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
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.util.logging.Level;

/**
 * GUI 图标解析器：把 gui.yml 里配置的材质字符串解析成物品。
 *
 * <p>支持两种写法：
 * <ul>
 *   <li>原版材质名，例如 {@code OAK_DOOR}、{@code BELL}</li>
 *   <li>CraftEngine 自定义物品，例如 {@code craftengine:hotelsx:key_card}</li>
 * </ul>
 *
 * <p>CraftEngine 通过反射调用，未安装时自动回退到原版材质，
 * 因此本类不会给插件引入编译期或运行期强依赖。
 */
public final class GuiItemResolver {

    /** CraftEngine 自定义物品前缀 */
    private static final String CE_PREFIX = "craftengine:";

    private static YamlConfiguration config;
    private static File configFile;

    private GuiItemResolver() {
    }

    /** 加载（或重载）gui.yml，文件不存在时释放内置默认值 */
    public static void reload(HotelsPlugin plugin) {
        try {
            if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
                plugin.getLogger().warning("无法创建插件数据目录，GUI 自定义将使用默认值");
            }
            configFile = new File(plugin.getDataFolder(), "gui.yml");
            if (!configFile.exists()) {
                plugin.saveResource("gui.yml", false);
            }
            config = YamlConfiguration.loadConfiguration(configFile);
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "加载 gui.yml 失败，将使用默认材质", e);
            config = null;
        }
    }

    /** 当前是否检测到 CraftEngine */
    public static boolean isCraftEngineAvailable() {
        try {
            Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineItems");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * 读取配置中的材质字符串，缺省时返回 fallback。
     *
     * @param path     配置路径，例如 {@code menu.main.bell}
     * @param fallback 默认值
     */
    public static String raw(String path, String fallback) {
        if (config == null || path == null) return fallback;
        String value = config.getString(path);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    /**
     * 按配置渲染图标。CraftEngine 物品会按查看者构建（可应用玩家相关占位符）。
     *
     * @param path     配置路径
     * @param fallback 配置缺失或解析失败时使用的原版材质
     * @param viewer   查看者，可为 null
     */
    public static ItemStack icon(String path, Material fallback, Player viewer) {
        String spec = raw(path, null);
        if (spec == null) return new ItemStack(fallback);
        return resolve(spec, fallback, viewer);
    }

    /**
     * 解析单个材质描述。
     *
     * @param spec     {@code MATERIAL} 或 {@code craftengine:namespace:path}
     * @param fallback 解析失败时的原版材质
     */
    public static ItemStack resolve(String spec, Material fallback, Player viewer) {
        if (spec == null || spec.isBlank()) return new ItemStack(fallback);

        if (spec.regionMatches(true, 0, CE_PREFIX, 0, CE_PREFIX.length())) {
            ItemStack custom = craftEngineItem(spec.substring(CE_PREFIX.length()).trim(), viewer);
            if (custom != null) return custom;
            // 未安装 CraftEngine 或物品 ID 不存在：回退原版材质
            return new ItemStack(fallback);
        }

        Material material = Material.matchMaterial(spec);
        return new ItemStack(material == null ? fallback : material);
    }

    /**
     * 通过反射从 CraftEngine 构建自定义物品。
     * 调用链：CraftEngineItems.byId(id) → BukkitItemDefinition.buildBukkitItem(viewer)
     */
    private static ItemStack craftEngineItem(String id, Player viewer) {
        try {
            Class<?> api = Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineItems");
            Object definition = api.getMethod("byId", String.class).invoke(null, id);
            if (definition == null) return null;

            Class<?> type = definition.getClass();
            if (viewer != null) {
                try {
                    Object result = type.getMethod("buildBukkitItem", Player.class).invoke(definition, viewer);
                    if (result instanceof ItemStack stack) return stack;
                } catch (NoSuchMethodException ignored) {
                    // 旧版本 CraftEngine 可能没有带玩家的重载，继续尝试无参版本
                }
            }
            Object result = type.getMethod("buildBukkitItem").invoke(definition);
            return result instanceof ItemStack stack ? stack : null;
        } catch (ClassNotFoundException e) {
            // 未安装 CraftEngine，静默回退
            return null;
        } catch (Throwable t) {
            return null;
        }
    }
}
