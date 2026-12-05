package com.superstar.api.worker;

import com.superstar.api.common.ApiException;
import com.superstar.api.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 把 Python worker 拉起来。这里是 Java 与 Python 之间唯一的接缝。
 *
 * 三件必须写对的事（每一条都是踩过坑才有的）：
 * 1. **工作目录指向任务私有目录**：上游把 cookies.txt / cache.json / chaoxing.log
 *    写死在当前目录，共用目录必然串号。
 * 2. **stdout 丢弃、stderr 收文件**：worker.py 自己会把 fd 1 重定向到 stdout.log，
 *    我们这边再收一遍只会多一份无用文件；stderr 留着，python 崩溃时的堆栈全在那。
 * 3. **关掉子进程的 stdin**：上游缺账密会走 input()，没人给它输入就永久挂起。
 *    worker.py 自己也做了重定向，两边都做一次才叫保险。
 */
@Component
public class WorkerLauncher {

    private static final Logger log = LoggerFactory.getLogger(WorkerLauncher.class);

    // 启动配置。python 解释器、worker 脚本、上游目录三个路径都从这里取。
    private final AppProperties properties;

    public WorkerLauncher(AppProperties properties) {
        this.properties = properties;
    }

    /**
     * 起一个 worker 进程。specPath 是已经写好的 job-spec.json，workDir 是它的私有目录。
     * 起不来就抛 ApiException（管理员看得懂的措辞），不返回 null。
     */
    public WorkerProcess launch(String jobId, Path specPath, Path workDir) {
        Path script = properties.workerScriptPath();
        if (!Files.isRegularFile(script)) {
            throw ApiException.internal("WORKER_MISSING",
                    "找不到 worker 脚本：" + script + "。请检查 superstar.worker-script 配置",
                    script.toString());
        }

        List<String> command = new ArrayList<>();
        command.add(properties.pythonExecutable());
        command.add(script.toString());
        command.add("--spec");
        command.add(specPath.toString());
        properties.upstreamDirPath().ifPresent(dir -> {
            command.add("--upstream-dir");
            command.add(dir.toString());
        });

        Path stderrLog = workDir.resolve("stderr.log");
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(workDir.toFile());
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(ProcessBuilder.Redirect.appendTo(stderrLog.toFile()));
        // Windows 上 Python 默认按 GBK 输出，事件流里就是乱码；这两个变量把它钉成 UTF-8
        builder.environment().put("PYTHONIOENCODING", "utf-8");
        builder.environment().put("PYTHONUTF8", "1");

        try {
            Process process = builder.start();
            // 关掉 stdin 写端：子进程读 input() 会立刻拿到 EOF，不会挂住
            process.getOutputStream().close();
            log.info("任务 {} 已启动 pid={} python={} workDir={}", jobId, process.pid(),
                    properties.pythonExecutable(), workDir);
            return new WorkerProcess(jobId, process, workDir);
        } catch (IOException e) {
            throw ApiException.internal("WORKER_LAUNCH_FAILED",
                    "起不来 Python 进程（检查 superstar.python-executable 是不是 '" + properties.pythonExecutable() + "'）",
                    e.getMessage());
        }
    }
}
