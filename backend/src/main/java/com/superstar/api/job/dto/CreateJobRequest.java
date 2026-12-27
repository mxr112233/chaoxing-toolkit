package com.superstar.api.job.dto;

import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 建任务的请求体（`POST /api/jobs`）。**一个账号一条任务**：传 3 个账号就建 3 个任务，返回 3 个 id。
 *
 * 命名上有一处**故意的错位**，别被绕进去：
 * 上游 ini 里那个 `jobs` 指的是"同一账号内同时跑几个章节"，
 * 我们这边的"任务"是另一个概念。所以对外统一叫 `chapterJobs`，
 * 到写 ini 时才翻译回上游的 `jobs` 键。
 *
 * chapterJobs 的 1–8 范围**故意不在这里用 @Min/@Max**：那条规则（D19）只有一份实现，
 * 在 `ConcurrencyRules` 里，因为"并发 > 6 不许 2 倍速"必须和范围判断一起看才对。
 * 这里再标一遍会让同一个错误出现两种机器码，前端就得写两个分支。
 */
public record CreateJobRequest(
        // 要跑哪些账号（账号表主键）。空数组直接 400；重复传会被去重。
        // 任何一个账号"已有任务在跑"都会整体拒绝（409 ACCOUNT_BUSY），不会建一半。
        @NotEmpty(message = "至少要选一个账号") List<Long> accountIds,
        // 课程 id 列表。上游就是这么传的（字符串 id，不是数字），空就直接 400。
        // 目前只能手填：自动拉课程列表要先登录学习通（M1b）。
        List<String> courseList,
        // 同一账号内同时跑几个章节，1–8。null = 用设置页的 defaultChapterJobs（默认 4）。
        // 注意语义：这是**章节**并发，不是"同时跑几个任务"。
        Integer chapterJobs,
        // 播放倍速，范围 (0, 2]。null = 用设置页的 defaultSpeed（默认 1.5）。
        // 约束：chapterJobs > 6 时不允许 2（实测会被平台清零进度，D19）。
        Double speed,
        // 章节没开放时怎么办：retry = 重试（默认）/ continue = 跳过。
        // null = 用设置页的 defaultNotopenAction。
        String notopenAction,
        String taskType,
        List<String> homeworkLinks,
        // 自动作业模式的种子链接：链接里带 courseId/enc 时可直接缓存 enc，缺 enc 时用于首次取 enc。
        String homeworkSeed,
        Boolean submitHomework
) {
}
