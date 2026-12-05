package com.superstar.api.account.dto;

import com.superstar.api.account.Account;

/**
 * 账号的对外形状。**唯一一份能出网的账号数据**——注意它没有密码字段。
 * 数据库里存的是明文（D35），但接口这一层根本不带这个字段：前端永远看不到凭证，
 * 改密码只能整条重设。
 *
 * 时间字段用字符串（ISO-8601 UTC）而不是 Instant：前端拿它只是显示，
 * 字符串最不容易在序列化上出岔子。
 *
 * 下面每个字段的注释回答三件事：**谁填的、干什么用、什么时候为空**。
 */
public record AccountView(
        // 数据库主键。前端删账号、启停、点"测试登录"都靠它定位。
        long id,
        // 用户自己起的名字（"主账号"）。只用于界面显示，和登录名没有任何关系。
        String name,
        // 学习通登录名，通常就是手机号。**前端显示时要打码**（只留前 3 后 4 位）。
        String username,
        // 是否启用。停用后不能建新任务；已经在跑的任务不受影响。默认 true。
        boolean enabled,
        // 添加时间，ISO-8601 的 UTC 字符串（例：2026-12-04T14:07:59.032027100Z）。
        // 前端 new Date() 能直接解析；永远不会为空。
        String createdAt,
        // 最近一次起任务的时间，从没跑过则为 null
        String lastUsedAt
) {
        //把相关账号信息转发到前端的时候去掉密码
    public static AccountView of(Account account) {
        return new AccountView(
                account.id(),
                account.name(),
                account.username(),
                account.enabled(),
                account.createdAt().toString(),
                account.lastUsedAt() == null ? null : account.lastUsedAt().toString());
    }
}
