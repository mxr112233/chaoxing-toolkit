# 当前进度与交接

核对日期为 2026-12-13。真实账号联调已完成，用户确认任务详情页的并发进度条与实时日志滚动推送无异常。已确认账号保存后可由列表接口读回。Service Worker 缓存空列表修复后，`node --test scripts/sw.test.mjs` 通过 3 项。此文件统一维护进度，其他文档仅保留各自职责。

## 已实现

| 范围 | 当前实现 |
|---|---|
| 后端基础 | Spring Boot、SQLite、MyBatis、健康检查、统一异常响应 |
| 账号 | CRUD、启停、真实登录检查、课程读取、同账号活跃任务唯一约束、删除账号级联清理任务与事件 |
| 任务 | 批量创建事务、提交后调度、队列、状态机、取消、启动恢复、超期事件清理 |
| worker | spec → ini → 子进程 → JSONL，工作目录按任务隔离 |
| 实时事件 | 日志和进度、SSE 订阅与历史回放、终态关流 |
| 页面 | 总览、账号、任务列表、新建任务、详情、设置六页已接接口 |
| 本地托管 | Maven 打包时将已有 frontend/dist 放入 jar，支持 SPA 路由回退 |
| 配置传递 | 题库和通知从设置到 JobSpecWriter，再由 ini_writer 写入 ini，未做真实上游验收 |
| Windows 安装包 | MSI（WiX 3.14），per-user / per-machine 双上下文、可选安装目录、根目录只放 SuperStar.exe（其余在 app\）、桌面与开始菜单快捷方式、同版本覆盖安装、关页面后端自动退出 |

## 尚未完成或尚未验收

- M1b 代码已实现真实登录检查与按账号读取课程，新建任务页已接入课程选择。登录检查调用上游登录，凭证经标准输入传递，45 秒超时，失败提示不透传上游可控文本。自动化验证通过。真实账号经应用接口调用及课程字段映射仍待用户联调验收。
- 登录失败向界面返回固定提示，不透传上游远端错误文本；凭证通过标准输入交给适配器，不写应用日志。
- M3 PC 页面隔离验收已完成。六个 SPA 路由均可访问；浏览器验证账号添加、任务创建、详情实时进度与日志、任务列表状态筛选，以及详情页取消操作。账号启停、删除、登录检查和设置保存与重读通过隔离 API 验证。SSE 重连后清除错误提示的修复已重新打包，并在新 JAR 页面完成任务详情验证。
- 作业任务已接入现有 Java 队列，支持用户填写多个作业链接，调用 `do_homework.py` 逐项处理，并在创建时选择预览或实际提交。该脚本使用题库配置生成答案，批量 `--all` 拉取未交作业模式尚未接入。作业实际效果与题库、通知的真实上游效果待用户统一联调。
- M3.5 手机 PWA 验收未开始，已有 manifest 和 service worker 不代表移动端已验收。
- M4 Windows 安装包已改为 MSI 并完成本机验证。镜像 938.3 MB 瘦到 284.8 MB（删掉误入的 659 MB 无关 Python 环境，numpy 单独保留），MSI 137.6 MB。安装/启动/关页面退出/卸载四项实测通过；安装向导已中文化（自定义 WixUI 语言包，主流程六页全中文）。
- 安装包权限差异未在非提升会话里验收：本次测试会话带管理员令牌，安装落成 per-machine（ARP 在 HKLM）；普通用户双击应走 per-user（不弹 UAC），需要用户在自己的桌面确认一次。
- 容器交付已取消，Docker 状态不再是交付阻塞条件。

## 当前工作区改动

本次文档整理前已有 9 个未提交文件。主要变化是全局默认并发由 2 改为 4，以及任务启动和取消竞态修补。后者通过带 QUEUED 条件的状态更新、进程登记后复查取消状态实现。本次保留这些业务代码改动，相关本地验证结果见下表。

## 本轮验证结果

2026-12-13 使用隔离数据与假上游执行，未连接真实平台。

