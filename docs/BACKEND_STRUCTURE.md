# 后端代码结构

> 面向不熟 Java 的读者。先讲"现在有什么"，再讲"一次任务怎么走"。
> 最后更新：M2 验收后（`/api/health` 到 SSE 全链路已跑通）。

## 一、现在实际有的东西（M2，26 个源文件 + 3 个测试）

```
backend/
├─ pom.xml                                 依赖：web / actuator / validation / jdbc / sqlite-jdbc / **mybatis-spring-boot-starter**
└─ src/main/
   ├─ resources/application.yml
   └─ java/com/superstar/api/
      ├─ SuperstarApiApplication.java
      │
      ├─ config/       AppProperties / DatabaseConfig / SpaWebConfig / WebConfig
      │                MyBatisConfig ← 下划线转驼峰、record 构造器映射、三个类型处理器注册
      ├─ common/       ApiException / ApiExceptionHandler / Result
      │   └─ mybatis/  InstantTextTypeHandler / CommaSeparatedListTypeHandler / PathTextTypeHandler
      ├─ store/        SchemaInitializer（建表，DDL 不属于 mapper）
      │
      ├─ account/      Account / AccountCredentials / AccountProbe / UnavailableProbe
      │   ├─ mapper/   AccountMapper    ← account 表**全部** SQL（注解 + 文本块）
      │   ├─ dto/      AccountView / CreateAccountRequest / UpdateAccountRequest / VerifyOutcome
      │   ├─ service/  AccountService
      │   └─ web/      AccountController
      │
      ├─ job/          Job / JobStatus / JobEvent / ConcurrencyRules / JobQueue / JobSpecWriter / StartupRecovery
      │   ├─ mapper/   JobMapper        ← job + job_event 表**全部** SQL（含动态 <where>）
      │   ├─ dto/      JobView / CreateJobRequest
      │   ├─ service/  JobService
      │   └─ web/      JobController（含 SSE /events）
      │
      ├─ worker/       WorkerLauncher / WorkerProcess / EventTailer
      ├─ sse/          JobEventHub
      ├─ report/       service/OverviewService + dto/OverviewView + web/OverviewController
      ├─ setting/      service/SettingsService + web/SettingsController
      │                （唯一还直接用 JdbcTemplate 的地方：键值表只有 2 条 SQL，见 D34）
      ├─ system/       dto/（Meta/HealthStatus/DirectoryPick）+ web/（三个控制器）
      │
      └─ src/test/java/...                 ConcurrencyRulesTest / EventTailerTest
```

### 每层只干一件事

**分包规则（D33）**：一个模块的东西全在它自己的包里，分三层目录：

| 目录 | 放什么 | 例 |
|---|---|---|
| `<模块>/` | 领域对象 + 纯规则 + 技术组件 | `account/Account`、`job/JobQueue` |
| `<模块>/mapper/` | **数据访问：该模块的全部 SQL**（MyBatis 注解 + 文本块） | `account/mapper/AccountMapper` |
| `<模块>/service/` | `@Service` 那一层：跨表/跨类的业务编排 | `account/service/AccountService` |
| `<模块>/dto/` | 进出 HTTP 的形状 | `account/dto/AccountView` |
| `<模块>/web/` | 该模块的控制器 | `account/web/AccountController` |

**根包下没有 `web/` 了**：控制器跟着模块走，改账号接口只需打开 `account/` 一个包。
"能不能出网"也一眼可查：只有 `dto/` 下的类会出现在响应里。
唯一不在模块里的是 `common/ApiExceptionHandler`——它是全局错误翻译，任何模块都不"拥有"它。

| 层 | 只管 | 绝对不做 |
|---|---|---|
| `web/` | 收参数、校验格式、翻译成 JSON | 不写 SQL、不起进程、不做业务判断 |
| `account/` `job/` | 业务规则：能不能重名、能不能建任务、取消怎么收场 | 不解析 HTTP、不拼 SQL 字符串 |
| `Repository` | 数据怎么存怎么取 | 不知道 HTTP，也不知道进程 |
| `worker/` | 起 Python 进程、读它吐的事件 | 不关心前端长什么样 |
| `sse/` | 把事件转发给订阅者 | 不产生事件 |

好处很实在：以后 Python 侧从"子进程"换成"HTTP 调用"，只改 `worker/` 一个包。

## 二、一次「新建任务」的完整链路（已实测走通）

