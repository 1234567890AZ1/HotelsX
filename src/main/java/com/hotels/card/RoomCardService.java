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
package com.hotels.card;

import com.hotels.HotelsPlugin;
import com.hotels.model.HotelRoom;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.Map;

/**
 * 房卡服务：入住时发放一张带房间标记的实体卡片。
 *
 * <p>房卡用 PersistentDataContainer 记录房间 ID 与住客 UUID，
 * 不依赖物品名称（玩家可以随意改名而不影响识别）。退房时按房间 ID 回收，
 * 玩家上线时会自动清理已失效的房卡。</p>
 */
public class RoomCardService {

    private final HotelsPlugin plugin;
    private final NamespacedKey keyRoom;
    private final NamespacedKey keyGuest;

    public RoomCardService(HotelsPlugin plugin) {
        this.plugin = plugin;
        this.keyRoom = new NamespacedKey(plugin, "room_card_room");
        this.keyGuest = new NamespacedKey(plugin, "room_card_guest");
    }

    /** 是否启用房卡功能 */
    public boolean isEnabled() {
        return plugin.getConfig().getBoolean("room-card.enabled", true);
    }

    /**
     * 构建一张房卡物品。
     *
     * @param room  房间
     * @param guest 住客（用于写入归属校验，防止多人互转房卡）
     */
    public ItemStack create(HotelRoom room, Player guest) {
        Material material = Material.matchMaterial(
                plugin.getConfig().getString("room-card.item", "PAPER"));
        if (material == null || material.isAir()) material = Material.PAPER;

        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return item;

        meta.setDisplayName(plugin.getLang().get("roomcard.item_name", "room", room.getName()));
        meta.setLore(plugin.getLang().getList("roomcard.lore", "room", room.getName()));

        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(keyRoom, PersistentDataType.STRING, room.getId());
        if (guest != null) {
            pdc.set(keyGuest, PersistentDataType.STRING, guest.getUniqueId().toString());
        }
        item.setItemMeta(meta);
        return item;
    }

    /** 判断物品是否为房卡 */
    public boolean isCard(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(keyRoom, PersistentDataType.STRING);
    }

    /** 读取房卡记录的房间 ID，非房卡返回 null */
    public String getRoomId(ItemStack item) {
        if (!isCard(item)) return null;
        return item.getItemMeta().getPersistentDataContainer().get(keyRoom, PersistentDataType.STRING);
    }

    /** 发放房卡（背包满时掉落至脚下，避免卡片丢失） */
    public void give(Player player, HotelRoom room) {
        if (!isEnabled() || player == null || room == null) return;
        ItemStack card = create(room, player);
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(card);
        for (ItemStack left : leftovers.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), left);
        }
        plugin.getLang().send(player, "roomcard.given");
    }

    /** 回收指定房间的房卡（退房时调用） */
    public void remove(Player player, String roomId) {
        if (player == null || roomId == null) return;
        ItemStack[] contents = player.getInventory().getContents();
        boolean removed = false;
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (item != null && roomId.equals(getRoomId(item))) {
                player.getInventory().setItem(i, null);
                removed = true;
            }
        }
        // 副手槽位单独检查
        ItemStack offhand = player.getInventory().getItemInOffHand();
        if (roomId.equals(getRoomId(offhand))) {
            player.getInventory().setItemInOffHand(null);
            removed = true;
        }
        if (removed) {
            plugin.getLang().send(player, "roomcard.removed");
        }
    }

    /** 判断房卡是否仍属于该玩家（房间存在且当前住客是自己） */
    public boolean stillValid(String roomId, Player player) {
        if (roomId == null || player == null) return false;
        HotelRoom room = plugin.getRoomStorage().getRoom(roomId);
        return room != null
                && room.getCurrentGuest() != null
                && room.getCurrentGuest().equals(player.getUniqueId());
    }
}
