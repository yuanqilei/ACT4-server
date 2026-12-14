package com.dylan.net;

import com.dylan.game.InventoryService;
import com.dylan.game.MailService;
import com.dylan.game.StatService;
import com.dylan.pvf.GameScripts;
import com.dylan.pvf.script.ItemScript;
import com.dylan.pvf.script.QuestRewardType;
import com.dylan.pvf.script.QuestScript;
import com.dylan.store.CharacterInventory;
import com.dylan.store.CharacterQuests;
import com.dylan.store.GameStore;
import com.dylan.store.QuestClearFlags;
import com.google.gson.JsonObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 原生 GM 任务读写：进行中任务、进度清零、标记完成/强制完成、按缺口补发材料。 */
final class NativeGmQuest {
    private static final int MATERIAL_MONEY = 0;
    private static final int MATERIAL_WIN_POINT = 2;

    private final GameStore store;
    private final GameScripts scripts;
    private final GatewayData data;

    NativeGmQuest(GameStore store, GameScripts scripts, GatewayData data) {
        this.store = store;
        this.scripts = scripts;
        this.data = data;
    }

    private static Map<String, Object> result() {
        return new LinkedHashMap<>();
    }

    private String itemName(int itemId) {
        if (itemId == MATERIAL_MONEY) {
            return "金币";
        }
        if (itemId == MATERIAL_WIN_POINT) {
            return "决斗胜点";
        }
        return scripts == null ? "" : scripts.item(itemId).map(ItemScript::name).orElse("");
    }

    private static long have(CharacterInventory inv, long winPoint, int itemId) {
        if (itemId == MATERIAL_MONEY) {
            return inv == null ? 0 : inv.money();
        }
        if (itemId == MATERIAL_WIN_POINT) {
            return winPoint;
        }
        return inv == null ? 0 : InventoryService.countOf(inv.inventory(), itemId);
    }

