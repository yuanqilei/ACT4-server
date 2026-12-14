package com.dylan.net;

import com.dylan.game.InventoryService;
import com.dylan.pvf.GameScripts;
import com.dylan.pvf.script.ItemScript;
import com.dylan.pvf.script.QuestRewardType;
import com.dylan.pvf.script.QuestScript;
import com.dylan.store.GameStore;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 原生 GM 自动回归（临时库，不写任何正式数据）。
 *
 * <p>用法：java -cp "target/test-classes;target/s1a5-0.1.0-SNAPSHOT-all.jar" \
 * com.dylan.net.NativeGmRegression &lt;client/Script.pvf&gt;
 *
 * <p>覆盖：状态能力、背包读取、堆叠物品发放/合并、装备发放+强化/耐久/附魔/附加信息、
 * 删除、非法参数、角色归属校验、在线角色拒写、写前备份与事务回读。
 */
public class NativeGmRegression {
    private static NativeGmApi api;
    private static int stackableId;
    private static int equipmentId;

    static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    static Map<String, Object> ok(String path, String text) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) api.call(path, json(text));
        if (!Boolean.TRUE.equals(result.get("ok"))) {
            throw new AssertionError(path + " 应成功，实际=" + result);
        }
        return result;
    }

    static void reject(String path, String text, String fragment) throws Exception {
        try {
            api.call(path, json(text));
        } catch (NativeGmApi.Reject e) {
            if (e.getMessage() == null || !e.getMessage().contains(fragment)) {
                throw new AssertionError("拒绝消息不符（" + text + "）：" + e.getMessage());
            }
            return;
        }
        throw new AssertionError(path + " 应被拒绝：" + text);
    }

    static void check(boolean cond, String message) {
        if (!cond) {
            throw new AssertionError(message);
        }
    }

    static void findItems(GameScripts scripts) {
        stackableId = 0;
        equipmentId = 0;
        for (int id = 1; id < 200_000 && (stackableId == 0 || equipmentId == 0); id++) {
            ItemScript s = scripts.item(id).orElse(null);
            if (s == null || s.name() == null || s.name().isBlank()) {
                continue;
            }
            if (InventoryService.isCurrencyPlaceholder(id) || s.isAvatar() || s.isCreature()) {
                continue;
            }
            int type = InventoryService.itemTypeOf(s);
            if (InventoryService.isCreatureItemType(type)) {
                continue;
            }
            if (stackableId == 0 && s.isStackableItem() && s.stackLimit() >= 10) {
                stackableId = id;
            }
            if (equipmentId == 0 && !s.isStackableItem() && type == 1 && s.durability() > 0) {
                equipmentId = id;
            }
        }
        check(stackableId > 0, "PVF 中找不到可测试的堆叠物品");
        check(equipmentId > 0, "PVF 中找不到可测试的装备");
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("需要 client/Script.pvf 路径");
        }
        Path pvf = Path.of(args[0]);
        check(Files.isRegularFile(pvf), "PVF 不存在：" + pvf);
        if (args.length >= 2) {
            System.setProperty("act4.imagepacks", args[1]);
        }
        Path tmp = Files.createTempDirectory(Path.of("."), "native-gm-test-");
        Files.createDirectories(tmp.resolve("sqlite"));
        System.setProperty("org.sqlite.tmpdir", tmp.resolve("sqlite").toString());
        boolean passed = false;
        try {
            String url = "jdbc:sqlite:" + tmp.resolve("s1a5.db");
            try (GameStore store = GameStore.open(url);
                 GameScripts scripts = GameScripts.load(pvf)) {
                long mId = store.account().createAccount("gmtest", "test-password-1");
                int characNo = store.character().createCharacter(mId, "GmTestRole", 0, 1);
                try (var c = java.sql.DriverManager.getConnection(url);
                     var ps = c.prepareStatement(
                             "INSERT OR REPLACE INTO sp_reward(grade, sp) VALUES(?, ?)")) {
                    for (int grade = 2; grade <= 60; grade++) {
                        ps.setInt(1, grade);
                        ps.setInt(2, 59);
                        ps.executeUpdate();
                    }
                }
                GatewayData data = new GatewayData(url);
                api = new NativeGmApi(store, scripts, data);
                findItems(scripts);
                System.out.println("stackable=" + stackableId + " equipment=" + equipmentId);

                // 状态与能力
                var status = ok("/api/status", "{}");
                check(Boolean.TRUE.equals(status.get("nativeGm")), "nativeGm 标记");
                check(Boolean.TRUE.equals(status.get("autoDetect")), "autoDetect 标记");
                check(((List<?>) status.get("nativePages")).contains("inventory"), "nativePages 含 inventory");

                // 空背包读取与错误容器
                var empty = ok("/api/inventory", "{\"characNo\":" + characNo + ",\"container\":0}");
                check(((List<?>) empty.get("rows")).isEmpty(), "初始背包应为空");
                reject("/api/inventory", "{\"characNo\":" + characNo + ",\"container\":9}", "不支持的容器");
                reject("/api/inventory", "{\"characNo\":999999999}", "角色不存在");

                // 堆叠物品发放、合并
                var add1 = ok("/api/bag/send", "{\"characNo\":" + characNo + ",\"itemId\":" + stackableId
                        + ",\"count\":3,\"mId\":" + mId + "}");
                int stackSlot = ((Number) add1.get("slot")).intValue();
                ok("/api/bag/send", "{\"characNo\":" + characNo + ",\"itemId\":" + stackableId
                        + ",\"count\":2}");
                var inv = ok("/api/inventory", "{\"characNo\":" + characNo + ",\"container\":0}");
                List<Map<String, Object>> rows = (List<Map<String, Object>>) inv.get("rows");
                check(rows.size() == 1, "两次发放应合并为一格，实际 " + rows.size());
                check(((Number) rows.get(0).get("count")).intValue() == 5, "合并后数量应为 5");
                check(((Number) rows.get(0).get("slot")).intValue() == stackSlot, "合并槽位应不变");

                // 非法参数
                reject("/api/bag/send", "{\"characNo\":" + characNo + ",\"itemId\":" + stackableId
                        + ",\"count\":100000}", "超出允许范围");
                reject("/api/bag/send", "{\"characNo\":" + characNo + ",\"itemId\":2000000000}",
                        "物品 ID 不存在");
                reject("/api/bag/send", "{\"characNo\":" + characNo + ",\"itemId\":" + stackableId
                        + ",\"count\":1,\"enhance\":1}", "堆叠物品不支持");
                reject("/api/bag/send", "{\"characNo\":" + characNo + ",\"mId\":" + (mId + 1)
                        + ",\"itemId\":" + stackableId + "}", "不属于该账号");
                reject("/api/inventory/edit", "{\"characNo\":" + characNo
                        + ",\"container\":0,\"slot\":" + stackSlot + ",\"op\":\"bogus\",\"value\":1}",
                        "不支持");

                // 删除堆叠物品与重复删除/空格
                ok("/api/inventory/edit", "{\"characNo\":" + characNo + ",\"container\":0,\"slot\":"
                        + stackSlot + ",\"op\":\"delete\",\"value\":0}");
                reject("/api/inventory/edit", "{\"characNo\":" + characNo + ",\"container\":0,\"slot\":"
                        + stackSlot + ",\"op\":\"delete\",\"value\":0}", "是空的");
                inv = ok("/api/inventory", "{\"characNo\":" + characNo + ",\"container\":0}");
                check(((List<?>) inv.get("rows")).isEmpty(), "删除后背包应为空");

                // 装备发放与字段编辑
                var eq = ok("/api/bag/send", "{\"characNo\":" + characNo + ",\"itemId\":" + equipmentId
                        + ",\"count\":1,\"enhance\":5,\"endurance\":123}");
                int eqSlot = ((Number) eq.get("slot")).intValue();
                reject("/api/bag/send", "{\"characNo\":" + characNo + ",\"itemId\":" + equipmentId
                        + ",\"count\":2}", "非堆叠物品数量只能是 1");
                String eqBase = "{\"characNo\":" + characNo + ",\"container\":0,\"slot\":" + eqSlot;
                ok("/api/inventory/edit", eqBase + ",\"op\":\"enhance\",\"value\":7}");
                ok("/api/inventory/edit", eqBase + ",\"op\":\"endurance\",\"value\":200}");
                ok("/api/inventory/edit", eqBase + ",\"op\":\"enchant\",\"value\":42}");
                ok("/api/inventory/edit", eqBase + ",\"op\":\"addinfo\",\"value\":99}");
                inv = ok("/api/inventory", "{\"characNo\":" + characNo + ",\"container\":0}");
                rows = (List<Map<String, Object>>) inv.get("rows");
                check(rows.size() == 1, "发放装备后应有一件");
                Map<String, Object> row = rows.get(0);
                check(((Number) row.get("upgrade")).intValue() == 7, "强化应为 7");
                check(((Number) row.get("endurance")).intValue() == 200, "耐久应为 200");
                check(((Number) row.get("enchant")).intValue() == 42, "附魔应为 42");
                check(((Number) row.get("addInfo")).intValue() == 99, "附加信息应为 99");

                // 在线保护：server_presence 有行就拒绝，清掉后恢复
                store.gm().markPresent(characNo, "GmTestRole", mId);
                reject("/api/inventory/edit", eqBase + ",\"op\":\"enhance\",\"value\":1}", "正在游戏中");
                reject("/api/bag/send", "{\"characNo\":" + characNo + ",\"itemId\":" + equipmentId + "}",
                        "正在游戏中");
                store.gm().clearPresence(characNo);
                ok("/api/inventory/edit", eqBase + ",\"op\":\"enhance\",\"value\":8}");

                // 其他容器可读
                ok("/api/inventory", "{\"characNo\":" + characNo + ",\"container\":3}");
                ok("/api/inventory", "{\"characNo\":" + characNo + ",\"container\":2}");
                ok("/api/inventory", "{\"characNo\":" + characNo + ",\"container\":7}");
                reject("/api/inventory/edit", "{\"characNo\":" + characNo
                        + ",\"container\":7,\"slot\":0,\"op\":\"delete\",\"value\":0}", "宠物栏暂不支持");

                // ---------------- 角色属性 / 货币 ----------------
                check(((List<?>) status.get("nativePages")).contains("character"),
                        "nativePages 含 character");
                var detail = ok("/api/character", "{\"characNo\":" + characNo + "}");
                check(((Number) detail.get("lev")).intValue() == 1, "新角色应为 1 级");
                check(((Number) detail.get("mId")).longValue() == mId, "角色应属于创建它的账号");
                check(((Number) detail.get("remainSp")).longValue() == 0, "初始 SP 为 0");
                check(detail.containsKey("currentLevelExp"), "详情应带当前等级经验门槛");
                long bottom10 = scripts.expTable().levelBottom(10);

                // 等级 + 经验 + SP 联动
                var lv = ok("/api/character/level", "{\"characNo\":" + characNo + ",\"level\":10}");
                check(((Number) lv.get("lev")).intValue() == 10, "等级应改为 10");
                check(((Number) lv.get("remainSp")).longValue() == 9L * 59, "SP 应按 9 级 × 59 增加");
                detail = ok("/api/character", "{\"characNo\":" + characNo + "}");
                check(((Number) detail.get("lev")).intValue() == 10, "详情等级应为 10");
                check(((Number) detail.get("remainSp")).longValue() == 9L * 59, "详情 SP 应为 531");
                check(((Number) detail.get("exp")).longValue() == bottom10
                        && ((Number) detail.get("currentLevelExp")).longValue() == bottom10,
                        "累计经验应写入等级门槛");
                var same = ok("/api/character/level", "{\"characNo\":" + characNo + ",\"level\":10}");
                check(Boolean.FALSE.equals(same.get("changed")), "同级且经验正常应提示不用重算");

                // 手工把累计经验写坏，再按等级重算
                try (var c = java.sql.DriverManager.getConnection(url);
                     var ps = c.prepareStatement(
                             "UPDATE charac_info SET exp = 0 WHERE charac_no = ?")) {
                    ps.setInt(1, characNo);
                    ps.executeUpdate();
                }
                var recalc = ok("/api/character/level", "{\"characNo\":" + characNo + ",\"level\":10}");
                check(Boolean.TRUE.equals(recalc.get("changed")), "经验写坏后重算应标记为已修改");
                check(((Number) recalc.get("exp")).longValue() > 0, "重算后累计经验应恢复");
                reject("/api/character/level", "{\"characNo\":" + characNo + ",\"level\":999}",
                        "超出上限");

                ok("/api/character/sp", "{\"characNo\":" + characNo + ",\"sp\":123}");
                ok("/api/character/money", "{\"characNo\":" + characNo + ",\"money\":5000}");
                ok("/api/character/cera", "{\"mId\":" + mId + ",\"cera\":700}");
                ok("/api/character/winpoint", "{\"characNo\":" + characNo + ",\"winPoint\":88}");
                try (var c = java.sql.DriverManager.getConnection(url);
                     var ps = c.prepareStatement(
                             "UPDATE charac_stat SET fatigue = 50, used_fatigue = 12 WHERE charac_no = ?")) {
                    ps.setInt(1, characNo);
                    ps.executeUpdate();
                }
                ok("/api/character/fatigue", "{\"characNo\":" + characNo + "}");
                detail = ok("/api/character", "{\"characNo\":" + characNo + "}");
                check(((Number) detail.get("remainSp")).longValue() == 123, "SP 应为 123");
                check(((Number) detail.get("money")).longValue() == 5000, "金币应为 5000");
                check(((Number) detail.get("cera")).longValue() == 700, "点券应为 700");
                check(((Number) detail.get("winPoint")).longValue() == 88, "胜点应为 88");
                check(((Number) detail.get("fatigue")).intValue() == 0
                        && ((Number) detail.get("usedFatigue")).intValue() == 0, "疲劳应清零");
                reject("/api/character/money", "{\"characNo\":" + characNo + ",\"mId\":" + (mId + 1)
                        + ",\"money\":1}", "不属于该账号");
                reject("/api/character/cera", "{\"mId\":" + mId + ",\"cera\":-1}", "超出允许范围");

                // 在线保护：角色在游戏里时，角色与账号级数值都拒绝
                store.gm().markPresent(characNo, "GmTestRole", mId);
                reject("/api/character/money", "{\"characNo\":" + characNo + ",\"money\":1}",
                        "正在游戏中");
                reject("/api/character/cera", "{\"mId\":" + mId + ",\"cera\":1}", "正在游戏中");
                store.gm().clearPresence(characNo);

                // 职业 + 一转：重建技能表并按等级重算 SP
                var cls = ok("/api/character/class",
                        "{\"characNo\":" + characNo + ",\"job\":1,\"firstGrow\":2,\"secondGrow\":0}");
                check(((Number) cls.get("job")).intValue() == 1, "职业应为 1");
                check(((Number) cls.get("growType")).intValue() == 2, "转职值应为 2");
                check(((Number) cls.get("remainSp")).longValue() == 9L * 59,
                        "转职后 SP 应按 10 级重算");
                detail = ok("/api/character", "{\"characNo\":" + characNo + "}");
                check(((Number) detail.get("job")).intValue() == 1, "详情职业应为 1");
                check(((Number) detail.get("growType")).intValue() == 2, "详情转职值应为 2");
                reject("/api/character/class",
                        "{\"characNo\":" + characNo + ",\"job\":0,\"firstGrow\":0,\"secondGrow\":1}",
                        "未转职不能设置觉醒");
                reject("/api/character/class",
                        "{\"characNo\":" + characNo + ",\"job\":9,\"firstGrow\":0,\"secondGrow\":0}",
                        "超出允许范围");

                // ---------------- 技能 ----------------
                check(((List<?>) status.get("nativePages")).contains("skills"), "nativePages 含 skills");
                check(((List<?>) status.get("nativePages")).contains("quest"), "nativePages 含 quest");
                var skills = ok("/api/skills", "{\"characNo\":" + characNo + "}");
                List<Map<String, Object>> skillRows =
                        (List<Map<String, Object>>) skills.get("rows");
                java.util.Set<Integer> usedSkillSlots = new java.util.HashSet<>();
                for (Map<String, Object> r : skillRows) {
                    usedSkillSlots.add(((Number) r.get("slot")).intValue());
                }
                if (!skillRows.isEmpty()) {
                    Map<String, Object> first = skillRows.get(0);
                    int sSlot = ((Number) first.get("slot")).intValue();
                    int sIdx = ((Number) first.get("skillIndex")).intValue();
                    int oldLevel = ((Number) first.get("level")).intValue();
                    int newLevel = oldLevel == 1 ? 2 : 1;
                    ok("/api/skills/set", "{\"characNo\":" + characNo + ",\"slot\":" + sSlot
                            + ",\"skillIndex\":" + sIdx + ",\"level\":" + newLevel + "}");
                    var after = ok("/api/skills", "{\"characNo\":" + characNo + "}");
                    boolean found = false;
                    for (Map<String, Object> r : (List<Map<String, Object>>) after.get("rows")) {
                        if (((Number) r.get("slot")).intValue() == sSlot) {
                            found = ((Number) r.get("skillIndex")).intValue() == sIdx
                                    && ((Number) r.get("level")).intValue() == newLevel;
                        }
                    }
                    check(found, "技能等级应保存");
                    reject("/api/skills/set", "{\"characNo\":" + characNo + ",\"slot\":" + sSlot
                            + ",\"skillIndex\":" + (sIdx + 1) + ",\"level\":1}",
                            "槽位技能与请求不一致");
                }
                int freeSkillSlot = -1;
                for (int i = 0; i < 222; i++) {
                    if (!usedSkillSlots.contains(i)) {
                        freeSkillSlot = i;
                        break;
                    }
                }
                if (freeSkillSlot >= 0 && scripts.skills() != null
                        && !scripts.skills().entries(1).isEmpty()) {
                    int idx = scripts.skills().entries(1).keySet().iterator().next();
                    ok("/api/skills/set", "{\"characNo\":" + characNo + ",\"slot\":" + freeSkillSlot
                            + ",\"skillIndex\":" + idx + ",\"level\":1}");
                    ok("/api/skills/set", "{\"characNo\":" + characNo + ",\"slot\":" + freeSkillSlot
                            + ",\"skillIndex\":" + idx + ",\"level\":0}");
                    reject("/api/skills/set", "{\"characNo\":" + characNo + ",\"slot\":"
                            + freeSkillSlot + ",\"skillIndex\":" + idx + ",\"level\":0}",
                            "本来就是空的");
                }
                reject("/api/skills/set", "{\"characNo\":" + characNo + ",\"slot\":999,"
                        + "\"skillIndex\":1,\"level\":1}", "超出允许范围");
                reject("/api/skills/set", "{\"characNo\":" + characNo + ",\"slot\":0,"
                        + "\"skillIndex\":1,\"level\":256}", "超出允许范围");
                store.gm().markPresent(characNo, "GmTestRole", mId);
                reject("/api/skills/set", "{\"characNo\":" + characNo + ",\"slot\":0,"
                        + "\"skillIndex\":1,\"level\":1}", "正在游戏中");
                store.gm().clearPresence(characNo);

                // ---------------- 任务 ----------------
                QuestScript forceQuest = null;
                QuestScript clearQuest = null;
                QuestScript matQuest = null;
                for (QuestScript q : scripts.quests().values()) {
                    if (forceQuest == null && q.id() > 0) {
                        forceQuest = q;
                    }
                    if (clearQuest == null && q.exposedByNpc() && !q.isRepeatable()
                            && q.rewardType() == QuestRewardType.ITEM
                            && q.checkPossible(10, 1, 2, 0, 0)) {
                        clearQuest = q;
                    }
                    if (matQuest == null) {
                        for (QuestScript.Objective o : q.seekingObjectives()) {
                            if (o.itemId() > 2 && scripts.item(o.itemId()).isPresent()) {
                                matQuest = q;
                                break;
                            }
                        }
                    }
                }
                check(forceQuest != null, "PVF 中找不到可测试任务");
                check(clearQuest != null, "找不到符合 10 级/职业 1/一转 2 的可通关任务");
                check(matQuest != null, "找不到带收集材料的任务");

                var q0 = ok("/api/quests", "{\"characNo\":" + characNo + "}");
                check(((Number) q0.get("clearedCount")).intValue() == 0, "初始已完成任务应为 0");

                // 塞一个进行中任务，验证读取/进度清零/强制完成
                try (var c = java.sql.DriverManager.getConnection(url);
                     var ps = c.prepareStatement("UPDATE new_charac_quest SET play_1 = ?,"
                             + " play_1_trigger = 123 WHERE charac_no = ?")) {
                    ps.setInt(1, forceQuest.id());
                    ps.setInt(2, characNo);
                    ps.executeUpdate();
                }
                var q1 = ok("/api/quests", "{\"characNo\":" + characNo + "}");
                boolean listed = false;
                for (Map<String, Object> r : (List<Map<String, Object>>) q1.get("running")) {
                    if (((Number) r.get("questId")).intValue() == forceQuest.id()
                            && ((Number) r.get("trigger")).longValue() == 123
                            && r.containsKey("materials")) {
                        listed = true;
                    }
                }
                check(listed, "进行中任务应出现在任务列表");
                var ready = ok("/api/quests/ready", "{\"characNo\":" + characNo
                        + ",\"ids\":[" + forceQuest.id() + "]}");
                check(((List<?>) ready.get("readied")).size() == 1, "任务应被标记可交");
                var notRunning = ok("/api/quests/ready", "{\"characNo\":" + characNo
                        + ",\"ids\":[29999]}");
                check(((List<?>) notRunning.get("notRunning")).size() == 1,
                        "不在进行中的任务应回 notRunning");

                // 标成已通关（不要求进行中）
                try (var c = java.sql.DriverManager.getConnection(url);
                     var ps = c.prepareStatement("UPDATE new_charac_quest SET play_2 = ?,"
                             + " play_2_trigger = 0 WHERE charac_no = ?")) {
                    ps.setInt(1, clearQuest.id());
                    ps.setInt(2, characNo);
                    ps.executeUpdate();
                }
                var cleared = ok("/api/quests/clear", "{\"characNo\":" + characNo
                        + ",\"ids\":[" + clearQuest.id() + "],\"all\":false}");
                check(((List<?>) cleared.get("cleared")).size() == 1, "任务应写入完成标记");
                var q2 = ok("/api/quests", "{\"characNo\":" + characNo + "}");
                check(((Number) q2.get("clearedCount")).intValue() >= 1, "已完成计数应增加");
                reject("/api/quests/clear", "{\"characNo\":" + characNo
                        + ",\"ids\":[29999],\"all\":false}", "任务不存在");

                // 强制完成：移出进行中 + 写完成标记
                var forced = ok("/api/quests/force", "{\"characNo\":" + characNo
                        + ",\"ids\":[" + forceQuest.id() + "]}");
                check(((List<?>) forced.get("released")).size() == 1, "任务应移出进行中");
                var q3 = ok("/api/quests", "{\"characNo\":" + characNo + "}");
                boolean stillRunning = false;
                for (Map<String, Object> r : (List<Map<String, Object>>) q3.get("running")) {
                    if (((Number) r.get("questId")).intValue() == forceQuest.id()) {
                        stillRunning = true;
                    }
                }
                check(!stillRunning, "强制完成后不应还在进行中");
                reject("/api/quests/force", "{\"characNo\":" + characNo + ",\"ids\":[29999]}",
                        "任务不存在");

                // 按缺失材料补发邮箱
                try (var c = java.sql.DriverManager.getConnection(url);
                     var ps = c.prepareStatement("UPDATE new_charac_quest SET play_3 = ?,"
                             + " play_3_trigger = 0 WHERE charac_no = ?")) {
                    ps.setInt(1, matQuest.id());
                    ps.setInt(2, characNo);
                    ps.executeUpdate();
                }
                var mats = ok("/api/quests/materials", "{\"characNo\":" + characNo + "}");
                check(!((List<?>) mats.get("sent")).isEmpty(), "应按缺口补发材料邮件");

                store.gm().markPresent(characNo, "GmTestRole", mId);
                reject("/api/quests/ready", "{\"characNo\":" + characNo
                        + ",\"ids\":[" + forceQuest.id() + "]}", "正在游戏中");
                store.gm().clearPresence(characNo);

                // ---------------- 活动/组合 CDK 与旧版单项码 ----------------
                check(((List<?>) status.get("nativePages")).contains("gift"), "nativePages 含 gift");
                var gen = ok("/api/campaign", "{\"op\":\"generate\",\"scope\":\"character\","
                        + "\"limit\":1,\"days\":30,\"gold\":0,\"points\":0,\"n\":2,"
                        + "\"items\":[{\"id\":" + stackableId + ",\"qty\":2}]}");
                List<String> cdk = (List<String>) gen.get("generated");
                check(cdk.size() == 2, "应生成 2 个组合 CDK");
                var cdkList = ok("/api/campaign", "{\"op\":\"list\"}");
                boolean cdkListed = false;
                for (Map<String, Object> r : (List<Map<String, Object>>) cdkList.get("rows")) {
                    if (cdk.get(0).equals(r.get("code")) && "未使用".equals(r.get("status"))
                            && ((List<?>) r.get("items")).size() == 1) {
                        cdkListed = true;
                    }
                }
                check(cdkListed, "生成的组合 CDK 应出现在列表且未使用");
                ok("/api/campaign", "{\"op\":\"claim\",\"code\":\"" + cdk.get(0)
                        + "\",\"target\":" + characNo + "}");
                cdkList = ok("/api/campaign", "{\"op\":\"list\"}");
                boolean claimed = false;
                for (Map<String, Object> r : (List<Map<String, Object>>) cdkList.get("rows")) {
                    if (cdk.get(0).equals(r.get("code")) && "已兑换".equals(r.get("status"))
                            && ((Number) r.get("target")).intValue() == characNo) {
                        claimed = true;
                    }
                }
                check(claimed, "已兑换的组合 CDK 应记录目标角色");
                reject("/api/campaign", "{\"op\":\"claim\",\"code\":\"" + cdk.get(1)
                        + "\",\"target\":" + characNo + "}", "今日兑换已达上限");
                ok("/api/campaign", "{\"op\":\"revoke\",\"code\":\"" + cdk.get(1) + "\"}");
                reject("/api/campaign", "{\"op\":\"claim\",\"code\":\"" + cdk.get(1)
                        + "\",\"target\":" + characNo + "}", "无效、已使用或过期");
                reject("/api/campaign", "{\"op\":\"generate\",\"scope\":\"character\","
                        + "\"limit\":1,\"days\":30,\"n\":1,\"items\":[]}", "请配置有效奖励");
                reject("/api/campaign", "{\"op\":\"generate\",\"scope\":\"character\","
                        + "\"limit\":1,\"days\":30,\"points\":0,\"n\":1,"
                        + "\"items\":[{\"id\":2000000000,\"qty\":1}]}",
                        "物品不存在");

                // 含点券：角色在线拒绝，角色不在游戏中才可兑换（小退后写账号点券）
                var pointsGen = ok("/api/campaign", "{\"op\":\"generate\",\"scope\":\"character\","
                        + "\"limit\":5,\"days\":30,\"gold\":500,\"points\":100,\"n\":1,"
                        + "\"items\":[]}");
                String pointsCode = ((List<String>) pointsGen.get("generated")).get(0);
                long ceraBefore = ((Number) ok("/api/character",
                        "{\"characNo\":" + characNo + "}").get("cera")).longValue();
                store.gm().markPresent(characNo, "GmTestRole", mId);
                reject("/api/campaign", "{\"op\":\"claim\",\"code\":\"" + pointsCode
                        + "\",\"target\":" + characNo + "}", "点券");
                store.gm().clearPresence(characNo);
                ok("/api/campaign", "{\"op\":\"claim\",\"code\":\"" + pointsCode
                        + "\",\"target\":" + characNo + "}");
                long ceraAfter = ((Number) ok("/api/character",
                        "{\"characNo\":" + characNo + "}").get("cera")).longValue();
                check(ceraAfter == ceraBefore + 100, "组合 CDK 点券应累加");
                try (var c = java.sql.DriverManager.getConnection(url);
                     var ps = c.prepareStatement(
                             "SELECT COUNT(*) FROM postal WHERE receive_charac_no=? AND gold=500")) {
                    ps.setInt(1, characNo);
                    try (var rs = ps.executeQuery()) {
                        check(rs.next() && rs.getInt(1) == 1, "金币奖励应写入一封邮件");
                    }
                }

                // 旧版单项兑换码（gm60-rewards.db）
                var giftGen = ok("/api/codes", "{\"kind\":\"gift\",\"op\":\"generate\",\"n\":2,"
                        + "\"item\":" + equipmentId + ",\"qty\":1,\"days\":30}");
                List<String> gifts = (List<String>) giftGen.get("generated");
                check(gifts.size() == 2, "应生成 2 个旧版兑换码");
                var giftList = ok("/api/codes", "{\"kind\":\"gift\",\"op\":\"list\"}");
                boolean giftListed = false;
                for (Map<String, Object> r : (List<Map<String, Object>>) giftList.get("rows")) {
                    if (gifts.get(1).equals(r.get("code")) && "未使用".equals(r.get("status"))
                            && ((Number) r.get("item")).intValue() == equipmentId) {
                        giftListed = true;
                    }
                }
                check(giftListed, "旧版兑换码应出现在列表");
                ok("/api/codes", "{\"kind\":\"gift\",\"op\":\"claim\",\"code\":\"" + gifts.get(0)
                        + "\",\"target\":" + characNo + "}");
                var giftList2 = ok("/api/codes", "{\"kind\":\"gift\",\"op\":\"list\"}");
                boolean giftClaimed = false;
                for (Map<String, Object> r : (List<Map<String, Object>>) giftList2.get("rows")) {
                    if (gifts.get(0).equals(r.get("code")) && "已兑换".equals(r.get("status"))
                            && ((Number) r.get("target")).intValue() == characNo) {
                        giftClaimed = true;
                    }
                }
                check(giftClaimed, "旧版兑换码应标记已兑换");
                ok("/api/codes", "{\"kind\":\"gift\",\"op\":\"revoke\",\"code\":\"" + gifts.get(1) + "\"}");
                reject("/api/codes", "{\"kind\":\"gift\",\"op\":\"claim\",\"code\":\"" + gifts.get(1)
                        + "\",\"target\":" + characNo + "}", "无效、已使用或已过期");

                // ---------------- GM 名单 ----------------
                check(((List<?>) status.get("nativePages")).contains("gmlist"),
                        "nativePages 含 gmlist");
                var gm0 = ok("/api/gmlist", "{}");
                check(((List<?>) gm0.get("rows")).isEmpty(), "初始 GM 名单应为空");
                boolean accountListed = false;
                for (Map<String, Object> a : (List<Map<String, Object>>) gm0.get("accounts")) {
                    if (((Number) a.get("mId")).longValue() == mId) {
                        accountListed = true;
                    }
                }
                check(accountListed, "账号列表应包含测试账号");
                var gmAdd = ok("/api/gmlist/add", "{\"account\":\"gmtest\",\"level\":2}");
                check(((Number) gmAdd.get("mId")).longValue() == mId, "按账号名应解析到账号编号");
                var gm1 = ok("/api/gmlist", "{}");
                boolean gmRow = false;
                for (Map<String, Object> r : (List<Map<String, Object>>) gm1.get("rows")) {
                    if (((Number) r.get("mId")).longValue() == mId
                            && ((Number) r.get("level")).intValue() == 2) {
                        gmRow = true;
                    }
                }
                check(gmRow, "GM 名单应写入账号与等级");
                ok("/api/gmlist/add", "{\"account\":\"" + mId + "\",\"level\":3}");
                reject("/api/gmlist/add", "{\"account\":\"no-such-account\"}", "账号不存在");
                ok("/api/gmlist/remove", "{\"mId\":" + mId + "}");
                reject("/api/gmlist/remove", "{\"mId\":" + mId + "}", "不在 GM 名单");

                // ---------------- 图标 ----------------
                if (args.length >= 2) {
                    var icon = ok("/api/icon", "{\"id\":" + equipmentId + "}");
                    check(Boolean.TRUE.equals(icon.get("ok")), "物品图标应渲染成功：" + icon);
                    byte[] png = java.util.Base64.getDecoder().decode((String) icon.get("png"));
                    check(png.length > 100 && png[0] == (byte) 0x89 && png[1] == (byte) 0x50
                            && png[2] == (byte) 0x4E && png[3] == (byte) 0x47,
                            "物品图标应为 PNG");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> missingIcon =
                            (Map<String, Object>) api.call("/api/icon",
                                    json("{\"id\":2000000000}"));
                    check(Boolean.FALSE.equals(missingIcon.get("ok")), "不存在的物品不应有图标");
                    int testSkill = 0;
                    if (scripts.skills() != null) {
                        for (int idx : scripts.skills().entries(1).keySet()) {
                            testSkill = idx;
                            if (testSkill > 0) {
                                break;
                            }
                        }
                    }
                    if (testSkill > 0) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> skIcon = (Map<String, Object>) api.call("/api/skill-icon",
                                json("{\"characNo\":" + characNo + ",\"skillIndex\":" + testSkill + "}"));
                        check(skIcon.containsKey("png"), "技能图标接口应返回 png 字段");
                        String b64 = (String) skIcon.get("png");
                        if (Boolean.TRUE.equals(skIcon.get("ok"))) {
                            byte[] spng = java.util.Base64.getDecoder().decode(b64);
                            check(spng.length > 100 && spng[0] == (byte) 0x89
                                    && spng[1] == (byte) 0x50, "技能图标应为 PNG");
                        } else {
                            check(b64 != null && b64.isEmpty(), "找不到技能图标时 png 应为空");
                        }
                    }
                }

                // 写前备份已生成且带 COMPLETE
                long backups;
                try (var stream = Files.list(tmp.resolve("backups"))) {
                    backups = stream.filter(Files::isDirectory)
                            .filter(p -> Files.isRegularFile(p.resolve("COMPLETE")))
                            .filter(p -> p.getFileName().toString().startsWith("write-"))
                            .count();
                }
                check(backups >= 4, "应生成写前备份，实际 " + backups);
                System.out.println("PASS native GM inventory+character+skills+quests+cdk+gmlist+icons: read, "
                        + "add/merge, equip edit, delete, validation, ownership, online guard, level/sp/"
                        + "money/cera/winpoint/fatigue/class, skill set, quest ready/clear/force/"
                        + "materials, campaign/gift codes, gm manifest, item icon PNG, backups=" + backups);
            }
            passed = true;
        } finally {
            if (passed) {
                try (var walk = Files.walk(tmp)) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (java.io.IOException ignored) {
                        }
                    });
                }
            } else {
                System.out.println("FAILED temp kept: " + tmp.toAbsolutePath());
            }
        }
    }
}
