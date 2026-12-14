package com.dylan.net;

import com.dylan.game.GameSession;
import com.dylan.game.SessionRegistry;
import com.dylan.store.GameStore;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** 原生 GM 各模块共用的参数校验、在线判定、备份与事务工具。 */
final class NativeGmGuard {
    private NativeGmGuard() {
    }

    static NativeGmApi.Reject reject(String message) {
        return new NativeGmApi.Reject(message);
    }

    static long integer(JsonObject b, String key, long min, long max) {
        if (!b.has(key) || b.get(key).isJsonNull() || !b.get(key).isJsonPrimitive()
                || !b.get(key).getAsJsonPrimitive().isNumber()) {
            throw reject("缺少或无效的参数 " + key);
        }
        long value;
        try {
            value = b.get(key).getAsBigDecimal().longValueExact();
        } catch (RuntimeException e) {
            throw reject("参数 " + key + " 不是有效整数");
        }
        if (value < min || value > max) {
            throw reject("参数 " + key + " 超出允许范围 " + min + ".." + max);
        }
        return value;
    }

    /** 校验角色存在且未删除；请求带 mId/account 时同时校验归属。 */
    static long character(Connection c, JsonObject b, int characNo) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT m_id, delete_flag FROM charac_info WHERE charac_no = ?")) {
            ps.setInt(1, characNo);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw reject("角色不存在：" + characNo);
                }
                if (rs.getInt("delete_flag") != 0) {
                    throw reject("角色已删除：" + characNo);
                }
                long mId = rs.getLong("m_id");
                if (b.has("mId") && !b.get("mId").isJsonNull()
                        && integer(b, "mId", 0, Long.MAX_VALUE) != mId) {
                    throw reject("角色不属于该账号");
                }
                if (!b.has("mId") && b.has("account") && !b.get("account").isJsonNull()) {
                    try (PreparedStatement q = c.prepareStatement(
                            "SELECT user_id FROM member_info WHERE m_id = ?")) {
                        q.setLong(1, mId);
                        try (ResultSet r = q.executeQuery()) {
                            if (!r.next() || !b.get("account").getAsString().equals(r.getString(1))) {
                                throw reject("角色不属于该账号");
                            }
                        }
                    }
                }
                return mId;
            }
        }
    }

    static void offline(GameStore store, int characNo) {
        for (GameSession session : SessionRegistry.playing()) {
            if (session.characNo() == characNo) {
                throw reject("角色正在游戏中，请先在游戏内小退到角色选择界面");
            }
        }
        boolean present;
        try {
            present = store.gm().loadPresent().contains(characNo);
        } catch (RuntimeException e) {
            throw reject("无法确认角色是否在线，已拒绝写入");
        }
        if (present) {
            throw reject("角色正在游戏中，请先在游戏内小退到角色选择界面");
        }
    }

    static String backup(GatewayData data) {
        try {
            return data.backupBeforeWrite().toString();
        } catch (Exception e) {
            throw reject("写前备份失败，已拒绝写入");
        }
    }

    static List<Integer> ids(JsonObject b, String key, boolean required) {
        if (!b.has(key) || b.get(key).isJsonNull()) {
            if (required) {
                throw reject("缺少参数 " + key);
            }
            return List.of();
        }
        JsonElement el = b.get(key);
        if (!el.isJsonArray()) {
            throw reject("参数 " + key + " 应为数组");
        }
        JsonArray array = el.getAsJsonArray();
        if (array.size() > 200) {
            throw reject("一次最多处理 200 个任务");
        }
        List<Integer> out = new ArrayList<>();
        for (JsonElement e : array) {
            int id;
            try {
                id = e.getAsBigDecimal().intValueExact();
            } catch (RuntimeException ex) {
                throw reject("任务号不是有效整数");
            }
            if (id < 1 || id > 29999) {
                throw reject("任务号超出范围：" + id);
            }
            out.add(id);
        }
        if (required && out.isEmpty()) {
            throw reject("请先选择任务");
        }
        return out;
    }
}
