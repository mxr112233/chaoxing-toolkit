package com.superstar.api.job.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.superstar.api.account.Account;
import com.superstar.api.account.mapper.AccountMapper;
import com.superstar.api.common.ApiException;
import com.superstar.api.config.AppProperties;
import com.superstar.api.job.ConcurrencyRules;
import com.superstar.api.job.Job;
import com.superstar.api.job.JobQueue;
import com.superstar.api.job.JobStatus;
import com.superstar.api.job.dto.CreateJobRequest;
import com.superstar.api.job.dto.JobView;
import com.superstar.api.job.mapper.JobMapper;
import com.superstar.api.setting.service.SettingsService;

/**
 * 建任务、查任务、取消任务。这里放"规则"，真正跑进程的活在 {@link JobQueue}。
 *
 * 建任务分两步走（**先全部校验，再逐个落库**）：一个请求可能带好几个账号，
 * 如果边校验边落库，"第二个账号在忙"会让第一个账号的任务已经提交出去、用户却看到报错。
 */
@Service
public class JobService {

    private static final Logger log = LoggerFactory.getLogger(JobService.class);
    private static final int LIST_LIMIT_DEFAULT = 100;
    private static final int LIST_LIMIT_MAX = 500;

    // 任务表读写（建、查、改状态、读事件）。
    private final JobMapper jobMapper;
    // 账号表。建任务前要确认账号存在、启用、且没有任务在跑。
    private final AccountMapper accountMapper;
    // 任务队列。落库之后把任务交给它，由它去真正起 Python 进程。
    private final JobQueue queue;
    // 设置项。前端没传的参数（章节并发/倍速等）从这里取默认值。
    private final SettingsService settings;
    // 启动配置。每个任务的工作目录是从数据目录算出来的。
    private final AppProperties properties;
    // JSON 工具。把章节并发/倍速/没开放时怎么办存成一行 JSON。
    private final ObjectMapper mapper;

    public JobService(JobMapper jobMapper, AccountMapper accountMapper, JobQueue queue,
                      SettingsService settings, AppProperties properties, ObjectMapper mapper) {
        this.jobMapper = jobMapper;
        this.accountMapper = accountMapper;
        this.queue = queue;
        this.settings = settings;
        this.properties = properties;
        this.mapper = mapper;
    }

