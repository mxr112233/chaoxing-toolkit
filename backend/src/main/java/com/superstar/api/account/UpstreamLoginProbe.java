package com.superstar.api.account;

import com.fasterxml.jackson.databind.JsonNode;
import com.superstar.api.common.Result;
import org.springframework.stereotype.Component;

@Component
public class UpstreamLoginProbe implements AccountProbe {
    private final UpstreamAccountClient client;

    public UpstreamLoginProbe(UpstreamAccountClient client) {
        this.client = client;
    }

    @Override
    public Result<ProbeReport> check(String username, String password) {
        JsonNode result = client.invoke(username, password, "login");
        if (result.path("ok").asBoolean()) {
            return new Result.Ok<>(new ProbeReport(true, result.path("message").asText("登录成功")));
        }
        return new Result.Failed<>(result.path("code").asText("LOGIN_FAILED"),
                result.path("message").asText("登录失败"), result.path("raw").asText(""));
    }
}
