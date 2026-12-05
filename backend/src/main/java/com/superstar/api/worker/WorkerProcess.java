package com.superstar.api.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * 一个正在跑的 Python worker 进程的把手。
 *
 * 为什么单独包一层而不直接把 `Process` 传来传去：
 * "取消任务"必须**连同子进程一起杀干净**，否则容器里会攒下一堆僵尸 python。
 * 这个规则写在一个地方，才不会有人漏掉。
 */
public final class WorkerProcess {

    private static final Logger log = LoggerFactory.getLogger(WorkerProcess.class);
    private static final long KILL_GRACE_SECONDS = 5;

    private final String jobId;
    private final Process process;
    private final Path workDir;

    WorkerProcess(String jobId, Process process, Path workDir) {
        this.jobId = jobId;
        this.process = process;
        this.workDir = workDir;
    }

    public String jobId() {
        return jobId;
    }

    public long pid() {
        return process.pid();
    }

    public Path workDir() {
        return workDir;
    }

    public boolean isAlive() {
        return process.isAlive();
    }

    /** 等它自己结束。返回退出码——0 是上游认为成功，其它都当失败。 */
    public int waitFor() throws InterruptedException {
        return process.waitFor();
    }

    /**
     * 杀掉它。先礼后兵：先正常 destroy，等几秒不走再 destroyForcibly。
     *
     * 注意**先杀子孙**：上游用线程池干活，本身没有子进程，但 Windows 上 Process 的
     * destroy 只杀直接子进程，万一将来 python 又拉起了别的进程，漏一个就会卡住管道。
     */
    public void kill() {
        if (!process.isAlive()) {
            return;
        }
        process.descendants().forEach(handle -> {
            log.info("任务 {} 杀掉子进程 pid={}", jobId, handle.pid());
            handle.destroyForcibly();
        });
        process.destroy();
        try {
            if (!process.waitFor(KILL_GRACE_SECONDS, TimeUnit.SECONDS)) {
                log.warn("任务 {} 的进程 {} 秒内没退出，强制杀掉", jobId, KILL_GRACE_SECONDS);
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            // 自己被打断了也要把活儿干完：这是清理路径，不能半路放弃
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }
}
