package com.superstar.api.sse;

import com.superstar.api.job.JobEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 事件的中转站：worker 那边读出的事件，从这里推给所有正在看这个任务的浏览器页面。
 *
 * 为什么用 SSE 而不是 WebSocket：这里的数据是**单向**的（后端推、前端听），
 * SSE 就是浏览器原生支持的单向推流，nginx 不用额外配置、断线由浏览器自己重连，
 * 比 WebSocket 少一整套心跳和握手代码。
 *
 * 一个任务可以同时被多个页面打开（开两个标签页很常见），所以每个任务挂一串 emitter。
 */
@Component
public class JobEventHub {

    private static final Logger log = LoggerFactory.getLogger(JobEventHub.class);

    /**
     * 超时设 0 = 永不超时。任务可能跑几小时，中途被服务端掐断只会让人以为卡死了。
     * 断线由前端（EventSource 自动重连 + 页面重新订阅）负责，不靠服务端兜底。
     */
    private static final long NEVER_TIMEOUT = 0L;

    private final Map<String, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();

    /**
     * 订阅一个任务的事件流。调用方拿到 emitter 后就返回给 Spring，由它负责写响应。
     * 页面关闭、超时、出错都会触发清理回调，不在表里留下死 emitter。
     */
    public SseEmitter subscribe(String jobId) {
        SseEmitter emitter = new SseEmitter(NEVER_TIMEOUT);
        List<SseEmitter> list = subscribers.computeIfAbsent(jobId, key -> new CopyOnWriteArrayList<>());
        list.add(emitter);
        emitter.onCompletion(() -> remove(jobId, emitter));
        emitter.onTimeout(() -> remove(jobId, emitter));
        emitter.onError(error -> remove(jobId, emitter));
        return emitter;
    }

    /**
     * 推一条事件。**数据体是 text/plain 的一行 JSON**（worker 写的原文，不做二次加工），
     * 前端拿到后自己 JSON.parse。之所以不用 application/json：那种情况下
     * Spring 会把它当字符串再序列化一遍，客户端收到的是带转义的双层 JSON。
     */
    public void publish(JobEvent event) {
        publishRaw(event.jobId(), event.seq(), event.raw());
    }

    /** 推一段已经成型的 JSON 文本（回放历史事件时用，那会儿手上只有原文）。 */
    public void publishRaw(String jobId, long seq, String raw) {
        List<SseEmitter> list = subscribers.get(jobId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                // 不设置 SSE id：浏览器会把带 event id 的帧用于 Last-Event-ID，
                // 但当前客户端按 JSON seq 去重，且只消费默认 message 事件。
                emitter.send(SseEmitter.event().data(raw));
            } catch (IOException | IllegalStateException e) {
                // 浏览器关页面了，这是常态，不是错误
                remove(jobId, emitter);
            }
        }
    }

    /** 任务结束了：把这些连接正常关掉，前端的 onerror 就不会被误触发成"连接失败"。 */
    public void complete(String jobId) {
        List<SseEmitter> list = subscribers.remove(jobId);
        if (list == null) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.complete();
            } catch (RuntimeException e) {
                log.debug("关闭事件流时出小问题（忽略）：{}", e.getMessage());
            }
        }
    }

    /** 当前有几个页面在看这个任务。测试里用来断言订阅真的挂上了。 */
    public int subscriberCount(String jobId) {
        List<SseEmitter> list = subscribers.get(jobId);
        return list == null ? 0 : list.size();
    }

    private void remove(String jobId, SseEmitter emitter) {
        List<SseEmitter> list = subscribers.get(jobId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                subscribers.remove(jobId);
            }
        }
    }
}
