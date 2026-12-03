/*
 * HotelsX - 酒店房间管理插件
 * MIT License
 *
 * Copyright (c) 2024-2026 HotelsX
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the Software), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED AS IS, WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.hotels;

import com.hotels.model.HotelRoom;
import com.hotels.model.Transaction;
import com.hotels.util.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 押金与损坏赔偿服务。
 *
 * <p>入住时扣押金并对房间区域做一次方块/容器快照；退房时对比快照：
 * <ul>
 *   <li>按被改动方块占房间总方块的比例，计算应退押金比例（支持容差与最低退还比例）；</li>
 *   <li>结算完成后，按快照把房间方块逐格还原，并清空房间内所有容器的内容（分批执行，避免卡主线程）。</li>
 * </ul>
 *
 * <p>快照仅保存在内存中（服务器重启后当前住客的押金按全额退还处理，且不再还原），
 * 房间体积超过配置上限时跳过对应步骤，避免大范围扫描开销。
 */
public class DepositService {

    /** 单个房间的一次押金持有记录 */
    private static class Hold {
        double amount;
        Map<String, Material> blocks;              // null = 未做改动检测
        Map<String, String> blockData;             // null = 未做还原快照（坐标 → BlockData 字符串）
        Map<String, Map<String, Integer>> items;   // null = 未做容器检测（坐标 → 物品类型→数量）
        List<String> containers;                   // null = 未做清空容器（容器坐标列表）
        int total;                                 // 快照覆盖的方块总数
    }

    private final HotelsPlugin plugin;
    private final Map<String, Hold> holds = new ConcurrentHashMap<>();

    public DepositService(HotelsPlugin plugin) {
        this.plugin = plugin;
    }

    /** 解析该房间应收取的押金金额（房间未设置时使用全局默认值），0 表示不启用 */
    public double resolveAmount(HotelRoom room) {
        if (room.hasDeposit()) return room.getDeposit();
        return Math.max(0, plugin.getConfig().getDouble("deposit.default-amount", 0));
    }

    /**
     * 记录押金持有并做快照（应在客人扣款成功后调用）。
     *
     * <p>即使本次押金为 0，只要开启了退房自动还原，也会建立快照以便还原装修。
     * 按「房间 + 客人」的组合键存储：同一房间先后入住不同客人时，
     * 前一位客人的押金不会被后一位客人的结算误取，避免押金错退给下一位住客。</p>
     */
    public void hold(HotelRoom room, UUID guestUuid, double amount) {
        if (guestUuid == null) return;
        boolean restoreEnabled = isRestoreEnabled();
        boolean clearEnabled = isClearContainersEnabled();
        if (amount <= 0 && !restoreEnabled && !clearEnabled) return;

        Hold hold = new Hold();
        hold.amount = Math.max(0, amount);

        long volume = room.getVolume();
        // 改动检测：收取押金且体积未超限
        boolean wantBlocks = amount > 0
                && volume <= plugin.getConfig().getInt("deposit.max-volume", 20000);
        int maxVolume = plugin.getConfig().getInt("restore.max-volume", 20000);
        // 还原快照：开启自动还原且体积未超限
        boolean wantData = restoreEnabled && volume <= maxVolume;
        // 清空容器：开启清空且体积未超限
        boolean wantClear = clearEnabled && volume <= maxVolume;

        World world = Bukkit.getWorld(room.getWorldName());
        if (world != null && (wantBlocks || wantData || wantClear)) {
            hold.blocks = wantBlocks ? new HashMap<>() : null;
            hold.blockData = wantData ? new HashMap<>() : null;
            hold.items = wantBlocks ? new HashMap<>() : null;
            hold.containers = wantClear ? new ArrayList<>() : null;
            snapshot(room, world, hold);
        }
        holds.put(holdKey(room, guestUuid), hold);
    }

