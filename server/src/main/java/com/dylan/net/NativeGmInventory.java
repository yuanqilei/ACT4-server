package com.dylan.net;

import com.dylan.game.GameSession;
import com.dylan.game.InventoryService;
import com.dylan.game.SessionRegistry;
import com.dylan.pvf.GameScripts;
import com.dylan.pvf.script.ItemScript;
import com.dylan.store.GameStore;
import com.dylan.store.blob.InvenItem;
import com.dylan.store.blob.ItemArray;
import com.google.gson.JsonObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 原生 GM 的离线安全写层：角色不在游戏里时才允许改背包/穿戴/金库。
 *
 * <p>写流程固定为：校验角色与参数 → 写前整库快照 → 单连接事务内改 BLOB →
 * 回读校验 → 提交；任何一步失败都回滚，不会把半截数据留在库里。
 * 在线角色拒绝直写，避免服务端内存里的旧数据回写时把改动覆盖掉。
 */
final class NativeGmInventory {
    static final int BAG = 0;
    static final int CARGO = 2;
    static final int EQUIPPED = 3;
    static final int CREATURE = 7;

    private final GameStore store;
    private final GameScripts scripts;
    private final GatewayData data;

    NativeGmInventory(GameStore store, GameScripts scripts, GatewayData data) {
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

    private static int container(JsonObject b) {
        if (!b.has("container") || b.get("container").isJsonNull()) {
            return BAG;
        }
        return (int) integer(b, "container", 0, 255);
    }

    private static String label(int container) {
        return switch (container) {
            case BAG -> "背包";
            case CARGO -> "金库";
            case EQUIPPED -> "穿戴";
            case CREATURE -> "宠物";
            default -> throw reject("不支持的容器：" + container);
        };
    }

    private static void writable(int container) {
        switch (container) {
            case BAG, CARGO, EQUIPPED -> {
            }
            case CREATURE -> throw reject("宠物栏暂不支持写入");
            default -> throw reject("不支持的容器：" + container);
        }
    }

    /** 校验角色存在且未删除；请求里带了 mId 时同时校验归属，防止切错账号串角色。 */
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
                return mId;
            }
        }
    }

    /** 角色进游戏后服务端内存持有整份存档，GM 不能直接改库。 */
    private void offline(int characNo) {
        for (GameSession session : SessionRegistry.playing()) {
            if (session.characNo() == characNo) {
                throw reject("角色正在游戏中，请先在游戏内小退到角色选择界面");
            }
        }
        if (store != null) {
            boolean present;
            try {
                present = store.gm().loadPresent().contains(characNo);
            } catch (RuntimeException e) {
                // 在线状态表读取失败时不放行写操作。
                throw reject("无法确认角色是否在线，已拒绝写入");
            }
            if (present) {
                throw reject("角色正在游戏中，请先在游戏内小退到角色选择界面");
            }
        }
    }

    private ItemArray load(Connection c, int characNo, int container) throws SQLException {
        if (container == CARGO) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cargo FROM charac_inven_expand WHERE charac_no = ?")) {
                ps.setInt(1, characNo);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw reject("角色没有金库行：" + characNo);
                    }
                    return ItemArray.decodeTolerant(rs.getBytes("cargo"), ItemArray.CARGO_SLOTS);
                }
            }
        }
        String column = switch (container) {
            case BAG -> "inventory";
            case EQUIPPED -> "equipslot";
            case CREATURE -> "creature";
            default -> throw reject("不支持的容器：" + container);
        };
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + column + " FROM inventory WHERE charac_no = ?")) {
            ps.setInt(1, characNo);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw reject("角色没有背包行：" + characNo);
                }
                int slots = switch (container) {
                    case BAG -> ItemArray.INVENTORY_SLOTS;
                    case EQUIPPED -> ItemArray.EQUIPSLOT_SLOTS;
                    default -> ItemArray.CREATURE_SLOTS;
                };
                return ItemArray.decodeTolerant(rs.getBytes(column), slots);
            }
        }
    }

    private int cargoCapacity(Connection c, int characNo) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cargo_capacity FROM charac_inven_expand WHERE charac_no = ?")) {
            ps.setInt(1, characNo);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static int usable(int container, int cargoCapacity, ItemArray array) {
        if (container == CARGO) {
            return cargoCapacity > 0
                    ? Math.min(cargoCapacity, array.slots())
                    : Math.min(8, array.slots());
        }
        return array.slots();
    }

    private static void save(Connection c, int characNo, int container, ItemArray array)
            throws SQLException {
        String sql = switch (container) {
            case BAG -> "UPDATE inventory SET inventory = ? WHERE charac_no = ?";
            case EQUIPPED -> "UPDATE inventory SET equipslot = ? WHERE charac_no = ?";
            case CREATURE -> "UPDATE inventory SET creature = ? WHERE charac_no = ?";
            case CARGO -> "UPDATE charac_inven_expand SET cargo = ? WHERE charac_no = ?";
            default -> throw reject("不支持的容器：" + container);
        };
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setBytes(1, array.encode());
            ps.setInt(2, characNo);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("更新物品栏失败");
            }
        }
    }

    /** 单连接事务；提交前用 {@link #verify} 回读，失败自动回滚。 */
    private <T> T transaction(java.util.function.Function<Connection, T> body) throws SQLException {
        try (Connection c = data.open()) {
            c.setAutoCommit(false);
            try {
                T result = body.apply(c);
                c.commit();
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

    /** 回读整列，确认与原对象逐字节一致。 */
    private void verify(Connection c, int characNo, int container, ItemArray expected)
            throws SQLException {
        ItemArray actual = load(c, characNo, container);
        if (!java.util.Arrays.equals(actual.encode(), expected.encode())) {
            throw reject("回读校验失败，已回滚");
        }
    }

    private String backup() {
        try {
            return data.backupBeforeWrite().toString();
        } catch (Exception e) {
            throw reject("写前备份失败，已拒绝写入");
        }
    }

    // ---------------------------------------------------------------- 读取

    Object inventory(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        int container = container(b);
        label(container);
        try (Connection c = data.open()) {
            character(c, b, id);
            ItemArray array = load(c, id, container);
            int capacity = container == CARGO ? cargoCapacity(c, id) : array.slots();
            List<Map<String, Object>> rows = rows(container, array, capacity);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("container", container);
            result.put("capacity", usable(container, capacity, array));
            result.put("rows", rows);
            return result;
        }
    }

    private List<Map<String, Object>> rows(int container, ItemArray array, int capacity) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int slot = 0; slot < array.slots(); slot++) {
            InvenItem item = array.get(slot);
            if (item.isEmpty()) {
                continue;
            }
            ItemScript script = scripts == null ? null
                    : scripts.item((int) item.itemId()).orElse(null);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", label(container));
            row.put("container", container);
            row.put("slot", slot);
            row.put("itemId", item.itemId());
            row.put("name", script == null ? "" : script.name());
            row.put("rarity", script == null ? 0 : script.rarity());
            row.put("count", item.stackCount());
            row.put("stackableItem", script != null && script.isStackableItem());
            row.put("upgrade", item.upgrade());
            row.put("endurance", item.endurance());
            row.put("enchant", item.enchant());
            row.put("addInfo", item.addInfo());
            row.put("itemType", item.itemType());
            if (container == CARGO && (capacity <= 0 ? slot >= 8 : slot >= capacity)) {
                row.put("outsideCapacity", true);
            }
            rows.add(row);
        }
        return rows;
    }

    // ---------------------------------------------------------------- 写入

    /** 往背包发放物品（离线直写）。装备类数量只能是 1；堆叠类不超过单组上限。 */
    Object add(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        int itemId = NativeGmApi.number(b, "itemId", Integer.MAX_VALUE);
        int count = b.has("count") ? (int) integer(b, "count", 1, 9999) : 1;
        int enhance = b.has("enhance") ? (int) integer(b, "enhance", 0, 31) : 0;
        int endurance = b.has("endurance") ? (int) integer(b, "endurance", 0, 0xFFFF) : 0;
        if (scripts == null) {
            throw reject("PVF 未读取，无法核对物品");
        }
        ItemScript script = scripts.item(itemId)
                .orElseThrow(() -> reject("物品 ID 不存在：" + itemId));
        if (InventoryService.isCurrencyPlaceholder(itemId)) {
            throw reject("该物品是虚拟货币占位，不能作为物品发放");
        }
        int itemType = InventoryService.itemTypeOf(script);
        if (script.isAvatar() || script.isCreature() || InventoryService.isCreatureItemType(itemType)) {
            throw reject("宠物/时装请走各自入口，背包写入只接受普通物品");
        }
        boolean stackable = script.isStackableItem();
        if (!stackable && count != 1) {
            throw reject("非堆叠物品数量只能是 1");
        }
        if (stackable && count > Math.max(1, script.stackLimit()) && script.stackLimit() > 0) {
            throw reject("数量超过单组上限 " + script.stackLimit());
        }
        if (stackable && (enhance != 0 || endurance != 0)) {
            throw reject("堆叠物品不支持设置强化或耐久");
        }
        offline(id);
        String snapshot = backup();
        return transaction(c -> {
            try {
                character(c, b, id);
                ItemArray bag = load(c, id, BAG);
                int slot = InventoryService.grant(bag, script, count);
                if (slot < 0) {
                    throw reject("背包已满，放不下");
                }
                InvenItem landed = bag.get(slot);
                InvenItem changed = landed;
                if (enhance > 0) {
                    changed = changed.withUpgrade(enhance);
                }
                if (endurance > 0) {
                    changed = changed.withEndurance(endurance);
                }
                if (!changed.equals(landed)) {
                    bag.set(slot, changed);
                }
                save(c, id, BAG, bag);
                verify(c, id, BAG, bag);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("ok", true);
                result.put("slot", slot);
                result.put("container", BAG);
                result.put("itemId", itemId);
                result.put("count", stackable ? Math.max(1, changed.addInfo()) : 1);
                result.put("message", "已写入背包第 " + slot + " 格（写前备份：" + snapshot + "）");
                return result;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    /** 改背包/穿戴/金库里的单件物品：强化、耐久、附魔、附加信息，或删除。 */
    Object edit(JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        int container = container(b);
        writable(container);
        int slot = (int) integer(b, "slot", 0, ItemArray.INVENTORY_SLOTS);
        String op = b.has("op") ? b.get("op").getAsString() : "";
        long value;
        switch (op) {
            case "enhance" -> value = integer(b, "value", 0, 31);
            case "endurance" -> value = integer(b, "value", 0, 0xFFFF);
            case "enchant", "addinfo" -> value = integer(b, "value", 0, 0xFFFF_FFFFL);
            case "delete" -> value = 0;
            default -> throw reject("不支持的背包操作：" + op);
        }
        offline(id);
        String snapshot = backup();
        return transaction(c -> {
            try {
                character(c, b, id);
                ItemArray array = load(c, id, container);
                int capacity = container == CARGO ? cargoCapacity(c, id) : array.slots();
                if (slot >= usable(container, capacity, array)) {
                    throw reject("槽位超出容器可用容量");
                }
                InvenItem item = array.get(slot);
                if (item.isEmpty()) {
                    throw reject("槽 " + slot + " 是空的");
                }
                InvenItem changed;
                switch (op) {
                    case "enhance" -> changed = item.withUpgrade((int) value);
                    case "endurance" -> changed = item.withEndurance((int) value);
                    case "enchant" -> changed = item.withEnchant(value);
                    case "addinfo" -> {
                        ItemScript script = scripts == null ? null
                                : scripts.item((int) item.itemId()).orElse(null);
                        if (script != null && script.isStackableItem()) {
                            throw reject("堆叠物品的附加信息就是数量，请用发放/删除来调整");
                        }
                        changed = item.withAddInfo(value);
                    }
                    case "delete" -> changed = InvenItem.EMPTY;
                    default -> throw reject("不支持的背包操作：" + op);
                }
                if (op.equals("delete") && container == BAG
                        && (InventoryService.isCurrencyPlaceholder(item.itemId()) || slot < 3)) {
                    throw reject("虚拟货币占位格不能删除");
                }
                array.set(slot, changed);
                save(c, id, container, array);
                verify(c, id, container, array);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("ok", true);
                result.put("container", container);
                result.put("slot", slot);
                result.put("message", op.equals("delete")
                        ? "已删除槽 " + slot + "（写前备份：" + snapshot + "）"
                        : "已保存槽 " + slot + "（写前备份：" + snapshot + "）");
                return result;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }
}
