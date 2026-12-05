package com.superstar.api.system.web;

import com.superstar.api.common.ApiException;
import com.superstar.api.system.dto.DirectoryPick;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 系统级小工具。目前只有一个：弹系统原生的目录选择框（D20）。
 *
 * 为什么必须由后端弹：浏览器出于安全**拿不到本地绝对路径**
 * （File System Access API 只给目录句柄，不给路径字符串），
 * 而设置页需要把路径填进一个输入框，所以只能让跑在同一台机器上的后端来弹。
 *
 * 局限照实说：后端跑在 Docker/NAS 上时，弹出来的是那边的桌面，没意义。
 * 前端在那种部署下应该把这个按钮藏起来。
 */
@RestController
@RequestMapping("/api/system")
public class SystemController {

    private static final Logger log = LoggerFactory.getLogger(SystemController.class);
    private static final long DIALOG_TIMEOUT_SECONDS = 300;

    /**
     * 弹选择框，等用户选完把绝对路径回传。
     * 会阻塞到用户动手为止（最长 5 分钟），所以前端点按钮时要显示"等待选择…"。
     */
    @PostMapping("/pick-directory")
    public DirectoryPick pickDirectory() {
        if (!isWindows()) {
            return pickWithZenity();
        }
        String script = "Add-Type -AssemblyName System.Windows.Forms; "
                + "$dialog = New-Object System.Windows.Forms.FolderBrowserDialog; "
                + "$dialog.Description = '选择数据目录（账号、任务、日志都存在这里）'; "
                + "$dialog.ShowNewFolderButton = $true; "
                + "if ($dialog.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) "
                + "{ Write-Output $dialog.SelectedPath }";
        List<String> command = List.of("powershell", "-NoProfile", "-Sta", "-Command", script);
        return runPicker(command, "系统选择框");
    }

    /** Linux 上优先 zenity，没有就试 kdialog。两个都没有就如实回答"这个环境弹不出来"。 */
    private DirectoryPick pickWithZenity() {
        if (which("zenity")) {
            return runPicker(List.of("zenity", "--file-selection", "--directory",
                    "--title=选择数据目录"), "zenity");
        }
        if (which("kdialog")) {
            return runPicker(List.of("kdialog", "--getexistingdirectory", "."), "kdialog");
        }
        throw ApiException.badRequest("PICK_UNSUPPORTED",
                "这个环境既没有图形界面也没有 zenity/kdialog，请直接手动输入路径");
    }

    private DirectoryPick runPicker(List<String> command, String label) {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        try {
            Process process = builder.start();
            String output;
            try (var stream = process.getInputStream()) {
                output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (!process.waitFor(DIALOG_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return new DirectoryPick(null, true, "选择框等了 5 分钟没人操作，已关闭");
            }
            String path = output.trim();
            if (path.isEmpty()) {
                return new DirectoryPick(null, true, "没有选择目录");
            }
            // 只取最后一行：某些环境下弹框框架会在前面多打几行提示
            String[] lines = path.split("\\R");
            return new DirectoryPick(lines[lines.length - 1].trim(), false, label + "选择完成");
        } catch (IOException e) {
            log.warn("弹目录选择框失败（{}）：{}", label, e.getMessage());
            throw ApiException.badRequest("PICK_FAILED",
                    "弹不出系统选择框（" + label + "）。请直接手动输入路径");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiException.badRequest("PICK_INTERRUPTED", "选择框被中断，请手动输入路径");
        }
    }

    private boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private boolean which(String binary) {
        try {
            Process process = new ProcessBuilder("which", binary).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            return process.waitFor(3, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }
}
