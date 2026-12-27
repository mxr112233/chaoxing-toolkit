# 后端接口契约

2026-12-13 核对。当前进度与验证记录见 HANDOFF.md。

> 前端接真接口的唯一依据。字段变了先改这里，再改代码。
> 所有接口前缀 `/api`，请求与响应都是 JSON（SSE 除外）。
> **改接口必须同时改本文件**（COLLAB §3.2）：路径、字段、状态码、错误形状，一处都不能只改代码。

## 0. 通用约定

**失败形状**：除 SSE 外，所有非 2xx 响应都是 **RFC 9457（problem+json）**，`Content-Type: application/problem+json`：

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "「主账号」还有任务没结束…",
  "instance": "/api/jobs",
  "code": "ACCOUNT_BUSY"
}
```

| 字段 | 谁给 | 前端怎么用 |
|---|---|---|
| `type` | Spring 固定填 `about:blank` | **忽略**。这是 RFC 里的"没有类型网址"哨兵，不是链接 |
| `instance` | Spring 填本次请求路径 | 排查时看，可忽略 |
| `status` | Spring 按 HTTP 状态码填 | 可以不看（响应本身的 status 就够） |
| `title` | Spring 按状态码生成的**状态短语**（"Conflict"） | **不要用来分支**，也不建议直接显示 |
| `detail` | 后端 | 直接显示给人看（已经是中文人话） |
| `code` | 后端（**扩展成员**） | **唯一的分支依据**：`ACCOUNT_BUSY` / `SPEED_LOCKED_BY_CONCURRENCY` … |
| `raw` | 后端（**扩展成员**） | 上游原文/额外线索，放"查看原始日志"折叠区；可能为 `null` |

- **不发 `type` 网址**（D32）：固定是标准哨兵 `about:blank`，省掉维护错误码文档站。代价是 `title` 只能是状态短语，业务含义一律看 `code`。
- 校验失败（`@Valid` 没通过）统一是 `400 / INVALID_REQUEST`。
- 未预期异常统一是 `500 / INTERNAL_ERROR`，**不把堆栈露给前端**，详情在后端日志里。
- 路径不存在 → `404 / NOT_FOUND`；方法不对 → `405 / METHOD_NOT_ALLOWED`。

| 业务码 | HTTP | 什么时候出现 |
|---|---|---|
| `INVALID_REQUEST` | 400 | 字段缺失/格式不对 |
| `ACCOUNT_NOT_FOUND` `JOB_NOT_FOUND` | 404 | id 不存在（删账号后它的任务也查不到了） |
| `ACCOUNT_DUPLICATE` | 409 | 同一个学习通账号已经加过 |
| `ACCOUNT_DISABLED` | 409 | 账号停用了还想跑任务 |
| `ACCOUNT_BUSY` | 409 | 该账号已有任务在排队或运行中（同账号串行）。并发撞车时也返回这个码，`detail` 会说明"这次没有创建任何任务" |
| `JOB_ALREADY_FINISHED` | 409 | 取消一个已经结束的任务 |
| `CHAPTER_JOBS_OUT_OF_RANGE` | 400 | 章节并发不在 1–8 |
| `SPEED_OUT_OF_RANGE` | 400 | 倍速不在 (0, 2] |
| `SPEED_LOCKED_BY_CONCURRENCY` | 400 | 并发 > 6 却要 2 倍速（D19） |
| `WORKER_MISSING` `WORKER_LAUNCH_FAILED` | 500 | Python 侧起不来（环境问题） |
| `PICK_FAILED` `PICK_UNSUPPORTED` | 400 | 弹不出系统目录选择框 |

## 1. 探活与元信息

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/health` | `{"status":"ok"}` |
| GET | `/api/meta` | `{"name","version","dataDir","authRequired"}`，`authRequired` 现在恒为 false（D18） |

## 2. 账号 `/api/accounts`

| 方法 | 路径 | 请求 | 响应 |
|---|---|---|---|
| GET | `/api/accounts` | — | `Account[]` |
| POST | `/api/accounts` | `{name, username, password}` | 201 `Account` |
| PUT | `/api/accounts/{id}` | `{name?, username?, password?, enabled?}` | `Account` |
| DELETE | `/api/accounts/{id}` | — | 204（**连带删掉它的任务与日志**） |
| POST | `/api/accounts/{id}/login-check` | — | `VerifyOutcome` |
| GET | `/api/accounts/{id}/courses` | — | `Course[]`，使用该账号保存的凭证读取 |