| 项目 | 本轮结果 |
|---|---|
| Java 单元测试 | 13/13，ConcurrencyGateTest 2 项、ConcurrencyRulesTest 7 项与 EventTailerTest 4 项 |
| worker 回归 | 3/3，正常完成、缺凭证退出、终止进程 |
| 前端标准构建 | npm run build 通过，包含 TypeScript 检查 |
| 作业任务接入 | Java 测试 13/13、worker/API 隔离检查通过，验证链接传递、预览/提交开关与凭证注入；未连接真实平台 |
| jar 打包 | 通过，已包含本轮前端产物 |
| 接口冒烟 | 历史 M2 mixed 假上游 33/33；本次新 JAR normal 假上游 27/27 |
| 全局并发 | 动态设为 2 后 2 个 RUNNING、2 个 QUEUED；扩容到 3 后第 3 个任务启动；缩容到 1 不打断已运行任务；4 个任务取消后均为 CANCELLED |
| 取消补充验证 | 排队和运行任务取消后维持 CANCELLED，连续 20 次创建后立即取消均未恢复运行状态 |

本轮 Maven 测试 13/13、worker 检查 5/5、前端构建、隔离 API 集成冒烟 33/33 均通过。作业任务接入另通过 `service/tests/run_checks.py` 6/6、Maven 测试 13/13 与前端构建验证。测试实例已关闭，数据位于 `.tmp/concurrency-check-data` 与 `.tmp/concurrency-check-fresh-data`。第二次组合运行使用全新隔离数据，避免第一次运行写入的默认设置影响冒烟断言。

M1b 自动化验证：Maven 测试 13/13、前端构建、worker 检查 5/5 通过。真实登录与课程读取尚未使用真实账号从应用接口验收。

M3 验收使用 `.tmp/m3-route-check` 隔离数据和假上游，未连接真实平台。新 JAR 启动成功，六个 SPA 路由返回 200。浏览器确认详情页的任务点进度与日志，并以挂起假上游验证取消按钮后状态为 `CANCELLED`。列表状态筛选通过浏览器和 API 检查。账号启停、删除、登录检查占位响应 `VERIFY_SKIPPED`、设置写入与读回通过 API 验证。SSE 重连提示清除修复已包含在本次 JAR；前端标准构建、Maven 测试 13/13、接口冒烟 27/27 通过。

backend/target/surefire-reports 中仍可能有已删除的 CredentialCipherTest 旧报告。本轮 11 项结果取 Maven 本次输出，没有汇总遗留报告。

## 2026-12-14 后台标签页误退出修复

- 根因：后端把 30 秒没心跳的页面一律当成已关闭；浏览器会把后台标签页的定时器节流到一分钟一次甚至冻结，隐藏页面因此被误判，后端空闲退出。详见 docs/DECISIONS.md D39。
- 改动：前端上报 visible/hidden（`visibilitychange`、`pageshow`、`focus`）并在切回前台立即 `open`，每个文档实例独立 sessionId；后端隐藏会话按 `hidden-session-ttl-seconds`（默认 86400 秒）兜底，可见会话仍按 30 秒。
- 验证：Maven 测试 19/19（新增 SessionRegistryTest 6 项）、`npm run build` 通过、jar 打包通过；隔离实例（`session-ttl-seconds=2`、`idle-grace-seconds=2`）实测隐藏会话 8 秒后仍存活、`close` 后退出、可见会话无心跳退出。
- 未验证：真实浏览器后台挂 5 分钟以上再切回的场景。

## 已知实现差异

- 文档曾称默认仅监听 127.0.0.1，但 application.yml 没有配置 server.address。启动时应显式绑定回环地址，当前没有应用登录鉴权。
- 全局并发设置保存后立即调整执行上限。缩容期间已运行任务继续，排队任务按新上限等待。
- 同账号活跃任务仍由数据库唯一索引限制为 1，不能因设置页允许修改 perAccountConcurrency 就认定支持同账号多任务。
- 设置页的 logRetentionDays 尚未接入启动清理，实际保留天数取启动配置 superstar.log-retention-days。
- 账号密码与任务配置为明文，数据目录和任务产物不能外发。

## 接续顺序

1. 由用户统一完成登录检查与课程读取的真实账号验收。
2. 验证题库和通知配置的真实上游效果。
3. 推进 Windows 安装包与干净环境安装验收。

