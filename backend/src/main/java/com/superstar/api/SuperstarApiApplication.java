package com.superstar.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 进程启动入口。由 `java -jar` 或 mvn spring-boot:run 调起，本类只负责把 Spring 拉起来。
 * 不承载业务逻辑，也不放任何配置——端口、数据目录等全部写在 application.yml 里。
 *
 * 两个注解各自的作用：
 * - `@ConfigurationPropertiesScan`：让 Spring 去扫 `@ConfigurationProperties` 类，省掉逐个注册。
 * - `@EnableScheduling`：任务队列的收尾清理按固定间隔跑，不需要引第三方调度框架。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class SuperstarApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(SuperstarApiApplication.class, args);
    }
}