```ts
interface Account { id: number; name: string; username: string; enabled: boolean; createdAt: string; lastUsedAt: string | null }
interface VerifyOutcome { ok: boolean; verified: boolean; code: string; message: string; raw: string }
interface Course { courseId: string; clazzId: string; cpi: string; title: string; teacher: string }
```

课程读取会先登录上游。登录检查直接调用上游登录流程。凭证通过标准输入交给隔离 Python 进程，不进入响应或应用日志。登录失败返回 `ok=false, verified=false, code=LOGIN_FAILED`，错误消息使用固定提示，不透传上游远端文本。上游故障或 45 秒超时返回相应 `5xx` problem 响应。课程读取登录失败返回 `401 / LOGIN_FAILED`。

**保存不校验密码**：`POST /api/accounts` 只写本地库，不联网、不试探登录。密码对不对由 `login-check` 单独回答。

**`ok` 与 `verified` 必须分开显示**（`login-check` 的返回）：
- `ok=true, verified=true` → 真的验证过，密码可用。
- `ok=true, verified=false` → **没验证**，此状态用于探针未执行校验时；当前 M1b 实现会尝试真实登录。
- `ok=false` → 验证过且失败，把 `message` 显示出来、`raw` 放进"查看原始日志"。

修改时 `password` 传 `null` 或不传 = **密码不动**；传空串也按"不动"处理。

## 3. 任务 `/api/jobs`

| 方法 | 路径 | 请求 | 响应 |
|---|---|---|---|
| POST | `/api/jobs` | `CreateJobRequest` | 201 `Job[]`（一个账号一条） |
| GET | `/api/jobs?status=&limit=` | status 可小写，空=全部 | `Job[]`（创建时间倒序） |
| GET | `/api/jobs/{id}` | — | `Job` |
| POST | `/api/jobs/{id}/cancel` | — | `Job`（status=CANCELLED） |
| GET | `/api/jobs/{id}/events` | — | **SSE 流** |

```ts
interface CreateJobRequest {
  accountIds: number[]     // 一个账号一条任务
  taskType?: 'COURSE' | 'HOMEWORK' // 默认 COURSE
  courseList?: string[]    // COURSE 必填；HOMEWORK 自动模式也必填（指定链接模式可空）
  homeworkLinks?: string[] // HOMEWORK 指定链接模式：非空时只处理这些链接，每项 HTTP(S)
  homeworkSeed?: string    // HOMEWORK 自动模式的种子作业链接（HTTP(S)）；首次无 enc 缓存时用于取 enc
  submitHomework?: boolean // HOMEWORK 是否实际提交，默认 false
  chapterJobs?: number     // 1–8，默认取设置页 defaultChapterJobs（4）
  speed?: number           // 默认 1.5；chapterJobs > 6 时不能是 2
  notopenAction?: 'retry' | 'continue'   // 章节没开放时：重试 / 跳过
}
interface Job {
  id: string; accountId: number; accountName: string | null
  status: 'QUEUED' | 'RUNNING' | 'SUCCESS' | 'FAILED' | 'CANCELLED'
  courseList: string[]; progress: number; currentTask: string | null
  error: string | null; createdAt: string | null; startedAt: string | null
  finishedAt: string | null; exitCode: number | null
}
```

- `accountName` 可能是 `null`（账号被删过），要显示成"已删除的账号"。
- `HOMEWORK` 有两种模式：`homeworkLinks` 非空为指定链接模式，逐一处理这些链接（不需要选课）；`homeworkLinks` 为空为自动模式，使用 `courseList` 调用 `do_homework.py --all --course <id>` 查找并处理未交/待重做作业。两种模式都要求 `submitHomework=false` 预览或 `true` 实际提交。所有链接必须为 HTTP(S)。
- 自动模式的课程需要 enc 缓存（存在数据目录 `accounts/<账号id>/.homework_enc.json`）。首次没有缓存时，前端应填写 `homeworkSeed`：worker 会从种子链接的 `courseId`/`enc` 参数直接缓存 enc；没有 enc 时只有在 `submitHomework=true` 且上游能通过种子提交取到 enc 才可运行，否则任务在启动前明确报「缺少课程 enc 缓存」。
- 作业脚本使用任务私有工作目录内的链接文件及现有题库配置。凭证由 worker 作为函数参数传递，不放入命令行参数。
- `progress` 来自进度条正则，是**当前任务点的百分比**，不是整个任务的完成度。
- 取消的落点是 `CANCELLED`（终态），不存在"取消后回到排队"。

