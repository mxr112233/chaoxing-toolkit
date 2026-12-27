package com.superstar.api.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import com.superstar.api.account.AccountCredentials;
import com.superstar.api.account.service.AccountService;
import com.superstar.api.common.ApiException;
import com.superstar.api.config.AppProperties;
import com.superstar.api.job.mapper.JobMapper;
import com.superstar.api.job.service.JobService;
import com.superstar.api.sse.JobEventHub;
import com.superstar.api.worker.EventTailer;
import com.superstar.api.worker.WorkerLauncher;
import com.superstar.api.worker.WorkerProcess;

/**
 * 任务队列：把一个"排队中"的任务变成一次真实的 Python 进程执行，并把它吐的事件转成
 * 数据库记录 + 前端推送。
 *
 * 这一个类的执行顺序就是一次任务的一生，写在这里方便对照：
 * <pre>
 * QUEUED ──取到线程──▶ RUNNING ──写 spec──▶ 起进程 ──跟随 events.jsonl──▶ 进程退出
 *                                                   │                     │
 *                                                   └──推 SSE / 落库───────┴──▶ SUCCESS | FAILED
 * </pre>
 *
 * 线程池初始大小取自 `superstar.global-concurrency`，运行期间由设置页动态调整上限。
 */
@Component
public class JobQueue {

    private static final Logger log = LoggerFactory.getLogger(JobQueue.class);

    /** 失败时顺手带上的 stderr 尾巴长度。够看出 python 为什么崩，又不至于把整篇堆栈塞进数据库。 */
    private static final int STDERR_TAIL_CHARS = 1200;

    // 任务表。取任务、改状态、把事件落库都靠它。
    private final JobMapper jobMapper;
    // 账号服务。起任务前要拿明文凭证写进 job-spec.json。
    private final AccountService accounts;
    // 把库里的一行任务写成 worker 能读的 job-spec.json。
    private final JobSpecWriter specWriter;
    // 真正去起 Python 进程的那一层（ProcessBuilder 在里面）。
    private final WorkerLauncher launcher;
    // 事件中转站。worker 读出来的每条事件都从这里推给浏览器。
    private final JobEventHub hub;
    // 启动配置：python 路径、worker 脚本、并发上限、任务目录。
    private final AppProperties properties;
    // JSON 工具。补发终态事件时要现拼一段 JSON。
    private final ObjectMapper mapper;

    // 真正干活的线程池。核心线程数即全局同时运行任务的上限。
    private final ExecutorService pool;
    private final ConcurrencyGate concurrencyGate;
    // 现在有哪些任务对应哪个进程。取消时靠它找到要杀的那个进程。
    private final Map<String, WorkerProcess> running = new ConcurrentHashMap<>();
    // 只用来给线程起名字（job-runner-1/2…），排查日志时好认。
    private final AtomicInteger threadCounter = new AtomicInteger();

    public JobQueue(JobMapper jobMapper, AccountService accounts, JobSpecWriter specWriter,
                    WorkerLauncher launcher, JobEventHub hub, AppProperties properties, ObjectMapper mapper) {
        this.jobMapper = jobMapper;
        this.accounts = accounts;
        this.specWriter = specWriter;
        this.launcher = launcher;
        this.hub = hub;
        this.properties = properties;
        this.mapper = mapper;

        int size = properties.globalConcurrency();
        this.concurrencyGate = new ConcurrencyGate(size);
        this.pool = Executors.newFixedThreadPool(8, runnable -> {
            Thread thread = new Thread(runnable, "job-runner-" + threadCounter.incrementAndGet());
            thread.setDaemon(true);     // 主进程退出时别被卡住
            return thread;
        });
        log.info("任务队列就绪：最多同时 {} 个任务进程", size);
    }

    /** 排进队列。调用后立刻返回，前端靠 SSE 看进展。 */
    public void submit(String jobId) {
        pool.execute(() -> runSafely(jobId));
    }

    /** 保存全局并发设置后立即调整执行上限。缩容时已运行任务自然结束后才会补充新任务。 */
    public void setGlobalConcurrency(int size) {
        concurrencyGate.setLimit(size);
        log.info("任务队列并发上限已调整为 {}", size);
    }

    int globalConcurrency() {
        return concurrencyGate.limit();
    }

    /**
     * 取消正在跑的进程。还在排队的任务不会被这里碰到——它的状态已经被 JobService 改成
     * CANCELLED，轮到它执行时第一步就会发现自己不该跑。
     */
    public void cancel(String jobId) {
        WorkerProcess process = running.get(jobId);
        if (process != null) {
            log.info("任务 {} 收到取消，杀掉进程 pid={}", jobId, process.pid());
            // 终态事件由 run() 在进程真的退出后补发——那时才知道退出码
            process.kill();
            return;
        }
        // 还在排队：根本没起过进程，没人会替它发结论，这里补上
        log.info("任务 {} 在排队阶段被取消", jobId);
        publishSyntheticTerminal(jobId, JobStatus.CANCELLED, "用户取消（还在排队时取消的）", null);
        hub.complete(jobId);
    }

