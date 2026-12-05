package com.superstar.api.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 开发期跨域。前端 dev server 在 5173/4175，后端在 8080，不同端口就是不同源，
 * 浏览器默认会拦掉。
 *
 * **只放开本机来源**：这是个本机自用的工具，把 Access-Control-Allow-Origin 写成 * 等于
 * 允许任意网页在用户浏览器里调这个后端（它能加账号、跑任务）。
 * 生产部署时前端和后端由 nginx 收到同一个源，这段配置自然不起作用。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOriginPatterns("http://127.0.0.1:*", "http://localhost:*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(false)
                .maxAge(3600);
    }
}
