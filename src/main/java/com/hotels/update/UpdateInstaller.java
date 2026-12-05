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

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自动替换插件 jar。
 *
 * <p>在插件禁用（停服、reload）时调用：把 {@code plugins/HotelsX/update/} 里已下载并通过
 * SHA-512 校验的新包，覆盖到当前正在使用的插件 jar 上。替换顺序为
 * 「备份旧包 → 直接覆盖」，覆盖成功后下次启动即加载新版本。</p>
 *
 * <p>部分环境不允许覆盖正在使用的 jar，此时不会强行删除现有文件，
 * 而是在 update 目录生成 apply-update 脚本，由服主在停服后手动执行，
 * 避免出现「旧包已删、新包没放进去」导致插件丢失的情况。</p>
 */
public final class UpdateInstaller {

    /** 插件 jar 文件名形如 HotelsX-1.5.3.jar，用于提取版本号 */
    private static final Pattern P_JAR_VERSION = Pattern.compile("^HotelsX-([0-9][0-9A-Za-z.\\-_]*)\\.jar$");

    private UpdateInstaller() {
    }

    /**
     * 尝试应用待安装的新版本。
     *
     * @param plugin 插件实例
     */
    public static void applyPending(HotelsPlugin plugin) {
        if (!plugin.getConfig().getBoolean("update.auto-replace", true)) {
            return;
        }

        Path currentJar = currentJar(plugin);
        if (currentJar == null) {
            plugin.getLogger().warning("无法定位插件 jar 路径，跳过自动替换");
            return;
        }

        Path updateDir = plugin.getDataFolder().toPath().resolve("update");
        if (!Files.isDirectory(updateDir)) {
            return;
        }

        String currentVersion = plugin.getDescription().getVersion();
        Path candidate = newestCandidate(updateDir, currentJar, currentVersion);
        if (candidate == null) {
            return;
        }

        if (!verifyChecksum(updateDir, candidate, plugin)) {
            plugin.getLogger().warning("新包校验未通过，已跳过自动替换：" + candidate.getFileName());
            return;
        }

        backup(updateDir.resolve("backup"), currentJar, plugin);

        try {
            Files.move(candidate, currentJar, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.deleteIfExists(updateDir.resolve(candidate.getFileName() + ".sha512"));
            } catch (IOException ignored) {
                // 收据清理失败不影响替换结果
            }
            plugin.getLogger().info("已用 " + candidate.getFileName()
                    + " 替换当前插件包，重启服务器后生效");
        } catch (IOException e) {
            // 覆盖失败：保留现有文件不动，改为生成脚本，避免插件包丢失
            plugin.getLogger().warning("自动替换失败（" + e.getMessage() + "），已生成手动替换脚本");
            writeHelperScripts(updateDir, candidate, currentJar);
        }
    }

    /** 通过类加载来源定位当前插件 jar */
    private static Path currentJar(HotelsPlugin plugin) {
        try {
            URI uri = plugin.getClass().getProtectionDomain().getCodeSource().getLocation().toURI();
            Path path = Paths.get(uri);
            return Files.isRegularFile(path) ? path : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 在 update 目录里挑选版本号高于当前版本的最新 jar。
     * 跳过 .tmp 与备份文件，避免误用半成品。
     */
    private static Path newestCandidate(Path updateDir, Path currentJar, String currentVersion) {
        Path best = null;
        String bestVersion = currentVersion;

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(updateDir, "*.jar")) {
            for (Path file : stream) {
                if (file.equals(currentJar) || !Files.isRegularFile(file)) {
                    continue;
                }
                Matcher m = P_JAR_VERSION.matcher(file.getFileName().toString());
                if (!m.matches()) {
                    continue;
                }
                String version = m.group(1);
                if (UpdateChecker.compareVersions(version, bestVersion) > 0) {
                    best = file;
                    bestVersion = version;
                }
            }
        } catch (IOException e) {
            return null;
        }
        return best;
    }

    /**
     * 校验新包完整性：下载时写过 .sha512 收据就比对，没有收据则放行并记录提示。
     */
    private static boolean verifyChecksum(Path updateDir, Path candidate, HotelsPlugin plugin) {
        String name = candidate.getFileName().toString();
        Path receipt = updateDir.resolve(name + ".sha512");
        if (!Files.isRegularFile(receipt)) {
            plugin.getLogger().warning("新包缺少 SHA-512 收据，跳过校验：" + name);
            return true;
        }
        try {
            String expected = new String(Files.readAllBytes(receipt), StandardCharsets.UTF_8).trim();
            String actual = UpdateChecker.sha512(candidate);
            return actual != null && actual.equalsIgnoreCase(expected);
        } catch (IOException e) {
            return false;
        }
    }

    /** 把即将被覆盖的插件包备份到 update/backup/，失败不阻断替换 */
    private static void backup(Path backupDir, Path currentJar, HotelsPlugin plugin) {
        try {
            Files.createDirectories(backupDir);
            Path target = backupDir.resolve(currentJar.getFileName().toString() + "."
                    + System.currentTimeMillis() + ".bak");
            Files.copy(currentJar, target, StandardCopyOption.REPLACE_EXISTING);
            plugin.getLogger().info("已备份旧插件包到 " + target);
        } catch (IOException e) {
            plugin.getLogger().warning("备份旧插件包失败：" + e.getMessage());
        }
    }

    /** 生成 Windows / Linux 下的手动替换脚本 */
    private static void writeHelperScripts(Path updateDir, Path candidate, Path currentJar) {
        long pid = ProcessHandle.current().pid();
        String from = candidate.toAbsolutePath().toString();
        String to = currentJar.toAbsolutePath().toString();
        try {
            String ps1 = "$pid = " + pid + System.lineSeparator()
                    + "while (Get-Process -Id $pid -ErrorAction SilentlyContinue) { Start-Sleep -Seconds 1 }"
                    + System.lineSeparator()
                    + "Copy-Item -LiteralPath '" + from + "' -Destination '" + to + "' -Force"
                    + System.lineSeparator();
            Files.write(updateDir.resolve("apply-update.ps1"), ps1.getBytes(StandardCharsets.UTF_8));

            String bat = "@echo off\r\npowershell -NoProfile -ExecutionPolicy Bypass -File \"%~dp0apply-update.ps1\"\r\n";
            Files.write(updateDir.resolve("apply-update.bat"), bat.getBytes(StandardCharsets.UTF_8));

            String sh = "#!/bin/sh\nwhile kill -0 " + pid + " 2>/dev/null; do sleep 1; done\n"
                    + "cp -f '" + from + "' '" + to + "'\n";
            Files.write(updateDir.resolve("apply-update.sh"), sh.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // 脚本生成失败不影响主流程，日志里已有替换失败提示
        }
    }
}
