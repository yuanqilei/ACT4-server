package com.dylan.net;

import com.dylan.game.GameSession;
import com.dylan.game.SessionRegistry;
import com.dylan.game.SkillChanger;
import com.dylan.game.SkillService;
import com.dylan.pvf.GameScripts;
import com.dylan.pvf.script.CharacterScript;
import com.dylan.pvf.script.ExpTable;
import com.dylan.pvf.script.SkillScript;
import com.dylan.store.CharacterSkills;
import com.dylan.store.GameStore;
import com.dylan.store.QuestClearFlags;
import com.dylan.store.blob.SkillSlots;
import com.google.gson.JsonObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 原生 GM 角色属性读写：等级/经验/SP、金币、点券、决斗胜点、疲劳、职业/转职。
 *
 * <p>写流程与背包模块一致：角色不在游戏中才允许写；写前整库备份；单连接事务；
 * 提交前回读校验。角色属性被服务端内存持有，在线直写会被覆盖，所以一律拒绝。
 */
final class NativeGmCharacter {
    private static final int MAX_JOB = 5;
    private static final int MAX_FIRST_GROW = 5;
    private static final int MAX_SECOND_GROW = 1;
    private static final long MAX_U32 = 0xFFFF_FFFFL;
    private static final long MAX_SP = Integer.MAX_VALUE;

    private final GameStore store;
    private final GameScripts scripts;
    private final GatewayData data;

    NativeGmCharacter(GameStore store, GameScripts scripts, GatewayData data) {
        this.store = store;
        this.scripts = scripts;
        this.data = data;
    }

    private static NativeGmApi.Reject reject(String message) {
        return new NativeGmApi.Reject(message);
    }

