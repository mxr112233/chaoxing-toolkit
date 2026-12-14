package com.superstar.api.session;

import com.superstar.api.config.AppProperties;
import com.superstar.api.job.service.JobService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * 页面全关了就退出后端。
 *
 * 只在安装版启动器带 --superstar.exit-on-idle=true 时生效；
 * 开发时直接 java -jar 不带这个参数，行为跟以前完全一样，不会因为没开浏览器就自己退出。
 *
 * 退出前把还在跑的任务取消掉：用户关页面就是要关程序，不该留着后台任务继续跑。
 * 走 SpringApplication.exit 而不是 Runtime.halt，是为了让 JobQueue 的 @PreDestroy 有机会
 * 杀掉 Python 子进程、SQLite 的 WAL 也能正常收尾。
 */
@Component
public class IdleShutdown {

    private static final Logger log = LoggerFactory.getLogger(IdleShutdown.class);

    private final AppProperties properties;
    private final SessionRegistry sessions;
    private final JobService jobs;
    private final ConfigurableApplicationContext context;
    private final Instant startedAt = Instant.now();

    private Instant emptySince;
    private boolean exiting;

    public IdleShutdown(AppProperties properties, SessionRegistry sessions, JobService jobs,
                        ConfigurableApplicationContext context) {
        this.properties = properties;
        this.sessions = sessions;
        this.jobs = jobs;
        this.context = context;
    }

    @Scheduled(fixedDelay = 2000)
    public void check() {
        if (!properties.exitOnIdle() || exiting) {
            return;
        }
        Instant now = Instant.now();
        if (now.isBefore(startedAt.plusSeconds(properties.startupGraceSeconds()))) {
            return;
        }
        // 隐藏页面用更长的兜底超时：后台标签页的定时器会被浏览器节流/冻结，
        // 按可见页面的 30 秒判死会把还开着的页面误当成已关闭。
        int expired = sessions.expireOlderThan(
                properties.sessionTtlSeconds(), properties.hiddenSessionTtlSeconds());
        if (expired > 0) {
            log.info("有 {} 个页面心跳超时，按已关闭处理", expired);
        }
        if (sessions.activeCount() > 0) {
            emptySince = null;
            return;
        }
        if (emptySince == null) {
            emptySince = now;
            return;
        }
        if (Duration.between(emptySince, now).getSeconds() < properties.idleGraceSeconds()) {
            return;
        }
        exiting = true;
        int cancelled = jobs.cancelAllActive();
        log.info("所有页面已关闭，取消 {} 个未结束任务，准备退出后端", cancelled);
        Thread shutdown = new Thread(() -> {
            SpringApplication.exit(context, () -> 0);
            System.exit(0);
        }, "idle-shutdown");
        shutdown.setDaemon(false);
        shutdown.start();
    }
}
