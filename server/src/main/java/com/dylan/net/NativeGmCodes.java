package com.dylan.net;

import com.dylan.game.GameSession;
import com.dylan.game.SessionRegistry;
import com.dylan.pvf.GameScripts;
import com.dylan.pvf.script.ItemScript;
import com.dylan.store.GameStore;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 原生 GM 兑换码：组合奖励 CDK（主库 xr_campaign）与旧版单项码（gm60-rewards.db 的 gift 表），
 * 表结构/规则 JSON 与兼容桥接保持一致，便于两套工具共用数据。
 */
final class NativeGmCodes {
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final long MAX_CERA = 0xFFFF_FFFFL;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final GameStore store;
    private final GameScripts scripts;
    private final GatewayData data;

    NativeGmCodes(GameStore store, GameScripts scripts, GatewayData data) {
        this.store = store;
        this.scripts = scripts;
        this.data = data;
    }

    private static NativeGmApi.Reject reject(String message) {
        return NativeGmGuard.reject(message);
    }

    private static long now() {
        return System.currentTimeMillis() / 1000L;
    }

    private static String newCode(char first) {
        StringBuilder sb = new StringBuilder(15);
        sb.append(first);
        for (int i = 1; i < 15; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    private static String text(JsonObject b, String key) {
        if (!b.has(key) || b.get(key).isJsonNull()) {
            return "";
        }
        return b.get(key).getAsString();
    }

    private static long off(JsonObject b, String key, long fallback) {
        if (!b.has(key) || b.get(key).isJsonNull()) {
            return fallback;
        }
        return NativeGmGuard.integer(b, key, 0, Long.MAX_VALUE);
    }

    private static Map<String, Object> map() {
        return new LinkedHashMap<>();
    }

    private void ensureCampaign(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS xr_campaign(code TEXT PRIMARY KEY,"
                    + "batch TEXT,rule TEXT,expiry INTEGER,status TEXT DEFAULT '未使用',"
                    + "target INTEGER DEFAULT 0,owner INTEGER,day TEXT,stamp INTEGER DEFAULT 0)");
            s.execute("CREATE INDEX IF NOT EXISTS xr_limits ON xr_campaign(batch,day,owner)");
        }
    }

    // ---------------------------------------------------------------- 组合 CDK

    Object campaign(JsonObject b) throws SQLException {
        String op = text(b, "op");
        String code = text(b, "code").trim().toUpperCase(Locale.ROOT);
        long now = now();
        return NativeGmSafe.transaction(data, c -> {
            try {
                ensureCampaign(c);
                List<String> generated = new ArrayList<>();
                if ("generate".equals(op)) {
                    generateCampaign(c, b, now, generated);
                } else if ("claim".equals(op) || "revoke".equals(op)) {
                    claimOrRevokeCampaign(c, b, op, code, now);
                } else if (!"list".equals(op)) {
                    throw reject("操作无效");
                }
                return campaignResult(c, generated, now);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private void generateCampaign(Connection c, JsonObject b, long now, List<String> generated)
            throws SQLException {
        int n = (int) NativeGmGuard.integer(b, "n", 1, 1000);
        int days = b.has("days") ? (int) NativeGmGuard.integer(b, "days", 1, 3650) : 3650;
        int limit = b.has("limit") ? (int) NativeGmGuard.integer(b, "limit", 1, 10000) : 10000;
        long gold = off(b, "gold", 0);
        long points = off(b, "points", 0);
        if (gold > 1_000_000_000L || points > 1_000_000_000L) {
            throw reject("金币/点券数量过大");
        }
        String scope = text(b, "scope");
        if (scope.isEmpty()) {
            scope = "account";
        }
        if (!"account".equals(scope) && !"character".equals(scope)) {
            throw reject("作用域只能是 account 或 character");
        }
        List<JsonObject> items = new ArrayList<>();
        JsonElement els = b.get("items");
        if (els != null && !els.isJsonNull()) {
            if (!els.isJsonArray()) {
                throw reject("items 应为数组");
            }
            JsonArray array = els.getAsJsonArray();
            if (array.size() > 20) {
                throw reject("奖励物品最多 20 种");
            }
            for (JsonElement e : array) {
                if (!e.isJsonObject()) {
                    throw reject("奖励物品格式无效");
                }
                JsonObject item = e.getAsJsonObject();
                int id = (int) NativeGmGuard.integer(item, "id", 1, Integer.MAX_VALUE);
                int qty = (int) NativeGmGuard.integer(item, "qty", 1, 9999);
                if (scripts == null) {
                    throw reject("PVF 未读取，无法核对物品");
                }
                ItemScript script = scripts.item(id)
                        .orElseThrow(() -> reject("物品不存在：" + id));
                if (script.isAvatar()) {
                    throw reject("时装暂不走 CDK 邮件：" + id);
                }
                JsonObject normalized = new JsonObject();
                normalized.addProperty("id", id);
                normalized.addProperty("qty", qty);
                normalized.addProperty("name", script.name());
                items.add(normalized);
            }
        }
        if (items.isEmpty() && gold == 0 && points == 0) {
            throw reject("请配置有效奖励，最多 20 种物品");
        }
        JsonObject rule = new JsonObject();
        rule.addProperty("scope", scope);
        rule.addProperty("limit", limit);
        rule.addProperty("days", days);
        rule.addProperty("gold", gold);
        rule.addProperty("points", points);
        rule.addProperty("n", n);
        JsonArray itemArray = new JsonArray();
        for (JsonObject item : items) {
            itemArray.add(item);
        }
        rule.add("items", itemArray);
        String batch = UUID.randomUUID().toString().replace("-", "");
        long expiry = now + 86400L * days;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO xr_campaign(code,batch,rule,expiry) VALUES(?,?,?,?)")) {
            for (int i = 0; i < n; i++) {
                String key = newCode('X');
                ps.setString(1, key);
                ps.setString(2, batch);
                ps.setString(3, rule.toString());
                ps.setLong(4, expiry);
                ps.executeUpdate();
                generated.add(key);
            }
        }
    }

    private void claimOrRevokeCampaign(Connection c, JsonObject b, String op, String code, long now)
            throws SQLException {
        if (code.isEmpty()) {
            throw reject("请填写兑换码");
        }
        String ruleText;
        String batch;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT rule,batch,status,expiry FROM xr_campaign WHERE code = ?")) {
            ps.setString(1, code);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !"未使用".equals(rs.getString("status"))
                        || rs.getLong("expiry") <= now) {
                    throw reject("兑换码无效、已使用或过期");
                }
                ruleText = rs.getString("rule");
                batch = rs.getString("batch");
            }
        }
        if ("revoke".equals(op)) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE xr_campaign SET status='已作废' WHERE code=? AND status='未使用'")) {
                ps.setString(1, code);
                if (ps.executeUpdate() != 1) {
                    throw reject("兑换码状态已变化");
                }
            }
            return;
        }
        int target = (int) NativeGmGuard.integer(b, "target", 1, Integer.MAX_VALUE);
        long mId = NativeGmGuard.character(c, b, target);
        JsonObject rule;
        try {
            rule = JsonParser.parseString(ruleText).getAsJsonObject();
        } catch (RuntimeException e) {
            throw reject("兑换规则损坏");
        }
        String scope = rule.has("scope") ? rule.get("scope").getAsString() : "account";
        long owner = "account".equals(scope) ? mId : target;
        String day = LocalDate.now(ZoneId.systemDefault()).format(DAY);
        int limit = rule.has("limit") ? rule.get("limit").getAsInt() : 10000;
        int used;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM xr_campaign WHERE batch=? AND owner=? AND day=?")) {
            ps.setString(1, batch);
            ps.setLong(2, owner);
            ps.setString(3, day);
            try (ResultSet rs = ps.executeQuery()) {
                used = rs.next() ? rs.getInt(1) : 0;
            }
        }
        if (used >= limit) {
            throw reject("本批次今日兑换已达上限");
        }
        long points = rule.has("points") ? rule.get("points").getAsLong() : 0;
        long gold = rule.has("gold") ? rule.get("gold").getAsLong() : 0;
        if (points > 0) {
            requireAccountOffline(c, mId);
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE member_info SET cera = coalesce(cera,0) + ? WHERE m_id = ? "
                            + "AND coalesce(cera,0) <= ?")) {
                ps.setLong(1, points);
                ps.setLong(2, mId);
                ps.setLong(3, MAX_CERA - points);
                if (ps.executeUpdate() != 1) {
                    throw reject("点券写入失败或超出上限");
                }
            }
        }
        JsonArray items = rule.has("items") && rule.get("items").isJsonArray()
                ? rule.getAsJsonArray("items") : new JsonArray();
        for (JsonElement e : items) {
            if (!e.isJsonObject()) {
                throw reject("兑换规则损坏");
            }
            JsonObject item = e.getAsJsonObject();
            int itemId = item.get("id").getAsInt();
            long qty = item.get("qty").getAsLong();
            ItemScript script = scripts == null ? null : scripts.item(itemId).orElse(null);
            if (script == null) {
                throw reject("物品已失效：" + itemId);
            }
            insertSystemMail(c, target, itemId, qty, 0, now);
        }
        if (gold > 0) {
            insertSystemMail(c, target, 0, 0, gold, now);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE xr_campaign SET status='已兑换',target=?,owner=?,day=?,stamp=? "
                        + "WHERE code=? AND status='未使用'")) {
            ps.setInt(1, target);
            ps.setLong(2, owner);
            ps.setString(3, day);
            ps.setLong(4, now);
            ps.setString(5, code);
            if (ps.executeUpdate() != 1) {
                throw reject("兑换码状态已变化");
            }
        }
    }

    private void requireAccountOffline(Connection c, long mId) throws SQLException {
        for (GameSession s : SessionRegistry.all()) {
            if (s.isActive() && s.account() != null && s.account().mId() == mId) {
                throw reject("含点券的奖励需角色小退到选择界面后兑换");
            }
        }
        java.util.Set<Integer> present = store.gm().loadPresent();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT charac_no FROM charac_info WHERE m_id = ?")) {
            ps.setLong(1, mId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (present.contains(rs.getInt(1))) {
                        throw reject("含点券的奖励需角色小退到选择界面后兑换");
                    }
                }
            }
        }
    }

    private void insertSystemMail(Connection c, int characNo, long itemId, long addInfo,
                                  long gold, long now) throws SQLException {
        int endurance = 0;
        if (itemId != 0 && scripts != null) {
            endurance = scripts.item((int) itemId).map(ItemScript::durability).orElse(0);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO postal (occ_time, send_charac_no, receive_charac_no, seal_flag, "
                        + "item_id, add_info, endurance, upgrade, amplify_option, amplify_value, "
                        + "gold, send_charac_name, avata_flag, letter_id, unlimit_flag, extend_info) "
                        + "VALUES (datetime(?,'unixepoch','localtime'), 0, ?, 0, ?, ?, ?, 0, 0, 0, "
                        + "?, 'GM', 0, 0, 1, 0)")) {
            ps.setLong(1, now);
            ps.setInt(2, characNo);
            ps.setLong(3, itemId);
            ps.setLong(4, addInfo);
            ps.setInt(5, endurance);
            ps.setLong(6, gold);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("邮件写入失败");
            }
        }
    }

    private Map<String, Object> campaignResult(Connection c, List<String> generated, long now)
            throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT code,rule,expiry,status,target,stamp FROM xr_campaign "
                        + "ORDER BY rowid DESC LIMIT 1000");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                try {
                    JsonObject rule = JsonParser.parseString(rs.getString("rule")).getAsJsonObject();
                    row.put("scope", rule.has("scope") ? rule.get("scope").getAsString() : "");
                    row.put("limit", rule.has("limit") ? rule.get("limit").getAsLong() : 0);
                    row.put("days", rule.has("days") ? rule.get("days").getAsLong() : 0);
                    row.put("gold", rule.has("gold") ? rule.get("gold").getAsLong() : 0);
                    row.put("points", rule.has("points") ? rule.get("points").getAsLong() : 0);
                    List<Map<String, Object>> items = new ArrayList<>();
                    if (rule.has("items") && rule.get("items").isJsonArray()) {
                        for (JsonElement e : rule.getAsJsonArray("items")) {
                            JsonObject item = e.getAsJsonObject();
                            Map<String, Object> im = new LinkedHashMap<>();
                            im.put("id", item.has("id") ? item.get("id").getAsLong() : 0);
                            im.put("qty", item.has("qty") ? item.get("qty").getAsLong() : 0);
                            im.put("name", item.has("name") ? item.get("name").getAsString() : "");
                            items.add(im);
                        }
                    }
                    row.put("items", items);
                } catch (RuntimeException ignored) {
                    row.put("scope", "");
                    row.put("items", List.of());
                }
                long expires = rs.getLong("expiry");
                String status = rs.getString("status");
                if ("未使用".equals(status) && expires <= now) {
                    status = "已过期";
                }
                row.put("code", rs.getString("code"));
                row.put("expires", expires);
                row.put("status", status);
                row.put("target", rs.getInt("target"));
                row.put("time", rs.getLong("stamp"));
                rows.add(row);
            }
        }
        Map<String, Object> result = map();
        result.put("ok", true);
        result.put("rows", rows);
        result.put("generated", generated);
        return result;
    }

    // ---------------------------------------------------------------- 旧版单项码

    Object gift(JsonObject b) throws SQLException {
        String op = text(b, "op");
        String code = text(b, "code").trim().toUpperCase(Locale.ROOT);
        long now = now();
        List<String> generated = new ArrayList<>();
        if ("claim".equals(op)) {
            int target = (int) NativeGmGuard.integer(b, "target", 1, Integer.MAX_VALUE);
            try (Connection main = data.open()) {
                NativeGmGuard.character(main, b, target);
            }
        }
        try (Connection c = data.openRewards()) {
            c.setAutoCommit(false);
            try {
                try (Statement s = c.createStatement()) {
                    s.execute("CREATE TABLE IF NOT EXISTS gift(code TEXT PRIMARY KEY,item INTEGER,"
                            + "qty INTEGER,expires INTEGER,state TEXT DEFAULT '未使用',"
                            + "target INTEGER DEFAULT 0,stamp INTEGER DEFAULT 0)");
                }
                if ("generate".equals(op)) {
                    int n = (int) NativeGmGuard.integer(b, "n", 1, 1000);
                    int item = (int) NativeGmGuard.integer(b, "item", 1, Integer.MAX_VALUE);
                    int qty = (int) NativeGmGuard.integer(b, "qty", 1, 9999);
                    int days = (int) NativeGmGuard.integer(b, "days", 1, 3650);
                    long expiry = now + 86400L * days;
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO gift(code,item,qty,expires) VALUES(?,?,?,?)")) {
                        for (int i = 0; i < n; i++) {
                            String key = newCode('G');
                            ps.setString(1, key);
                            ps.setInt(2, item);
                            ps.setInt(3, qty);
                            ps.setLong(4, expiry);
                            ps.executeUpdate();
                            generated.add(key);
                        }
                    }
                    c.commit();
                } else if ("claim".equals(op)) {
                    int target = (int) NativeGmGuard.integer(b, "target", 1, Integer.MAX_VALUE);
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE gift SET state='待核对', target=?, stamp=? WHERE code=? "
                                    + "AND state='未使用' AND expires>?")) {
                        ps.setInt(1, target);
                        ps.setLong(2, now);
                        ps.setString(3, code);
                        ps.setLong(4, now);
                        if (ps.executeUpdate() != 1) {
                            throw reject("无效、已使用或已过期，未重复发放");
                        }
                    }
                    int item;
                    int qty;
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT item,qty FROM gift WHERE code=?")) {
                        ps.setString(1, code);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                throw reject("兑换码记录丢失");
                            }
                            item = rs.getInt(1);
                            qty = rs.getInt(2);
                        }
                    }
                    c.commit();
                    try {
                        if (scripts == null || scripts.item(item).isEmpty()) {
                            throw new IllegalStateException("物品已失效");
                        }
                        try (Connection main = data.open()) {
                            main.setAutoCommit(false);
                            try {
                                insertSystemMail(main, target, item, qty, 0, now);
                                main.commit();
                            } catch (RuntimeException | SQLException e) {
                                main.rollback();
                                throw e;
                            }
                        }
                    } catch (RuntimeException | SQLException e) {
                        throw reject("发放未确认，已锁定防重复，请核对：" + e.getMessage());
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE gift SET state='已兑换' WHERE code=? AND state='待核对'")) {
                        ps.setString(1, code);
                        ps.executeUpdate();
                    }
                    c.commit();
                } else if ("revoke".equals(op)) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE gift SET state='已作废', target=0, stamp=? WHERE code=? "
                                    + "AND state='未使用' AND expires>?")) {
                        ps.setLong(1, now);
                        ps.setString(2, code);
                        ps.setLong(3, now);
                        if (ps.executeUpdate() != 1) {
                            throw reject("无效、已使用或已过期");
                        }
                    }
                    c.commit();
                } else if ("list".equals(op)) {
                    c.commit();
                } else {
                    throw reject("操作无效");
                }
                List<Map<String, Object>> rows = giftResult(c, now);
                Map<String, Object> result = map();
                result.put("ok", true);
                result.put("rows", rows);
                result.put("generated", generated);
                return result;
            } catch (RuntimeException | SQLException e) {
                try {
                    c.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            }
        }
    }

    private List<Map<String, Object>> giftResult(Connection c, long now) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT code,item,qty,expires,state,target,stamp FROM gift "
                        + "ORDER BY rowid DESC LIMIT 1000");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long expires = rs.getLong("expires");
                String state = rs.getString("state");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("code", rs.getString("code"));
                row.put("item", rs.getInt("item"));
                row.put("qty", rs.getInt("qty"));
                row.put("expires", expires);
                row.put("status", "未使用".equals(state) && expires <= now ? "已过期" : state);
                row.put("target", rs.getInt("target"));
                row.put("time", rs.getLong("stamp"));
                rows.add(row);
            }
        }
        return rows;
    }
}
