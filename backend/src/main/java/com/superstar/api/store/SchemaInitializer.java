package com.superstar.api.store;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 建表。启动时跑一遍，全部 IF NOT EXISTS，所以重复启动没有副作用。
 *
 * 为什么不用 Flyway/Liquibase 这类迁移工具：本项目只有四张表、且**不做线上升级**，
 * 用户的数据目录是本机的一份文件，出了问题直接删掉重来即可。引迁移框架只会多一层要学的东西。
 * 将来真需要改表结构时，再加也不迟（那时才有"已有用户数据不能丢"的问题）。
 *
 * 时间字段统一存 ISO-8601 的 UTC 字符串：可直接用字符串比较大小，
 * 也能在任何客户端一眼看懂，不需要时区表。
 */
@Component
public class SchemaInitializer {

    private static final Logger log = LoggerFactory.getLogger(SchemaInitializer.class);

    private static final List<String> STATEMENTS = List.of(
            // 账号。password 是**明文**（D35）：本机自用 + 密钥本来就躺在同一目录，
            // 加密只防"只拷走 .db"这一种情况，却带来"密钥丢了密码全废"的风险。
            """
            CREATE TABLE IF NOT EXISTS account (
                id             INTEGER PRIMARY KEY AUTOINCREMENT,
                name           TEXT    NOT NULL,
                username       TEXT    NOT NULL,
                password       TEXT    NOT NULL,
                enabled        INTEGER NOT NULL DEFAULT 1,
                created_at     TEXT    NOT NULL,
                last_used_at   TEXT
            )
            """,
            "CREATE UNIQUE INDEX IF NOT EXISTS ux_account_username ON account(username)",
            // 任务。id 用带前缀的短串，方便日志里一眼认出来是任务 id 而不是账号 id
            """
            CREATE TABLE IF NOT EXISTS job (
                id            TEXT    PRIMARY KEY,
                account_id    INTEGER NOT NULL,
                status        TEXT    NOT NULL,
                course_list   TEXT    NOT NULL,
                options_json  TEXT    NOT NULL,
                progress      INTEGER NOT NULL DEFAULT 0,
                current_task  TEXT,
                error         TEXT,
                work_dir      TEXT    NOT NULL,
                exit_code     INTEGER,
                created_at    TEXT    NOT NULL,
                started_at    TEXT,
                finished_at   TEXT
            )
            """,
            "CREATE INDEX IF NOT EXISTS ix_job_status ON job(status)",
            "CREATE INDEX IF NOT EXISTS ix_job_account ON job(account_id, status)",
            // 上线这条索引之前，先收拾历史遗留：同账号可能存在多条未结束任务
            // （旧版本"先查后插"的竞态窗口留下的，或上次进程被强杀留下的）。
            // 全标成 FAILED 是安全的：新进程刚启动，这些任务对应的 python 进程已经不存在了。
            """
            UPDATE job SET status = 'FAILED', error = '启动清理：同一账号存在多条未结束任务，已统一标记失败'
            WHERE status IN ('QUEUED', 'RUNNING')
              AND account_id IN (SELECT account_id FROM job WHERE status IN ('QUEUED', 'RUNNING')
                                 GROUP BY account_id HAVING COUNT(*) > 1)
            """,
            // **同一账号最多一条未结束任务**，这条从"应用层尽量检查"变成"数据库保证"。
            // 部分索引（带 WHERE）只有状态是 QUEUED/RUNNING 的行才参与唯一性，任务一结束就自动释放名额。
            "CREATE UNIQUE INDEX IF NOT EXISTS ux_job_active_account ON job(account_id) "
                    + "WHERE status IN ('QUEUED', 'RUNNING')",
            // 事件流水。raw 存 worker 吐的那一行原文，回放时原样发出去，不做二次拼装
            """
            CREATE TABLE IF NOT EXISTS job_event (
                job_id  TEXT    NOT NULL,
                seq     INTEGER NOT NULL,
                type    TEXT    NOT NULL,
                at      TEXT    NOT NULL,
                raw     TEXT    NOT NULL,
                PRIMARY KEY (job_id, seq)
            )
            """,
            "CREATE TABLE IF NOT EXISTS setting (key TEXT PRIMARY KEY, value TEXT NOT NULL)"
    );

    // 数据库连接工具。启动时用它建表、开 WAL。
    private final JdbcTemplate jdbc;

    public SchemaInitializer(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    void initialize() {
        // WAL：写的时候还能读，前端刷新历史事件不会被写操作卡住
        jdbc.execute("PRAGMA journal_mode=WAL");
        for (String statement : STATEMENTS) {
            jdbc.execute(statement);
        }
        log.info("数据库表结构就绪（4 张表）");
    }
}
