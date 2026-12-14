package com.superstar.api.job.dto;

import java.util.List;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.superstar.api.job.Job;
import com.superstar.api.job.mapper.JobMapper;

/**
 * 任务的对外形状。列表、详情、取消接口都返回它。
 *
 * 两个刻意的设计：
 * - `accountName` 来自联表查询。账号被删掉后这个值是 null，前端要显示成"已删除的账号"而不是空白。
 * - `status` 用字符串而不是枚举名：前端拿到 'RUNNING' 自己映射中文，后端将来加状态时，
 *   前端最差也只是显示原文，不会因为解析失败整页白掉。
 */
public record JobView(
        // 任务 id（j_ 开头）。详情页、取消接口、SSE 订阅都用它定位。
        String id,
        // 属于哪个账号（账号表主键）。账号被删后这个 id 查不到账号，但历史任务里仍留着它。
        long accountId,
        // 账号名，联表带出来便于直接显示。**可能为 null**（账号被删过）→ 前端显示"已删除的账号"。
        String accountName,
        // QUEUED / RUNNING / SUCCESS / FAILED / CANCELLED。前两个不是终态，后三个是。
        String status,
        // 这次要刷的课程 id（就是建任务时传进来的那份）。
        List<String> courseList,
        // **当前任务点**的百分比 0–100，从上游进度条正则里抠出来的。
        // 注意：这不是"整个任务完成了多少"，一门课有几十个任务点。
        int progress,
        // 当前正在处理的任务点名字，例如"章节3视频"。还没产出过进度时为 null。
        String currentTask,
        // 失败原因。成功时为 null；失败时通常包含 Python 那边的 stderr 末段，够看出为什么崩。
        String error,
        // 建任务的时间（ISO-8601 UTC 字符串，下同）。
        String createdAt,
        // 真正起 Python 进程的时间。还在排队时为 null。
        String startedAt,
        // 结束时间（成功/失败/取消都算）。没结束时为 null。
        String finishedAt,
        // Python 进程退出码。从未起来过则为 null；0 = 上游认为成功。
        Integer exitCode,
        // 建任务时选择的章节并发数。旧任务的参数缺失时使用默认值。
        int chapterJobs
) {

    private static final ObjectMapper OPTIONS_MAPPER = new ObjectMapper();

    public static JobView of(Job job) {
        return new JobView(job.id(), job.accountId(), null, job.status().name(), job.courseList(), job.progress(),
                job.currentTask(), job.error(), job.createdAt().toString(),
                job.startedAt() == null ? null : job.startedAt().toString(),
                job.finishedAt() == null ? null : job.finishedAt().toString(),
                job.exitCode(), chapterJobs(job.optionsJson()));
    }

    public static JobView of(JobMapper.JobWithAccount row) {
        return new JobView(row.id(), row.accountId(), row.accountName(), row.status().name(), row.courseList(),
                row.progress(), row.currentTask(), row.error(), row.createdAt(), row.startedAt(),
                row.finishedAt(), row.exitCode(), chapterJobs(row.optionsJson()));
    }

    private static int chapterJobs(String optionsJson) {
        try {
            JsonNode value = OPTIONS_MAPPER.readTree(optionsJson).path("chapterJobs");
            int count = value.asInt(4);
            return count >= 1 && count <= 8 ? count : 4;
        } catch (Exception ignored) {
            return 4;
        }
    }

    /** 补上账号名（列表里已经带了，单个任务查询时会补一次）。 */
    public JobView withAccountName(String name) {
        return new JobView(id, accountId, name, status, courseList, progress, currentTask, error,
                createdAt, startedAt, finishedAt, exitCode, chapterJobs);
    }
}
