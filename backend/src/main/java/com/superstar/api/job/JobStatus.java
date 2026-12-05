package com.superstar.api.job;

/**
 * 任务的生命周期。**没做"已取消"这个独立状态**——取消就是一次提前收场的失败，
 * 少一支状态就少一处判断（前端详情页也按这个约定写好了）。
 *
 * QUEUED → RUNNING → SUCCESS / FAILED / CANCELLED
 * QUEUED 可以直接 → CANCELLED（还没轮到就被取消）。
 */
public enum JobStatus {
    QUEUED,
    RUNNING,
    SUCCESS,
    FAILED,
    CANCELLED;

    /** 终态：不会再有下一个状态了。落库、推事件、算统计都以它为准。 */
    public boolean isTerminal() {
        return this == SUCCESS || this == FAILED || this == CANCELLED;
    }

    /** 还占着账号：同一个账号不允许有两个"非终态"的任务。 */
    public boolean isActive() {
        return this == QUEUED || this == RUNNING;
    }
}
