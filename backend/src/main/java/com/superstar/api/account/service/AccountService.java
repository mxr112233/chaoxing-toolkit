package com.superstar.api.account.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.List;
import com.superstar.api.account.Account;
import com.superstar.api.account.AccountCredentials;
import com.superstar.api.account.AccountProbe;
import com.superstar.api.account.UpstreamAccountClient;
import com.superstar.api.account.dto.CourseView;
import com.superstar.api.account.dto.AccountView;
import com.superstar.api.account.dto.VerifyOutcome;
import com.superstar.api.account.mapper.AccountMapper;
import com.superstar.api.common.ApiException;
import com.superstar.api.common.Result;
import com.superstar.api.job.mapper.JobMapper;

/**
 * 账号这块的全部业务规则。控制器只负责收参数，密码的存取都发生在这里。
 *
 * 三条不变量（无论从哪个接口进来都必须成立）：
 * 1. 同一个学习通账号名只能存一份，否则跑任务时会互相踢下线还不知道为什么。
 * 2. 密码是**明文存库**（D35），但只走两条路：进库、进 job-spec.json。
 *    绝不出现在接口返回值（AccountView 没有这个字段）、绝不进日志。
 * 3. 有任务在跑的账号不能删——删了那个 python 进程就成了没人管的孤儿。
 */
