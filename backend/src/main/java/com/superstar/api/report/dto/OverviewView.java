package com.superstar.api.report.dto;

import java.util.List;

/**
 * 总览页一个请求拿全（`GET /api/overview`）。原设计是前端发四次请求拼一份统计，
 * 既有竞态问题也多三次往返。
 *
 * 四个数字**全部由后端算**：前端自己数列表长度，一旦列表做了分页或截断就会对不上。
 */
public record OverviewView(
        // 现在真正在跑的任务数（只算 RUNNING，不含排队中）。
        int runningCount,
        // 今天成功收场的任务数。"今天"按**后端机器所在时区**的自然日算，不是 UTC 日。
        int successToday,
        // 今天失败的任务数（被取消的也算在这一栏里）。
        int failedToday,
        // 本地保存的账号总数。
        int accountCount,
        // 正在跑的清单（最多 20 条），给总览页的"正在执行"卡片用。一个都没跑时是空数组，不是 null。
        List<RunningJob> running,
        // 最近结束的清单（最多 10 条），按结束时间倒序。
        List<RecentJob> recent
) {

    /** 正在跑的任务卡片：要回答"哪个账号、在做什么、做到哪、什么时候开始的"。 */
    public record RunningJob(
            // 任务 id，点卡片跳详情页用。
            String id,
            // 账号名；null 表示这个账号已被删除。
            String accountName,
            // 当前任务点百分比 0–100（不是整个任务的完成度）。
            int progress,
            // 当前任务点名字，例如"章节3视频"；刚启动还没出进度时为 null。
            String currentTask,
            // 开始时间（ISO-8601 UTC），前端用它算"已经跑了多久"。
            String startedAt
    ) {
    }

    /** 最近完成的一条：只要结论——"哪个账号、跑了几门课、成功还是失败、什么时候结束"。 */
    public record RecentJob(
            // 任务 id，点进去看那次到底发生了什么。
            String id,
            // 账号名；null 表示账号已被删除。
            String accountName,
            // 这个任务当时带了几门课（不是完成了几门）。
            int courseCount,
            // SUCCESS / FAILED / CANCELLED。
            String status,
            // 结束时间（ISO-8601 UTC）。
            String finishedAt
    ) {
    }
}
