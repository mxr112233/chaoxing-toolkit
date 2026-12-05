package com.superstar.api.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.stream.Collectors;

/**
 * 把异常翻译成浏览器能直接显示的 **problem+json**（RFC 9457，见 DECISIONS D32）。
 *
 * 全后端只有这一个出口，形状固定为：
 * <pre>
 * { "title": "Conflict", "status": 409, "detail": "「主账号」还有任务没结束…",
 *   "code": "ACCOUNT_BUSY", "raw": null }
 * </pre>
 *
 * 三个字段分工必须记住（前端照这个用）：
 * - `title` / `status`：Spring 按状态码自动生成。**故意不自己编短标签**——
 *   RFC 9457 规定 `type` 缺席（= about:blank）时 `title` 就该是状态短语，正好是 Spring 的默认行为。
 * - `detail`：这一次具体怎么回事，可以直接显示给用户。
 * - `code`：机器码（扩展成员），**前端唯一的分支依据**；`raw` 放上游原文。
 *
 * 为什么不带 `type` 网址：那等于长期维护一个错误码文档站，漏更新就是死链。省掉它，
 * 代价是业务含义只能看 `code`——这一条写在 docs/API.md §0 里。
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /** 业务异常：状态码和文案都是抛的时候定的，这里原样透传。 */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemDetail> handleApi(ApiException ex) {
        // 4xx 是用户操作问题，不打 error 级日志，免得真出问题时被淹掉
        if (ex.status().is5xxServerError()) {
            log.error("接口出错 {}: {}", ex.code(), ex.getMessage(), ex);
        } else {
            log.info("请求被拒 {}: {}", ex.code(), ex.getMessage());
        }
        return problem(ex.status(), ex.code(), ex.getMessage(), ex.detail());
    }

    /** `@Valid` 校验没过：把哪几个字段不对拼成人话，前端不用自己拼。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleInvalid(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(this::describe)
                .collect(Collectors.joining("；"));
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", detail, null);
    }

    /** `IllegalArgumentException` 基本等于"参数离谱"（比如把并发传成 0），当成 400 处理。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleIllegalArgument(IllegalArgumentException ex) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", ex.getMessage(), null);
    }

    /**
     * 请求体不是合法 JSON（例如多打了一个逗号）。
     * 不单独接住会掉进兜底被报成 500——"你 JSON 写坏了"是用户的问题，不该说成服务器崩了。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadable(HttpMessageNotReadableException ex) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "请求体不是合法的 JSON", null);
    }

    /** 查询参数的写法不对（例如 `?limit=abc`）——同样是 400，不是 500。 */
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<ProblemDetail> handleBadParameter(Exception ex) {
        String name = ex instanceof MethodArgumentTypeMismatchException mismatch
                ? mismatch.getName()
                : ((MissingServletRequestParameterException) ex).getParameterName();
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "参数 " + name + " 的写法不对", null);
    }

    /**
     * 路径对、方法不对（例如拿 POST 打一个只认 PUT 的地址）。
     * 不接住它会掉进下面的兜底变成 500，让"你方法写错了"看起来像服务器崩了。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        String[] supported = ex.getSupportedMethods();
        String raw = supported == null || supported.length == 0 ? null : "支持：" + String.join(", ", supported);
        return problem(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED",
                "这个地址不接受 " + ex.getMethod() + " 请求", raw);
    }

    /**
     * 路径既不是接口、也不是静态文件。
     *
     * Spring 6.1 起这种情况抛的是 `NoResourceFoundException`。不单独接住的话它会掉进下面的兜底，
     * 于是"你路径写错了"被报成 500 服务器错误，排查时非常误导。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> handleNoResource(NoResourceFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "没有这个接口或文件", ex.getResourcePath());
    }

    /**
     * 兜底。**故意不把异常的 message 原样丢给前端**：那里可能带文件路径、SQL 片段，
     * 也可能被 JVM 打包成一句没人看得懂的话。完整堆栈只进后端日志。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        log.error("未预期的异常", ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "后端出了个意外错误，详细信息已写进后端日志", null);
    }

    /**
     * 唯一的出口：按 RFC 9457 造响应。
     *
     * `raw` 只在有东西的时候才加——空值也塞一个 `"raw": null` 徒增噪音，
     * 而且不同序列化配置下 null 是否出现并不稳定，前端按"取不到就是没有"处理。
     */
    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail, String raw) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("code", code);
        if (raw != null && !raw.isBlank()) {
            body.setProperty("raw", raw);
        }
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private String describe(FieldError error) {
        return (error.getField() == null ? "参数" : error.getField()) + " " + error.getDefaultMessage();
    }
}