@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    // 账号表的读写。所有账号数据的出入口
    private final AccountMapper accountMapper;
    // 任务表。删账号前查有没有活着的任务、删账号时连带清任务。
    private final JobMapper jobMapper;
    // 登录校验通道。「测试登录」按钮通过隔离的 Python 适配器执行真实上游登录。
    private final AccountProbe probe;
    private final UpstreamAccountClient upstream;

    public AccountService(AccountMapper accountMapper, JobMapper jobMapper, AccountProbe probe, UpstreamAccountClient upstream) {
        this.accountMapper = accountMapper;
        this.jobMapper = jobMapper;
        this.probe = probe;
        this.upstream = upstream;
    }

    /** 列表。按添加时间倒序，且永远不含凭证。 */
    public List<AccountView> list() {
        return accountMapper.findAll().stream().map(AccountView::of).toList();
    }

    public AccountView get(long id) {
        return AccountView.of(require(id));
    }

    //新增账号
    public AccountView create(String name, String username, String password) {
        String cleanName = requireText(name, "账号名");
        String cleanUser = requireText(username, "学习通账号");
        requireText(password, "密码");
        //检查账号重复
        if (accountMapper.existsByUsername(cleanUser)) {
            throw ApiException.conflict("ACCOUNT_DUPLICATE", "这个学习通账号（" + cleanUser + "）已经加过了");
        }
        long id = accountMapper.insert(cleanName, cleanUser, password, Instant.now());
        // 日志手机号脱敏
        log.info("新增账号 id={} 账号={}", id, mask(cleanUser));
        return get(id);
    }

    //修改账号/密码，null为不修改
    public AccountView update(long id, String name, String username, String password, Boolean enabled) {
        Account current = require(id);
        String nextName = name == null || name.isBlank() ? current.name() : requireText(name, "账号名");
        String nextUser = username == null || username.isBlank()
                ? current.username()
                : requireText(username, "学习通账号");
        //检查账号重复 返回统一值
        if (!nextUser.equals(current.username()) && accountMapper.existsByUsername(nextUser)) {
            throw ApiException.conflict("ACCOUNT_DUPLICATE", "这个学习通账号（" + nextUser + "）已经加过了");
        }
        // null 表示"这次不改密码"，和"把密码改成空"必须能区分开
        String nextPassword = password == null || password.isEmpty() ? null : password;
        boolean nextEnabled = enabled == null ? current.enabled() : enabled;

        accountMapper.update(id, nextName, nextUser, nextPassword, nextEnabled);
        return get(id);
    }

    /**
     * 删除。连带删掉它名下的任务与事件——账号页的删除确认弹窗明确承诺过这一点。
     * 有任务在跑时拒绝：那种情况下该先取消任务，否则 Python 进程会继续跑但没人收结果。
     *
     * **三步（事件 → 任务 → 账号）放在一个事务里**（D36）。不然中途失败会留下
     * "账号还在、任务没了"这种半截状态，而且用户从界面上完全看不出来。
     */
    @Transactional
    public void delete(long id) {
        Account account = require(id);
        if (jobMapper.hasActiveJob(id)) {
            throw ApiException.conflict("ACCOUNT_BUSY", "「" + account.name() + "」还有任务没结束，先取消或等它跑完");
        }
        jobMapper.deleteByAccount(id);
        accountMapper.delete(id);
        log.info("删除账号 id={} 账号={}，其任务记录已一并清除", id, mask(account.username()));
    }

    /**
     * 拿到一份可用凭证。只有写 job-spec.json 的那一步会调它。
     * 库里已经是明文（D35），所以这里只是"把密码从一个不该随手传阅的对象里取出来"，
     * 并没有解密动作——但调用方仍然只该是 JobQueue。
     */
    public AccountCredentials credentialsOf(long id) {
        Account account = require(id);
        return new AccountCredentials(account.username(), account.password());
    }

    /** Reads courses with this account's stored credentials. */
    public List<CourseView> courses(long id) {
        AccountCredentials credentials = credentialsOf(id);
        var result = upstream.invoke(credentials.username(), credentials.password(), "courses");
        if (!result.path("ok").asBoolean()) {
            String code = result.path("code").asText("UPSTREAM_ERROR");
            if ("LOGIN_FAILED".equals(code)) {
                throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED, code,
                        result.path("message").asText("学习通登录失败"), result.path("raw").asText(null));
            }
            throw ApiException.internal(code, result.path("message").asText("课程读取失败"), result.path("raw").asText(null));
        }
        var courses = result.path("courses");
        if (!courses.isArray()) {
            throw ApiException.internal("UPSTREAM_INVALID_RESPONSE", "课程列表响应格式异常", null);
        }
        return java.util.stream.StreamSupport.stream(courses.spliterator(), false)
                .map(course -> new CourseView(text(course, "courseId"), text(course, "clazzId"),
                        text(course, "cpi"), text(course, "title"), text(course, "teacher")))
                .toList();
    }

    private static String text(com.fasterxml.jackson.databind.JsonNode node, String field) {
        var value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText();
    }

    /** 记一下"最近用过"，只在真正起任务时调。 */
    public void touchLastUsed(long id) {
        accountMapper.touchLastUsed(id, Instant.now());
    }

    /**
     * 试探一对账号密码能不能登录。**不写库，不改任何状态**。
     * 私有：新增账号不校验密码，登录检查只使用库里保存的凭证。
     */
    private VerifyOutcome verify(String username, String password) {
        requireText(username, "学习通账号");
        requireText(password, "密码");

        return switch (probe.check(username, password)) {
            case Result.Ok<AccountProbe.ProbeReport> ok ->
                    new VerifyOutcome(true, ok.value().verified(), "OK", ok.value().message(), "");
            case Result.Failed<AccountProbe.ProbeReport> failed ->
                    // 跳过才代表没有实际执行；登录失败表示确实试过且未通过。
                    new VerifyOutcome("VERIFY_SKIPPED".equals(failed.code()),
                            !"VERIFY_SKIPPED".equals(failed.code()),
                            failed.code(), failed.message(), failed.raw());
        };
    }

    /** 用库里存的凭证做一次校验（"测试登录"按钮）。密码不出这个类。 */
    public VerifyOutcome verifyStored(long id) {
        AccountCredentials credentials = credentialsOf(id);
        return verify(credentials.username(), credentials.password());
    }

    /** 只留前 3 后 4 位，中间打码。和前端账号页的显示规则保持一致。 */
    private static String mask(String username) {
        if (username == null || username.length() <= 7) {
            return "***";
        }
        return username.substring(0, 3) + "****" + username.substring(username.length() - 4);
    }

    private Account require(long id) {
        return accountMapper.findById(id)
                .orElseThrow(() -> ApiException.notFound("ACCOUNT_NOT_FOUND", "找不到 id 为 " + id + " 的账号"));
    }

    private String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw ApiException.badRequest("INVALID_ACCOUNT", label + "不能为空");
        }
        return value.trim();
    }
}
