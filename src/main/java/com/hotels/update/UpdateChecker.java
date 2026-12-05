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
package com.hotels.update;

import com.hotels.HotelsPlugin;
import com.hotels.util.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自动更新检查：定期向 Modrinth 查询**正式版**版本号，发现新版本时
 * 在控制台提示、通知有权限的管理员，并按配置把新 jar 下载到
 * {@code plugins/HotelsX/update/} 目录，插件禁用时替换当前插件包（重启后生效）。
 *
 * <p>所有网络与磁盘操作都在独立的守护线程中执行，不会阻塞服务器主线程；
 * Folia 与 Paper 同样适用。下载文件带大小上限，避免异常响应写满磁盘。</p>
 */
public class UpdateChecker implements Listener {

    /** Modrinth 项目 ID（HotelsX 正式版） */
    private static final String MODRINTH_PROJECT_ID = "PEStmtp4";
    private static final String VERSION_API =
            "https://api.modrinth.com/v2/project/" + MODRINTH_PROJECT_ID + "/version";
    private static final String PROJECT_PAGE =
            "https://modrinth.com/plugin/" + MODRINTH_PROJECT_ID;

    /** 首次检查延迟：避开服务器启动阶段的网络与磁盘高峰 */
    private static final long INITIAL_DELAY_MS = 60_000L;
    /** 下载体积上限（64 MB），防止异常响应写满磁盘 */
    private static final long MAX_DOWNLOAD_BYTES = 64L * 1024 * 1024L;
    /** API 响应体积上限（1 MB），版本列表通常只有几十 KB */
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;

    private static final Pattern P_VERSION = Pattern.compile("\"version_number\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern P_URL = Pattern.compile("\"url\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern P_FILENAME = Pattern.compile("\"filename\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern P_SHA512 = Pattern.compile("\"sha512\"\\s*:\\s*\"([0-9a-fA-F]{128})\"");
    private static final Pattern P_VERSION_TYPE = Pattern.compile("\"version_type\"\\s*:\\s*\"([^\"]+)\"");

    private final HotelsPlugin plugin;
    private final String currentVersion;

    private volatile String latestVersion;
    private volatile boolean updateAvailable;
    private String announcedVersion;
    private String downloadedVersion;
    private Thread worker;

    private final Set<java.util.UUID> notifiedPlayers = ConcurrentHashMap.newKeySet();

    public UpdateChecker(HotelsPlugin plugin) {
        this.plugin = plugin;
        this.currentVersion = plugin.getDescription().getVersion();
    }

