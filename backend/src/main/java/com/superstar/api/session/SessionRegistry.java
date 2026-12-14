package com.superstar.api.session;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 当前还开着的页面（每个页面实例一个 id）。
 *
 * 为什么不用 SSE 连接数：只有任务详情页才有 SSE，首页/账号页没有。
 * 关掉首页也得让后端知道"没人看我了"，所以单独记一份轻量心跳。
 *
 * 会话分两种：可见页面按正常心跳超时（{@code session-ttl-seconds}）判死；
 * 隐藏页面（标签页切到后台、最小化）不按这个短超时判死——浏览器会把后台标签页的
 * 定时器节流到一分钟一次甚至冻结，10 秒心跳根本保证不了。隐藏页面只在长时间
 * 完全没心跳后用长超时兜底（{@code hidden-session-ttl-seconds}），页面切回前台时
 * 前端会立刻重新 open，把它恢复成可见会话。
 */
@Component
public class SessionRegistry {

    private final Clock clock;
    private final Map<String, Entry> sessions = new ConcurrentHashMap<>();

    /** 一条页面的存活记录。hidden 表示页面最后一次上报时是不是在后台。 */
    private record Entry(Instant lastSeen, boolean hidden) {
    }

    public SessionRegistry() {
        this(Clock.systemUTC());
    }

    SessionRegistry(Clock clock) {
        this.clock = clock;
    }

    /** 页面打开或从后台切回前台：登记为可见（或 hidden=true 时为隐藏）并刷新心跳。 */
    public void open(String sessionId, boolean hidden) {
        sessions.put(sessionId, new Entry(Instant.now(clock), hidden));
    }

    /**
     * 心跳。hidden 传 null 表示沿用上次的可见性（旧客户端不带这个字段时），
     * 传 true/false 则按页面当前状态更新。会话已被清理时重新登记。
     */
    public void ping(String sessionId, Boolean hidden) {
        Instant now = Instant.now(clock);
        sessions.compute(sessionId, (key, current) -> {
            boolean nextHidden = hidden != null ? hidden : current != null && current.hidden();
            return new Entry(now, nextHidden);
        });
    }

    /** 页面切到后台：标记隐藏并刷新心跳。 */
    public void hide(String sessionId) {
        sessions.compute(sessionId, (key, current) -> new Entry(Instant.now(clock), true));
    }

    /** 页面正常关闭（或刷新时的旧页面）：直接删掉。 */
    public void close(String sessionId) {
        sessions.remove(sessionId);
    }

    public int activeCount() {
        return sessions.size();
    }

    /**
     * 清掉超时没心跳的页面，返回清掉的个数。
     * 可见页面超过 ttlSeconds 没心跳就清理；隐藏页面要超过 hiddenTtlSeconds 才清理。
     * 浏览器崩溃、断网、直接断电时收不到 close 回调，只能靠这里兜底。
     */
    public int expireOlderThan(int ttlSeconds, int hiddenTtlSeconds) {
        Instant now = Instant.now(clock);
        Instant visibleDeadline = now.minus(Duration.ofSeconds(ttlSeconds));
        Instant hiddenDeadline = now.minus(Duration.ofSeconds(hiddenTtlSeconds));
        int removed = 0;
        for (Map.Entry<String, Entry> mapEntry : sessions.entrySet()) {
            Entry entry = mapEntry.getValue();
            Instant deadline = entry.hidden() ? hiddenDeadline : visibleDeadline;
            if (entry.lastSeen().isBefore(deadline) && sessions.remove(mapEntry.getKey(), entry)) {
                removed++;
            }
        }
        return removed;
    }
}
