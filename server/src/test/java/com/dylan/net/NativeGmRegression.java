package com.dylan.net;

import com.dylan.game.InventoryService;
import com.dylan.pvf.GameScripts;
import com.dylan.pvf.script.ItemScript;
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
        Path tmp = Files.createTempDirectory(Path.of("."), "native-gm-test-");
        boolean passed = false;
        try {
            String url = "jdbc:sqlite:" + tmp.resolve("s1a5.db");
            try (GameStore store = GameStore.open(url);
                 GameScripts scripts = GameScripts.load(pvf)) {
                long mId = store.account().createAccount("gmtest", "test-password-1");
                int characNo = store.character().createCharacter(mId, "GmTestRole", 0, 1);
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

                // 写前备份已生成且带 COMPLETE
                long backups;
                try (var stream = Files.list(tmp.resolve("backups"))) {
                    backups = stream.filter(Files::isDirectory)
                            .filter(p -> Files.isRegularFile(p.resolve("COMPLETE")))
                            .filter(p -> p.getFileName().toString().startsWith("write-"))
                            .count();
                }
                check(backups >= 4, "应生成写前备份，实际 " + backups);
                System.out.println("PASS native GM inventory: read, add/merge, equip edit, delete, "
                        + "validation, ownership, online guard, backups=" + backups);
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