    /**
     * 建任务：一个账号一条任务。返回新建的这批任务，顺序与请求里的账号顺序一致。
     * 失败情况：账号不存在 / 已停用 / 该账号有任务没结束 / 并发与倍速组合非法。
     *
     * **整个批量是一个事务**：一次请求可能带多个账号，只要有一个出问题就整批不落库，
     * 不会留下"前两个建好了、第三个报错"这种用户看不懂的半截状态。
     *
     * 真正的"同账号只能跑一个"由数据库的部分唯一索引 ux_job_active_account 保证，
     * 下面那个 hasActiveJob 检查只是为了给出一句更好懂的话（409 ACCOUNT_BUSY）。
     */
    @Transactional
    public List<JobView> create(CreateJobRequest request) {
        String taskType = request.taskType() == null ? "COURSE" : request.taskType().trim().toUpperCase();
        if (!taskType.equals("COURSE") && !taskType.equals("HOMEWORK")) {
            throw ApiException.badRequest("INVALID_TASK_TYPE", "任务类型仅支持 COURSE 或 HOMEWORK");
        }
        List<String> courses = normaliseCourses(request.courseList());
        List<String> homeworkLinks = taskType.equals("HOMEWORK")
                ? normaliseHomeworkLinks(request.homeworkLinks()) : List.of();
        String homeworkSeed = taskType.equals("HOMEWORK")
                ? normaliseOptionalLink(request.homeworkSeed(), "种子作业链接") : "";
        if (taskType.equals("COURSE") && courses.isEmpty()) {
            throw ApiException.badRequest("NO_COURSE", "至少要选一门课");
        }
        if (taskType.equals("HOMEWORK") && courses.isEmpty() && homeworkLinks.isEmpty()) {
            throw ApiException.badRequest("NO_HOMEWORK_SCOPE",
                    "作业任务要自动查找课程时至少选一门课，或者填写至少一条作业链接");
        }
        int chapterJobs = Optional.ofNullable(request.chapterJobs())
                .orElseGet(() -> settings.number("defaultChapterJobs", 4));
        double speed = Optional.ofNullable(request.speed())
                .orElseGet(() -> parseSpeed(settings.text("defaultSpeed")));
        String notopenAction = Optional.ofNullable(request.notopenAction())
                .filter(text -> !text.isBlank())
                .orElseGet(() -> settings.text("defaultNotopenAction"));

        ConcurrencyRules.validate(chapterJobs, speed);

        List<Long> accountIds = new ArrayList<>(new LinkedHashSet<>(request.accountIds()));
        List<Account> targets = accountIds.stream().map(this::requireUsableAccount).toList();

        String optionsJson = writeOptions(chapterJobs, speed, notopenAction, taskType,
                homeworkLinks, homeworkSeed, Boolean.TRUE.equals(request.submitHomework()));
        Instant now = Instant.now();
        List<JobView> created = new ArrayList<>();
        for (Account account : targets) {
            String id = newJobId();
            Job job = new Job(id, account.id(), JobStatus.QUEUED, courses, optionsJson, 0, null, null,
                    properties.jobWorkDir(id), null, now, null, null);
            try {
                jobMapper.insert(job);
            } catch (DataIntegrityViolationException e) {
                // 兜底：并发请求绕过上面那次检查时，唯一索引会在这里拦下来。
                // 对用户来说这跟"该账号已有任务"是同一件事，所以给同一个码。
                throw ApiException.conflict("ACCOUNT_BUSY",
                        "「" + account.name() + "」刚刚被另一个请求抢先建了任务（同一账号只能同时跑一个），"
                                + "这次没有创建任何任务");
            }
            log.info("任务 {} 已建（账号 {}，{} 门课，章节并发 {}，倍速 {}）",
                    id, account.name(), courses.size(), chapterJobs, speed);
            created.add(JobView.of(job).withAccountName(account.name()));
        }
        submitAfterCommit(new ArrayList<>(created));
        return created;
    }

