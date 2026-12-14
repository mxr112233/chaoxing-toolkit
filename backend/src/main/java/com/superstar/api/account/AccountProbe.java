package com.superstar.api.account;

import com.superstar.api.common.Result;
import com.superstar.api.account.service.AccountService;

/**
 * "这个账号的密码对不对"——接口只有这一件事。
 *
 * 账号页的登录检查通过上游登录流程完成。此接口隔离业务逻辑与上游客户端，
 * 结果仅描述本次检查，不会修改账号记录。
 */
public interface AccountProbe {

    /**
     * 校验一次登录。
     * 返回 {@link Result.Ok} 表示"确实验证过，结论是能登录"；
     * {@link Result.Failed} 的 code 分两种：`VERIFY_SKIPPED` 表示没验证，
     * 其余表示验证过且失败了。raw 仅放可安全展示的诊断信息。
     */
    Result<ProbeReport> check(String username, String password);

    /** 校验结果。verified 说明这次到底有没有真的去试登录。 */
    record ProbeReport(boolean verified, String message) {
    }
}