```
浏览器                Java 后端                                   Python
  │
  │ POST /api/jobs {accountIds:[1], courseList:[...], chapterJobs:4, speed:1.5}
  ├──────────────▶ JobController              校验请求体格式
  │                     │
  │                     ▼
  │                JobService                 业务规则
  │                     │  · 账号存在吗、停用了吗
  │                     │  · 该账号有任务在跑吗（409 ACCOUNT_BUSY）
  │                     │  · ConcurrencyRules：1–8、>6 禁 2 倍速
  │                     ▼
  │                JobRepository               落库，状态 QUEUED（工作目录 data/jobs/<id>）
  │                     │
  │                     ▼
  │                JobQueue.submit              排进线程池（全局同时 2 个）
  │                     │
  │            取到线程 ▼
  │                markStarted                  QUEUED → RUNNING
  │                AccountService.credentialsOf 解出明文（唯一的明文出口）
  │                JobSpecWriter               写 job-spec.json → 明文只到这一步
  │                EventTailer.start            先起跟随器，再起进程（顺序不能反）
  │                WorkerLauncher ────────────▶ python service/worker.py --spec ...
  │                                                  │ CWD = data/jobs/<id>
  │                     ┌────────────────────────────┘ 写 events.jsonl（逐条 fsync）
  │                     ▼
  │                EventTailer                读到一行 → JobEvent
  │                     │  · 落库 job_event（heartbeat 除外）
  │                     │  · task.progress → 更新 job.progress / current_task
  │                     ▼
  │ ◀── SSE ───── JobEventHub                推给所有在看这个任务的页面
  │
  │            进程退出 → 读事件尾巴 → 退出码 0 ? SUCCESS : FAILED（带 stderr 末段）
  │                     ▼
  │            被取消过？→ CANCELLED + 补发终态事件 → 关掉所有 SSE
```

## 三、几条不会变的约束

1. **同一账号默认串行**，可配并发，但这不是平台硬规则。
   | 层次 | 谁决定 | 现状 |
   |---|---|---|
   | **进程内并发**（上游自带） | 上游 | 同账号跨章节：`config["jobs"]`，默认 4；同章节跨任务点：固定 5 |
   | **进程级并发**（本项目） | 我们 | 同一账号同时几个 `main.py` 进程，默认 1，第二个直接 409。**这条由数据库部分唯一索引 `ux_job_active_account` 保证**（D36），应用层那次检查只负责给出好懂的报错 |
   多起来一个进程就多登录一次，可能互踢会话——**这点还没用真账号验证过**。
2. **凭证是明文存库（D35）。** 它只走两条路：进库、进 `job-spec.json`。三条纪律配套：
   - 不进接口返回体：`AccountView` 根本没有这个字段（`Account` 才有）
   - 不进日志：账号打码成 `138****8000`，密码一个字都不打
   - 不进项目目录：数据目录默认 `%LOCALAPPDATA%\SuperStar`（其它系统 `$XDG_DATA_HOME/superstar`），
     里面还有一份启动时自动写回的 `!请先读我-这里存着账号密码.txt`

   **为什么放弃加密**：密钥本来就和密文放同一个目录，"拷走数据目录"= 拿到钥匙+保险箱；
   它只防"只拷 `.db`"这一种情况，却带来"密钥丢了密码全废"的真实故障。见 D35。
   **没有迁移代码**：改这一版时库里只有测试数据，旧库直接删了重建；用户拿到的是全新明文库。
3. **进程必须能在失败路径上被杀掉。** 取消 = 先杀子孙再杀自己；服务关闭时也走同一条路。
4. **worker 的输出只有一条契约：`events.jsonl`。** stdout/stderr 后端不解析。
5. **批量写库是一个事务。** 建任务（多账号）与删账号（事件→任务→账号）都包在 `@Transactional` 里；
   起进程的动作放在 `afterCommit`，避免任务线程读到还没提交的行。
5. **SSE 数据体是 text/plain 的 JSON 原文**，不是 application/json（否则会被二次序列化）。
6. **事件按字节跟随**：只消费到最后一个换行符为止，半行与汉字边界都不会读坏。

## 四、错误与返回形状

所有失败都是同一种 **problem+json**（RFC 9457，见 `docs/API.md` §0 / `DECISIONS.md` D32）：

```json
{ "title": "Conflict", "status": 409, "detail": "「主账号」还有任务没结束…", "code": "ACCOUNT_BUSY", "raw": null }
```

- `ApiExceptionHandler` 是**唯一出口**：`ApiException`（业务）、`@Valid` 校验失败、405 方法不对、404 路径不存在、未预期异常，全部在这一处翻译。
- `title`/`status` 由 Spring 按状态码生成；**`code` 才是前端分支依据**；`raw` 放上游原文。
- 故意不带 `type` 网址（省掉维护错误码文档站），因此 `title` 只能是状态短语。
- "失败也是答案"（登录能不能过）→ `Result.Ok/Failed`，HTTP 仍然是 200，与错误体无关。

## 五、M2 的验证方式（下次改动照这个跑）

```powershell
cd E:\超星小工具\backend
mvn -s E:\超星小工具\maven-settings.xml -B test     # 11/11
mvn -s E:\超星小工具\maven-settings.xml -B -DskipTests package

# 假上游起实例（FAKE_MODE=normal 正常跑完；hang 用来测取消）
cd E:\超星小工具\backend
$env:FAKE_MODE='normal'
java -jar target\superstar-api-0.0.1-SNAPSHOT.jar --server.port=18080 `
  --superstar.data-dir=..\.tmp\smoke --superstar.worker-script=..\service\worker.py `
  --superstar.upstream-dir=..\service\tests\fake_upstream

# 另开窗口
cd E:\超星小工具; node scripts\api-smoke.mjs http://127.0.0.1:18080          # 26/26
node scripts\api-smoke.mjs http://127.0.0.1:18080 --cancel                    # 取消（需 FAKE_MODE=hang）
```
