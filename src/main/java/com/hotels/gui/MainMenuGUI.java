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
package com.hotels.gui;

import com.hotels.HotelsPlugin;
import com.hotels.model.HotelRoom;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 主菜单：酒店礼宾台。
 *
 * <p>视觉结构（暖木 + 黄铜）：
 * <ul>
 *   <li>上下两条琥珀色檐口（{@link #RAIL}）框住台面</li>
 *   <li>四角与左右立柱为深木色（{@link #POST}），中庭为墨黑（{@link #FIELD}）</li>
 *   <li>正中 4 号位是礼宾铃，兼作欢迎牌与实时概览</li>
 *   <li>第一排三件「房间业务」，中庭一块「大堂看板」，第三排三件「后台事务」</li>
 * </ul>
 */
public class MainMenuGUI {

    public static final String GUI_NAME = "main_menu";

    /** 说明文字里的分隔细线：删除线空格是原版界面画线的惯用手法 */
    private static final String RULE = "§8§m                    ";

    public static void open(Player player) {
        HotelsPlugin plugin = HotelsPlugin.getInstance();
        Inventory inv = Bukkit.createInventory(new GUIHolder(GUI_NAME), 45, plugin.getLang().get("gui.main_menu.title"));

        // 装饰材质支持 gui.yml 自定义（含 CraftEngine 物品）
        fill(inv, GuiItemResolver.icon("menu.main.rail", Material.ORANGE_STAINED_GLASS_PANE, player),
                1, 2, 3, 5, 6, 7, 37, 38, 39, 40, 41, 42, 43);
        fill(inv, GuiItemResolver.icon("menu.main.post", Material.BROWN_STAINED_GLASS_PANE, player),
                0, 8, 9, 17, 18, 26, 27, 35, 36, 44);
        fill(inv, GuiItemResolver.icon("menu.main.field", Material.BLACK_STAINED_GLASS_PANE, player),
                10, 12, 14, 16, 19, 20, 21, 23, 24, 25, 28, 30, 32, 34);

        int myRooms = countPlayerRooms(player);
        int available = countAvailableRooms();
        int occupied = countByStatus(HotelRoom.RoomStatus.OCCUPIED);
        int maintenance = countByStatus(HotelRoom.RoomStatus.MAINTENANCE);

        // 台面正中：礼宾铃，兼作欢迎牌与实时概览
        inv.setItem(4, createItem(GuiItemResolver.icon("menu.main.bell", Material.BELL, player), plugin.getLang().get("gui.main_menu.title"),
                plugin.getLang().get("gui.main_menu.welcome", "player", player.getName()),
                RULE,
                plugin.getLang().get("gui.main_menu.summary", "rooms", myRooms, "available", available),
                RULE,
                plugin.getLang().get("gui.main_menu.prompt")));

        // 第一排：房间业务
        inv.setItem(11, createItem(GuiItemResolver.icon("menu.main.my_rooms", Material.OAK_DOOR, player), plugin.getLang().get("gui.main_menu.my_rooms_name"),
                plugin.getLang().get("gui.main_menu.my_rooms_lore1"),
                RULE,
                plugin.getLang().get("gui.main_menu.my_rooms_lore2", "count", myRooms),
                RULE,
                plugin.getLang().get("gui.main_menu.click_enter")));

        inv.setItem(13, createItem(GuiItemResolver.icon("menu.main.browse", Material.COMPASS, player), plugin.getLang().get("gui.main_menu.browse_name"),
                plugin.getLang().get("gui.main_menu.browse_lore1"),
                RULE,
                plugin.getLang().get("gui.main_menu.browse_lore2", "count", available),
                RULE,
                plugin.getLang().get("gui.main_menu.click_browse")));

        inv.setItem(15, createItem(GuiItemResolver.icon("menu.main.create", Material.EMERALD_BLOCK, player), plugin.getLang().get("gui.main_menu.create_name"),
                plugin.getLang().get("gui.main_menu.create_lore1"),
                RULE,
                plugin.getLang().get("gui.main_menu.create_lore2"),
                plugin.getLang().get("gui.main_menu.create_lore3"),
                plugin.getLang().get("gui.main_menu.create_lore4"),
                RULE,
                plugin.getLang().get("gui.main_menu.create_lore5")));

        // 中庭：大堂看板
        inv.setItem(22, createItem(GuiItemResolver.icon("menu.main.overview", Material.OAK_SIGN, player), plugin.getLang().get("gui.main_menu.overview_name"),
                plugin.getLang().get("gui.main_menu.overview_lore1"),
                RULE,
                plugin.getLang().get("gui.main_menu.overview_lore2", "count", countTotalRooms()),
                plugin.getLang().get("gui.main_menu.overview_lore3", "count", available),
                plugin.getLang().get("gui.main_menu.overview_lore4", "count", occupied),
                plugin.getLang().get("gui.main_menu.overview_lore5", "count", maintenance),
                RULE,
                plugin.getLang().get("gui.main_menu.overview_lore6")));

        // 第三排：后台事务
        inv.setItem(29, createItem(GuiItemResolver.icon("menu.main.collection", Material.CHEST, player), plugin.getLang().get("gui.main_menu.collection_name"),
                plugin.getLang().get("gui.main_menu.collection_lore1"),
                plugin.getLang().get("gui.main_menu.collection_lore2"),
                RULE,
                plugin.getLang().get("gui.main_menu.click_enter")));

        // 帮助说明：QQ 群一行取自 config.yml 的 community.qq-group，留空则不显示
        List<String> helpLore = new ArrayList<>();
        helpLore.add(plugin.getLang().get("gui.main_menu.help_lore1"));
        helpLore.add(plugin.getLang().get("gui.main_menu.help_lore2"));
        String qqGroup = plugin.getConfig().getString("community.qq-group", "");
        if (qqGroup != null && !qqGroup.trim().isEmpty()) {
            helpLore.add(plugin.getLang().get("gui.main_menu.qq_line", "qq", qqGroup.trim()));
        }
        helpLore.add(RULE);
        helpLore.add(plugin.getLang().get("gui.main_menu.click_view"));
        inv.setItem(31, createItem(GuiItemResolver.icon("menu.main.help", Material.BOOK, player), plugin.getLang().get("gui.main_menu.help_name"),
                helpLore.toArray(new String[0])));

        inv.setItem(33, createItem(GuiItemResolver.icon("menu.main.ranking", Material.GOLD_BLOCK, player), plugin.getLang().get("gui.main_menu.ranking_name"),
                plugin.getLang().get("gui.main_menu.ranking_lore1"),
                RULE,
                plugin.getLang().get("gui.main_menu.ranking_lore2"),
                RULE,
                plugin.getLang().get("gui.main_menu.click_view")));

        player.openInventory(inv);
    }

    /** 用同一种物品铺满一组槽位 */
    private static void fill(Inventory inv, ItemStack base, int... slots) {
        for (int slot : slots) {
            inv.setItem(slot, base.clone());
        }
    }

    private static int countPlayerRooms(Player player) {
        HotelsPlugin plugin = HotelsPlugin.getInstance();
        if (plugin == null) return 0;
        return plugin.getRoomStorage().getRoomsByOwner(player.getUniqueId()).size();
    }

    private static int countAvailableRooms() {
        HotelsPlugin plugin = HotelsPlugin.getInstance();
        if (plugin == null) return 0;
        return plugin.getRoomStorage().getAvailableRooms().size();
    }

    private static int countTotalRooms() {
        HotelsPlugin plugin = HotelsPlugin.getInstance();
        if (plugin == null) return 0;
        return plugin.getRoomStorage().getRoomCount();
    }

    private static int countByStatus(HotelRoom.RoomStatus status) {
        HotelsPlugin plugin = HotelsPlugin.getInstance();
        if (plugin == null) return 0;
        int count = 0;
        for (HotelRoom room : plugin.getRoomStorage().getAllRooms()) {
            if (room.getStatus() == status) {
                count++;
            }
        }
        return count;
    }

    public static void openRanking(Player player) {
        HotelsPlugin plugin = HotelsPlugin.getInstance();
        if (plugin == null) return;
        RankingGUI.open(player, RankingGUI.TAB_REVENUE);
    }

    private static String getStatusDisplay(HotelRoom.RoomStatus status) {
        switch (status) {
            case AVAILABLE: return HotelsPlugin.getInstance().getLang().get("command.status.available");
            case OCCUPIED: return HotelsPlugin.getInstance().getLang().get("command.status.occupied");
            case MAINTENANCE: return HotelsPlugin.getInstance().getLang().get("command.status.maintenance");
            default: return HotelsPlugin.getInstance().getLang().get("command.status.unknown");
        }
    }

    private static ItemStack createItem(ItemStack base, String name, String... lore) {
        ItemStack item = base.clone();
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            if (lore.length > 0) {
                meta.setLore(Arrays.asList(lore));
            }
            item.setItemMeta(meta);
        }
        return item;
    }
}
