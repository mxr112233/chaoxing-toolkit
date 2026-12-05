package com.superstar.api.config;

import com.superstar.api.common.mybatis.CommaSeparatedListTypeHandler;
import com.superstar.api.common.mybatis.InstantTextTypeHandler;
import com.superstar.api.common.mybatis.PathTextTypeHandler;
import org.apache.ibatis.session.Configuration;
import org.mybatis.spring.boot.autoconfigure.ConfigurationCustomizer;
import org.springframework.context.annotation.Bean;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * MyBatis 的三个必须配置项。不配这三条，Mapper 能编译但跑起来会错，所以集中在这里并写明原因。
 *
 * 1. **下划线转驼峰**：数据库列叫 `last_used_at`，Java 字段叫 `lastUsedAt`。
 * 2. **record 构造器按参数名映射**：我们的返回对象都是 record（不可变、没有 setter），
 *    MyBatis 默认按 setter 填值填不进去，必须允许它"按构造器参数名对列名"。
 *    前提是编译时保留了参数名（`-parameters`，Spring Boot 的父 POM 默认开），已验证生效。
 * 3. **Instant 用文本处理器**：见 InstantTextTypeHandler 的说明。
 * 4. **List&lt;String&gt; 用逗号串处理器**：见 CommaSeparatedListTypeHandler 的说明。
 * 5. **Path 用文本处理器**：见 PathTextTypeHandler 的说明。
 */
@org.springframework.context.annotation.Configuration
public class MyBatisConfig {

    @Bean
    public ConfigurationCustomizer superstarMyBatisCustomizer() {
        return configuration -> {
            configuration.setMapUnderscoreToCamelCase(true);
            configuration.setArgNameBasedConstructorAutoMapping(true);
            registerInstant(configuration);
            registerCourseList(configuration);
            registerPath(configuration);
        };
    }

    /**
     * 任务表的 course_list 是逗号串，Job.courseList 是 List<String>：
     * 不注册这个处理器，自动映射时会因为类型对不上直接抛异常。
     */
    private void registerCourseList(Configuration configuration) {
        CommaSeparatedListTypeHandler handler = new CommaSeparatedListTypeHandler();
        configuration.getTypeHandlerRegistry().register(List.class, handler);
        configuration.getTypeHandlerRegistry().register(List.class, org.apache.ibatis.type.JdbcType.VARCHAR, handler);
    }

    /** Job.workDir 是 Path，work_dir 列是 TEXT：没有它读出来就是"String 塞不进 Path"。 */
    private void registerPath(Configuration configuration) {
        PathTextTypeHandler handler = new PathTextTypeHandler();
        configuration.getTypeHandlerRegistry().register(Path.class, handler);
        configuration.getTypeHandlerRegistry().register(Path.class, org.apache.ibatis.type.JdbcType.VARCHAR, handler);
    }

    /** 注册两种：带 jdbcType 的那份用于"值为 null 时也要知道怎么写"，不带的那份用于一般读写。 */
    private void registerInstant(Configuration configuration) {
        InstantTextTypeHandler handler = new InstantTextTypeHandler();
        configuration.getTypeHandlerRegistry().register(Instant.class, handler);
        configuration.getTypeHandlerRegistry().register(Instant.class, org.apache.ibatis.type.JdbcType.VARCHAR, handler);
    }
}
