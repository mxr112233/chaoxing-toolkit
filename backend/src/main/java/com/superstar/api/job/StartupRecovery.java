package com.superstar.api.job;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import com.superstar.api.config.AppProperties;
import com.superstar.api.job.mapper.JobMapper;
import com.superstar.api.job.service.JobService;

/**
 * 启动时的两件收尾活，必须在接到第一个 HTTP 请求之前做完：
 *
 * 1. **把上次没跑完的任务标成失败**。后端被杀掉时 python 子进程也跟着没了，
 *    那些任务永远等不到 job.finished，界面上就会一直显示"运行中"。
 * 2. **清掉超期的历史事件**。日志是"看现场"用的，不是档案；留着自己设的天数就够。
 *
 * 这两件事都是幂等的，多跑几次没有副作用。
 */
@Component
public class StartupRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupRecovery.class);

    // 调它把上次没跑完的任务统一标成失败（否则界面永远显示「运行中」）。
    private final JobService jobService;
    // 任务表。这里用它清掉超期的历史事件。
    private final JobMapper jobMapper;
    // 启动配置。日志保留天数从它来。
    private final AppProperties properties;

    public StartupRecovery(JobService jobService, JobMapper jobMapper, AppProperties properties) {
        this.jobService = jobService;
        this.jobMapper = jobMapper;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        jobService.failInterrupted();
        Instant threshold = Instant.now().minus(properties.logRetentionDays(), ChronoUnit.DAYS);
        int purged = jobMapper.purgeEventsBefore(threshold);
        log.info("启动收尾完成：清理 {} 天前的事件 {} 条；数据目录 {}", properties.logRetentionDays(), purged,
                properties.dataDirPath());
    }
}
