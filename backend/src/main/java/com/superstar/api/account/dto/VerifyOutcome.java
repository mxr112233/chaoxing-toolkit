package com.superstar.api.account.dto;

/**
 * "测试登录"的返回体（`POST /api/accounts/{id}/login-check`）。
 *
 * **它不是错误响应体**：这个接口永远返回 HTTP 200，密码不对也算它回答了一个问题。
 * 这一点和全项目的 problem+json 错误体是两条不同的路（见 DECISIONS D22）。
 *
 * 正常检查会真实调用上游登录。`verified=false` 仅用于探测器明确跳过检查的情况。
 */
public record VerifyOutcome(
        // 本次检查是否通过。
        boolean ok,
        // 这次是否实际执行了上游登录。
        boolean verified,
        // 程序用的分支码：OK / VERIFY_SKIPPED / LOGIN_FAILED …
        String code,
        // 一句中文人话，可以直接显示给用户。
        String message,
        // 上游原文/额外线索，放在"查看原始日志"的折叠区里；没有额外线索时是空串。
        String raw
) {
}