    /**
     * 启动后台检查线程；配置关闭时直接返回。
     */
    public void start() {
        if (!plugin.getConfig().getBoolean("update.enabled", true)) {
            plugin.getLogger().info("自动更新检查已关闭");
            return;
        }
        worker = new Thread(this::loop, "HotelsX-UpdateChecker");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 停止后台线程（插件禁用时调用）。
     */
    public void stop() {
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
    }

    private void loop() {
        int hours = Math.max(1, plugin.getConfig().getInt("update.check-interval-hours", 6));
        long intervalMs = hours * 60L * 60L * 1000L;
        try {
            Thread.sleep(INITIAL_DELAY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        while (plugin.isEnabled() && !Thread.currentThread().isInterrupted()) {
            try {
                checkOnce();
            } catch (Exception e) {
                // 网络异常不打断循环，下个周期继续尝试
                plugin.getLogger().warning("自动更新检查失败: " + e.getMessage());
            }
            try {
                Thread.sleep(intervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void checkOnce() throws IOException {
        String body = httpGet(VERSION_API, MAX_RESPONSE_BYTES);
        if (body == null) {
            return;
        }
        // 只在正式版里取最新：Modrinth 的版本列表同时包含 beta / alpha，
        // 若不过滤，发布测试版会让正式服自动替换到测试版。
        String entry = latestReleaseEntry(body);
        if (entry == null) {
            return;
        }
        String version = firstMatch(P_VERSION, entry);
        if (version == null || compareVersions(version, currentVersion) <= 0) {
            return;
        }

        latestVersion = version;
        updateAvailable = true;

        // 只在发现"新出现的版本"时公告一次，避免每个检查周期都刷屏
        if (!version.equals(announcedVersion)) {
            announcedVersion = version;
            notifiedPlayers.clear();
            plugin.getLogger().info("发现新版本 " + version + "（当前 " + currentVersion + "）: " + PROJECT_PAGE);
            broadcast();
        }

        if (plugin.getConfig().getBoolean("update.auto-download", true)
                && !version.equals(downloadedVersion)) {
            String url = firstMatch(P_URL, entry);
            String fileName = firstMatch(P_FILENAME, entry);
            String sha512 = firstMatch(P_SHA512, entry);
            if (url != null) {
                download(url, fileName, version, sha512);
            } else {
                plugin.getLogger().warning("新版本 " + version + " 未找到下载地址，请手动前往 " + PROJECT_PAGE);
            }
        }
    }

    /**
     * 下载新版本 jar 到 plugins/HotelsX/update/，先写 .tmp 再原子改名，
     * 下载失败不会留下损坏的半成品；带 SHA-512 校验，校验失败直接丢弃。
     */
    private void download(String url, String fileName, String version, String expectedSha512) {
        Path dir = plugin.getDataFolder().toPath().resolve("update");
        String safeName = sanitizeFileName(fileName, "HotelsX-" + version + ".jar");
        Path target = dir.resolve(safeName);
        try {
            Files.createDirectories(dir);
            if (Files.exists(target)) {
                downloadedVersion = version;
                plugin.getLogger().info("新版本已存在于 " + target + "，跳过下载");
                return;
            }
            Path tmp = dir.resolve(safeName + ".tmp");
            HttpURLConnection conn = open(url);
            try (InputStream in = conn.getInputStream();
                 OutputStream out = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                long total = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_DOWNLOAD_BYTES) {
                        throw new IOException("文件超过下载大小上限");
                    }
                    out.write(buf, 0, n);
                }
            } finally {
                conn.disconnect();
            }

            String actual = sha512(tmp);
            if (expectedSha512 != null && actual != null && !actual.equalsIgnoreCase(expectedSha512)) {
                throw new IOException("SHA-512 校验失败，已丢弃下载文件");
            }

            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            if (actual != null) {
                // 校验和随包保存，供插件禁用时替换前复核
                Files.write(dir.resolve(safeName + ".sha512"),
                        actual.getBytes(StandardCharsets.UTF_8));
            }
            downloadedVersion = version;
            plugin.getLogger().info("新版本 " + version + " 已下载到 " + target + "，重启服务器后生效");
            notifyDownloaded(target);
        } catch (Exception e) {
            plugin.getLogger().warning("下载新版本失败: " + e.getMessage());
            try {
                Files.deleteIfExists(dir.resolve(safeName + ".tmp"));
            } catch (IOException ignored) {
                // 清理失败不影响主流程
            }
        }
    }

    private String httpGet(String url, int maxBytes) throws IOException {
        HttpURLConnection conn = open(url);
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                plugin.getLogger().warning("更新检查返回状态码 " + code);
                return null;
            }
            try (InputStream in = conn.getInputStream();
                 java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (bos.size() + n > maxBytes) {
                        throw new IOException("响应超过大小上限");
                    }
                    bos.write(buf, 0, n);
                }
                return bos.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection open(String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(20_000);
        conn.setRequestProperty("User-Agent",
                "HotelsX/" + currentVersion + " (github.com/1234567890AZ1/HotelsX)");
        conn.setRequestProperty("Accept", "application/json");
        return conn;
    }

    private void broadcast() {
        if (!plugin.getConfig().getBoolean("update.notify-admins", true)) {
            return;
        }
        String version = latestVersion;
        SchedulerCompat.runTask(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.hasPermission("hotels.admin") && notifiedPlayers.add(p.getUniqueId())) {
                    sendNotify(p, version);
                }
            }
        });
    }

    private void notifyDownloaded(Path path) {
        if (!plugin.getConfig().getBoolean("update.notify-admins", true)) {
            return;
        }
        String version = latestVersion;
        String shown = path.toString();
        SchedulerCompat.runTask(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.hasPermission("hotels.admin")) {
                    plugin.getLang().send(p, "update.downloaded", "latest", version, "path", shown);
                }
            }
        });
    }

    private void sendNotify(Player p, String version) {
        plugin.getLang().send(p, "update.notify",
                "latest", version, "current", currentVersion, "url", PROJECT_PAGE);
    }

    /**
     * 管理员上线时补发一次提示（已在广播时通知过的不重复发送）。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (!updateAvailable || !plugin.getConfig().getBoolean("update.notify-admins", true)) {
            return;
        }
        Player p = event.getPlayer();
        if (!p.hasPermission("hotels.admin")) {
            return;
        }
        if (!notifiedPlayers.add(p.getUniqueId())) {
            return;
        }
        String version = latestVersion;
        // 延迟 2 秒，避开登录瞬间的其他提示与传送
        SchedulerCompat.runTaskLater(plugin, () -> {
            if (p.isOnline()) {
                sendNotify(p, version);
            }
        }, 40L);
    }

    /**
     * 从版本列表里取出「第一个正式版」的 JSON 片段。
     *
     * <p>Modrinth 按发布时间倒序返回，因此第一个 release 即最新的正式版。
     * 整个列表可能是 beta / alpha，此时返回 null，不做任何更新动作。</p>
     */
    private static String latestReleaseEntry(String body) {
        for (String entry : topLevelObjects(body)) {
            String type = firstMatch(P_VERSION_TYPE, entry);
            if (type != null && "release".equalsIgnoreCase(type.trim())) {
                return entry;
            }
        }
        return null;
    }

    /**
     * 拆分 JSON 数组里的顶层对象。
     *
     * <p>按字符扫描并跟踪大括号层级与字符串转义，避免版本对象内部的嵌套结构
     * （依赖列表、文件列表）被误判为对象边界。</p>
     */
    private static List<String> topLevelObjects(String body) {
        List<String> objects = new ArrayList<>();
        int depth = 0;
        int start = -1;
        boolean inString = false;
        boolean escaped = false;

        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                if (depth == 0) {
                    start = i;
                }
                depth++;
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                    if (depth == 0 && start >= 0) {
                        objects.add(body.substring(start, i + 1));
                        start = -1;
                    }
                }
            }
        }
        return objects;
    }

    private static String firstMatch(Pattern pattern, String body) {
        Matcher m = pattern.matcher(body);
        return m.find() ? m.group(1) : null;
    }

    /** 计算文件的 SHA-512，失败时返回 null */
    static String sha512(Path file) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-512");
            byte[] buf = new byte[8192];
            try (InputStream in = Files.newInputStream(file)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    md.update(buf, 0, n);
                }
            }
            StringBuilder sb = new StringBuilder(128);
            for (byte b : md.digest()) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static String sanitizeFileName(String name, String fallback) {
        if (name == null || name.isEmpty()) {
            return fallback;
        }
        String cleaned = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (cleaned.isEmpty() || cleaned.contains("..")) {
            return fallback;
        }
        return cleaned;
    }

    /**
     * 比较两个版本号（按数字段逐级比较，忽略前缀 v 与后缀修饰）。
     *
     * @return 负数表示 a 小于 b，0 表示相等，正数表示 a 大于 b
     */
    public static int compareVersions(String a, String b) {
        int[] x = segments(a);
        int[] y = segments(b);
        int len = Math.max(x.length, y.length);
        for (int i = 0; i < len; i++) {
            int va = i < x.length ? x[i] : 0;
            int vb = i < y.length ? y[i] : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int[] segments(String version) {
        String normalized = version == null ? "" : version.trim().replaceFirst("^[vV]", "");
        String[] parts = normalized.split("[^0-9]+");
        List<Integer> nums = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            try {
                nums.add(Integer.parseInt(part));
            } catch (NumberFormatException ignored) {
                // 超长数字段按 0 处理，不影响常规版本号比较
                nums.add(0);
            }
        }
        int[] result = new int[nums.size()];
        for (int i = 0; i < nums.size(); i++) {
            result[i] = nums.get(i);
        }
        return result;
    }
}
