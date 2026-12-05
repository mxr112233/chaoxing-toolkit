package com.superstar.api.system.web;

import com.superstar.api.system.dto.HealthStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 对外暴露探活接口 /api/health。调用方是运维探活脚本和前端启动前的自检。
 * 只管"进程能不能回话"这件事——不碰数据库、不碰缓存，也就不代表下游依赖的健康状况。
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    /**
     * 没有任何入参，吐出一个固定写死 ok 的返回体；除非进程已死，否则不会失败。
     * 之所以每次都新建对象而不缓存，是因为它只读常量，开销低到不值得引入共享状态。
     */
    @GetMapping("/health")
    public HealthStatus health() {
        return HealthStatus.ok();
    }
}
