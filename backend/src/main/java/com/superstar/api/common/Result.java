package com.superstar.api.common;

/**
 * "要末成功、要末失败"的显式返回值，抄的是 Rust 的 `Result`。
 *
 * 用在哪：**失败也是正常结果**的地方。比如"这次登录校验到底过没过"——
 * 没过不是程序出错，是它要回答的答案。用异常表达会让日志里堆满假警报。
 *
 * 不用在哪：本该抛 {@link ApiException} 的请求级错误（找不到账号、参数非法）。
 * 那类东西需要被统一翻成 HTTP 状态码，返回值做不到。
 */
public sealed interface Result<T> permits Result.Ok, Result.Failed {

    /** 成功了，带一个值。 */
    record Ok<T>(T value) implements Result<T> {
    }

    /**
     * 失败了。code 给程序分支用，message 给人看，raw 放上游原文（日志片段、原始报错）。
     * raw 允许为空字符串——有些失败根本没有原文可给。
     */
    record Failed<T>(String code, String message, String raw) implements Result<T> {
        public Failed {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("失败码不能为空");
            }
            raw = raw == null ? "" : raw;
        }
    }

    default boolean isOk() {
        return this instanceof Ok<T>;
    }
}
