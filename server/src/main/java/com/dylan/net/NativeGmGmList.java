package com.dylan.net;

import com.dylan.store.GameStore;
import com.google.gson.JsonObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 原生 GM 的 GM 名单（gm_manifest）：账号进/出 GM 权限，重启服务端后生效。 */
final class NativeGmGmList {
    private final GameStore store;
    private final GatewayData data;

    NativeGmGmList(GameStore store, GatewayData data) {
        this.store = store;
        this.data = data;
    }

    Object list(JsonObject b) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        List<Map<String, Object>> accounts = new ArrayList<>();
        try (Connection c = data.open()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT g.m_id, m.user_id, g.level FROM gm_manifest g "
                            + "LEFT JOIN member_info m ON m.m_id = g.m_id ORDER BY g.m_id");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("mId", rs.getLong("m_id"));
                    row.put("userName", rs.getString("user_id") == null
                            ? "" : rs.getString("user_id"));
                    row.put("level", rs.getInt("level"));
                    rows.add(row);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT m_id, user_id, user_name FROM member_info "
                            + "ORDER BY m_id DESC LIMIT 1000");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> account = new LinkedHashMap<>();
                    account.put("mId", rs.getLong("m_id"));
                    account.put("userId", rs.getString("user_id") == null
                            ? "" : rs.getString("user_id"));
                    account.put("userName", rs.getString("user_name") == null
                            ? "" : rs.getString("user_name"));
                    accounts.add(account);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("rows", rows);
        out.put("accounts", accounts);
        return out;
    }

    Object add(JsonObject b) throws SQLException {
        String account = bodyText(b, "account");
        if (account.isEmpty() || account.length() > 64) {
            throw NativeGmGuard.reject("请填写账号名或账号编号");
        }
        int level = b.has("level") ? (int) NativeGmGuard.integer(b, "level", 1, 255) : 1;
        long mId;
        try (Connection c = data.open()) {
            mId = resolve(c, account);
        }
        if (mId <= 0) {
            throw NativeGmGuard.reject("账号不存在：" + account);
        }
        String snapshot = NativeGmGuard.backup(data);
        long finalMId = mId;
        return NativeGmSafe.transaction(data, c -> {
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO gm_manifest (m_id, level) VALUES (?, ?) "
                                + "ON CONFLICT(m_id) DO UPDATE SET level = excluded.level")) {
                    ps.setLong(1, finalMId);
                    ps.setInt(2, level);
                    if (ps.executeUpdate() != 1) {
                        throw new SQLException("写 GM 名单失败");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT level FROM gm_manifest WHERE m_id = ?")) {
                    ps.setLong(1, finalMId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getInt(1) != level) {
                            throw NativeGmGuard.reject("回读校验失败，已回滚");
                        }
                    }
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("ok", true);
                out.put("mId", finalMId);
                out.put("level", level);
                out.put("message", "账号「" + account + "」(账号编号 " + finalMId
                        + ") 加入 GM 名单（等级 " + level + "，重启服务端生效，写前备份："
                        + snapshot + "）");
                return out;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    Object remove(JsonObject b) throws SQLException {
        long mId = NativeGmGuard.integer(b, "mId", 1, Long.MAX_VALUE);
        String snapshot = NativeGmGuard.backup(data);
        return NativeGmSafe.transaction(data, c -> {
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM gm_manifest WHERE m_id = ?")) {
                    ps.setLong(1, mId);
                    if (ps.executeUpdate() != 1) {
                        throw NativeGmGuard.reject("账号 " + mId + " 不在 GM 名单里");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM gm_manifest WHERE m_id = ?")) {
                    ps.setLong(1, mId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getInt(1) != 0) {
                            throw NativeGmGuard.reject("回读校验失败，已回滚");
                        }
                    }
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("ok", true);
                out.put("mId", mId);
                out.put("message", "账号 " + mId + " 已移出 GM 名单（重启服务端生效，写前备份："
                        + snapshot + "）");
                return out;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static String bodyText(JsonObject b, String key) {
        if (!b.has(key) || b.get(key).isJsonNull()) {
            return "";
        }
        return b.get(key).getAsString().trim();
    }

    /** 账号名（user_id）优先；找不到且输入纯数字时再按账号编号查。 */
    private static long resolve(Connection c, String account) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m_id FROM member_info WHERE user_id = ? ORDER BY m_id LIMIT 1")) {
            ps.setString(1, account);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        }
        if (account.matches("[0-9]{1,18}")) {
            long id;
            try {
                id = Long.parseLong(account);
            } catch (NumberFormatException e) {
                return 0;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT m_id FROM member_info WHERE m_id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return rs.getLong(1);
                    }
                }
            }
        }
        return 0;
    }
}
