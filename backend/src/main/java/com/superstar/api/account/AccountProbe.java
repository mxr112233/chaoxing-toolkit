package com.superstar.api.account;

import com.superstar.api.common.Result;
import com.superstar.api.account.service.AccountService;

/**
 * "这个账号的密码对不对"——接口只有这一件事。
 *
 * 为什么做成接口：真正的校验必须拉起上游的登录流程（要联网、要花几秒、可能要过验证码），
 * 那属于 M1b 的活。现在先用一个明确说"没验证"的实现顶上，
 * **绝不假装成功**——假成功会让用户以为密码存对了，等真跑任务时才发现密码错。
 *
 * 将来接真上游时，新写一个实现类替换掉 {@link UnavailableProbe}，
 * 上层 AccountService 一行都不用改。
 */
public interface AccountProbe {

    /**
     * 校验一次登录。
     * 返回 {@link Result.Ok} 表示"确实验证过，结论是能登录"；
     * {@link Result.Failed} 的 code 分两种：`VERIFY_SKIPPED` 表示没验证，
     * 其余表示验证过且失败了（raw 里放上游原文）。
     */
    Result<ProbeReport> check(String username, String password);

    /** 校验结果。verified 说明这次到底有没有真的去试登录。 */
    record ProbeReport(boolean verified, String message) {
    }
}
