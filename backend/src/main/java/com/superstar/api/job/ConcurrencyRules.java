package com.superstar.api.job;

import com.superstar.api.common.ApiException;

/**
 * 并发与倍速的硬规则（D19），服务端这一份才是防线——前端那份只是体验。
 *
 * 规则从哪来：用户实测 8 并发 + 2 倍速连跑，第二天平台把进度清零。
 * 平台对"单位时间推进了多少内容"有速度判定，超过就按异常处理并回滚。
 * 代价是用户一整天白跑且不可恢复，所以宁可拦错也不放过。
 *
 * 这个类全是纯函数，不碰数据库不起进程，方便直接写单元测试。
 */
public final class ConcurrencyRules {

    /** 同账号内的章节并发。超过 8 上游也扛不住。 */
    public static final int CHAPTER_JOBS_MIN = 1;
    public static final int CHAPTER_JOBS_MAX = 8;

    /** 并发超过这个值就不许用 2 倍速。 */
    public static final int FAST_SPEED_LOCK_AT_CHAPTER_JOBS = 6;

    /** 平台播放器支持的倍速档位。除这些以外的值上游会当成非法输入。 */
    public static final double SPEED_TWO = 2.0;
    public static final double SPEED_TWO_CAP = 1.5;

    private ConcurrencyRules() {
    }

    /**
     * 校验一组参数。不合规直接抛 400，带上机器码方便前端定位是哪个输入框。
     * 空值在这里已经被调用方补过默认值，所以只管范围。
     */
    public static void validate(int chapterJobs, double speed) {
        if (chapterJobs < CHAPTER_JOBS_MIN || chapterJobs > CHAPTER_JOBS_MAX) {
            throw ApiException.badRequest("CHAPTER_JOBS_OUT_OF_RANGE",
                    "章节并发只能是 " + CHAPTER_JOBS_MIN + "–" + CHAPTER_JOBS_MAX + "，你填的是 " + chapterJobs);
        }
        if (speed <= 0 || speed > SPEED_TWO) {
            throw ApiException.badRequest("SPEED_OUT_OF_RANGE", "倍速只能是 1 到 2 之间，你填的是 " + speed);
        }
        if (chapterJobs > FAST_SPEED_LOCK_AT_CHAPTER_JOBS && speed >= SPEED_TWO) {
            throw ApiException.badRequest("SPEED_LOCKED_BY_CONCURRENCY",
                    "并发超过 " + FAST_SPEED_LOCK_AT_CHAPTER_JOBS + " 时不允许 2 倍速（实测会被平台清零进度），"
                            + "最高只能 " + SPEED_TWO_CAP + " 倍");
        }
    }

    /** 前端把倍速往上调时用：这个并发下允许的最高倍速。界面据此禁用 2 倍速选项。 */
    public static double maxSpeedFor(int chapterJobs) {
        return chapterJobs > FAST_SPEED_LOCK_AT_CHAPTER_JOBS ? SPEED_TWO_CAP : SPEED_TWO;
    }
}