    /**
     * 结算押金并按损坏比例退还，随后自动还原房间。
     *
     * @return 实际退还给客人的金额
     */
    public double settle(UUID guestUuid, String guestName, HotelRoom room) {
        if (guestUuid == null) return 0;
        Hold hold = holds.remove(holdKey(room, guestUuid));
        if (hold == null) return 0;

        // 1) 统计被改动的方块数量
        int changed = hold.blocks != null ? countChanged(room, hold) : 0;

        // 2) 按损坏比例计算应退金额
        double damagePercent = hold.total > 0 ? changed * 100.0 / hold.total : 0;
        double refundPercent = computeRefundPercent(changed, hold.total);
        double refund = round2(hold.amount * refundPercent / 100.0);
        double forfeit = round2(hold.amount - refund);
        if (forfeit < 0.01) forfeit = 0;

        // 3) 结算金额
        if (hold.amount > 0) {
            settleMoney(hold, refund, forfeit, damagePercent, changed, guestUuid, guestName, room);
        }

        // 4) 退房清理：还原装修并清空容器（必须在统计完成后进行，否则损坏会被抹掉）
        startCleanup(room, hold);
        return refund;
    }

    /** 金额结算与提示 */
    private void settleMoney(Hold hold, double refund, double forfeit, double damagePercent,
                             int changed, UUID guestUuid, String guestName, HotelRoom room) {
        EconomyManager economy = plugin.getEconomyManager();

        if (refund > 0 && economy.isEnabled()) {
            OfflinePlayer guest = Bukkit.getOfflinePlayer(guestUuid);
            economy.deposit(guest, refund);
            recordTx(Transaction.TxType.DEPOSIT_REFUND, guestUuid, guestName,
                    refund, room, "押金退还(" + round2(100 - damagePercent) + "%)");
        }
        if (forfeit > 0 && economy.isEnabled()) {
            boolean escrowMode = plugin.getConfig().getBoolean("economy.escrow-mode", false);
            if (escrowMode) {
                plugin.getEscrowStorage().deposit(room.getOwner().toString(), room.getOwnerName(), forfeit);
            } else {
                economy.deposit(Bukkit.getOfflinePlayer(room.getOwner()), forfeit);
            }
            recordTx(Transaction.TxType.DEPOSIT_FORFEIT, guestUuid, guestName,
                    forfeit, room, "押金赔付(房间被改动 " + changed + " 格)");
        }

        Player online = Bukkit.getPlayer(guestUuid);
        if (online != null && online.isOnline()) {
            if (forfeit <= 0) {
                plugin.getLang().send(online, "deposit.refunded", "amount", economy.format(refund));
            } else if (refund <= 0) {
                plugin.getLang().send(online, "deposit.forfeit", "amount", economy.format(forfeit));
            } else {
                plugin.getLang().send(online, "deposit.partial_refund",
                        "refund", economy.format(refund),
                        "forfeit", economy.format(forfeit),
                        "percent", round2(damagePercent));
            }
        }
        if (forfeit > 0) {
            Player owner = Bukkit.getPlayer(room.getOwner());
            if (owner != null && owner.isOnline()) {
                owner.sendMessage(plugin.getLang().get("deposit.notify_owner_forfeit",
                        "player", guestName != null ? guestName : "?",
                        "room", room.getName(),
                        "amount", economy.format(forfeit)));
            }
        }
        plugin.log(null, "押金结算: " + guestName + " 房间 " + room.getName()
                + " 改动 " + changed + " 格, 退还 " + refund + ", 赔付 " + forfeit);
    }

    /** 房间销毁 / 无需检测时清理内存快照 */
    public void discard(String roomId) {
        holds.keySet().removeIf(k -> k.startsWith(roomId + "|"));
    }

    private boolean isRestoreEnabled() {
        return plugin.getConfig().getBoolean("restore.enabled", true);
    }

    private boolean isClearContainersEnabled() {
        return plugin.getConfig().getBoolean("restore.clear-containers", true);
    }

    private static String holdKey(HotelRoom room, UUID guestUuid) {
        return room.getId() + "|" + guestUuid;
    }

