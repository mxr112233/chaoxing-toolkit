package com.superstar.api.account.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 新增账号的请求体（`POST /api/accounts`）。
 *
 * 这里只做"非空 + 长度"这类格式检查；密码对不对格式检查管不了，
 * 得真去登录一次才知道——那是 `POST /api/accounts/{id}/login-check` 的事（D31）。
 */
public record CreateAccountRequest(
        // 显示用的名字，例如"主账号"。只影响界面，1–32 字，必填，可以重名。
        @NotBlank(message = "不能为空") @Size(max = 32, message = "最长 32 个字") String name,
        // 学习通登录名（手机号）。1–64 字符，必填。**同一个用户名不能加两次**（会返回 409）。
        @NotBlank(message = "不能为空") @Size(max = 64, message = "最长 64 个字符") String username,
        // 密码。会**明文存进本机数据库**（D35），但不会回显、不进日志。别在截图/录屏时露出来。
        @NotBlank(message = "不能为空") @Size(max = 128, message = "最长 128 个字符") String password
) {
}
