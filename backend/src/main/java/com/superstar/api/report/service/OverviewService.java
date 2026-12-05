package com.superstar.api.report.service;

import org.springframework.stereotype.Service;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import com.superstar.api.account.mapper.AccountMapper;
import com.superstar.api.job.JobStatus;
import com.superstar.api.job.mapper.JobMapper;
import com.superstar.api.report.dto.OverviewView;

/**
 * 总览页要的那一份汇总。
 *
 * 为什么单独一个类：它同时要看任务和账号两张表，塞进任何一边的 Service 都会让那个类
 * 长出"为了另一个页面而存在"的方法。这里只做只读汇总，不写任何数据。
 */
@Service
public class OverviewService {

    private static final int RUNNING_LIMIT = 20;
    private static final int RECENT_LIMIT = 10;

    // 任务表：总览页的四个数字与两张清单都从它查。
    private final JobMapper jobMapper;
    // 账号表。这里只用它数一下账号总数。
    private final AccountMapper accountMapper;

    public OverviewService(JobMapper jobMapper, AccountMapper accountMapper) {
        this.jobMapper = jobMapper;
        this.accountMapper = accountMapper;
    }

    /**
     * 现在这一刻的整体情况。
     * "今日"按**本机时区的自然日**算——用户说的"今天"是他墙上的日历，不是 UTC。
     */
    public OverviewView snapshot() {
        Instant todayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant();

        List<OverviewView.RunningJob> running = jobMapper.findWithAccount(JobStatus.RUNNING, RUNNING_LIMIT).stream()
                .map(row -> new OverviewView.RunningJob(row.id(), nameOr(row.accountName()), row.progress(),
                        row.currentTask(), row.startedAt()))
                .toList();

        List<OverviewView.RecentJob> recent = jobMapper.findRecentFinished(RECENT_LIMIT).stream()
                .map(row -> new OverviewView.RecentJob(row.id(), nameOr(row.accountName()),
                        row.courseList().size(), row.status().name(), row.finishedAt()))
                .toList();

        return new OverviewView(
                jobMapper.countByStatus(JobStatus.RUNNING),
                jobMapper.countFinishedSince(JobStatus.SUCCESS, todayStart),
                jobMapper.countFinishedSince(JobStatus.FAILED, todayStart),
                accountMapper.count(),
                running,
                recent);
    }

    /** 账号被删掉后联表查出 null，界面要能显示成人话而不是空白。 */
    private String nameOr(String accountName) {
        return accountName == null ? "已删除的账号" : accountName;
    }
}
