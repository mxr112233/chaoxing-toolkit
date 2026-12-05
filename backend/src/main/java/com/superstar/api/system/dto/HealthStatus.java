package com.superstar.api.system.dto;

/**
 * 探活接口的返回体。由 HealthController 造，交给 Jackson 序列化成 JSON（JavaScript 对象记法，
 * 一种文本格式，浏览器和前端都能直接读）。
 * 它只是数据载体，不查任何外部依赖，也不含时间戳之类的可变部分。
 */
public record HealthStatus(String status) {

    /**
     * 造一个合法的返回体。status 传空串或 null 说明调用方写错了，当场抛错比让坏对象流出去更容易查。
     */
    public HealthStatus {
        if (status == null || status.isBlank()) {
            throw new IllegalArgumentException("status 不能为空");
        }
    }

    /**
     * 没入参，吐出一个表示"我还活着"的返回体。
     */
    public static HealthStatus ok() {
        return new HealthStatus("ok");
    }
}
