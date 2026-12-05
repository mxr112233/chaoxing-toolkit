package com.superstar.api.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 数据库怎么连。整个项目就一个 SQLite 文件，放在数据目录下。
 *
 * 两个刻意的决定：
 * 1. **连接池只留 1 条连接**。SQLite 同一时刻只有一个写入者，给多连接只会换来 "database is locked"。
 *    我们的并发压力在 Python 子进程那边，Java 侧读写量很小，一条连接完全够。
 * 2. **JDBC 地址里的路径用正斜杠**。Windows 的反斜杠在 URL 里是转义符，
 *    中文目录名再叠上转义问题就很难查，所以统一换成正斜杠。
 */
@Configuration
public class DatabaseConfig {

    @Bean
    public DataSource dataSource(AppProperties properties) throws IOException {
        Path dir = properties.dataDirPath();
        Files.createDirectories(dir);
        Path file = dir.resolve("superstar.db");

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + file.toString().replace('\\', '/'));
        config.setMaximumPoolSize(1);
        config.setPoolName("superstar-sqlite");
        config.setAutoCommit(true);
        return new HikariDataSource(config);
    }

    @Bean
    public JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }
}
