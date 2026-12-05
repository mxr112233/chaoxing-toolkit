package com.superstar.api.account.dto;

/**
 * "测试登录"的返回体（`POST /api/accounts/{id}/login-check`）。
 *
 * **它不是错误响应体**：这个接口永远返回 HTTP 200，密码不对也算它回答了一个问题。
 * 这一点和全项目的 problem+json 错误体是两条不同的路（见 DECISIONS D22）。
 *
 * 关键约定：`ok=true` 且 `verified=false` 是**合法组合**，意思是"没验证过，但允许你先存下来"。
 * 前端必须把这两种情况显示得不一样，否则用户会误以为密码已经被确认过。
 */
public record VerifyOutcome(
        // 能不能继续下一步（保存账号）。false = 试过了、没通过，别存。
        boolean ok,
        // 这次**到底有没有真的去试过**登录。false = 压根没试（现在就是这个状态，见 D25），
        // 所以"ok=true"这种情况下只代表"没发现问题"，不代表"密码对"。
        boolean verified,
        // 程序用的分支码：OK / VERIFY_SKIPPED / LOGIN_FAILED …
        String code,
        // 一句中文人话，可以直接显示给用户。
        String message,
        // 上游原文/额外线索，放在"查看原始日志"的折叠区里；没有额外线索时是空串。
        String raw
) {
}