    Object quests(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        try (Connection c = data.open()) {
            NativeGmGuard.character(c, b, id);
        }
        CharacterQuests quests = store.quest().loadQuests(id).orElse(null);
        CharacterInventory inv = store.inventory().loadInventory(id).orElse(null);
        long winPoint = store.pvp().winPoint(id);
        List<Map<String, Object>> running = new ArrayList<>();
        if (quests != null) {
            for (int slot = 0; slot < CharacterQuests.SLOTS; slot++) {
                int questId = quests.questIdAt(slot);
                if (questId == CharacterQuests.EMPTY) {
                    continue;
                }
                QuestScript quest = scripts == null ? null : scripts.quest(questId).orElse(null);
                List<Map<String, Object>> materials = new ArrayList<>();
                if (quest != null) {
                    for (QuestScript.Objective objective : quest.seekingObjectives()) {
                        long have = have(inv, winPoint, objective.itemId());
                        long need = objective.count();
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("itemId", objective.itemId());
                        m.put("name", itemName(objective.itemId()));
                        m.put("need", need);
                        m.put("have", have);
                        m.put("gap", Math.max(0L, need - have));
                        materials.add(m);
                    }
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("questId", questId);
                row.put("name", quest == null || quest.nameKey() == null || scripts == null
                        ? "" : scripts.etcString(quest.nameKey()).orElse(""));
                row.put("trigger", quests.triggerAt(slot));
                row.put("materials", materials);
                running.add(row);
            }
        }
        Map<String, Object> out = result();
        out.put("ok", true);
        out.put("running", running);
        out.put("clearedCount", quests == null ? 0 : quests.cleared().count());
        return out;
    }

    // ---------------------------------------------------------------- 写操作

    private CharacterQuests loadQuests(Connection c, int characNo) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT clear_quest, urgentQuestIndex");
        for (int i = 1; i <= CharacterQuests.SLOTS; i++) {
            sql.append(", play_").append(i).append(", play_").append(i).append("_trigger");
        }
        sql.append(" FROM new_charac_quest WHERE charac_no = ?");
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            ps.setInt(1, characNo);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw NativeGmGuard.reject("角色没有任务行");
                }
                int[] ids = new int[CharacterQuests.SLOTS];
                long[] triggers = new long[CharacterQuests.SLOTS];
                for (int i = 0; i < CharacterQuests.SLOTS; i++) {
                    ids[i] = rs.getInt("play_" + (i + 1));
                    triggers[i] = rs.getLong("play_" + (i + 1) + "_trigger");
                }
                return CharacterQuests.of(characNo,
                        QuestClearFlags.decode(rs.getBytes("clear_quest")),
                        ids, triggers, rs.getInt("urgentQuestIndex"));
            }
        }
    }

    private void saveQuests(Connection c, CharacterQuests q) throws SQLException {
        StringBuilder sql = new StringBuilder(
                "UPDATE new_charac_quest SET clear_quest = ?, urgentQuestIndex = ?");
        for (int i = 1; i <= CharacterQuests.SLOTS; i++) {
            sql.append(", play_").append(i).append(" = ?, play_").append(i).append("_trigger = ?");
        }
        sql.append(" WHERE charac_no = ?");
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            int p = 1;
            ps.setBytes(p++, q.cleared().encode());
            ps.setInt(p++, q.urgentQuestIndex());
            for (int i = 0; i < CharacterQuests.SLOTS; i++) {
                ps.setInt(p++, q.questIdAt(i));
                ps.setLong(p++, q.triggerAt(i));
            }
            ps.setInt(p, q.characNo());
            if (ps.executeUpdate() != 1) {
                throw new SQLException("更新任务失败");
            }
        }
    }

    private void verifyQuests(Connection c, CharacterQuests expected) throws SQLException {
        CharacterQuests actual = loadQuests(c, expected.characNo());
        boolean same = actual.urgentQuestIndex() == expected.urgentQuestIndex()
                && actual.cleared().count() == expected.cleared().count()
                && java.util.Arrays.equals(actual.cleared().encode(), expected.cleared().encode());
        for (int i = 0; same && i < CharacterQuests.SLOTS; i++) {
            same = actual.questIdAt(i) == expected.questIdAt(i)
                    && actual.triggerAt(i) == expected.triggerAt(i);
        }
        if (!same) {
            throw NativeGmGuard.reject("回读校验失败，已回滚");
        }
    }

    private Object write(JsonObject b, int id, java.util.function.Function<Connection, Object> body)
            throws SQLException {
        NativeGmGuard.offline(store, id);
        String snapshot = NativeGmGuard.backup(data);
        return NativeGmSafe.transaction(data, c -> {
            try {
                NativeGmGuard.character(c, b, id);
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

    Object ready(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        List<Integer> ids = NativeGmGuard.ids(b, "ids", true);
        return write(b, id, c -> {
            try {
                CharacterQuests quests = loadQuests(c, id);
                List<Integer> readied = new ArrayList<>();
                List<Integer> notRunning = new ArrayList<>();
                for (int questId : ids) {
                    int slot = quests.slotOf(questId);
                    if (slot < 0) {
                        notRunning.add(questId);
                        continue;
                    }
                    quests.trigger(slot, 0);
                    readied.add(questId);
                }
                saveQuests(c, quests);
                verifyQuests(c, quests);
                Map<String, Object> out = result();
                out.put("readied", readied);
                out.put("notRunning", notRunning);
                out.put("message", "已把 " + readied.size() + " 个任务的进度清零"
                        + (notRunning.isEmpty() ? "" : "；不在进行中：" + notRunning));
                return out;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    Object clear(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        boolean all = b.has("all") && !b.get("all").isJsonNull() && b.get("all").getAsBoolean();
        List<Integer> ids = NativeGmGuard.ids(b, "ids", false);
        if (!all && ids.isEmpty()) {
            throw NativeGmGuard.reject("请先选择任务");
        }
        if (scripts == null) {
            throw NativeGmGuard.reject("PVF 未读取，无法核对任务");
        }
        return write(b, id, c -> {
            try {
                CharacterQuests quests = loadQuests(c, id);
                int lev;
                int job;
                int growType;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT lev, job, grow_type FROM charac_info WHERE charac_no = ?")) {
                    ps.setInt(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw NativeGmGuard.reject("角色不存在：" + id);
                        }
                        lev = rs.getInt(1);
                        job = rs.getInt(2);
                        growType = rs.getInt(3);
                    }
                }
                int grow = StatService.firstGrow(growType);
                int awakening = StatService.secondGrow(growType);
                List<Integer> targets = new ArrayList<>(ids);
                if (all) {
                    targets.clear();
                    for (QuestScript quest : scripts.quests().values()) {
                        if (quest.id() == QuestScript.ALWAYS_ACCEPTABLE_QUEST_ID
                                || quest.isRepeatable() || !quest.exposedByNpc()
                                || quest.rewardType() == QuestRewardType.GROW_TYPE
                                || quest.rewardType() == QuestRewardType.AWAKENING
                                || quest.rewardType() == QuestRewardType.EXPERT_JOB) {
                            continue;
                        }
                        if (quest.checkPossible(Math.max(1, quest.minLevel()), job, grow,
                                awakening, 0xFF)) {
                            targets.add(quest.id());
                        }
                    }
                }
                for (int questId : targets) {
                    if (scripts.quest(questId).isEmpty()) {
                        throw NativeGmGuard.reject("任务不存在：" + questId);
                    }
                }
                List<Integer> cleared = new ArrayList<>();
                List<Integer> already = new ArrayList<>();
                List<Integer> skipped = new ArrayList<>();
                for (int questId : targets) {
                    QuestScript quest = scripts.quest(questId).orElseThrow();
                    if (quests.cleared().isCleared(questId)) {
                        already.add(questId);
                        continue;
                    }
                    if (!quest.exposedByNpc()
                            || !quest.checkPossible(lev, job, grow, awakening, 0)) {
                        skipped.add(questId);
                        continue;
                    }
                    quests.cleared().setCleared(questId);
                    cleared.add(questId);
                }
                saveQuests(c, quests);
                verifyQuests(c, quests);
                Map<String, Object> out = result();
                out.put("cleared", cleared);
                out.put("already", already);
                out.put("skipped", skipped);
                out.put("message", "标成已通关 " + cleared.size() + " 个"
                        + (already.isEmpty() ? "" : "；本来就已完成 " + already.size() + " 个")
                        + (skipped.isEmpty() ? "" : "；条件不符跳过 " + skipped));
                return out;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    Object force(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        List<Integer> ids = NativeGmGuard.ids(b, "ids", true);
        if (scripts == null) {
            throw NativeGmGuard.reject("PVF 未读取，无法核对任务");
        }
        return write(b, id, c -> {
            try {
                CharacterQuests quests = loadQuests(c, id);
                for (int questId : ids) {
                    if (scripts.quest(questId).isEmpty() && !quests.cleared().isCleared(questId)) {
                        throw NativeGmGuard.reject("任务不存在：" + questId);
                    }
                }
                List<Integer> released = new ArrayList<>();
                for (int questId : ids) {
                    int slot = quests.slotOf(questId);
                    if (slot >= 0) {
                        quests.release(slot);
                        released.add(questId);
                    }
                    quests.cleared().setCleared(questId);
                }
                saveQuests(c, quests);
                verifyQuests(c, quests);
                Map<String, Object> out = result();
                out.put("released", released);
                out.put("ids", ids);
                out.put("message", "已强制完成 " + ids.size() + " 个任务并移出进行中");
                return out;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    /** 一键补发任务材料：按收集类任务缺口聚合，全部投不过期系统邮件（在线角色会自动推送）。 */
    Object materials(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        try (Connection c = data.open()) {
            NativeGmGuard.character(c, b, id);
        }
        if (scripts == null) {
            throw NativeGmGuard.reject("PVF 未读取，无法计算任务材料");
        }
        CharacterQuests quests = store.quest().loadQuests(id).orElse(null);
        CharacterInventory inv = store.inventory().loadInventory(id).orElse(null);
        long winPoint = store.pvp().winPoint(id);
        Map<Integer, Long> gaps = new LinkedHashMap<>();
        if (quests != null) {
            for (int slot = 0; slot < CharacterQuests.SLOTS; slot++) {
                int questId = quests.questIdAt(slot);
                if (questId == CharacterQuests.EMPTY) {
                    continue;
                }
                QuestScript quest = scripts.quest(questId).orElse(null);
                if (quest == null) {
                    continue;
                }
                for (QuestScript.Objective objective : quest.seekingObjectives()) {
                    long gap = objective.count() - have(inv, winPoint, objective.itemId());
                    if (gap > 0) {
                        gaps.merge(objective.itemId(), gap, Long::sum);
                    }
                }
            }
        }
        List<Map<String, Object>> sent = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        for (Map.Entry<Integer, Long> entry : gaps.entrySet()) {
            int itemId = entry.getKey();
            long gap = entry.getValue();
            if (itemId == MATERIAL_MONEY || itemId == MATERIAL_WIN_POINT) {
                skipped.add(Map.of("itemId", itemId, "name", itemName(itemId), "gap", gap,
                        "reason", "金币/胜点请在角色页直接修改"));
                continue;
            }
            ItemScript script = scripts.item(itemId).orElse(null);
            if (script == null) {
                skipped.add(Map.of("itemId", itemId, "name", "", "gap", gap,
                        "reason", "PVF 中找不到该物品"));
                continue;
            }
            long limit = script.isStackableItem() ? Math.max(1, script.stackLimit()) : 1;
            long remaining = gap;
            List<Long> postals = new ArrayList<>();
            while (remaining > 0) {
                long chunk = Math.min(remaining, limit);
                long postal = MailService.deliver(store, id, "任务材料", itemId, chunk, 0,
                        "任务材料补发", true);
                if (postal <= 0) {
                    throw new IllegalStateException("邮件写入失败");
                }
                postals.add(postal);
                remaining -= chunk;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", itemId);
            row.put("name", script.name());
            row.put("count", gap);
            row.put("postals", postals);
            sent.add(row);
        }
        Map<String, Object> out = result();
        out.put("ok", true);
        out.put("sent", sent);
        out.put("skipped", skipped);
        out.put("message", sent.isEmpty() ? "没有需要补发的任务材料"
                : "已按缺口投递 " + sent.size() + " 种材料到邮箱");
        return out;
    }
}
