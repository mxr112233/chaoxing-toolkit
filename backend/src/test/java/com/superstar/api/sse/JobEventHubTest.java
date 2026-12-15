package com.superstar.api.sse;

import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事件中转站的核心约定：publish 永远不能被一个卡住的 SSE 客户端拖住。
 *
 * 线上反馈：页面在后台约 5 分钟后日志/进度全部停住。根因是旧实现直接在 EventTailer 线程上
 * 同步 SseEmitter.send——浏览器冻结页面后 TCP 背压把 send 永久卡住，整条事件管线
 * （落库、进度、其他页面、终态）跟着一起停。这里用假 sender 复现"send 卡死"。
 */
class JobEventHubTest {

    @Test
    void publishDoesNotBlockAndEvictsSlowSubscriber() throws Exception {
        FakeSender slow = new FakeSender(true);
        JobEventHub hub = hubWith(4, slow);
        String jobId = "job-slow";

        hub.subscribe(jobId, List::of);
        // 第一条数据进 send 后卡住（模拟 TCP 接收窗口收满的浏览器）
        hub.publishRaw(jobId, 1, "e0");
        assertTrue(slow.entered.await(2, TimeUnit.SECONDS), "发送线程应进入被阻塞的 sendData");

        // 队列容量 4：塞满后再来一条就必须被判定为慢订阅者，而 publish 调用本身始终立即返回
        long startedAt = System.nanoTime();
        for (int i = 1; i <= 5; i++) {
            hub.publishRaw(jobId, i + 1L, "e" + i);
        }
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

        assertTrue(elapsedMillis < 500, "publish 不应等待网络写完，实际耗时 " + elapsedMillis + "ms");
        assertEquals(0, hub.subscriberCount(jobId), "积压满的慢订阅者应被移出广播名单");

        slow.release.countDown();
        assertTrue(slow.done.await(2, TimeUnit.SECONDS), "释放后发送线程应退出");
        assertTrue(slow.closedByMain, "慢订阅者应收到断开信号");
    }

    @Test
    void healthySubscriberKeepsReceivingWhileAnotherStalls() throws Exception {
        FakeSender slow = new FakeSender(true);
        FakeSender fast = new FakeSender(false);
        JobEventHub hub = hubWith(16, slow, fast);
        String jobId = "job-mixed";

        hub.subscribe(jobId, List::of);       // 先订阅的页面卡住
        hub.subscribe(jobId, List::of);       // 后订阅的页面正常
        hub.publishRaw(jobId, 1, "e1");
        hub.publishRaw(jobId, 2, "e2");
        hub.publishRaw(jobId, 3, "e3");

        awaitFrameCount(fast, 4);
        assertEquals(List.of("comment:connected", "data:e1", "data:e2", "data:e3"), fast.frames);
        assertTrue(slow.entered.await(2, TimeUnit.SECONDS));
        assertEquals(2, hub.subscriberCount(jobId), "队列没满时慢订阅者先保留，等它自己恢复");

        slow.release.countDown();
        awaitFrameCount(slow, 4);
        assertEquals(List.of("comment:connected", "data:e1", "data:e2", "data:e3"), slow.frames);
    }

    @Test
    void replaysHistoryThenLiveEventsThenCompletesInOrder() throws Exception {
        FakeSender sender = new FakeSender(false);
        JobEventHub hub = hubWith(16, sender);
        String jobId = "job-order";

        hub.subscribe(jobId, () -> List.of("h1", "h2"));
        hub.publishRaw(jobId, 1, "live1");
        hub.publishRaw(jobId, 2, "live2");
        hub.complete(jobId);

        assertTrue(sender.done.await(2, TimeUnit.SECONDS), "终态后发送线程应排空队列并关流");
        assertEquals(List.of("comment:connected", "data:h1", "data:h2", "data:live1", "data:live2", "complete"),
                sender.frames);
        assertEquals(0, hub.subscriberCount(jobId));
    }

    @Test
    void completeWithFullQueueEvictsInsteadOfBlocking() throws Exception {
        FakeSender slow = new FakeSender(true);
        JobEventHub hub = hubWith(4, slow);
        String jobId = "job-full";

        hub.subscribe(jobId, List::of);
        hub.publishRaw(jobId, 1, "e0");
        assertTrue(slow.entered.await(2, TimeUnit.SECONDS));
        long startedAt = System.nanoTime();
        for (int i = 1; i <= 5; i++) {
            hub.publishRaw(jobId, i + 1L, "e" + i);
        }
        hub.complete(jobId);
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        assertTrue(elapsedMillis < 500, "complete 也不应被卡住的订阅者拖住，实际耗时 " + elapsedMillis + "ms");
        slow.release.countDown();
        assertTrue(slow.done.await(2, TimeUnit.SECONDS));
    }

    private static void awaitFrameCount(FakeSender sender, int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            synchronized (sender.frames) {
                if (sender.frames.size() >= count) {
                    return;
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("等待帧超时，实际只有 " + sender.frames);
    }

    private static JobEventHub hubWith(int capacity, FakeSender... senders) {
        Queue<FakeSender> queue = new ArrayDeque<>(List.of(senders));
        return new JobEventHub(capacity, (SseEmitter ignored) -> queue.remove());
    }

    /** 记录每一帧的假发送器；block=true 时 sendData 会卡在 release 闩上，直到测试放行。 */
    static final class FakeSender implements JobEventHub.Sender {
        final List<String> frames = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final boolean block;
        volatile boolean closedByMain;

        FakeSender(boolean block) {
            this.block = block;
        }

        @Override
        public void sendComment(String comment) {
            frames.add("comment:" + comment);
        }

        @Override
        public void sendData(String raw) throws IOException {
            if (block) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting for release");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }
            }
            frames.add("data:" + raw);
        }

        @Override
        public void complete() {
            frames.add("complete");
            done.countDown();
        }

        @Override
        public void completeWithError(Throwable error) {
            closedByMain = true;
            frames.add("error");
            done.countDown();
        }
    }
}
