package com.superstar.api.account.dto;

import jakarta.validation.constraints.Size;

/**
 * 修改账号的请求体（`PUT /api/accounts/{id}`）。**四个字段都可空，语义各不相同**——
 * 这是这个类最容易看错的地方，所以逐个写在字段上。
 *
 * 一句话记法："不传 = 不动"。
 */
public record UpdateAccountRequest(
        // 新名字。null 或空白 = 名字不动。
        @Size(max = 32, message = "最长 32 个字") String name,
        // 新登录名。null 或空白 = 不动；**改了**会去查重，撞车返回 409 ACCOUNT_DUPLICATE。
        @Size(max = 64, message = "最长 64 个字符") String username,
        // 新密码。null 或空串 = **密码不动**（编辑界面不回显密码，空着提交是常态，不能当成清空密码）；
        // 非空 = 整条替换并重新加密。
        @Size(max = 128, message = "最长 128 个字符") String password,
        // 启停。null = 不动；false = 停用（不能再建新任务，跑着的任务不受影响）。
        Boolean enabled
) {
}
