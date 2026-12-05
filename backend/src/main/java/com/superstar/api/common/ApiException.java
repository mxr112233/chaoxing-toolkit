package com.superstar.api.common;

import org.springframework.http.HttpStatus;

/**
 * 业务上"这个请求不能这么做"的统一载体。
 *
 * 为什么用异常而不是返回值：这里是 Web 应用的边界层，几乎每个方法都要能在深层报错，
 * 一路往上 return 会让每个中间方法都被迫写 if-else 转发。异常在这里只承担"提前结束并带上原因"，
 * 由 {@link ApiExceptionHandler} 统一翻成 HTTP 状态码和 JSON，所以它不是那种"拿异常当流程"的坏味道。
 *
 * code 是给程序看的（前端据此分支），message 是给人看的（直接展示），detail 放上游原文这类原始线索。
 */
public class ApiException extends RuntimeException {

    private final String code;
    private final HttpStatus status;
    private final String detail;

    public ApiException(HttpStatus status, String code, String message, String detail) {
        super(message);
        this.status = status;
        this.code = code;
        this.detail = detail;
    }

    public static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message, null);
    }

    public static ApiException notFound(String code, String message) {
        return new ApiException(HttpStatus.NOT_FOUND, code, message, null);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message, null);
    }

    public static ApiException internal(String code, String message, String detail) {
        return new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, code, message, detail);
    }

    public String code() {
        return code;
    }

    public HttpStatus status() {
        return status;
    }

    public String detail() {
        return detail;
    }
}
