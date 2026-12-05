package com.superstar.api.config;

import java.io.IOException;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

/**
 * 把打包进 jar 的前端页面当成静态资源发出去，省掉 nginx。
 *
 * 规则只有两条：
 * 1. 请求的路径能在 `classpath:/static/` 里找到同名文件，就发这个文件；
 * 2. 找不到、且不属于 `/api/**`，就发 `index.html` 让前端自己路由。
 *
 * 第 2 条是必须的：前端用的是 history 路由，在 `/accounts` 页面按 F5，
 * 浏览器会真的来要 `/accounts` 这个「文件」，而它并不存在。
 * 不回落到 index.html 就是一片 404 白屏。
 *
 * `/api/**` 必须排除，否则接口写错路径时会静默返回一个 HTML 页面，
 * 前端拿去 JSON.parse 才报错，排查起来非常绕。
 */
@Configuration
public class SpaWebConfig implements WebMvcConfigurer {

    private static final String STATIC_LOCATION = "classpath:/static/";
    private static final String INDEX = "/static/index.html";

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/**")
                .addResourceLocations(STATIC_LOCATION)
                .resourceChain(true)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        Resource requested = location.createRelative(resourcePath);
                        if (requested.exists() && requested.isReadable()) {
                            return requested;
                        }
                        if (isApiPath(resourcePath)) {
                            return null;
                        }
                        Resource index = new ClassPathResource(INDEX);
                        return index.exists() ? index : null;
                    }
                });
    }

    /** 接口路径和它的子路径都不做页面回退 */
    private static boolean isApiPath(String resourcePath) {
        return resourcePath.equals("api") || resourcePath.startsWith("api/");
    }
}
