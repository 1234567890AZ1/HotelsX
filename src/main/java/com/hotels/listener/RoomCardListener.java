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
package com.hotels.listener;

import com.hotels.HotelsPlugin;
import com.hotels.card.RoomCardService;
import com.hotels.model.HotelRoom;
import com.hotels.util.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * 房卡交互：
 * <ul>
 *   <li>右键房卡：传送回房间</li>
 *   <li>潜行 + 右键：查看房间信息</li>
 *   <li>禁止丢弃房卡，避免误操作丢失</li>
 *   <li>玩家上线时清理已失效的房卡</li>
 * </ul>
 * 点击门、按钮、容器等可交互方块时不拦截，保证原版交互正常。
 */
public class RoomCardListener implements Listener {

    private final HotelsPlugin plugin;

    public RoomCardListener(HotelsPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR
                && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (event.getHand() != EquipmentSlot.HAND) return;

        RoomCardService cards = plugin.getRoomCardService();
        Player player = event.getPlayer();
        ItemStack item = event.getItem();
        if (!cards.isCard(item)) return;

        // 门、按钮、箱子等原版交互优先，不抢事件
        Block clicked = event.getClickedBlock();
        if (clicked != null && clicked.getType().isInteractable()) return;

        event.setCancelled(true);

        String roomId = cards.getRoomId(item);
        if (!cards.stillValid(roomId, player)) {
            plugin.getLang().send(player, "roomcard.invalid");
            cards.remove(player, roomId);
            return;
        }

        HotelRoom room = plugin.getRoomStorage().getRoom(roomId);
        if (room == null) return;

        if (player.isSneaking()) {
            plugin.getLang().send(player, "roomcard.info",
                    "room", room.getName(), "id", room.getId());
            return;
        }

        World world = Bukkit.getWorld(room.getWorldName());
        if (world == null) {
            plugin.getLang().send(player, "roomcard.invalid");
            return;
        }
        Location target = new Location(world,
                room.getSpawnX(), room.getSpawnY(), room.getSpawnZ(),
                room.getSpawnYaw(), room.getSpawnPitch());
        SchedulerCompat.teleport(player, target);
        plugin.getLang().send(player, "roomcard.teleported", "room", room.getName());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (!plugin.getRoomCardService().isCard(event.getItemDrop().getItemStack())) return;
        event.setCancelled(true);
        plugin.getLang().send(event.getPlayer(), "roomcard.keep");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        RoomCardService cards = plugin.getRoomCardService();
        for (ItemStack item : player.getInventory().getContents()) {
            if (item == null || !cards.isCard(item)) continue;
            if (!cards.stillValid(cards.getRoomId(item), player)) {
                player.getInventory().remove(item);
            }
        }
    }
}