    /** 现在真有几个进程在跑（测试和总览页用得到）。 */
    public int runningCount() {
        return running.size();
    }

    /**
     * 进程退出前把所有子进程带走。不做这件事，Ctrl-C 之后容器里会留一堆 python 在后台跑。
     * 不睡等人：daemon 线程 + destroyForcibly 足够，剩下的交给操作系统回收。
     */
    @PreDestroy
    void shutdown() {
        running.values().forEach(WorkerProcess::kill);
        pool.shutdownNow();
        log.info("任务队列已关闭");
    }

    /** 兜住一切意外：这里抛出异常会让线程池里的线程静默死掉，任务永远停在 RUNNING。 */
    private void runSafely(String jobId) {
        try {
            concurrencyGate.enter();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            run(jobId);
        } catch (Throwable error) {
            log.error("任务 {} 执行过程中出意外", jobId, error);
            // getMessage() 可能是 null（比如反射的 ClassCastException），那就退回类名，别写出一句"后端异常：null"
            String reason = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
            markFailed(jobId, null, "后端异常：" + reason);
        } finally {
            concurrencyGate.leave();
        }
    }

    private void run(String jobId) {
        Job job = jobMapper.findById(jobId).orElse(null);
        if (job == null) {
            log.warn("任务 {} 在库里不存在，跳过", jobId);
            return;
        }
        // 排队期间可能已经被取消，轮到它时不该再跑
        if (job.status() != JobStatus.QUEUED) {
            log.info("任务 {} 状态已是 {}，不再执行", jobId, job.status());
            // 终态事件在 cancel() 里已经补发过，这里只负责把还可能挂着的连接关掉
            hub.complete(jobId);
            return;
        }

        // 上面那次状态检查只是省一次 UPDATE；真正的裁判是这条 CAS——
        // 取消可能刚好插在检查和这里之间，那时库里已经是 CANCELLED，CAS 会返回 0。
        if (jobMapper.markStarted(jobId, Instant.now()) == 0) {
            log.info("任务 {} 已不是 QUEUED（多半是排队时被取消），不再执行", jobId);
            hub.complete(jobId);
            return;
        }
        Path workDir = properties.jobWorkDir(jobId);
        try {
            Files.createDirectories(workDir);
        } catch (IOException e) {
            markFailed(jobId, null, "建不出任务目录：" + workDir);
            return;
        }

        AccountCredentials credentials;
        try {
            credentials = accounts.credentialsOf(job.accountId());
        } catch (RuntimeException e) {
            markFailed(jobId, null, "取不到账号凭证：" + e.getMessage());
            return;
        }
        accounts.touchLastUsed(job.accountId());

        Path specPath;
        try {
            specPath = specWriter.write(job, credentials, workDir);
        } catch (RuntimeException e) {
            markFailed(jobId, null, "生成任务参数失败：" + e.getMessage());
            return;
        }

        // 先起 tailer 再起进程：反过来的话，进程写的前几行事件会被漏掉
        AtomicBoolean terminalEventSeen = new AtomicBoolean(false);
        AtomicReference<String> terminalEventError = new AtomicReference<>(null);
        EventTailer tailer = new EventTailer(workDir.resolve("events.jsonl"), jobId, mapper,
                event -> onEvent(jobId, event, terminalEventSeen, terminalEventError));
        Thread tailerThread = new Thread(tailer, "event-tailer-" + jobId);
        tailerThread.setDaemon(true);
        tailerThread.start();

        WorkerProcess process;
        try {
            process = launcher.launch(jobId, specPath, workDir);
        } catch (ApiException e) {
            tailer.stop();
            markFailed(jobId, null, e.getMessage());
            return;
        }

        int exitCode;
        running.put(jobId, process);
        // 关上 launch 与 put 之间的窗口：取消如果恰好落在这两行中间，cancel() 在 running
        // 里找不到进程，只会补一条终态事件、不会杀进程。这里复查一次库里的状态，
        // 已经是 CANCELLED 就立刻杀——waitFor 返回后，收尾逻辑会照常补发终态并关流。
        if (jobMapper.findById(jobId).map(Job::status).orElse(null) == JobStatus.CANCELLED) {
            log.info("任务 {} 在启动瞬间被取消，直接杀进程 pid={}", jobId, process.pid());
            process.kill();
        }
        try {
            exitCode = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.kill();
            markFailed(jobId, null, "执行线程被中断");
            return;
        } finally {
            running.remove(jobId);
        }

        // 收尾：等 tailer 把文件里剩下的事件读完，否则最后的 job.finished 会被漏掉
        tailer.stop();
        try {
            tailerThread.join(3000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        tailer.drain();

        JobStatus current = jobMapper.findById(jobId).map(Job::status).orElse(JobStatus.FAILED);
        if (current == JobStatus.CANCELLED) {
            log.info("任务 {} 是用户取消后结束的", jobId);
            // 取消也要通知前端：只关流不给结论，页面会停在"运行中"直到用户手动刷新。
            // 这里复用 job.failed 而不是新造一个 job.cancelled——前端只认 finished/failed 两种终态，
            // 真正的区别写在 status 字段里（cancelled）。
            publishSyntheticTerminal(jobId, JobStatus.CANCELLED, "用户取消", exitCode);
            hub.complete(jobId);
            return;
        }

        boolean success = exitCode == 0;
        JobStatus result = success ? JobStatus.SUCCESS : JobStatus.FAILED;
        String workerError = terminalEventError.get();
        String error = success ? null : (workerError != null && !workerError.isBlank()
                ? workerError : describeFailure(workDir, exitCode));
        jobMapper.markFinished(jobId, result, Instant.now(), exitCode, error);
        log.info("任务 {} 结束：{}（退出码 {}）", jobId, result, exitCode);

        // worker 正常收尾会自己发 job.finished；它要是崩在半路，前端就只能一直等——
        // 这里补发一条，保证"任务结束"这件事一定有人通知前端
        if (!terminalEventSeen.get()) {
            publishSyntheticTerminal(jobId, result, error, exitCode);
        }
        hub.complete(jobId);
    }

    /** 每读到一条事件就干三件事：落库、推送、顺手把进度同步到任务行上。 */
    private void onEvent(String jobId, JobEvent event, AtomicBoolean terminalEventSeen,
                         AtomicReference<String> terminalEventError) {
        if ("job.finished".equals(event.type()) || "job.failed".equals(event.type())) {
            terminalEventSeen.set(true);
            if ("job.failed".equals(event.type())) {
                Object value = event.fields().get("error");
                if (value != null) {
                    terminalEventError.set(String.valueOf(value));
                }
            }
        }
        if (!event.isHeartbeat()) {
            try {
                jobMapper.appendEvent(event);
            } catch (RuntimeException e) {
                // 事件写不进库不该让整个任务停下，最坏情况是"刷新页面看不到这条日志"
                log.warn("任务 {} 的事件写库失败：{}", jobId, e.getMessage());
            }
        }
        hub.publish(event);

        if ("task.progress".equals(event.type())) {
            int percent = intOf(event.fields().get("percent"));
            String name = String.valueOf(event.fields().getOrDefault("name", ""));
            jobMapper.updateProgress(jobId, Math.max(0, Math.min(100, percent)), name);
        }
    }

    private void markFailed(String jobId, Integer exitCode, String error) {
        jobMapper.markFinished(jobId, JobStatus.FAILED, Instant.now(), exitCode, error);
        publishSyntheticTerminal(jobId, JobStatus.FAILED, error, exitCode);
        hub.complete(jobId);
    }

    /**
     * 补一条"任务结束"事件。seq 用 0，因为它是后端补的、不是 worker 产生的；
     * 前端按 type 而非 seq 判断终态，所以不会和真实事件混淆。
     */
    private void publishSyntheticTerminal(String jobId, JobStatus status, String error, Integer exitCode) {
        ObjectNode event = mapper.createObjectNode();
        event.put("seq", 0);
        event.put("ts", Instant.now().toEpochMilli() / 1000.0);
        event.put("jobId", jobId);
        event.put("type", status == JobStatus.SUCCESS ? "job.finished" : "job.failed");
        event.put("status", status.name().toLowerCase());
        event.put("synthetic", true);
        if (error != null) {
            event.put("error", error);
        }
        if (exitCode != null) {
            event.put("exitCode", exitCode);
        }
        hub.publishRaw(jobId, 0, event.toString());
        // 也落库一份，刷新页面后仍能看到结论
        jobMapper.appendEvent(new JobEvent(jobId, 0, Instant.now(),
                status == JobStatus.SUCCESS ? "job.finished" : "job.failed", event.toString(), Map.of()));
    }

    /**
     * 失败原因：优先给 stderr 的最后一段。python 的报错信息（缺依赖、语法错、上游抛异常）
     * 都在那里，比一句"进程退出码 1"有用得多。
     */
    private String describeFailure(Path workDir, int exitCode) {
        Path stderr = workDir.resolve("stderr.log");
        if (Files.isRegularFile(stderr)) {
            try {
                String text = Files.readString(stderr, StandardCharsets.UTF_8).trim();
                if (!text.isEmpty()) {
                    String tail = text.length() <= STDERR_TAIL_CHARS
                            ? text
                            : text.substring(text.length() - STDERR_TAIL_CHARS);
                    return "退出码 " + exitCode + "；stderr 末段：\n" + tail;
                }
            } catch (IOException e) {
                log.debug("读 stderr 失败：{}", e.getMessage());
            }
        }
        return "进程退出码 " + exitCode;
    }

    private static int intOf(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