### 3.1 事件流（SSE）

- `Content-Type: text/event-stream`；**连上会立刻收到一帧注释 `:connected`**（让响应头先出去）。
- 每条业务事件的 `data` 是一行 JSON 原文，前端 `JSON.parse` 后按 `type` 分支。
- 连上时**先回放历史事件**（最多 500 条），所以刷新页面不会看到空日志框。
- 收到 `job.finished` / `job.failed` 后服务端会关流；**前端收到终态后应主动 `close()`**，
  否则 EventSource 会自动重连并再回放一遍历史，日志就重复了。
- 服务端每个订阅者有独立的有界队列（1024 帧）和发送线程：`publish` 只做非阻塞入队，单个页面卡住（后台标签页被浏览器冻结、休眠、网络抖动）不会阻塞事件落库、进度更新或其他页面。队列堆满的慢订阅者会被断开，页面恢复后 EventSource 自动重连，由历史回放补齐。
- 页面从后台切回可见（`visibilitychange` / `pageshow`）时主动刷新任务状态并重建事件流，补齐浏览器冻结期间漏掉的进度。

| type | 关键字段 | 用途 |
|---|---|---|
| `job.started` | `pid` | 日志区起一行"已启动" |
| `log` | `level`, `msg` | 上游 loguru 日志，INFO/WARNING/ERROR |
| `task.progress` | `name`, `percent`, `position`, `total` | 刷新进度条与"当前任务" |
| `heartbeat` | — | 15 秒一次，只证明进程还活着（**不落库**） |
| `job.finished` | `status`, `elapsedSeconds` | 成功收尾 |
| `job.failed` | `status`, `error`, `exitCode`, `synthetic?` | 失败或被取消（`status:"cancelled"`） |

`synthetic: true` 表示这条是后端补的（进程崩了没留下结论，或用户取消）。

**去重注意**：worker 写的 `seq` 从 1 递增，但**后端补发的终态事件 `seq` 恒为 0**。
前端按 `seq` 去重时必须跳过 0，否则刷新后回放的那条"结论"会被当成重复吞掉。

## 4. 总览 `/api/overview`

一次拿全，别分四次请求拼。

```ts
interface Overview {
  runningCount: number; successToday: number; failedToday: number; accountCount: number
  running: { id: string; accountName: string; progress: number; currentTask: string | null; startedAt: string | null }[]
  recent: { id: string; accountName: string; courseCount: number; status: string; finishedAt: string | null }[]
}
```

"今日"按后端所在机器时区的自然日算。

## 5. 设置 `/api/settings`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/settings` | `{values: Record<string,string>, dataDir: string, notes: Record<string,string>}` |
| PUT | `/api/settings` | 请求体是 `Record<string,string>`，**未知键直接 400 `UNKNOWN_SETTING`** |

已知键：`globalConcurrency`(1–8)、`perAccountConcurrency`(1–8)、`defaultChapterJobs`(1–8)、
`defaultSpeed`(0–2)、`defaultNotopenAction`(retry|continue)、`logRetentionDays`(1–3650)、
`tiku`(JSON 字符串)、`notification`(JSON 字符串)。

- `dataDir` **只读**：它由启动参数决定，改它要重启进程。**默认值**：Windows `%LOCALAPPDATA%\SuperStar`、
   Linux/macOS `$XDG_DATA_HOME/superstar`（可用 `SUPERSTAR_DATA_DIR` 或 `--superstar.data-dir` 覆盖）。
- 库里存着**明文账号密码**（D35），所以要备份就连整个数据目录一起拷，但别把目录发给别人；
  数据目录里有一份启动时自动生成的提醒文件 `!请先读我-这里存着账号密码.txt`。

**`tiku` 与 `notification` 里面存什么**（键名直接取 `upstream/config_template.ini`，后端与 `ini_writer` 都不做映射）：

