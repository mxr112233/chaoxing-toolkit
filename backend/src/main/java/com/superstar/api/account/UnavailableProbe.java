package com.superstar.api.account;

import com.superstar.api.common.Result;
import org.springframework.stereotype.Component;

/**
 * 现在的占位实现：**它不会真的去登录**。
 *
 * 之所以保留这个类而不是让 login-check 直接 404：账号列表里的"测试登录"按钮
 * 需要一个能回话的端点（失败时能摊开原始日志）。
 * 这里如实回答"没验证，密码原样保存"，用户看到的是真相，不是一句假的"登录正常"。
 */
@Component
public class UnavailableProbe implements AccountProbe {

    @Override
    public Result<ProbeReport> check(String username, String password) {
        return new Result.Failed<>("VERIFY_SKIPPED",
                "还没有接通学习通的真实登录校验（M1b 待做），这次只检查了格式，密码按原样保存",
                "");
    }
}