    /**
     * 把"起进程"推迟到事务提交之后。
     *
     * 为什么不能直接在这里 submit：任务线程第一件事就是回库读这一行、把它标成 RUNNING。
     * 事务还没提交时它读到的是"不存在"——单连接池下它会一直等连接（等于等到提交），
     * 看着能用，但这是靠连接池数量兜住的巧合。写在 afterCommit 里才是明文意图。
     */
    private void submitAfterCommit(List<JobView> created) {
        List<String> ids = created.stream().map(JobView::id).toList();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                ids.forEach(queue::submit);
            }
        });
    }

    /** 列表：带账号名，按创建时间倒序。status 为空表示全部。 */
    public List<JobView> list(JobStatus status, int limit) {
        int safeLimit = limit <= 0 ? LIST_LIMIT_DEFAULT : Math.min(limit, LIST_LIMIT_MAX);
        return jobMapper.findWithAccount(status, safeLimit).stream().map(JobView::of).toList();
    }

    public JobView get(String id) {
        Job job = requireJob(id);
        String accountName = accountMapper.findById(job.accountId()).map(Account::name).orElse(null);
        return JobView.of(job).withAccountName(accountName);
    }

    /**
     * 取消。正在跑的杀进程，还在排队的直接从队列里划掉。
     * 取消的落点是 CANCELLED（一个终态），不回"排队"——前端详情页也按这个约定写的。
     */
    public JobView cancel(String id) {
        Job job = requireJob(id);
        if (job.status().isTerminal()) {
            throw ApiException.conflict("JOB_ALREADY_FINISHED", "这个任务已经结束了，没法取消");
        }
        jobMapper.markFinished(id, JobStatus.CANCELLED, Instant.now(), null, "用户取消");
        queue.cancel(id);
        log.info("任务 {} 已取消（取消时状态 {}）", id, job.status());
        return get(id);
    }

    /**
     * 关页面退出前调用：把所有未结束的任务取消掉。
     *
     * 用户关掉页面就是要关程序，不该留着后台任务继续跑（已确认的产品选择）。
     * 单个取消失败不影响其他，最后返回成功取消的数量。
     */
    public int cancelAllActive() {
        List<Job> active = jobMapper.find(null, LIST_LIMIT_MAX);
        int cancelled = 0;
        for (Job job : active) {
            if (job.status().isTerminal()) {
                continue;
            }
            try {
                cancel(job.id());
                cancelled++;
            } catch (RuntimeException e) {
                log.warn("退出前取消任务 {} 失败：{}", job.id(), e.getMessage());
            }
        }
        return cancelled;
    }

    /** 服务启动时调用：上次没跑完的任务永远等不到结果了，统一收成失败，别让它们挂在 RUNNING。 */
    public int failInterrupted() {
        int affected = jobMapper.failAllActive("服务重启，这个任务被中断了", Instant.now());
        if (affected > 0) {
            log.warn("启动时发现 {} 个没跑完的任务，已标记为失败", affected);
        }
        return affected;
    }

    private Account requireUsableAccount(long accountId) {
        Account account = accountMapper.findById(accountId).orElseThrow(
                () -> ApiException.notFound("ACCOUNT_NOT_FOUND", "找不到 id 为 " + accountId + " 的账号"));
        if (!account.enabled()) {
            throw ApiException.conflict("ACCOUNT_DISABLED", "「" + account.name() + "」已经停用了，先启用再跑");
        }
        if (jobMapper.hasActiveJob(accountId)) {
            throw ApiException.conflict("ACCOUNT_BUSY",
                    "「" + account.name() + "」还有任务没结束。同一个账号同时跑两个会被平台互踢，等它跑完再建");
        }
        return account;
    }

    private List<String> normaliseCourses(List<String> raw) {
        return raw == null ? List.of()
                : raw.stream().map(String::trim).filter(text -> !text.isEmpty()).distinct().toList();
    }

    private double parseSpeed(String raw) {
        try {
            return Double.parseDouble(raw.trim());
        } catch (RuntimeException e) {
            return 1.5;
        }
    }

    private String writeOptions(int chapterJobs, double speed, String notopenAction,
                                String taskType, List<String> homeworkLinks, String homeworkSeed,
                                boolean submitHomework) {
        ObjectNode options = mapper.createObjectNode();
        options.put("taskType", taskType);
        options.put("submitHomework", submitHomework);
        options.set("homeworkLinks", mapper.valueToTree(homeworkLinks));
        options.put("homeworkSeed", homeworkSeed);
        options.put("chapterJobs", chapterJobs);
        options.put("speed", speed);
        options.put("notopenAction", notopenAction);
        return options.toString();
    }

    private List<String> normaliseHomeworkLinks(List<String> raw) {
        List<String> links = raw == null ? List.of() : raw.stream().map(String::trim)
                .filter(value -> !value.isEmpty()).distinct().toList();
        if (links.stream().anyMatch(link -> !(link.startsWith("https://") || link.startsWith("http://")))) {
            throw ApiException.badRequest("INVALID_HOMEWORK_LINK", "作业链接必须以 http:// 或 https:// 开头");
        }
        return links;
    }

    private String normaliseOptionalLink(String raw, String label) {
        String link = raw == null ? "" : raw.trim();
        if (!link.isEmpty() && !(link.startsWith("https://") || link.startsWith("http://"))) {
            throw ApiException.badRequest("INVALID_HOMEWORK_LINK", label + "必须以 http:// 或 https:// 开头");
        }
        return link;
    }

    private String newJobId() {
        return "j_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private Job requireJob(String id) {
        return jobMapper.findById(id)
                .orElseThrow(() -> ApiException.notFound("JOB_NOT_FOUND", "找不到任务 " + id));
    }
}
