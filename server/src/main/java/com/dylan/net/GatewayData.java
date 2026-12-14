package com.dylan.net;

import com.dylan.account.AccountService;
import com.dylan.store.AccountStore;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import java.util.*;

final class GatewayData {
    private final String game;
    private final Path dir;
    private final SecureRandom random = new SecureRandom();

    GatewayData(String url) throws SQLException {
        if (!url.startsWith("jdbc:sqlite:") || url.contains("?") || url.contains(":memory:"))
            throw new SQLException("需要本地 SQLite 文件");
        game = url;
        dir = Path.of(url.substring("jdbc:sqlite:".length())).toAbsolutePath().getParent();
        try (var c = open(); var s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS gw.config(key TEXT PRIMARY KEY,value TEXT NOT NULL)");
            s.execute("INSERT OR IGNORE INTO gw.config VALUES('cdk_required','1')");
            s.execute("CREATE TABLE IF NOT EXISTS gw.cdkey(code TEXT PRIMARY KEY,kind TEXT NOT NULL DEFAULT 'register',"
                    + "used_by TEXT NOT NULL DEFAULT '',used_at INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL DEFAULT 0)");
        }
    }

    Connection open() throws SQLException {
        Connection c = DriverManager.getConnection(game);
        try (var q = c.prepareStatement("ATTACH DATABASE ? AS gw")) {
            q.setString(1,dir.resolve("gateway.db").toString());
            q.execute();
            return c;
        } catch (SQLException ex) { c.close(); throw ex; }
    }

    private String hash(String password) {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        var spec = new PBEKeySpec(password.toCharArray(),salt,600000,256);
        try {
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return "$pbkdf2$600000$" + HexFormat.of().formatHex(salt) + "$" + HexFormat.of().formatHex(key);
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
        finally { spec.clearPassword(); }
    }

    String invite() throws SQLException {
        byte[] bytes = new byte[10];
        random.nextBytes(bytes);
        String code = "XR-" + HexFormat.of().withUpperCase().formatHex(bytes);
        try (var c = open(); var q = c.prepareStatement("INSERT INTO gw.cdkey(code,created_at) VALUES(?,unixepoch())")) {
            q.setString(1,code);
            q.executeUpdate();
            return code;
        }
    }

    /** 旧版单项兑换码库（gm60-rewards.db），与兼容桥接共用同一份数据。 */
    Connection openRewards() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("gm60-rewards.db"));
    }

    boolean register(String user,String password,String code) throws SQLException {
        try (var c = open()) {
            c.setAutoCommit(false);
            try (var s = c.createStatement();
                 var use = c.prepareStatement("UPDATE gw.cdkey SET used_by=?,used_at=unixepoch() WHERE code=? "
                         + "AND kind='register' AND used_by='' AND used_at=0");
                 var add = c.prepareStatement("INSERT INTO member_info(user_id,user_name,passwd,nickname,slot,reg_date) "
                         + "VALUES(?,?,?,?,?,unixepoch())")) {
                boolean required;
                try (var rs=s.executeQuery("SELECT value FROM gw.config WHERE key='cdk_required'")) {
                    required = !rs.next() || !"0".equals(rs.getString(1));
                }
                if (required) {
                    use.setString(1,user);
                    use.setString(2,code.trim().toUpperCase(Locale.ROOT));
                    if (use.executeUpdate()!=1) { c.rollback(); return false; }
                }
                add.setString(1,user);
                add.setString(2,user);
                add.setString(3,hash(password));
                add.setString(4,user);
                add.setInt(5,AccountStore.DEFAULT_CHARACTER_SLOTS);
                add.executeUpdate();
                c.commit();
                return true;
            } catch (SQLException | RuntimeException e) { c.rollback(); throw e; }
        }
    }

    boolean change(AccountService auth,AccountStore accounts,String user,String old,String next) throws SQLException {
        var before = accounts.findCredential(user);
        if (before.isEmpty() || !auth.loginExisting(user,old).ok() || old.equals(next)) return false;
        try (var c = open()) {
            c.setAutoCommit(false);
            try (var q = c.prepareStatement("UPDATE member_info SET passwd=? WHERE user_id=? AND passwd=? AND state=1");
                 var s = c.createStatement()) {
                q.setString(1,hash(next));
                q.setString(2,user);
                q.setString(3,before.get().password());
                if (q.executeUpdate()!=1) { c.rollback(); return false; }
                if (s.executeQuery("SELECT 1 FROM sqlite_master WHERE name='gw_login_token'").next()) {
                    try (var revoke = c.prepareStatement("DELETE FROM gw_login_token WHERE user_id=?")) {
                        revoke.setString(1,user);
                        revoke.executeUpdate();
                    }
                }
                c.commit();
                return true;
            } catch (SQLException e) { c.rollback(); throw e; }
        }
    }

    synchronized Path backup() throws Exception {
        var base = Files.createDirectories(dir.resolve("backups"));
        var folder = Files.createTempDirectory(base,"snapshot-");
        try (var c = open()) {
            var sources = new LinkedHashMap<String,String>();
            sources.put("main","s1a5.db");
            sources.put("gw","gateway.db");
            Path rewards = dir.resolve("gm60-rewards.db");
            if (Files.isRegularFile(rewards)) {
                try (var attach = c.prepareStatement("ATTACH DATABASE ? AS rewards")) {
                    attach.setString(1,rewards.toString());
                    attach.execute();
                }
                sources.put("rewards","gm60-rewards.db");
            }
            for (String db : sources.keySet()) {
                Path file = folder.resolve(sources.get(db));
                try (var q=c.prepareStatement("VACUUM "+db+" INTO ?")) {
                    q.setString(1,file.toString());
                    q.execute();
                }
                try (var check=DriverManager.getConnection("jdbc:sqlite:"+file);
                     var s=check.createStatement(); var result=s.executeQuery("PRAGMA quick_check")) {
                    if (!result.next() || !"ok".equals(result.getString(1))) throw new SQLException("快照校验失败");
                }
            }
        }
        Files.createFile(folder.resolve("COMPLETE"));
        return folder;
    }

    /**
     * 单次写库前的整库快照（只备份主库）。先 VACUUM INTO 生成独立文件并 quick_check，
     * 校验通过才写 COMPLETE 标记；调用方必须确认文件成功后才允许继续写库。
     */
    synchronized Path backupBeforeWrite() throws Exception {
        var base = Files.createDirectories(dir.resolve("backups"));
        var folder = Files.createTempDirectory(base, "write-");
        Path file = folder.resolve("s1a5.db");
        try (var c = open(); var q = c.prepareStatement("VACUUM main INTO ?")) {
            q.setString(1, file.toString());
            q.execute();
        }
        try (var check = DriverManager.getConnection("jdbc:sqlite:" + file);
             var s = check.createStatement(); var result = s.executeQuery("PRAGMA quick_check")) {
            if (!result.next() || !"ok".equals(result.getString(1))) {
                throw new SQLException("写前备份校验失败");
            }
        }
        Files.createFile(folder.resolve("COMPLETE"));
        return folder;
    }
}
