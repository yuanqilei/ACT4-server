package com.dylan.net;

import com.dylan.game.SkillService;
import com.dylan.pvf.GameScripts;
import com.dylan.pvf.script.SkillScript;
import com.dylan.store.CharacterSkills;
import com.dylan.store.GameStore;
import com.dylan.store.blob.SkillSlots;
import com.google.gson.JsonObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 原生 GM 技能读写：按槽位读取/设置技能等级，离线写库、写前备份、回读校验。 */
final class NativeGmSkill {
    private final GameStore store;
    private final GameScripts scripts;
    private final GatewayData data;

    NativeGmSkill(GameStore store, GameScripts scripts, GatewayData data) {
        this.store = store;
        this.scripts = scripts;
        this.data = data;
    }

    Object skills(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        int job;
        try (Connection c = data.open()) {
            NativeGmGuard.character(c, b, id);
            job = job(c, id);
        }
        CharacterSkills skills = store.skill().loadSkills(id).orElse(null);
        List<Map<String, Object>> rows = new ArrayList<>();
        if (skills != null) {
            SkillSlots slots = skills.primary();
            for (int slot = 0; slot < SkillSlots.SLOTS; slot++) {
                if (slots.isEmptyAt(slot)) {
                    continue;
                }
                int skillIndex = slots.skillIndexAt(slot);
                int level = slots.levelAt(slot);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("slot", slot);
                row.put("skillIndex", skillIndex);
                row.put("level", level);
                row.put("name", "");
                rows.add(row);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("remainSp", skills == null ? 0 : skills.remainSp());
        out.put("usedSp", usedSp(id));
        out.put("job", job);
        out.put("rows", rows);
        return out;
    }

    private int job(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT job FROM charac_info WHERE charac_no = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private long usedSp(int id) {
        try (Connection c = data.open(); PreparedStatement ps = c.prepareStatement(
                "SELECT used_sp FROM skill WHERE charac_no = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        } catch (SQLException e) {
            return 0;
        }
    }

    Object set(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        int slot = (int) NativeGmGuard.integer(b, "slot", 0, SkillSlots.SLOTS - 1);
        int skillIndex = (int) NativeGmGuard.integer(b, "skillIndex", 1, 65535);
        int level = (int) NativeGmGuard.integer(b, "level", 0, 255);
        NativeGmGuard.offline(store, id);
        String snapshot = NativeGmGuard.backup(data);
        return NativeGmSafe.transaction(data, c -> {
            try {
                NativeGmGuard.character(c, b, id);
                int job = job(c, id);
                CharacterSkills skills;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT remain_sp, skill_slot, skill_slot_2nd FROM skill WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw NativeGmGuard.reject("角色没有技能行");
                        }
                        skills = new CharacterSkills(id, rs.getLong(1),
                                SkillSlots.decode(rs.getBytes(2)), SkillSlots.decode(rs.getBytes(3)));
                    }
                }
                SkillSlots primary = skills.primary();
                boolean empty = primary.isEmptyAt(slot);
                int current = empty ? 0 : primary.skillIndexAt(slot);
                if (level == 0) {
                    if (empty) {
                        throw NativeGmGuard.reject("槽 " + slot + " 本来就是空的");
                    }
                    if (current != skillIndex) {
                        throw NativeGmGuard.reject("槽位技能与请求不一致");
                    }
                    primary.clear(slot);
                } else {
                    if (!empty && current != skillIndex) {
                        throw NativeGmGuard.reject("槽位技能与请求不一致");
                    }
                    if (empty && !skillExists(job, skillIndex)) {
                        throw NativeGmGuard.reject("该职业没有技能 " + skillIndex);
                    }
                    primary.set(slot, skillIndex, level);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE skill SET skill_slot = ? WHERE charac_no = ?")) {
                    ps.setBytes(1, primary.encode());
                    ps.setInt(2, id);
                    if (ps.executeUpdate() != 1) {
                        throw new SQLException("更新技能表失败");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT skill_slot FROM skill WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || !java.util.Arrays.equals(
                                SkillSlots.decode(rs.getBytes(1)).encode(), primary.encode())) {
                            throw NativeGmGuard.reject("回读校验失败，已回滚");
                        }
                    }
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("ok", true);
                out.put("slot", slot);
                out.put("skillIndex", skillIndex);
                out.put("level", level);
                out.put("message", "技能已保存（写前备份：" + snapshot + "）");
                return out;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private boolean skillExists(int job, int skillIndex) {
        if (scripts == null || scripts.skills() == null) {
            return false;
        }
        return scripts.skills().skill(job, skillIndex)
                .map(s -> s.maximumLevel() > 0)
                .orElse(false);
    }
}