开发构建命令见 README，接口和假上游验证方法见 docs/API.md。环境权限与版本随会话变化，旧沙箱和 TLS 绕行记录不作为当前必需条件，也不建议关闭 TLS 证书验证。

## 2026-12-14 安装目录布局与快捷方式优化

- 安装根目录只保留 `SuperStar.exe`，Java / Python / worker / 上游 / `app.jar` 全部收进 `app\`；启动器改为从 `app\` 解析 `runtime\bin\java.exe`、`app.jar`、`python.exe`、`service\worker.py`、`upstream`，端口文件移到 `app\runtime\port.txt`。
- `installer\msi\main.wxs`：INSTALLDIR 改挂 `ProgramFiles64Folder`（per-machine → `C:\Program Files\SuperStar`；per-user 由 Windows Installer 重定向到 `%LOCALAPPDATA%\Programs\SuperStar`）；快捷方式组件写标准的 `DesktopFolder` / `ProgramMenuFolder`，由安装上下文自动重定向到当前用户或所有用户的桌面/开始菜单；注册表键值根用 `HKMU`；新增 `MajorUpgrade AllowSameVersionUpgrades="yes"`；启动器内嵌 `installer\launcher\SuperStar.ico` 图标（`scripts\make-launcher-icon.ps1` 从 `frontend/public/icons/icon-512.png` 生成）。
- `scripts\build-msi.ps1`：新增“组装安装布局”一步（根目录仅 `SuperStar.exe` + `app\`，不符合即抛错）；修正 light 的 `-pdbout` 参数（旧脚本写的 `-pdb` 被当成源文件，报 LGHT0103）。
- 实测（本机管理员会话，UAC 已关闭）：旧版（per-machine，装于 Desktop\1）上用 `msiexec /i ... ALLUSERS=1` 覆盖升级成功，旧产品被移除、旧空目录清空；默认 `msiexec /i ...` 装成 per-user（`%LOCALAPPDATA%\Programs\SuperStar`，用户桌面/开始菜单快捷方式，`HKCU\Software\SuperStar`）；`ALLUSERS=1` 装成 per-machine（`C:\Program Files\SuperStar`，`C:\Users\Public\Desktop\SuperStar.lnk`、所有用户开始菜单，快捷方式目标正确）；两种上下文启动器 `--no-browser --silent` 退出码 0、`/actuator/health` 为 UP、首页 200、java 进程来自 `<安装目录>\app\runtime\bin\java.exe`；安装版自带的 `app\python.exe app\service\tests\run_checks.py` 7/7 通过；两种上下文卸载后安装目录、快捷方式、开始菜单目录、注册表键均清干净。
- 最终机器状态：保留新版的 per-machine 安装（`C:\Program Files\SuperStar`，公共桌面快捷方式）。
- 22:39 更新：把 22:30 构建的 `app.jar`（D39 后台标签页会话修复，42515298 字节）放进镜像重打 MSI（137.8 MB），在旧构建的 per-machine 安装上覆盖安装验证通过（退出码 0，启动器健康检查 UP、首页 200）；本机已装此次构建。
- 22:48 更新：换新图标后重打——`installer\launcher\SuperStar.ico`（199961 字节，7 个尺寸，来源 `scripts\app-icon.jpg` → `scripts\make-app-icons.py` → `make-launcher-icon.ps1`）内嵌进启动器（`SuperStar.exe` 208896 字节）；`app.jar` 换成 22:45 构建（42983193 字节，含新 favicon/PWA 图标）；MSI 138.3 MB，per-machine 覆盖安装验证通过（退出码 0、快捷方式在、启动器健康检查 UP）。
- 22:58 发布准备：版本号升到 1.0.1（`main.wxs` ProductVersion 1.0.1.0、`license.rtf`、`build-msi.ps1` 默认 `Version`、README）；README 新增「反馈问题」章节；构建 `dist\SuperStar-Setup-1.0.1.msi`（138.3 MB，SHA256 23C344284C845BF19204BE9A0DF2E634098814A52E4CAE09592B917ACBB6E630），已从 1.0.0 覆盖升级验证通过（ARP 显示 1.0.1.0，旧 ProductCode `{6C06F902-…}` 被替换为 `{BC0FC125-…}`）。待审核后提交 PR 并建 v1.0.1 release。

## 2026-12-15 任务约 5 分钟后日志/进度停滞修复（v1.0.2）

- 现象：用户反馈任务启动约 5 分钟后，详情页日志停止滚动、进度条停止前进，不确定后端任务是否被暂停。
- 根因：`JobEventHub.publishRaw` 在 `EventTailer` 线程上同步调用 `SseEmitter.send`。Chromium 把隐藏约 5 分钟的后台标签页冻结后，页面不再读取 SSE 连接，TCP 背压让 `send` 阻塞；tailer 线程卡住后不再读 `events.jsonl`、`job_event` 不落库、`job.progress` 停更、同一任务的其他页面也收不到事件，worker 退出后终态行同样读不到，任务会一直停在 RUNNING（Python 任务本身仍在跑）。详见 docs/DECISIONS.md D41。
- 复现：本地探针用原生 TCP 连上 SSE 后暂停读取模拟冻结页面，假上游每秒写日志+进度。旧 JAR：`dbEvents` 停在 904、另一个正常读取的 SSE 客户端停在 889 条，而 `events.jsonl` 继续涨到 12003 行，任务停在 RUNNING；修复后同一探针：事件持续落库到 12005、健康订阅者持续收到事件、任务 16 秒正常 SUCCESS，新订阅者回放 500 条含终态。
- 改动：
  - `JobEventHub`：每个订阅者一个有界队列（1024 帧）+ 独立守护发送线程；publish / complete / abort 只做非阻塞入队；队列堆满的慢订阅者被断开，EventSource 重连后通过历史回放补齐；历史回放与实时登记在同一把锁内，顺序 connected → 历史 → 实时 → 终态。
  - `JobController.events`：订阅改为 `hub.subscribe(id, replay)`，不再在请求线程直接写 emitter。
  - `JobDetailView.vue`：收到终态事件主动关闭 EventSource；`visibilitychange` 切回可见 / `pageshow` 从 bfcache 恢复时刷新任务状态并重连事件流，重置 `now` 计时。
  - 新增 `JobEventHubTest` 4 项（publish 非阻塞 + 慢订阅者驱逐、健康订阅者不受影响、回放与实时顺序、满队列 complete 不阻塞）。
- 验证：Maven 23/23；`npm run build`（vue-tsc + vite build）通过；`mvn clean package` 生成 JAR 41,938,718 字节（SHA256 7B7F7275BC28526BC57080AA8AAD3CF9C9427EEA5D641174C426BF5741173FBF），并清掉 target/classes/static 中历次构建残留的旧 hash chunk，JAR 只含当前前端产物。
- 打包：`.tmp/package-stage` 更新 app.jar 并移除残留的 `runtime/port.txt`、`service/__pycache__` 后，`scripts/build-msi.ps1` 构建 `dist/SuperStar-Setup-1.0.2.msi`（144,045,369 字节 / 137.4 MB，SHA256 92F6B6DDC121423D1617DE7C31BB73CA01AC1BA207B4AACFBCF16EFF8136E4FE）。
- 安装包实测（默认 per-user 静默安装到 `%LOCALAPPDATA%\Programs\SuperStar`）：根目录仅 `SuperStar.exe` + `app\`，不含 port.txt，JAR 哈希与构建产物一致，ARP 显示 1.0.2.0（ProductCode {8282BC05-2FC8-44FF-87FF-B999D08ED4BB}），桌面与开始菜单快捷方式存在；启动器 `--no-browser --silent` 退出码 0、`/actuator/health` UP、首页 200、页面引用 `JobDetailView-DOCgl62I.js`（含 visibilitychange/pageshow 新逻辑）、`/api/meta` 指向隔离测试数据目录、账号新增/列表 201/200；安装版 `app\python.exe app\service\tests\run_checks.py` 7/7；隔离参数下实测可见会话心跳保活 5 秒、`session-ttl-seconds=2` 时隐藏会话存活 8 秒、`close` 后数秒内退出码 0；安装版 `app\runtime\bin\java.exe` + `app.jar` 跑暂停读取探针通过（事件持续落库、任务 SUCCESS、新订阅者回放 500 条含终态）。
- 清理：测试后已静默卸载 1.0.2（ARP / 注册表 / 快捷方式已移除），并手工删除 MSI 卸载不会删的运行时残留（`app\runtime\port.txt`、run_checks 的 `app\.tmp\checks`、空目录）与全部测试数据；`%LOCALAPPDATA%\SuperStar` 原有用户数据未改动，无残留进程。已知未改：卸载器不自动清理运行时生成的 `app\runtime\port.txt`（启动器写出的未跟踪文件），需要时可后续在 WiX 里加 RemoveFile。
- 发布：PR 合并到 main 后打 tag `v1.0.2`，创建 Release 并上传 `SuperStar-Setup-1.0.2.msi`。

## 2026-12-25 重新打包 v1.0.3（包含 AI 答题默认提交与作业入口修复）

- 变更基线：commit `8057687`（修复 AI 答题默认不提交并校正作业入口参数），版本号由 1.0.2 升到 1.0.3（`installer\msi\main.wxs`、`installer\msi\license.rtf`、`scripts\build-msi.ps1`、`README.md`）。
- 构建：`python service/tests/run_checks.py` 8/8；`npm --prefix frontend run build` 通过；`mvn -s maven-settings.xml -f backend/pom.xml -B clean package` 23/23 通过，JAR 41,938,990 字节（SHA256 `F9FF525656E30F5A1E26450A15352D382B85F7C3551CA45EEB737FDE03FCFEBB`）。
- 打包：`.tmp/package-stage` 基于 1.0.2 安装布局更新 `app.jar` 与 `service/`（移除 `service/__pycache__`、`runtime/port.txt`），`scripts/build-msi.ps1` 产出 `dist/SuperStar-Setup-1.0.3.msi`（144,045,369 字节 / 137.4 MB，SHA256 `00D90A0AD2FBD6F248E9261D7076A1A007A70D870B2EBB0603551FBBA1A800AF`）。
- 验证：MSI 管理安装解包后根目录仅 `SuperStar.exe` + `app`，`app.jar` 哈希与构建产物一致，`service/ini_writer.py`、`service/worker.py` 与仓库一致，无 `port.txt`；MSI Property 表 `ProductVersion=1.0.3.0`、`ProductCode={AE35CB17-659E-4A1B-BB54-B6D2AACF138C}`；解包后的 `app\python.exe app\service\tests\run_checks.py` 8/8；用解包后的 `app\runtime\bin\java.exe` 启动 `app.jar`，`/actuator/health` 为 UP，首页 200 且引用新前端资源 `index-Cd2lGpTb.js`，`SettingsView-B-yX3Ev3.js` 含「答题后自动提交」。
- 说明：本次只生成本地安装包与版本号改动，未创建 git 提交、tag 或推送 GitHub Release。

## 2026-12-26 修复作业任务 argv 报错并重打 v1.0.4

- 现象：安装包版运行作业任务报 `TypeError: main() got an unexpected keyword argument 'argv'. Did you mean 'args'?`。
- 根因：旧版安装包内 `service/worker.py` 调用 `do_homework.main(credentials=..., argv=...)`，而当前上游入口签名是 `main(args=None, credentials=None)`。仓库 1.0.3 基线已改为传 `args=homework.parse_args(argv)`，但 dist 中仍保留旧的 1.0.2 安装包；本次同时给 `vendor/upstream/do_homework.py` 的 `main` 增加 `argv=None` 兼容入口，旧调用方传入 `argv` 时统一归一化为 `args`。
- 回归：`service/tests/run_checks.py` 新增真实上游 `do_homework.py` 的 `args/argv` 双入口检查，本地 9/9 通过。
- 打包：同步 `service/` 与 `upstream/do_homework.py` 到 `.tmp/package-stage`，版本号升到 1.0.4，构建 `dist/SuperStar-Setup-1.0.4.msi`（143,895,335 字节 / 137.2 MB，SHA256 `5381B16BABEFD8FA4CF9CCBE038D27F1DDC924ED0BF48795E06D2B74E3877783`，ProductVersion 1.0.4.0）。
- 验证：MSI 管理安装解包后根目录仅 `SuperStar.exe` + `app`；包内 `service/worker.py` 已不再含 `argv=` 调用，改用 `homework.main(args=homework.parse_args(argv), credentials=account)`；`upstream/do_homework.py` 为 `main(args=None, credentials=None, argv=None)`；解包后的 `app\python.exe app\service\tests\run_checks.py` 9/9 通过；用解包后的 `python.exe` 执行假上游 HOMEWORK 任务 spec，退出码 0 且写入 `job.finished`（status=success）。未改 Java 后端与前端，`app.jar` 沿用 1.0.3 构建产物。

## 2026-12-27 作业任务首跑修复与 v1.0.5

- 补充现象：v1.0.4 安装后作业任务仍失败，界面/详情只给 `SystemExit(1)` 或进程退出码 1。排查原因是 `do_homework.py --all --course` 首次运行需要课程 enc 缓存，而此前新账号数据目录下没有 `.homework_enc.json`；此前 `argv` 报错使首次缓存从未生成，所以修复参数后必然走到 `缺少课程 enc` 并 `sys.exit(1)`。同时界面上 `job.failed` 的详细原因没有写回任务行（JobQueue 最终错误取 stderr 末段，worker 的 `SystemExit(1)` 具体原因在事件里被刷新覆盖），用户只能看到退出码 1。
- 修复：
  - `service/worker.py`：自动作业模式支持 `homeworkSeed`；从种子链接解析 `courseId/enc`，把 enc 缓存写入任务私有 `.homework_enc.json` 并回写账号共享缓存；启动前检查每门课的 enc 覆盖，缺缓存直接报可操作的中文原因而不是让上游 `sys.exit(1)`；`SystemExit` 失败时附带 stdout/stderr 最后一条真实原因。
  - `service/worker.py` 指定链接模式保持原有行为：`homeworkLinks` 非空只处理这些链接，首次实际提交成功会缓存 enc，之后自动模式可用。
  - 后端 `CreateJobRequest/JobService/JobSpecWriter`：新增 `homeworkSeed` 字段并校验 HTTP(S)；HOMEWORK 指定链接模式允许不选课程，自动模式仍要求课程列表；接口文档同步。
  - `JobQueue`：任务最终错误优先使用 worker 终态事件上报的具体 error，避免只显示「进程退出码 1」。
  - 前端新建任务页：作业任务可选择「自动查找所选课程 / 处理指定作业链接」；自动模式提供种子作业链接输入与说明，指定链接模式提供多行链接输入；校验与请求参数同步。
  - `service/tests/run_checks.py`：新增种子 enc 缓存、缺失缓存中文报错、SystemExit 附带真实原因三项检查，扩展后 12/12。
- 验证：
  - `python service/tests/run_checks.py` 12/12；前端 `npm --prefix frontend run build` 通过；Maven `clean package` 测试 23/23，JAR 41,940,603 字节（SHA256 `1448C48E37D91983C6D2EFDDA8A6C8735D14BC0C8CBA3D9ED846349EC702B11F`）。
  - 用真实 `vendor/upstream/do_homework.py` 逻辑配合 fake Chaoxing/Tiku/Session 验证：种子链接的 enc 被写入 `.homework_enc.json`，`list_works` 收到正确 enc，待做作业进入 `submit_homework`。
  - 真实 Spring Boot API 隔离实测（解包后的 1.0.5 运行时 + 假上游）：指定链接模式 SUCCESS，自动模式带种子 enc SUCCESS，缺少 enc 的课程 FAILED 且任务 error 为具体的「缺少课程 enc 缓存…」。
  - 1.0.5 MSI（143,899,431 字节 / 137.2 MB，SHA256 `284960AEDA97014122A533356153AB43D50AEEA0246FDDA16CC0729FE45B5B83`，ProductVersion 1.0.5.0）解包后：worker/JAR 哈希与构建一致，前端资源包含新作业模式，打包内置 Python 跑 `run_checks.py` 12/12，真实 API 链路通过。
- 说明：v1.0.4 因首次 enc 缓存缺失不可用，已由 v1.0.5 取代；发布时移除 v1.0.4 Release/标签，避免误下载。
