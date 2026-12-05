package com.superstar.api.job;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * 一个任务在库里的一行。
 *
 * 字段取舍说明：
 * - courseList 单独存成列表而不是塞进 optionsJson：总览页要显示"几个课程"，掏 JSON 太绕。
 * - optionsJson 存原始 JSON 字符串：参数会随上游增加而变，硬编码成字段的话每加一个都要改表。
 * - workDir 落库而不是每次算：将来支持改数据目录时，老任务的文件还在老位置，得能找回去。
 */
public record Job(
        String id,
        long accountId,
        JobStatus status,
        List<String> courseList,
        String optionsJson,
        int progress,
        String currentTask,
        String error,
        Path workDir,
        Integer exitCode,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt
) {

    public Job {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("任务 id 不能为空");
        }
        courseList = courseList == null ? List.of() : List.copyOf(courseList);
    }

    /** 换个状态但保留其它字段，返回新对象（record 不可变，不原地改）。 */
    public Job withStatus(JobStatus next, Instant at, Integer code, String reason) {
        return new Job(id, accountId, next, courseList, optionsJson, progress, currentTask, reason,
                workDir, code, createdAt,
                next == JobStatus.RUNNING ? at : startedAt,
                next.isTerminal() ? at : finishedAt);
    }
}
