package com.superstar.api.session;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 当前还开着的页面（每个标签页一个 id）。
 *
 * 为什么不用 SSE 连接数：只有任务详情页才有 SSE，首页/账号页没有。
 * 关掉首页也得让后端知道“没人看我了”，所以单独记一份轻量心跳。
 */
@Component
public class SessionRegistry {

    private final Map<String, Instant> sessions = new ConcurrentHashMap<>();

    public void open(String sessionId) {
        sessions.put(sessionId, Instant.now());
    }

    public void ping(String sessionId) {
        sessions.put(sessionId, Instant.now());
    }

    public void close(String sessionId) {
        sessions.remove(sessionId);
    }

    public int activeCount() {
        return sessions.size();
    }

    /**
     * 清掉超过 ttl 秒没心跳的页面。
     * 浏览器崩溃、断网、直接断电时收不到 close 回调，只能靠这里兜底。
     * 返回清掉的个数。
     */
    public int expireOlderThan(int ttlSeconds) {
        Instant deadline = Instant.now().minus(Duration.ofSeconds(ttlSeconds));
        int removed = 0;
        for (Map.Entry<String, Instant> entry : sessions.entrySet()) {
            Instant seen = entry.getValue();
            if (seen != null && seen.isBefore(deadline)) {
                sessions.remove(entry.getKey());
                removed++;
            }
        }
        return removed;
    }
}