```json
{ "provider": "AI", "submit": true, "tokens": "", "go_authorization": "", "url": "",
  "endpoint": "https://api.deepseek.com/v1", "key": "sk-...", "model": "deepseek-chat",
  "min_interval_seconds": 3 }
```
- `provider` 必须是 `AI` / `TikuYanxi` / `TikuGo` / `TikuLike` / `TikuAdapter` 之一（**大小写敏感**），空串表示不用题库（上游读到空 provider 会干净地禁用题库）。
- `submit` 缺省为 `true`：题库覆盖率达标后自动提交测验；显式传 `false` 则只保存答案、不提交。
- 言溪 / LIKE 的 Token 进 `tokens`；GO题的 Token 进 `go_authorization`；TikuAdapter 的地址进 `url`。

```json
{ "provider": "Telegram", "url": "https://api.telegram.org/bot<token>/sendMessage", "tg_chat_id": "123456" }
```
- `provider` 是上游**类名**：`ServerChan` / `Qmsg` / `Bark` / `Telegram`，空串表示不推送。
- 推送地址统一放 `url`（整条，不拆 key）；只有 Telegram 用 `tg_chat_id`。
- `defaultChapterJobs`、`defaultSpeed`、`defaultNotopenAction` 供下次创建任务使用。
- `globalConcurrency` 保存后立即调整任务执行上限，范围为 1–8。缩容不会中断已运行任务，排队任务按新上限等待。
- `perAccountConcurrency` 固定为 1，同账号活跃任务受数据库唯一索引限制为 1。
- `logRetentionDays` 保存到设置后尚未接入启动清理。实际保留天数取启动配置 `superstar.log-retention-days`，修改启动配置后重启生效。

## 6. 系统 `/api/system`

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/system/pick-directory` | `{path: string \| null, cancelled: boolean, message: string}`，会阻塞到用户选完（最长 5 分钟） |

浏览器拿不到本地绝对路径（D20），所以这个按钮必须由后端弹原生选择框。
**自动化脚本不要调这个接口**：它会一直阻塞到有人点掉那个原生弹框（最长 5 分钟），
冒烟测试里调它等于让整条流水线挂住。本项目的 `scripts/api-smoke.mjs` 故意跳过了它。
该接口依赖后端所在机器的桌面环境，当前交付目标为本机 Windows 应用。

## 7. 页面会话 `/api/session`

安装版（`--superstar.exit-on-idle=true`）用它判断是否还有页面开着：所有会话都没了并持续 `idle-grace-seconds` 后，后端取消未结束任务并退出。前端在 `App.vue` 挂载时调用一次 `startSession()`，每个文档实例新生成一个 `sessionId`（不复用 `sessionStorage`，避免刷新时旧页面晚到的 close 删掉新页面的登记）。

| 方法 | 路径 | 请求体 | 说明 |
|---|---|---|---|
| POST | `/api/session/open` | `{sessionId, hidden?: boolean}` | 页面打开或从后台切回前台；登记/刷新会话并上报当前是否隐藏 |
| POST | `/api/session/ping` | `{sessionId, hidden?: boolean}` | 每 10 秒心跳；`hidden` 不带时沿用上次状态 |
| POST | `/api/session/hide` | `{sessionId}` | 页面切到后台/最小化；标记为隐藏会话 |
| POST | `/api/session/close` | `{sessionId}` | 页面关闭（`sendBeacon` 或 `fetch keepalive`） |

返回体统一为 `{active: number}`。可见页面超过 `session-ttl-seconds`（默认 30 秒）没心跳会被清理；隐藏页面不按这个短超时判死（后台标签页定时器会被节流到一分钟一次甚至冻结），只在超过 `hidden-session-ttl-seconds`（默认 24 小时）完全没心跳后兜底清理。页面切回前台会立刻重新 `open`，恢复为可见会话。

## 8. 怎么验（不需要真账号）

```powershell
# 1. 打包
cd E:\超星小工具\backend
mvn -s E:\超星小工具\maven-settings.xml -B -DskipTests package
# 2. 用假上游起一个实例（normal 正常跑完；hang 用来测取消；mixed 用于 --concurrency 集成验证）
$env:FAKE_MODE='normal'
java -jar target\superstar-api-0.0.1-SNAPSHOT.jar --server.address=127.0.0.1 --server.port=18080 `
  --superstar.data-dir=..\.tmp\smoke --superstar.worker-script=..\service\worker.py `
  --superstar.upstream-dir=..\service\tests\fake_upstream
# 3. 冒烟（接口约定）
node ..\scripts\api-smoke.mjs http://127.0.0.1:18080
# 4. normal 模式还可加 --cancel；mixed 模式加 --concurrency 验证动态扩缩容与取消
```