    /**
     * 按损坏比例计算押金退还百分比（0-100）。
     *
     * <p>损坏比例不超过容差时全额退还；超过后按「每损坏 1% 扣多少」线性扣减，
     * 并受最低退还比例限制。关闭比例模式时退化为「有改动就全扣」的旧行为。</p>
     */
    private double computeRefundPercent(int changed, int total) {
        if (total <= 0) return 100;
        double damagePercent = changed * 100.0 / total;

        if (!plugin.getConfig().getBoolean("deposit.proportional", true)) {
            return changed > 0 ? 0 : 100;
        }

        double tolerance = plugin.getConfig().getDouble("deposit.tolerance-percent", 2);
        if (damagePercent <= tolerance) return 100;

        double penalty = plugin.getConfig().getDouble("deposit.penalty-per-1-percent", 100);
        double deduct = (damagePercent - tolerance) * penalty / 100.0;
        double min = plugin.getConfig().getDouble("deposit.min-refund-percent", 0);
        return Math.max(Math.max(0, min), Math.min(100, 100 - deduct));
    }

    private void snapshot(HotelRoom room, World world, Hold hold) {
        int minX = (int) Math.floor(Math.min(room.getX1(), room.getX2()));
        int maxX = (int) Math.floor(Math.max(room.getX1(), room.getX2()));
        int minY = (int) Math.floor(Math.min(room.getY1(), room.getY2()));
        int maxY = (int) Math.floor(Math.max(room.getY1(), room.getY2()));
        int minZ = (int) Math.floor(Math.min(room.getZ1(), room.getZ2()));
        int maxZ = (int) Math.floor(Math.max(room.getZ1(), room.getZ2()));

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    Block block = world.getBlockAt(x, y, z);
                    String key = key(x, y, z);
                    if (hold.blocks != null) {
                        hold.blocks.put(key, block.getType());
                    }
                    if (hold.blockData != null) {
                        hold.blockData.put(key, block.getBlockData().getAsString());
                    }
                    if (hold.items != null || hold.containers != null) {
                        org.bukkit.block.BlockState state = block.getState();
                        if (state instanceof Container) {
                            if (hold.items != null) {
                                hold.items.put(key, itemFingerprint((Container) state));
                            }
                            if (hold.containers != null) {
                                hold.containers.add(key);
                            }
                        }
                    }
                    hold.total++;
                }
            }
        }
    }

    /**
     * 统计被改动的方块数量。
     *
     * <p>只比较材质而不比较完整 BlockData：玩家踩踏草方块、开关门这类
     * 不改材质的动作不应算作损坏，否则误判率过高。</p>
     */
    private int countChanged(HotelRoom room, Hold hold) {
        World world = Bukkit.getWorld(room.getWorldName());
        if (world == null) return 0;

        int changed = 0;
        for (Map.Entry<String, Material> e : hold.blocks.entrySet()) {
            int[] pos = parseKey(e.getKey());
            if (pos == null) continue;
            if (world.getBlockAt(pos[0], pos[1], pos[2]).getType() != e.getValue()) {
                changed++;
            }
        }
        for (Map.Entry<String, Map<String, Integer>> e : hold.items.entrySet()) {
            int[] pos = parseKey(e.getKey());
            if (pos == null) continue;
            Block block = world.getBlockAt(pos[0], pos[1], pos[2]);
            // 容器被整个拆掉的情况已由上面的材质比对计入，这里只补「材质没变但内容变了」
            if (block.getState() instanceof Container
                    && !itemFingerprint((Container) block.getState()).equals(e.getValue())) {
                changed++;
            }
        }
        return changed;
    }

    /**
     * 容器内物品指纹：物品类型 → 总数量
     */
    private Map<String, Integer> itemFingerprint(Container container) {
        Map<String, Integer> fp = new HashMap<>();
        for (ItemStack item : container.getInventory().getContents()) {
            if (item != null) fp.merge(item.getType().name(), item.getAmount(), Integer::sum);
        }
        return fp;
    }

    // ===== 退房清理：还原装修 + 清空容器 =====

    /**
     * 把快照转成分批清理任务。
     *
     * <p>方块先按快照还原，再清空容器内容：如果住客把箱子敲掉换成别的方块，
     * 还原后该位置重新变回箱子，此时再清空才能保证里面是空的。</p>
     */
    private void startCleanup(HotelRoom room, Hold hold) {
        boolean restore = hold.blockData != null && !hold.blockData.isEmpty();
        boolean clear = isClearContainersEnabled()
                && hold.containers != null && !hold.containers.isEmpty();
        if (!restore && !clear) return;

        Set<String> merged = new LinkedHashSet<>();
        if (restore) merged.addAll(hold.blockData.keySet());
        if (clear) merged.addAll(hold.containers);

        List<String> list = new ArrayList<>(merged);
        int perTick = Math.max(1, plugin.getConfig().getInt("restore.blocks-per-tick", 1000));
        cleanupBatch(room, list, hold.blockData, restore, clear, 0, perTick);
    }

    /**
     * 分批执行清理。
     *
     * <p>每批通过 {@link SchedulerCompat#runOnRegion} 调度到房间所在区域线程，
     * 兼容 Folia 的区域线程模型；批次之间间隔 1 tick，避免一次性改写大量方块造成卡顿。</p>
     */
    private void cleanupBatch(HotelRoom room, List<String> list, Map<String, String> blockData,
                              boolean restore, boolean clear, int from, int perTick) {
        World world = Bukkit.getWorld(room.getWorldName());
        if (world == null || from >= list.size()) return;

        int to = Math.min(list.size(), from + perTick);
        Location center = new Location(world, room.getX1(), room.getY1(), room.getZ1());
        SchedulerCompat.runOnRegion(plugin, center, () -> {
            for (int i = from; i < to; i++) {
                String key = list.get(i);
                int[] pos = parseKey(key);
                if (pos == null) continue;
                Block block = world.getBlockAt(pos[0], pos[1], pos[2]);

                if (restore) {
                    String data = blockData.get(key);
                    if (data != null) {
                        try {
                            block.setBlockData(Bukkit.createBlockData(data), false);
                            // 还原后重新取方块，确保容器判定基于新状态
                            block = world.getBlockAt(pos[0], pos[1], pos[2]);
                        } catch (IllegalArgumentException ignored) {
                            // 方块数据在服务端版本升级后可能失效，跳过该格
                        }
                    }
                }

                if (clear) {
                    org.bukkit.block.BlockState state = block.getState();
                    if (state instanceof Container) {
                        ((Container) state).getInventory().clear();
                    }
                }
            }
            if (to < list.size()) {
                SchedulerCompat.runTaskLater(plugin,
                        () -> cleanupBatch(room, list, blockData, restore, clear, to, perTick), 1L);
            } else {
                onCleanupDone(room, list.size(), restore, clear);
            }
        });
    }

    private void onCleanupDone(HotelRoom room, int count, boolean restore, boolean clear) {
        StringBuilder log = new StringBuilder("房间 ").append(room.getName()).append(" 退房清理完成");
        if (restore) log.append("，还原 ").append(count).append(" 格");
        if (clear) log.append("，容器已清空");
        plugin.log(null, log.toString());

        Player owner = Bukkit.getPlayer(room.getOwner());
        if (owner == null || !owner.isOnline()) return;
        if (restore) {
            owner.sendMessage(plugin.getLang().get("restore.notify_owner",
                    "room", room.getName(), "count", String.valueOf(count)));
        } else if (clear) {
            owner.sendMessage(plugin.getLang().get("restore.notify_containers",
                    "room", room.getName()));
        }
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String key(int x, int y, int z) {
        return x + ":" + y + ":" + z;
    }

    private static int[] parseKey(String key) {
        try {
            String[] parts = key.split(":");
            if (parts.length != 3) return null;
            return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void recordTx(Transaction.TxType type, UUID uuid, String name, double amount,
                          HotelRoom room, String remark) {
        try {
            Transaction tx = new Transaction();
            tx.setType(type);
            tx.setPlayerUUID(uuid != null ? uuid.toString() : null);
            tx.setPlayerName(name != null ? name : "未知");
            tx.setAmount(amount);
            tx.setRoomId(room.getId());
            tx.setRoomName(room.getName());
            tx.setRemark(remark);
            plugin.getTransactionStorage().add(tx);
        } catch (Exception e) {
            plugin.getLogger().warning("记录押金流水失败: " + e.getMessage());
        }
    }
}
