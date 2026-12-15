package com.superstar.api.sse;

import com.superstar.api.job.JobEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 事件的中转站：worker 那边读出的事件，从这里推给所有正在看这个任务的浏览器页面。
 *
 * 为什么用 SSE 而不是 WebSocket：这里的数据是**单向**的（后端推、前端听），
 * SSE 就是浏览器原生支持的单向推流，nginx 不用额外配置、断线由浏览器自己重连，
 * 比 WebSocket 少一整套心跳和握手代码。
 *
 * 一个任务可以同时被多个页面打开（开两个标签页很常见），所以每个任务挂一串订阅者。
 *
 * **发送绝不能占用读事件文件的线程（2026-12-15 修复）**：
 * 浏览器把后台标签页冻结（Chromium 隐藏约 5 分钟后）、机器休眠或网络抖动时，页面不再读
 * SSE 连接，TCP 接收窗口收满后 {@code SseEmitter.send} 会一直阻塞。旧实现直接在调用
 * {@link #publish} 的 EventTailer 线程上同步 send：一个被冻结的页面就足以把整条事件
 * 管线卡死——events.jsonl 不再被读取、数据库进度停更、其他页面也收不到事件，
 * 连 worker 退出后的尾行都读不到，任务永远停在 RUNNING。现在每个订阅者有自己的
 * 有界队列和独立发送线程：{@link #publish} 只做非阻塞入队；队列堆积超过上限就断开
 * 这个慢订阅者，页面恢复后浏览器 EventSource 自动重连、从历史回放里补齐（前端按 seq 去重）。
 */
@Component
public class JobEventHub {

    private static final Logger log = LoggerFactory.getLogger(JobEventHub.class);

    /**
     * 超时设 0 = 永不超时。任务可能跑几小时，中途被服务端掐断只会让人以为卡死了。
     * 断线由前端（EventSource 自动重连 + 页面重新订阅）负责，不靠服务端兜底。
     */
    private static final long NEVER_TIMEOUT = 0L;

    /**
     * 每个订阅者最多积压多少帧还没发出去。要能装下"connected + 最多 500 条回放"，
     * 所以取 1024。普通日志量下足够吸收几分钟的后台冻结；真堆满说明这个页面已经跟不上，
     * 断开它比卡住整个任务安全。
     */
    static final int DEFAULT_QUEUE_CAPACITY = 1024;

    private final Map<String, List<Subscriber>> subscribers = new ConcurrentHashMap<>();
    /** 保护"回放历史 + 登记订阅"与广播之间的顺序：两者都拿这把锁，之间不会漏事件。 */
    private final Object lock = new Object();
    private final int queueCapacity;
    private final Function<SseEmitter, Sender> senderFactory;

    public JobEventHub() {
        this(DEFAULT_QUEUE_CAPACITY, SseEmitterSender::new);
    }

    JobEventHub(int queueCapacity, Function<SseEmitter, Sender> senderFactory) {
        this.queueCapacity = Math.max(2, queueCapacity);
        this.senderFactory = senderFactory;
    }

    /**
     * 订阅一个任务的事件流：先把 connected 注释与历史回放排进这个订阅者的队列，再登记进
     * 实时广播名单，最后由它自己的发送线程按顺序写出。
     *
     * @param replay 回放历史事件的加载器，在锁内执行。它必须在锁内取库，才能保证
     *               "取历史"和"登记订阅"之间新产生的事件不会漏掉（JobQueue 先落库再 publish）。
     */
    public SseEmitter subscribe(String jobId, Supplier<List<String>> replay) {
        SseEmitter emitter = new SseEmitter(NEVER_TIMEOUT);
        Subscriber subscriber = new Subscriber(jobId, emitter, senderFactory.apply(emitter), queueCapacity);
        subscriber.offer(Frame.comment("connected"));
        synchronized (lock) {
            if (replay != null) {
                List<String> history = replay.get();
                if (history != null) {
                    for (String raw : history) {
                        subscriber.offer(Frame.data(raw));
                    }
                }
            }
            subscribers.computeIfAbsent(jobId, key -> new CopyOnWriteArrayList<>()).add(subscriber);
            subscriber.start();
        }
        return emitter;
    }

    /**
     * 推一条事件。**数据体是 text/plain 的一行 JSON**（worker 写的原文，不做二次加工），
     * 前端拿到后自己 JSON.parse。之所以不用 application/json：那种情况下
     * Spring 会把它当字符串再序列化一遍，客户端收到的是带转义的双层 JSON。
     *
     * 这里只做非阻塞入队，永远不等待网络写完。
     */
    public void publish(JobEvent event) {
        publishRaw(event.jobId(), event.seq(), event.raw());
    }

    /** 推一段已经成型的 JSON 文本（回放历史事件时用，那会儿手上只有原文）。 */
    public void publishRaw(String jobId, long seq, String raw) {
        List<Subscriber> slow = null;
        synchronized (lock) {
            List<Subscriber> list = subscribers.get(jobId);
            if (list == null || list.isEmpty()) {
                return;
            }
            for (Subscriber subscriber : list) {
                if (!subscriber.offer(Frame.data(raw))) {
                    list.remove(subscriber);
                    if (slow == null) {
                        slow = new ArrayList<>();
                    }
                    slow.add(subscriber);
                }
            }
            if (list.isEmpty()) {
                subscribers.remove(jobId);
            }
        }
        if (slow != null) {
            for (Subscriber subscriber : slow) {
                log.warn("任务 {} 的 SSE 订阅者消费过慢，积压超过 {} 帧，断开等待重连回放", jobId, queueCapacity);
                subscriber.abort(new IOException("SSE 订阅者消费过慢"));
            }
        }
    }

    /** 任务结束了：把队列里剩下的事件（含终态）发完后再正常关流。 */
    public void complete(String jobId) {
        List<Subscriber> list;
        synchronized (lock) {
            list = subscribers.remove(jobId);
        }
        if (list == null) {
            return;
        }
        for (Subscriber subscriber : list) {
            subscriber.completeAfterDrain();
        }
    }

    /** 当前有几个页面在看这个任务。测试里用来断言订阅真的挂上了。 */
    public int subscriberCount(String jobId) {
        synchronized (lock) {
            List<Subscriber> list = subscribers.get(jobId);
            return list == null ? 0 : list.size();
        }
    }

    private void remove(String jobId, Subscriber subscriber) {
        synchronized (lock) {
            List<Subscriber> list = subscribers.get(jobId);
            if (list != null) {
                list.remove(subscriber);
                if (list.isEmpty()) {
                    subscribers.remove(jobId);
                }
            }
        }
    }

    /** 发给某一帧的抽象：真实实现写 SseEmitter，测试里可以换成会阻塞的假实现。 */
    interface Sender {
        void sendComment(String comment) throws IOException;

        void sendData(String raw) throws IOException;

        void complete();

        void completeWithError(Throwable error);
    }

    private static final class SseEmitterSender implements Sender {
        private final SseEmitter emitter;

        private SseEmitterSender(SseEmitter emitter) {
            this.emitter = emitter;
        }

        @Override
        public void sendComment(String comment) throws IOException {
            emitter.send(SseEmitter.event().comment(comment));
        }

        @Override
        public void sendData(String raw) throws IOException {
            emitter.send(SseEmitter.event().data(raw));
        }

        @Override
        public void complete() {
            emitter.complete();
        }

        @Override
        public void completeWithError(Throwable error) {
            emitter.completeWithError(error);
        }
    }

    private record Frame(Kind kind, String text, Throwable error) {
        enum Kind {COMMENT, DATA, COMPLETE, ABORT, STOP}

        static Frame comment(String text) {
            return new Frame(Kind.COMMENT, text, null);
        }

        static Frame data(String raw) {
            return new Frame(Kind.DATA, raw, null);
        }

        static Frame abort(Throwable error) {
            return new Frame(Kind.ABORT, null, error);
        }

        static final Frame COMPLETE = new Frame(Kind.COMPLETE, null, null);
        static final Frame STOP = new Frame(Kind.STOP, null, null);
    }

    /**
     * 一条订阅。emitter 的写操作只由自己的 sender 线程执行；其他线程（publish/complete/
     * 容器回调）只碰队列和关闭标记，因此不会出现两个线程同时写同一个响应。
     */
    private final class Subscriber {
        private final String jobId;
        private final Sender sender;
        private final BlockingQueue<Frame> queue;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private Thread senderThread;

        private Subscriber(String jobId, SseEmitter emitter, Sender sender, int capacity) {
            this.jobId = jobId;
            this.sender = sender;
            this.queue = new ArrayBlockingQueue<>(capacity);
            emitter.onCompletion(this::shutdown);
            emitter.onTimeout(this::shutdown);
            emitter.onError(error -> this.shutdown());
        }

        private void start() {
            senderThread = new Thread(this::loop, "sse-sender-" + jobId);
            senderThread.setDaemon(true);
            senderThread.start();
        }

        /** 非阻塞入队；队列满返回 false，由 publish 决定断开这个慢订阅者。 */
        private boolean offer(Frame frame) {
            return !closed.get() && queue.offer(frame);
        }

        private void loop() {
            try {
                while (true) {
                    Frame frame = queue.take();
                    switch (frame.kind()) {
                        case COMMENT -> sender.sendComment(frame.text());
                        case DATA -> sender.sendData(frame.text());
                        case COMPLETE -> {
                            sender.complete();
                            return;
                        }
                        case ABORT -> {
                            sender.completeWithError(frame.error());
                            return;
                        }
                        case STOP -> {
                            return;
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalStateException e) {
                // 页面关了或连接断了：这是常态，不是错误；标记关闭后由 finally 注销
                try {
                    sender.completeWithError(e);
                } catch (RuntimeException ignored) {
                    // 连接已经坏透时关闭动作本身也可能抛，忽略即可
                }
            } finally {
                closed.set(true);
                remove(jobId, this);
            }
        }

        /** 容器侧完成/超时/出错回调：唤醒发送线程退出，不再碰 emitter。 */
        private void shutdown() {
            if (closed.compareAndSet(false, true)) {
                queue.clear();
                queue.offer(Frame.STOP);
                Thread thread = senderThread;
                if (thread != null && thread != Thread.currentThread()) {
                    thread.interrupt();
                }
            }
        }

        /** 终态事件已入队之后调用：发送线程把队列排空再 complete；队列满则直接断开等重连回放。 */
        private void completeAfterDrain() {
            if (closed.get()) {
                return;
            }
            if (!queue.offer(Frame.COMPLETE)) {
                abort(new IOException("SSE 订阅者消费过慢，终态事件排不进队列"));
            }
        }

        /** 慢订阅者：清空积压、让发送线程在从 send 返回后立刻关闭连接并退出。 */
        private void abort(Throwable error) {
            if (closed.compareAndSet(false, true)) {
                queue.clear();
                queue.offer(Frame.abort(error));
                Thread thread = senderThread;
                if (thread != null && thread != Thread.currentThread()) {
                    thread.interrupt();
                }
            }
        }
    }
}