    private static long integer(JsonObject b, String key, long min, long max) {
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

    private static long character(Connection c, JsonObject b, int characNo) throws SQLException {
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
                if (b.has("mId") == false && b.has("account")) {
                    // 账号名校验（可选）：避免界面切错账号时写到其他角色的数据。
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

    private static void offline(GameStore store, int characNo) {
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

    /** 账号级数值（点券）在该账号任意角色在游戏中时都拒绝写。 */
    private void offlineAccount(long mId) throws SQLException {
        java.util.List<Integer> characNos = new java.util.ArrayList<>();
        try (Connection c = data.open(); PreparedStatement ps = c.prepareStatement(
                "SELECT charac_no FROM charac_info WHERE m_id = ?")) {
            ps.setLong(1, mId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    characNos.add(rs.getInt(1));
                }
            }
        }
        for (int characNo : characNos) {
            offline(store, characNo);
        }
        for (GameSession session : SessionRegistry.all()) {
            if (session.isActive() && session.account() != null
                    && session.account().mId() == mId) {
                throw reject("账号有角色正在游戏中，请先在游戏内小退到角色选择界面");
            }
        }
    }

    private String backup() {
        try {
            return data.backupBeforeWrite().toString();
        } catch (Exception e) {
            throw reject("写前备份失败，已拒绝写入");
        }
    }

    private Object write(JsonObject b, int characNo, java.util.function.Function<Connection, Object> body)
            throws SQLException {
        offline(store, characNo);
        String snapshot = backup();
        return NativeGmSafe.transaction(data, c -> {
            try {
                character(c, b, characNo);
                Object result = body.apply(c);
                if (result instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> mutable = (Map<String, Object>) map;
                    mutable.put("ok", true);
                    mutable.put("message", String.valueOf(mutable.getOrDefault("message", "已保存"))
                            + "（写前备份：" + snapshot + "）");
                }
                return result;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static Map<String, Object> result() {
        return new LinkedHashMap<>();
    }

    // ---------------------------------------------------------------- 读取

    Object detail(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        try (Connection c = data.open()) {
            character(c, b, id);
            Map<String, Object> row = result();
            try (PreparedStatement ps = c.prepareStatement("""
                    SELECT c.charac_no, c.m_id, c.charac_name, c.job, c.lev, c.exp, c.grow_type,
                           c.village, c.sex, c.expert_job, c.max_fatigue,
                           coalesce(st.fatigue,0) AS fatigue,
                           coalesce(st.used_fatigue,0) AS used_fatigue,
                           coalesce(k.remain_sp,0) AS remain_sp,
                           coalesce(k.used_sp,0) AS used_sp,
                           coalesce(i.money,0) AS money,
                           coalesce(i.coin,0) AS coin,
                           coalesce(m.cera,0) AS cera,
                           coalesce(p.win_point,0) AS win_point
                    FROM charac_info c
                    JOIN member_info m ON m.m_id = c.m_id
                    LEFT JOIN charac_stat st ON st.charac_no = c.charac_no
                    LEFT JOIN skill k ON k.charac_no = c.charac_no
                    LEFT JOIN inventory i ON i.charac_no = c.charac_no
                    LEFT JOIN pvp_result p ON p.charac_no = c.charac_no
                    WHERE c.charac_no = ?""")) {
                ps.setInt(1, id);
                try (ResultSet r = ps.executeQuery()) {
                    if (!r.next()) {
                        throw reject("角色不存在：" + id);
                    }
                    row.put("characNo", r.getInt("charac_no"));
                    row.put("mId", r.getLong("m_id"));
                    row.put("name", r.getString("charac_name"));
                    row.put("job", r.getInt("job"));
                    row.put("lev", r.getInt("lev"));
                    row.put("exp", r.getLong("exp"));
                    row.put("growType", r.getInt("grow_type"));
                    row.put("village", r.getInt("village"));
                    row.put("sex", r.getInt("sex"));
                    row.put("expertJob", r.getInt("expert_job"));
                    row.put("maxFatigue", r.getInt("max_fatigue"));
                    row.put("fatigue", r.getInt("fatigue"));
                    row.put("usedFatigue", r.getInt("used_fatigue"));
                    row.put("remainSp", r.getLong("remain_sp"));
                    row.put("usedSp", r.getLong("used_sp"));
                    row.put("money", r.getLong("money"));
                    row.put("coin", r.getLong("coin"));
                    row.put("cera", r.getLong("cera"));
                    row.put("winPoint", r.getLong("win_point"));
                }
            }
            if (scripts != null && scripts.expTable() != null) {
                ExpTable table = scripts.expTable();
                int lev = ((Number) row.get("lev")).intValue();
                int max = Math.max(1, Math.min(ServerConfig.MAX_CHARACTER_LEVEL, table.maxLevel()));
                row.put("currentLevelExp", table.levelBottom(lev));
                if (lev < max) {
                    row.put("nextLevelExp", table.levelBottom(lev + 1));
                }
            }
            row.put("ok", true);
            return row;
        }
    }

    // ---------------------------------------------------------------- 等级 / 经验

    Object level(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        int target = (int) integer(b, "level", 1, 1000);
        if (scripts == null || scripts.expTable() == null) {
            throw reject("PVF 经验表未读取，无法改等级");
        }
        ExpTable table = scripts.expTable();
        int max = Math.max(1, Math.min(ServerConfig.MAX_CHARACTER_LEVEL, table.maxLevel()));
        if (target > max) {
            throw reject("等级超出上限 " + max);
        }
        return write(b, id, c -> {
            try {
                int before;
                long expBefore;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT lev, exp FROM charac_info WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw reject("角色不存在：" + id);
                        }
                        before = rs.getInt("lev");
                        expBefore = rs.getLong("exp");
                    }
                }
                long exp;
                long sp = loadRemainSp(c, id);
                if (target == before) {
                    long bottom = table.levelBottom(target);
                    long top = target >= max ? Long.MAX_VALUE : table.levelBottom(target + 1);
                    exp = Math.clamp(expBefore, bottom, top == Long.MAX_VALUE ? top : top - 1);
                    if (exp == expBefore) {
                        Map<String, Object> r = result();
                        r.put("lev", before);
                        r.put("exp", exp);
                        r.put("changed", false);
                        r.put("message", "累计经验已在合法区间，不用重算");
                        return r;
                    }
                } else {
                    exp = table.levelBottom(target);
                    int spPerLevel = store.growthTable().spAtLevelUp(target > before ? target : target + 1);
                    long delta = (long) spPerLevel * (target - before);
                    sp = Math.clamp(sp + delta, 0L, MAX_SP);
                    saveRemainSp(c, id, sp);
                }
                saveLevelExp(c, id, target, exp);
                verifyLevelExp(c, id, target, exp);
                Map<String, Object> r = result();
                r.put("lev", target);
                r.put("exp", exp);
                r.put("remainSp", sp);
                r.put("changed", true);
                r.put("message", "等级 " + before + " → " + target + "，累计经验 " + exp);
                return r;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static void saveLevelExp(Connection c, int id, int level, long exp) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE charac_info SET lev = ?, exp = ? WHERE charac_no = ?")) {
            ps.setInt(1, level);
            ps.setInt(2, (int) exp);
            ps.setInt(3, id);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("更新等级失败");
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE charac_stat SET exp = ? WHERE charac_no = ?")) {
            ps.setInt(1, (int) exp);
            ps.setInt(2, id);
            ps.executeUpdate();
        }
    }

    private static void verifyLevelExp(Connection c, int id, int level, long exp) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT lev, exp FROM charac_info WHERE charac_no = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getInt(1) != level || rs.getLong(2) != exp) {
                    throw reject("回读校验失败，已回滚");
                }
            }
        }
    }

    private static long loadRemainSp(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT remain_sp FROM skill WHERE charac_no = ?")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    private static void saveRemainSp(Connection c, int id, long sp) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE skill SET remain_sp = ? WHERE charac_no = ?")) {
            ps.setLong(1, Math.clamp(sp, 0L, MAX_U32));
            ps.setInt(2, id);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("更新 SP 失败");
            }
        }
    }

    // ---------------------------------------------------------------- 单项数值

    Object sp(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        long value = integer(b, "sp", 0, MAX_SP);
        return write(b, id, c -> {
            try {
                saveRemainSp(c, id, value);
                if (loadRemainSp(c, id) != value) {
                    throw reject("回读校验失败，已回滚");
                }
                Map<String, Object> r = result();
                r.put("remainSp", value);
                r.put("message", "SP 已保存");
                return r;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    Object money(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        long value = integer(b, "money", 0, MAX_U32);
        return write(b, id, c -> {
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE inventory SET money = ? WHERE charac_no = ?")) {
                    ps.setLong(1, value);
                    ps.setInt(2, id);
                    if (ps.executeUpdate() != 1) {
                        throw new SQLException("更新金币失败");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT money FROM inventory WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getLong(1) != value) {
                            throw reject("回读校验失败，已回滚");
                        }
                    }
                }
                Map<String, Object> r = result();
                r.put("money", value);
                r.put("message", "金币已保存");
                return r;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    Object cera(JsonObject b) throws SQLException {
        long mId = integer(b, "mId", 1, Long.MAX_VALUE);
        long value = integer(b, "cera", 0, MAX_U32);
        offlineAccount(mId);
        String snapshot = backup();
        return NativeGmSafe.transaction(data, c -> {
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE member_info SET cera = ? WHERE m_id = ?")) {
                    ps.setLong(1, value);
                    ps.setLong(2, mId);
                    if (ps.executeUpdate() != 1) {
                        throw reject("账号不存在：" + mId);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT cera FROM member_info WHERE m_id = ?")) {
                    ps.setLong(1, mId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getLong(1) != value) {
                            throw reject("回读校验失败，已回滚");
                        }
                    }
                }
                Map<String, Object> r = result();
                r.put("ok", true);
                r.put("mId", mId);
                r.put("cera", value);
                r.put("message", "点券已保存（写前备份：" + snapshot + "）");
                return r;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    Object winPoint(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        long value = integer(b, "winPoint", 0, MAX_U32);
        return write(b, id, c -> {
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE pvp_result SET win_point = ? WHERE charac_no = ?")) {
                    ps.setLong(1, value);
                    ps.setInt(2, id);
                    if (ps.executeUpdate() != 1) {
                        throw reject("角色没有决斗记录行");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT win_point FROM pvp_result WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getLong(1) != value) {
                            throw reject("回读校验失败，已回滚");
                        }
                    }
                }
                Map<String, Object> r = result();
                r.put("winPoint", value);
                r.put("message", "决斗胜点已保存");
                return r;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    Object fatigue(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        return write(b, id, c -> {
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE charac_stat SET fatigue = 0, used_fatigue = 0 WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    if (ps.executeUpdate() != 1) {
                        throw reject("角色没有状态行");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT fatigue, used_fatigue FROM charac_stat WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getInt(1) != 0 || rs.getInt(2) != 0) {
                            throw reject("回读校验失败，已回滚");
                        }
                    }
                }
                Map<String, Object> r = result();
                r.put("fatigue", 0);
                r.put("usedFatigue", 0);
                r.put("message", "疲劳已恢复");
                return r;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    // ---------------------------------------------------------------- 职业 / 转职

    Object characterClass(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        int job = (int) integer(b, "job", 0, MAX_JOB);
        int first = (int) integer(b, "firstGrow", 0, MAX_FIRST_GROW);
        int second = (int) integer(b, "secondGrow", 0, MAX_SECOND_GROW);
        if (first == 0 && second != 0) {
            throw reject("未转职不能设置觉醒");
        }
        if (scripts == null) {
            throw reject("PVF 未读取，无法重建技能");
        }
        CharacterScript characterScript = scripts.characterScript(job)
                .orElseThrow(() -> reject("职业不存在：" + job));
        return write(b, id, c -> {
            try {
                int lev;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT lev FROM charac_info WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw reject("角色不存在：" + id);
                        }
                        lev = rs.getInt(1);
                    }
                }
                SkillSlots primary = SkillService.initialSlots(scripts, job);
                for (CharacterScript.InitialSkill entry : characterScript.growTypeSkills(first)) {
                    growtypeSkill(primary, job, entry.skillId(), entry.level());
                }
                if (second > 0) {
                    for (CharacterScript.InitialSkill entry
                            : characterScript.awakeningSkillsForGrowType(first, second)) {
                        growtypeSkill(primary, job, entry.skillId(), entry.level());
                    }
                }
                QuestClearFlags cleared = store.quest().loadQuests(id)
                        .map(q -> q.cleared()).orElseGet(QuestClearFlags::empty);
                long totalSp = SkillChanger.totalSp(store, scripts, cleared, lev).total();
                int packed = ((second & 0x07) << 4) | (first & 0x0F);
                CharacterSkills existing = store.skill().loadSkills(id).orElse(null);
                SkillSlots secondary = existing == null ? SkillSlots.empty() : existing.secondary();
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE charac_info SET job = ?, grow_type = ? WHERE charac_no = ?")) {
                    ps.setInt(1, job);
                    ps.setInt(2, packed);
                    ps.setInt(3, id);
                    if (ps.executeUpdate() != 1) {
                        throw reject("角色不存在：" + id);
                    }
                }
                saveSkills(c, id, totalSp, primary, secondary);
                // 回读校验
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT job, grow_type FROM charac_info WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || rs.getInt(1) != job || rs.getInt(2) != packed) {
                            throw reject("回读校验失败，已回滚");
                        }
                    }
                }
                Map<String, Object> r = result();
                r.put("job", job);
                r.put("growType", packed);
                r.put("remainSp", totalSp);
                r.put("message", "职业/转职已保存，技能表已按新职业重建，SP " + totalSp);
                return r;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static void saveSkills(Connection c, int id, long remainSp, SkillSlots primary,
                                   SkillSlots secondary) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE skill SET remain_sp = ?, skill_slot = ?, skill_slot_2nd = ? WHERE charac_no = ?")) {
            ps.setLong(1, Math.clamp(remainSp, 0L, MAX_SP));
            ps.setBytes(2, primary.encode());
            ps.setBytes(3, secondary.encode());
            ps.setInt(4, id);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("更新技能表失败");
            }
        }
    }

    /** 与 SkillService.growtypeSkill 相同：按技能组/快捷栏放置并截到最大等级。 */
    private void growtypeSkill(SkillSlots slots, int job, int skillId, int level) {
        int at = -1;
        for (int slot = 0; slot < SkillSlots.SLOTS; slot++) {
            if (!slots.isEmptyAt(slot) && slots.skillIndexAt(slot) == skillId) {
                at = slot;
                break;
            }
        }
        if (level <= 0) {
            if (at >= 0) {
                slots.clear(at);
            }
            return;
        }
        var definition = scripts.skills() == null
                ? java.util.Optional.<SkillScript>empty()
                : scripts.skills().skill(job, skillId);
        if (definition.isEmpty()) {
            return;
        }
        SkillScript skill = definition.get();
        int capped = Math.min(level, skill.maximumLevel());
        if (at >= 0) {
            slots.set(at, skillId, capped);
            return;
        }
        int slot = -1;
        if (skill.isActive()) {
            slot = slots.learnInQuickSlot(skillId, capped);
        }
        if (slot < 0) {
            int group = skill.slotGroup();
            if (group == SkillScript.NO_GROUP) {
                return;
            }
            slots.learn(group, skillId, capped);
        }
    }
}
