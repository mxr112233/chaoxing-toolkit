package com.superstar.api.job;

import java.time.Instant;
import java.util.Map;

/**
 * worker 写进 events.jsonl 的一行，转成对象。
 *
 * 同时保留三样东西，各有各的用处：
 * - raw：原始那一行 JSON。存库、走 SSE 都直接发它，不做二次拼装，前端看到的和后端看到的一模一样。
 * - fields：解析出来的键值，后端自己用（比如从 task.progress 里读 percent 更新任务进度）。
 * - seq：worker 自己递增的序号，用来去重和对齐。
 */
public record JobEvent(String jobId, long seq, Instant at, String type, String raw, Map<String, Object> fields) {

    /** 心跳只是"我还活着"，不是业务事件：它不落库、不推进度，只在内存里透传给前端。 */
    public boolean isHeartbeat() {
        return "heartbeat".equals(type);
    }
}
