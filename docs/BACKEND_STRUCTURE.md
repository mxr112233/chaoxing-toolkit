# 后端结构与任务数据流

2026-12-13 按工作区源码核对。包根为 backend/src/main/java/com/superstar/api。

## 模块

| 包 | 职责与主要入口 |
|---|---|
| account | 账号 CRUD、凭证读取、真实登录检查与课程读取，AccountService、AccountMapper、AccountController、UpstreamLoginProbe、UpstreamAccountClient |
| job | JobService、JobMapper、JobQueue、JobSpecWriter、ConcurrencyRules、StartupRecovery，负责事务、队列、状态与恢复；支持课程任务和按链接作业任务 |
| worker | WorkerLauncher、WorkerProcess、EventTailer，负责进程生命周期与事件文件跟随 |
| sse | JobEventHub，负责订阅、历史回放和终态关流 |
| session | SessionRegistry、SessionController、IdleShutdown，页面心跳、可见/隐藏会话与空闲退出 |
| report | OverviewService 与总览接口 |
| setting | SettingsService 与设置接口 |
| system | 健康检查、元信息、本机目录选择接口 |
| store | SchemaInitializer、DataDirectoryNotice，初始化库和敏感目录提醒 |
| config | AppProperties、数据库与 MyBatis 配置、CORS、SPA 静态托管 |
| common | 统一异常、结果类型、MyBatis 字段类型转换 |

业务模块内部按 dto、mapper、service、web 分层。SQL 集中在 Mapper，依赖通过构造器注入。

## 任务生命周期

1. JobController 接收请求，JobService 校验账号和参数。
2. 在事务中创建任务，数据库唯一索引保证同账号最多一条活跃任务，事务提交后调度。
3. JobQueue 使用启动时建立的线程池执行任务，仅在状态仍为 QUEUED 时更新为 RUNNING。
4. JobSpecWriter 在独立任务目录写出含凭证的 spec，WorkerLauncher 启动 Python。课程任务调用 `main.py`，作业任务调用 `do_homework.py` 并从任务私有链接文件读取作业地址。
5. 进程登记后复查取消状态，处理启动期间发生取消的窗口。
6. EventTailer 消费 JSONL，后端保存业务事件、更新进度并通过 JobEventHub 推送。
7. 进程退出后确定终态，必要时补发终态事件并关闭 SSE。取消路径会终止进程树。

源码存在这些竞态处理不代表已覆盖全部并发场景，当前验证范围见 HANDOFF.md。

## 配置与边界

- 全局进程数默认 4，由 AppProperties 和 JobQueue 启动配置控制，设置保存不会热调整线程池。
- 同账号活跃任务唯一索引限制为 1，设置项不能突破此约束。
- SQLite 和 job-spec.json 含明文密码，接口响应对象不含密码。
- 题库和通知由 SettingsService → JobSpecWriter → ini_writer 传递，真实效果待验证。
- 作业任务通过 `taskType=HOMEWORK`、`homeworkLinks` 与 `submitHomework` 选择链接模式和预览/提交行为；`--all` 批量拉取模式未接入。
- Maven 将已有 frontend/dist 拷入 jar 的 static 目录，SpaWebConfig 提供文件与页面路由回退。
- application.yml 未设置监听地址，运行时应显式绑定 127.0.0.1。

## 测试入口

Java 测试源码目前为 ConcurrencyGateTest、ConcurrencyRulesTest、EventTailerTest 与 SessionRegistryTest。Python 回归位于 service/tests/run_checks.py，接口冒烟位于 scripts/api-smoke.mjs。历史测试结果及尚未完成的验收统一记录在 HANDOFF.md。
