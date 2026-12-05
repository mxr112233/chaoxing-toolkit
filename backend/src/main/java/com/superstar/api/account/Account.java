package com.superstar.api.account;

import java.time.Instant;

/**
 * 一个学习通账号在库里的一行。
 *
 * **password 是明文**（D35）。这是刻意的取舍：本项目只部署在用户自己机器上，
 * 原来的 AES-GCM 加密把密钥也放在同一个数据目录里，等于把钥匙和保险箱放在一起，
 * 只能防"只拷走 .db"这一种情况，却带来"密钥丢了密码全废"的真实风险。
 *
 * 明文不等于随便泄露，三条纪律不变：
 * 1. 绝不进日志（日志里账号打码，密码一个字都不打）
 * 2. 绝不进返回给浏览器的对象（前端拿到的永远是 AccountView，它没有密码字段）
 * 3. 绝不进 git（数据目录默认已经不在项目里了）
 * 数据目录里放了一个显眼的提醒文件，告诉用户"这里存着明文密码，别外发"。
 *
 * lastUsedAt 可能为空（刚加进来还没跑过任务），所以用可空引用的 Instant 而不是 0 时刻。
 */
public record Account(
        long id,
        String name,
        String username,
        String password,
        boolean enabled,
        Instant createdAt,
        Instant lastUsedAt
) {

    public Account {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("账号名不能为空");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("密码不能为空");
        }
    }
}
