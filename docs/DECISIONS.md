# 决策日志

一条一行：**选了什么 / 为什么 / 什么情况下推翻**。

---

## D1 架构路线：分阶段（先包裹，再抽接口）
- **选择**：Worker 层包裹上游，Phase 1 不改上游源码；Phase 2 才在 `api/base.py` 插 emit 钩子。
- **为什么**：上游是 70 KB 无测试的同步脚本，一步到位重写风险不可控；包裹层能把风险限制在一个文件里。
- **推翻条件**：需要"暂停/恢复"级别的控制，或上游日志格式频繁变动导致正则失效。

## D2 一任务一进程 + 一任务一工作目录
- **选择**：Java 用 ProcessBuilder 为每个任务起独立 Python 进程，CWD 指向任务私有目录。
- **为什么**：上游把 `cookies.txt`(`api/config.py:4`)、`cache.json`(`api/answer.py:33`)、`chaoxing.log`(`api/logger.py:13`) 写死为**相对路径**，共用目录必然串号；独立进程让"取消"退化成 kill，实现成本最低。
- **推翻条件**：单机任务数常态超过 50，进程启动开销不可接受。

## D3 事件走文件而不是 stdout
- **选择**：worker 把事件写入 `events.jsonl`（逐条 flush + fsync），Java 侧跟随文件；上游 stdout 转存 `stdout.log`。
- **为什么**：`api/process.py:61` 用 `print(..., end="", flush=True)` 往 **stdout** 狂刷 `\r` 进度条，stdout 被污染，不能作为控制通道。
- **推翻条件**：改为管道 + 独立 fd 3 传输（更优雅但 Windows 上更易踩坑）。

## D4 进度靠解析 stdout 日志行
- **选择**：正则 `当前任务:\s*(.+?)\s*\|...\|\s*(\d+)%\s+(\S+)/(\S+)` 解析 `api/process.py:57` 的固定格式。
- **为什么**：实测已跑通，Phase 1 即可拿到真实吞吐，不必先改上游。
- **推翻条件**：上游改了进度条文案（升级时要跑的检查清单里加一条）。

## D5 配置一律走 ini，不走命令行
- **选择**：worker 生成临时 `config.ini`，以 `-c` 启动上游。
- **为什么**：`main.py:181-187` 证明 `-c` 与 `-u/-p/-l` **互斥**——给了 `-c` 就丢弃其余 CLI 参数（仅 `-v` 例外）。
- **推翻条件**：无。

## D6 stdin 必须重定向
- **选择**：worker 启动时把 fd 0 指向 `os.devnull`。
- **为什么**：`main.py:199-200` 缺账密会走 `input()`，容器里没有 stdin → 永久挂起，只能 kills。已有回归用例（`run_checks.py` 第二项，实测 0.8 秒内以 `job.failed` 收场）。
- **推翻条件**：无。

## D7 事件流强制 UTF-8
- **选择**：worker 在重定向后调用 `sys.stdout.reconfigure(encoding="utf-8")`。
- **为什么**：Windows 默认按 GBK 写重定向的 stdout，正则读出来是乱码，进度事件全丢（已实测踩过）。
- **推翻条件**：全链路改为 Linux 容器内运行（默认 UTF-8），此代码保留作为兜底。

## D8 仓库不含上游代码
- **选择**：`upstream.lock` 锁 commit + 归档 sha256，`scripts/fetch-upstream.py` 拉取到 `vendor/`（gitignore）。
- **为什么**：上游 `pyproject.toml:6` 声明了 LICENSE 但仓库里没有该文件，直接分发有许可风险。
- **推翻条件**：上游补齐 LICENSE 且条款允许再分发。

## D9 技术栈：Spring Boot 3 + Vue3 SPA
- **选择**：后端全 Java（JDK 21），前端 Vue3 + Vite + TS + Tailwind。
- **为什么**：用户指定 PC 端用 Java；SPA 同时服务 PC 与安卓 PWA，省掉原生 App 工程。
- **推翻条件**：需要原生推送或后台保活 → 转 Capacitor。

## D10 容器：单镜像主推 + compose 分体
- **选择**：all-in-one 镜像（nginx + JRE + Python）优先，另出 compose。
  > ⚠ **已被 D29 / D30 取代**：容器交付线已砍掉，且前端改为后端直接托管、不再有 nginx。本条保留用于说明当初为什么那样分。
- **为什么**：开源自托管用户以"零配置跑起来"为第一体验；compose 给愿意拆的人。
- **推翻条件**：镜像体积超过 1 GB，或需要独立扩 worker。

## D11 工程内缓存目录
- **选择**：Maven 用 `maven-settings.xml` 把 localRepository 指到 `E:\超星小工具\.m2repo`；npm 用 `--cache .tmp\npm-cache`。
- **为什么**：本机沙箱把 `~/.m2` 与默认 npm 缓存判为不可写，直接报 AccessDenied；不改全局配置，只影响本工程。
- **推翻条件**：换到无沙箱环境时，这些参数可省（但保留也无害）。

## D12 上游拉取时允许跳过 TLS 校验
- **选择**：`scripts/fetch-upstream.py` 支持 `SKIP_TLS_VERIFY=1`，但仍强制核对 `upstream.lock` 里的 sha256。
- **为什么**：本机存在 TLS 中间代理（git/curl/Node 的证书链全断），没有这一条连代码都拉不下来；哈希核对保证内容没被动过。
- **推翻条件**：本机证书链修好后应默认关闭该校验。
## D13 端口：容器内固定 8080，本机调试另起端口
- **选择**：`application.yml` 保持 `server.port=8080`；本机验证一律显式加 `--server.port=18080`（或更高）。
- **为什么**：宿主机的 8080 被 CEF 远程调试服务（本 IDE 的浏览器内核）长期占用——实测 `GET http://127.0.0.1:8080/` 返回 `<title>CEF remote debugging</title>`，`/api/health` 在该端口是 404。8080 是容器内外的主流约定，Dockerfile 与 compose 都靠它省略参数；为迁就一台开发机的端口冲突改默认值，会让部署侧多一个隐式约定。
- **推翻条件**：目标部署环境同样占用 8080 → 统一改用 `SERVER_PORT` 环境变量注入（Spring Boot 原生支持，零代码改动）。
## D14 交付顺序：PC Web 先落地，安卓端后做
- **选择**：先把 PC Web 做完并能独立使用（M3 交付点），安卓端放到 M3.5 单独收口。
- **为什么**：两端共用同一套 Vue 代码，安卓端不是另建工程，而是"把同一份页面在手机上调到能用 + PWA 安装体验"。先做 PC 能最快得到一个真正可用的东西；手机的适配问题（触控尺寸、安全区、软键盘、竖屏布局）放在页面结构稳定之后再调，改一次就够。
- **具体影响**：
  - M3 的验收以 PC 1280 宽度为准，手机只要不崩就算过。
  - M3.5 才验收：360px 竖屏、底部导航、安全区留白、添加到主屏幕、离线壳。
- **推翻条件**：用户实际主要用手机 → 提前把 M3.5 的内容并进 M3。
## D15 前端构建：标准命令走 Vite，沙箱专用链路降级为逃生口
- **选择**：`npm run build` = `vue-tsc --noEmit && vite build`（标准）；`npm run build:sandbox` = `scripts/build.mjs`（无子进程链路）。
- **为什么**：本机沙箱禁止创建带管道 stdio 的子进程（`spawn EPERM`），esbuild 服务与 Vite 的 `net use` realpath 探测都被打死，因此子代理写了一条 171 行的降级构建链。它能出等价产物，但对开源项目是维护债——外部用户必须拿到一条**所有人都认识**的构建命令。Docker 构建与 CI 一律走标准链路。
- **实测**：`npm run build:sandbox` 退出码 0，`dist` 11 个文件、127,186 B。
- **维护清单（M2 补记）**：降级链路靠一张"预替换表"骗过 Vite 的 `vite:define`——凡是 Vite 要用 esbuild 现算的常量，都得先在这里填掉。M2 接前端接口时踩了一次：新引入的 `import.meta.env.*` 没进表，`build:sandbox` 直接 `spawn EPERM`。**以后任何人往代码里加 `import.meta.env`、`process.env`、`__VUE_*` 这类打包期常量，先跑一次 `build:sandbox`。** 现在表里已有 `process.env.NODE_ENV`、`import.meta.env.<KEY>`（→ `undefined`，与 Vite 对未定义键的行为一致）、`import.meta.env`（→ `({})`）等条目。
- **推翻条件**：沙箱不再限制子进程 → 删除 `scripts/build.mjs` 与 `build:sandbox`。
## D16 UI 组件库：选 daisyUI，弃 Naive UI（实测构建失败）
- **候选实测数据（GitHub API，2026-12）**：
  | 仓库 | star | 许可证 | 说明 |
  |---|---|---|---|
  | saadeghi/daisyui | 43,088 | MIT | 纯 CSS 的 Tailwind 组件层，无 JS 运行时 |
  | vuetifyjs/vuetify | 41,046 | NOASSERTION | Material 风，与 PCL 观感不符 |
  | element-plus/element-plus | 27,882 | MIT | 中后台风，改造成 PCL 成本高 |
  | microsoft/fluentui | 20,449 | NOASSERTION | Fluent 最接近 PCL，但是 **React** |
  | tusen-ai/naive-ui | 18,631 | MIT | Vue3 组件最全，主题可配 |
  | unovue/shadcn-vue | 10,872 | MIT | 源码拷入式，最自由，但要自己组装 |
  | unovue/reka-ui | 6,986 | MIT | 无样式原语 |
  | PCL-Community/PCL2.Nova.App | 70 | GPL-3.0 | PCL 的跨平台重写（Wails/Go），GPL 传染且已停更，不引 |

- **Naive UI 2.40.1 实测失败**：`npm install` 成功，`npm run build` 挂在
  `[commonjs--resolver] spawn EPERM`，源头是它的 CJS 依赖 `async-validator`——
  Vite 必须调 esbuild 子进程做 CJS→ESM，而本机沙箱禁止 `spawn`。标准 `vite build` 同样失败。
  结论：**当前环境只能用纯 ESM / 纯 CSS 依赖**。
- **选择 daisyUI 4.12.14**：MIT、43k star、纯 CSS 插件，构建完全不碰 esbuild 的 CJS 路径；
  主题是一组 CSS 变量，换皮只改 `tailwind.config.js` 一处。
- **落地**：`tailwind.config.js` 定义 `pcl` 主题（冷蓝主色 #3B82F6、base-200 #F4F7FB、
  --rounded-box 1rem），`index.html` 加 `data-theme="pcl"`，页面只写语义类名
  （`bg-base-100` / `btn` / `card`），不写具体色值。
- **推翻条件**：换到不限子进程的构建环境，且需要 DataTable / 虚拟滚动这类重组件时，重新评估 Naive UI。
## D17 鉴权：默认无口令，仅本机可用；开局域网才要求口令
- **背景**：原设计里有登录口令。用户明确"不上线，只开源，下载后打开本地端口就能用"——这种用法下口令是纯摩擦。
- **它真正防的是什么**：不是使用者本人，而是"能连到那个端口的人"。所以要不要口令，取决于监听地址，不取决于代码偏好。
- **选择**：
  1. **默认不设口令**，容器和进程都只监听 `127.0.0.1`，别人碰不到，直接进总览页。
  2. **可选开关** `SUPERSTAR_ACCESS_TOKEN`：设了才在入口要求口令；不设就是零摩擦。
  3. **打开"允许局域网访问"时必须设口令**——因为一旦监听 `0.0.0.0`，同一 WiFi 下任何人都能加账号、看日志、跑任务。
- **为什么保留开关而不是直接删掉**：手机要用 PWA 就必须走局域网 IP（`127.0.0.1` 在手机上指向手机自己），而监听局域网就绕不开口令。删掉的话 M3.5 还得原样加回来。
- **实现代价**：前端一个 `authRequired` 布尔判断，后端一个过滤器，不是一整套用户体系。
- **推翻条件**：用户改主意要公网部署 → 口令只是底线，还得补 HTTPS、失败锁定、限流。
## D18 PC 端阶段：不做鉴权，登录页移除；安卓相关决策全部推迟
- **背景**：用户明确"先把 PC 端做好，安卓端的决策后面再议"。而 PC 端的使用形态是"下载后本机跑，打开本地端口就用"（D17）。
- **推论**：
  1. 本机使用没有"别人连进来"的问题，**登录页与路由守卫直接移除**，打开即总览。
  2. `SUPERSTAR_ACCESS_TOKEN` 开关**暂不实现**——它存在的唯一理由是手机走局域网。YAGNI，等 M3.5 再补。
  3. 假登录（任意口令即通过）彻底消失，顺带消掉"裸奔"风险。
- **PC 端页面范围**：总览 / 账号 / 任务 / 设置，四页。导航用左侧图标导轨，文字只在悬停提示。
- **推翻条件**：用户决定要手机访问 → 恢复 D17 的"局域网即须口令"规则。
## D19 并发上限 8，且并发 > 6 时禁用 2 倍速（实测踩出来的硬约束）
- **来源**：用户实测——8 并发 + 2 倍速连跑，**第二天平台把进度清零**。
- **机理**：平台对"单位时间推进了多少内容"有速度判定，并发与倍速同时拉满时，有效推进速度超出人类观看上限，被判定为异常并回滚进度。
- **规则**（前后端都必须执行，不能只靠界面拦）：
  1. `chapterJobs` 取值 **1–8**，默认 4。
  2. `chapterJobs > 6` 时，`speed` **禁止取 2.0**，最高 1.5。
  3. 用户先选 2 倍速再把并发调高，界面**自动把倍速降回 1.5** 并显示原因，不允许出现非法组合。
- **为什么不做成"警告但允许"**：清零的代价是用户一整天白跑，且不可恢复；这属于"宁可拦错也别放过"的情形。
- **落地位置**：`NewJobView.vue`、`SettingsView.vue`；M2 写 `JobSpecWriter` 时在服务端再校验一次（前端校验只是体验，不是防线）。
- **推翻条件**：拿到平台速度判定的明确阈值，或实测发现 1.5 倍速在 8 并发下同样被清零 → 需要把并发上限继续下调。
## D20 数据目录可修改；「浏览…」必须由后端弹系统原生选择框
- **需求**：数据目录不能写死，用户要能改，并且点按钮直接开资源管理器新建/选择文件夹。
- **技术约束**：**浏览器拿不到本地绝对路径**。File System Access API（`showDirectoryPicker()`）只返回目录句柄，不给路径字符串，无法回填到配置里。
- **选择**：`浏览…` 按钮调后端接口 `POST /api/system/pick-directory`，由后端调系统原生选择框再把绝对路径回传。Windows 用 `System.Windows.Forms.FolderBrowserDialog`（PowerShell `Add-Type` 调起），Linux 用 `zenity`/`kdialog`。
- **生效前提**：后端与浏览器在**同一台机器**上。Docker 部署到 NAS 时弹出来的是 NAS 的桌面，没意义——那种情况下该按钮要隐藏或禁用，只保留手填。
- **备选方案**：后端提供"列目录"接口，前端自己画一个目录树选择器。更通用（跨机可用），但要自己做新建文件夹、路径面包屑等一堆东西，成本高一个量级。先不做。
- **落地位置**：`SettingsView.vue` 已就绪（可编辑 + 按钮 + 提示）；后端接口在 M2 实现，加到 `/api/system/*`。
- **推翻条件**：用户主要在 Docker/NAS 上跑 → 原生选择框失去意义，改用配置项或目录树。

## D21 日志模块五个决策点：先按这套默认落地，你随时可推翻
- **背景**：交接文档 §8 列了五个待你拍板的点，其中前两条决定接口返回结构。M2 开工时它们还没答案，但接口不能等，所以按下表落地——**每一条都是可逆的**，你只要说"改成另一个"，改的是单点，不是架构。
- **默认答案**：

  | # | 议题 | 现在怎么做的 | 依据 |
  |---|---|---|---|
  | 1 | 账号验证时机 | **只有 `POST /api/accounts/{id}/login-check`**（用存量凭证试探，不落库）；新增账号**不校验密码**，保存是纯本地写库 | 加账号时那次试探在 M1b 前恒返回"没验证"，白等一次往返；编辑账号不回显密码，只能靠存量凭证重测（见 D27） |
  | 2 | 错误码要不要翻成人话 | **三层都给**：机器码 `code` + 人话 `message` + 上游原文 `detail` | 说不清原因的失败别硬翻译，把原文摊开让用户自己判断更诚实 |
  | 3 | 日志存哪、留多久 | SQLite `job_event` 表 + 任务目录里的 `events.jsonl`；默认留 **30 天**，启动时清理一次 | 日志是"看现场"不是档案；30 天是设置页已有的默认值 |
  | 4 | 默认日志级别 | `INFO`（`heartbeat` 不落库、不进日志区） | 15 秒一条心跳会淹没真正有用的行 |
  | 5 | 登录失败自动重试 | **不自动重试** | 反复失败登录是最容易触发平台风控的动作，代价远大于省下的时间 |

- **推翻条件**：你明确说"验证必须在保存前强制通过" → 把 `/api/accounts` 改成先调 probe 即可，别的都不用动（D27 记了当初为什么去掉）。
- **⑤ 题库/通知的持久化折衷（M2 定）**：题库 `tokens` 只存"当前选中那一家"的（上游 ini 只有一个 `tokens` 键，存多份就是假的）；通知界面填整条推送地址，落库时抽出末尾的 key/token 存进 `serverChanKey`/`qmsgKey`/`barkKey`/`telegramToken`。**M3 接 ini 时要注意**：题库 `provider` 现在存小写（`ai`/`yanxi`/`go`/`like`），上游要的是 `AI`/`TikuYanxi`，得在 `ini_writer` 里做一次值映射。

## D22 业务失败用 `ApiException`，`Result` 只留给"失败也是答案"的场景
- **背景**：`docs/CODE_STYLE.md` 说"业务失败是返回值不是异常"。M2 落地时发现照搬到 Web 边界会让每个控制器都写一遍 switch，于是做了区分。
- **选择**：
  - **请求级失败**（账号不存在、重名、并发非法）→ 抛 `ApiException(HttpStatus, code, message, detail)`，由 `ApiExceptionHandler` 一处翻译成 HTTP 状态码 + JSON。前端只需要认识一种错误形状。
  - **失败是正常答案**的地方（"这对密码能不能登录"）→ 用 `Result<T>`，因为"不能登录"不是错误，是它要回答的结论，用异常表达会在日志里堆满假警报。
- **为什么**：两种失败在语义上本来就不一样，硬用一套会让其中一边别扭。区分点是"这个失败该不该变成 HTTP 错误码"。
- **推翻条件**：出现第三类"半失败"场景（比如批量操作部分成功）→ 那时引入 `Result` 的批量形态，别让异常承担局部失败。

## D23 持久化：SQLite + JdbcTemplate + 单连接，手写 SQL
- **选择**：`spring-boot-starter-jdbc` + `org.xerial:sqlite-jdbc`，Hikari 池**固定 1 条连接**；四张表（account / job / job_event / setting）手写 SQL；不用 JPA / Hibernate / Flyway。
- **为什么**：
  - SQLite 同一时刻只有一个写入者，给多条连接只会换来 `database is locked`。并发压力在 Python 子进程那边，Java 侧读写量极小。
  - 只有四张表，JPA 的映射与 N+1 排查成本高于手写 SQL 的收益。
  - 不做线上升级：用户的数据就是本机一个文件，坏了删了重跑即可，不需要迁移框架。
- **落地**：`store/SchemaInitializer` 启动时 `CREATE TABLE IF NOT EXISTS` + `PRAGMA journal_mode=WAL`（写的时候还能读，前端刷历史事件不被卡住）。
- **推翻条件**：出现"多实例同时写同一个库"或"需要保留用户历史数据做迁移" → 换 Postgres，只改 `DatabaseConfig`。

## D24 SSE 的三个必要细节（都不是可选项）
- **背景**：M2 实测踩到两个真问题，第三个是设计决定。
- **选择**：
  1. **连上先发一帧注释 `:connected`**。不发的话，一个刚建好、还没有事件的任务会让响应头一直不出去，浏览器卡在"连接中"（实测：排队中的任务，8ms vs 永远等不到）。
  2. **订阅先于回放**。反过来做，回放与订阅之间产生的事件会凭空消失；先订阅最坏只是收到一条重复的，前端按 `seq` 去重即可。
  3. **取消也发终态事件**（复用 `job.failed`，`status:"cancelled"`，`synthetic:true`）。只关流不给结论，页面会停在"运行中"直到用户手动刷新。
- **推翻条件**：换成 WebSocket 时第 1 条不再需要，第 2、3 条照样成立。

## D25 账号登录校验：接口先就位，但**如实回答"没验证"**
- **选择**：`AccountProbe` 是接口，现在的实现 `UnavailableProbe` 直接返回 `VERIFY_SKIPPED`，附带一句"还没有接通真实登录校验（M1b 待做）"。返回体里 `ok=true` 但 `verified=false`。
- **为什么**：假成功比"不验证"危险得多——用户会以为密码存对了，等真跑任务时才发现是错的，而那时可能已经半夜排队等了两小时。所以宁可显示"没验证"。
- **前端义务**：`ok=true / verified=false` 必须和"验证通过"显示得不一样（见 docs/API.md §2）。
- **推翻条件**：M1b 接上真上游登录后，新写一个 `UpstreamLoginProbe implements AccountProbe`，上层一行不用改。
- **后续**：D31 之后 `AccountProbe` 只服务 `login-check`，"保存前先验"的分支已不存在。
## D26 模块推进顺序：前端页面 → 对齐接口 → 后端实现
- **选择**：每个业务模块先做前端页面（数据可以是页面内演示数组），页面定稿后据页面反推接口契约，最后写后端。
- **为什么**：页面是产品决定的载体。先写后端等于先猜产品形态；先做页面则把"改错"的成本压在模板层，而不是数据库层。演示数据还能让人提前发现流程问题。
- **落地**：`COLLAB.md` §4.1，作为阶段门的一部分。M2 就是照这个顺序走的——前端六页先定稿，`docs/API.md` 的字段与状态照着页面来，然后才写后端。后续模块继续照此执行。
- **例外**：无页面对应的纯后端能力（worker 桥）先定契约文档再实现；修 bug 不受限。
- **推翻条件**：某个模块的页面强依赖后端才能看（例如必须真实数据的图表），则该模块可先出接口骨架。

## D27 不做需求外的「顺手美化」
- **选择**：只实现需求写明的能力，不擅自加过渡动画、自动保存之类的附加效果。
- **为什么**：收益与风险不对称。已发生事故——未经要求给路由切换加 `<Transition mode="out-in">`，而账号页是多根节点组件，导致切换后整页白屏。锦上添花换来的是整页不可用。
- **落地**：`COLLAB.md` §4.2。想加先说，等确认再动。
- **推翻条件**：无。这条不随时间放松。
## D28 非 Docker 用户走安装包（jpackage），两条交付路径并行
- **背景**：目标用户是"下载压缩包就能用"的人，不能假设他们装了 Docker。而当前没有 Docker 就得自己装 Java 21 + Python 3.13，等于劝退。
- **选择**：**jpackage 生成 Windows 安装包（exe）**，自带裁剪过的 JRE 与便携版 Python，用户装一次，之后双击图标即用。Docker 那三条路径保留，给会用的人。
- **安装包里装什么**：
  | 组件 | 来源 | 约体积 |
  |---|---|---|
  | 裁剪 JRE | `jlink`（java.base / java.sql / java.naming / jdk.crypto.ec 等） | 45 MB |
  | 便携版 Python 3.13 | python.org embeddable zip | 15 MB |
  | 上游 Python 依赖 | `pip install --target`（lxml 有 win_amd64 wheel） | 35 MB |
  | 后端 jar | `mvn package` | 25 MB |
  | 前端 dist | **打进 jar 的 `static/`**，省掉 nginx | 1 MB |
  | 上游代码 + 字体表 | `fetch-upstream` 拉取 | 4 MB |
- **关键改动**：
  1. 后端要能托管前端静态资源（pom 里把 `frontend/dist` 拷进 `src/main/resources/static`），变成一个进程一个端口。
  2. 启动时探测空闲端口并自动打开浏览器（8080 常被占）。
  3. 数据目录放 `%LOCALAPPDATA%\SuperStar`，**不能放安装目录**（Program Files 只读）。
- **已知风险**：
  - **未签名的 exe 会被 SmartScreen 拦**。要么买签名证书，要么在下载页写清"更多信息 → 仍要运行"。
  - Python embeddable 默认不加载 `site-packages`，要在 `python313._pth` 里加依赖目录。
  - 安装包整体约 120–140 MB，比 Docker 镜像小一点但也不算轻。
- **推翻条件**：用户群实际都会用 Docker → 砍掉安装包，节省一次打包链路维护。
## D29 砍掉 Docker 交付线，只保留 Windows 安装包
- **选择**：不再维护 `deploy/` 那套容器交付，项目只提供一条用户能走的路径——Windows 安装包（D28）。原 7 个文件移到 `.archive/docker-deploy/`（已 gitignore），不再出现在项目树里。
- **理由**：上游项目本身就有 Docker 使用教程，我们再复制一遍不产生新价值，却多出一条要长期维护、要每次发版验证的链路。
- **一处必须说清的区别**：上游的 Dockerfile 是"跑一次脚本就退出"的一次性容器（`ENTRYPOINT python3 main.py -c /config/config.ini`），我们的三条 Dockerfile 是"nginx + Java + Python"常驻服务。**两者不等价**——砍掉的是"我们自己做容器交付"，而不是"上游能替代我们的容器"。
- **代价**：想"NAS 上常驻、多设备访问"的用户没有交付路径了。安装包是 Windows 桌面程序，关程序就停，也不支持手机连。
- **仍然可行**：源码本身在任何有 Java 21 + Python 3.13 的机器上手动起就能跑，只是不算产品化交付。
- **推翻条件**：出现明确的 NAS / 常驻需求 → 用 `.archive/docker-deploy/` 里的 app 与 web 两份 Dockerfile 重建，半天工作量。
## D30 前端打进 jar，后端直接托管——不再需要任何静态服务器
- **改动**：前端 `dist` 在 `mvn package` 时拷进 jar 的 `static/`（`pom.xml` 的 `<resources>`），
  后端新增 `SpaWebConfig` 把 `classpath:/static/` 当静态资源发出，并对非 `/api/**` 的未知路径回退到 `index.html`。
- **为什么**：D29 已经砍掉容器交付，只剩 Windows 安装包。**安装包里绝不该再塞一个 nginx**——
  多一个进程、多一份配置、多一个端口、多一个 SSE 代理缓冲的坑（必须 `proxy_buffering off`）。
  一个 java 进程同时供界面和接口，是唯一合理的形态。
- **顺带**：D10 里"all-in-one = nginx + JRE + Python"的拆法随之失效，那条仅作历史说明保留。
- **实测**（单 jar 直接跑，端口 18082）：
  | 请求 | 结果 |
  |---|---|
  | `/` | 200 HTML |
  | `/accounts` | 200 HTML（SPA 回退生效，刷新不 404） |
  | `/api/health` | 200 `{"status":"ok"}` |
  | `/api/does-not-exist` | **404 JSON**（修复前是 500） |
  | `/actuator/health` | 200 `{"status":"UP"}` |
- **顺带修掉一个 bug**：Spring 6.1 对"既不是接口也不是静态文件"抛的是 `NoResourceFoundException`，
  原先掉进 `handleUnexpected` 兜底被报成 500。已加专用处理器返回 404，语义才对。
- **推翻条件**：将来真要挂公网/多用户 → 那时才需要反向代理、HTTPS 终止、静态资源缓存，届时重新引入。

## D31 去掉 `POST /api/accounts/verify`：新增账号不再先试一次登录
- **选择**：删掉 `POST /api/accounts/verify` 与 `VerifyRequest`；`AccountService.verify` 收紧为 private，只由 `verifyStored`（login-check）调用。前端"添加账号"直接 `POST /api/accounts`，保存后如实提示"这次没有校验密码"。
- **为什么**：那条链路的唯一意义是"存之前先问一句能不能登录"。M1b 之前 `UnavailableProbe` 恒回 `VERIFY_SKIPPED`，所以它必然是一次注定放行的往返——占一次点击、一次等待，换不到任何信息；而它真正能提供的价值（真登录）本来也不该挡本地保存（D21 第 1 行、D25）。
- **代价**：加账号时输错密码不会被当场拦下。补救是列表里的"测试登录"——它用库里已存的凭证去试，语义更准（编辑时不回显密码也能用）。
- **推翻条件**：M1b 接上真上游后，如果希望"存之前先验、验不过就不存"，重新加回端点并在 `create` 前调用；`AccountProbe` 接口没动，加回成本是一个 Controller 方法 + 一个 DTO。

## D32 错误返回统一成 RFC 9457（problem+json），但**不带 `type` 网址**
- **选择**：全后端（账号/任务/设置/总览/系统，以及框架级 404/405）的错误返回体统一为 `application/problem+json`：
  ```json
  { "title": "Conflict", "status": 409, "detail": "「主账号」还有任务没结束…", "code": "ACCOUNT_BUSY", "raw": null }
  ```
  - `title` / `status`：由 Spring 按状态码生成（标准做法）。
  - `detail`：这一次具体怎么回事，可直接显示给用户。
  - `code`：**机器码，前端真正用来分支的字段**（扩展成员）。
  - `raw`：上游原文或额外线索（扩展成员），可能为 null。
- **为什么统一**：原来 `{"error":{...}}` 是我们自造的壳，好处只是"套一层将来能加 traceId"；坏处是每个新占位方案都得自己定。problem+json 是 HTTP 层的既有标准，Spring 6 原生支持（`ProblemDetail` 类 + `ProblemDetailJacksonMixin`），日志/网关/OpenAPI 都认识它，未来接第三方不用解释格式。
- **为什么不发 `type` 网址**：`type` 要求一个指向"这类错误是什么"的网址，等于长期维护一个错误码文档站；漏更新就是死链，比没有更糟。RFC 9457 允许 `type` 缺席（默认 `about:blank`）——实际报文里 Spring 会显式写 `"type":"about:blank"`，这是**标准哨兵、不是链接**，看到它等于看到"没有类型网址"。既然它缺席/等于 about:blank，`title` 就该是 HTTP 状态短语，正好是 Spring 的默认行为，不需要我们自己编短标签。**除此之外完全按标准**，没有第二处偏离。
- **偏离说明（有意，且只此一处）**：多数实现会把业务错误也塞进 `type` URI 空间；我们改用扩展成员 `code` 承担区分职责。前端分支只准看 `code`，不要靠解析 `title` 或 `detail` 的文案。
- **代价**：错误体多两个键；前端解析从"认 `error` 壳"改成"读顶层字段"（已改在 `frontend/src/api/client.ts` 一处）。
- **推翻条件**：要对外开放 API 并出错误码文档时 → 补 `type`（指向那份文档的锚点），其余不动。

## D33 按功能分包；出入参放各自功能包的 `dto/` 子包；`web/` 只放控制器
- **背景**：原来混了两套规矩——领域对象按功能放（`account/Account`），出入参却全堆在 `web/dto`；同时
  `VerifyOutcome` 留在 `account/`、`HealthStatus` 落在 `web/` 根、`Meta` 与 `DirectoryPick` 写成控制器的嵌套 record。
  同一个问题有四种答案，新读者会以为 `VerifyOutcome` 是领域对象，其实它只活在 HTTP 层。
- **选择**（一句话）：**领域对象在功能包根；出入参在该功能包的 `dto/` 子包；`web/` 里只有控制器。**
  - `account/dto/`：AccountView / CreateAccountRequest / UpdateAccountRequest / VerifyOutcome
  - `job/dto/`：JobView / CreateJobRequest
  - `report/dto/`：OverviewView
  - `system/dto/`：Meta / HealthStatus / DirectoryPick
  - `job/JobRepository.JobWithAccount` 保持嵌套：它是某个查询的投影，不是对外形状，也不会被别处用。
- **为什么这样分**（而不是建 `entity/` 或 `model/` 大包）：
  1. 改一个功能只在一个包里动手。给账号加字段，要动的都在 `account/` 与 `account/dto/`，不用跨四个包。
  2. **"能不能出网"变成一眼可查**：`Account` 带密码、`AccountView` 不带；规则被目录强化，而不是靠自觉。
  3. 这里没有"必须集中"的技术约束：用 JdbcTemplate 手写 SQL + `record`，没有 JPA 的 `@EntityScan`、没有 MyBatis 的 mapper 扫描。
  4. 没有公共实体池，就没有"A 模块顺手 new 一个 B 模块实体"的诱惑，依赖方向保持单向（`job → account → common`）。
- **后续1（同次改动）**：`@Service` 也单独进 `<模块>/service/`（AccountService / JobService / OverviewService / SettingsService）。判据是**注解**而不是类名：`JobQueue`、`JobSpecWriter`、`CredentialCipher` 这些是 `@Component` 技术组件，留在模块根。
- **后续2（同次改动）**：根包 `web/` 也取消了——控制器搬进 `<模块>/web/`（`account/web`、`job/web`、`report/web`、`setting/web`、`system/web`）。理由同上：改一个模块的接口不该跨到另一个包去找控制器。`common/ApiExceptionHandler` 例外，它是全局错误翻译，不属于任何模块。
- **代价**：包变多（多 4 个 `dto` 子包 + 5 个 `web` 子包）；跨包 import 多一行。
- **推翻条件**：引入 JPA/MyBatis、或实体数量涨到需要统一注解扫描时 → 那时才建 `entity/`，并同步改本文件与 `BACKEND_STRUCTURE.md` 的包树。

## D34 数据访问层改用 MyBatis Mapper（SQL 写在 mapper 接口里）
- **选择**：删掉手写的 `AccountRepository` / `JobRepository`（JdbcTemplate + RowMapper），
  改成 `<模块>/mapper/` 下的 MyBatis 接口：`AccountMapper`、`JobMapper`。
  SQL 直接写在接口方法上（注解 + Java 文本块），不另放 XML——这个项目的 SQL 都很短，多一个文件反而难找。
  方法名与改造前**保持一致**，调用方只换类型不换名字。
- **为什么换**：
  1. **动态查询不再拼 Java**。以前 `find(status, limit)` 用 if 拼两段 SQL；现在一条 `<where><if test="status != null">`。加筛选条件只改 SQL。
  2. **少一层样板**：不再需要为每张表手写 `RowMapper`（5 处），列名转驼峰由配置统一处理。
  3. **SQL 更集中**：某个模块碰哪张表，看 `<模块>/mapper/` 就够。
- **换的代价（都是实测踩到的）**：
  1. **record 不能靠 setter 填值** → 必须开 `argNameBasedConstructorAutoMapping`，并要求编译保留参数名（`-parameters`，Spring Boot 父 POM 已默认开）。
  2. **自定义类型要写处理器**，否则报错在运行期才出现：
     - `Instant` ↔ TEXT（不用自带的 TIMESTAMP 版，避免时区来回转）
     - `List<String>` ↔ 逗号串（`course_list` 列）
     - `Path` ↔ TEXT（`work_dir` 列；漏了这条会报 `Cannot cast String to Path`）
  3. **自增 id 不能用 `useGeneratedKeys`**（那是给可变对象回填的）：改成"插入 + `SELECT last_insert_rowid()`"，靠连接池只有 1 条连接保证读到自己的行。
  4. 多一层框架：报错信息里会出现 `mapped statement`、启动多一次 Mapper 扫描。
- **没跟着改的地方**：`setting/service/SettingsService` 仍直接用 JdbcTemplate（一张两列键值表、2 条 SQL，为它建 mapper 只是搬运），`store/SchemaInitializer` 的建表语句也留在原地（DDL 不是数据访问）。
- **验证**：接口冒烟 **26/26**（含建账号、建任务、SSE、取消、级联删除）；单测 16/16；真启动后每个 mapper 方法都被至少一条请求走过。（D35 删掉加密器后单测为 11/11）
- **推翻条件**：出现"SQL 需要 DBA 单独维护"或"多表 join 带大量可选条件"时，把 SQL 挪进 XML（接口不变，只加 `*Mapper.xml` + `mybatis.mapper-locations`）。

## D35 账号密码明文存库；数据目录移出项目目录
- **背景**：原方案（PLAN #7）是 AES-GCM 自加密，密钥由环境变量或首次启动生成后存在**同一个数据目录**里。
- **决定撤销原方案**，理由三条，按重要性排列：
  1. **它防不住主要威胁**。密钥就躺在密文旁边，"偷走数据目录"= 同时拿到保险箱和钥匙。真正被防住的只有"只拷走 `superstar.db`、没拷 `secret.key`"这一种情况。
  2. **它带来一个自造的故障**。密钥丢失/被替换/换机器时忘了搬，所有密码就解不开了，用户只能逐个重填。开源项目里这类支持请求没有尽头，而且远程帮不上。
  3. **复杂度换不到等价的收益**：多一个密钥文件、多一个 `SUPERSTAR_SECRET` 环境变量、多一条解密失败分支、多一个只测它的单元测试。
- **换来的是什么**：本项目只部署在用户自己机器上、只有他自己能读的那些文件；威胁模型里真正的对手是**误操作**（把目录打包发人、传网盘），不是本地提权。
- **因此配套三条硬措施**（只删加密不做这三条 = 真的变危险）：
  1. **数据目录默认移出项目目录**：Windows `%LOCALAPPDATA%\SuperStar`，其它系统 `$XDG_DATA_HOME/superstar`。项目目录里默认什么都没有，用户"打包整个文件夹"不会再带上密码。
  2. **数据目录里放提醒文件** `!请先读我-这里存着账号密码.txt`，启动时自动写回（用户删了也会再出现）。
  3. **三条老纪律不动**：不进日志（账号打码、密码一个字不打）、不进接口返回体（`AccountView` 无此字段）、不进 git（`data/` 与 `*.sqlite` 已在 gitignore）。
- **数据迁移**：没有。改的时候库里只有测试账号（`v1:` 开头的密文已随旧库一起删除），用户直接得到新库。
- **推翻条件**（任一成立就回到加密，届时必须同时解决密钥托管）：
  - 出现"多用户共用一台机器 / 服务器部署"的用法（那时文件权限不再是边界）；
  - 数据目录被允许放回同步盘或项目目录；
  - 用户明确要求"库文件被拷走也不该泄露"。
- **顺带影响**：`CreateAccountRequest` 的注释、账号页与设置页的说明文案都改成真话（原来写的是"加密保存/不会明文落盘"）。**UI 上说假话比不加密更糟。**

## D36 「同账号只跑一个」交给数据库保证；批量建任务与删账号加事务
- **背景**：原实现是"建任务前查一下这个账号有没有活跃任务，没有就插入"。检查与插入是两条语句，
  两个并发请求可能都通过检查 → 同一账号起两个 Python 进程（可能互踢会话）。文档里写着"同一账号只能跑一个"，
  代码却只是"大多数情况下成立"。
- **选择**：
  1. **数据库部分唯一索引**：`CREATE UNIQUE INDEX ux_job_active_account ON job(account_id) WHERE status IN ('QUEUED','RUNNING')`。
     只有"未结束"的行参与唯一性，任务一进终态就自动释放名额，不需要额外清理。
  2. 应用层那次 `hasActiveJob` 检查**保留**，但它只负责给出好懂的话（409 ACCOUNT_BUSY）；
     真正拦人的是索引——撞上约束时同样翻成 409，并说明"这次没有创建任何任务"。
  3. 建任务的整个批量加 `@Transactional`：一次请求带多个账号时，一个失败就整批不落库，
     不留"前两个建好了、第三个报错"的半截状态。
  4. 删账号的三步（事件 → 任务 → 账号）也加 `@Transactional`，同样的道理。
- **为什么用索引而不是"只加事务"**：事务只能保证**同一个 JVM 内**串行；索引把这条规则变成跨进程、
  跨实例的事实（哪天用户开两个后端指向同一个库也照样成立）。
- **一个实现细节**：起进程的动作改到 `afterCommit` 里做。任务线程第一件事就是回库把这行标成 RUNNING，
  事务没提交时它读到的是"还不存在"——单连接池下它恰好会等，但那是巧合，不该靠巧合。
- **升级处理**：建索引前先跑一条清理语句，把"同账号多条未结束任务"统一标成 FAILED。
  安全性来自"进程刚启动，那些任务对应的 Python 进程早就不在了"。
- **验证**：① 6 个并发请求打同一账号 → 恰好 1 个 201、5 个 409；② 绕过应用层直接往库里插第二条活跃任务
  → `UNIQUE constraint failed: job.account_id`；把任务标成 FAILED 后再插 → 成功（名额确实释放）；
  ③ 批量 [空账号 + 忙账号] → 409 且空账号名下 0 条；④ 两个空账号一次建两条 → 两条都 RUNNING（afterCommit 生效）。
- **推翻条件**：改成支持"同账号多开"（例如上游证实多进程不会互踢）→ 删索引即可，其它不动。


## D38 安装包改用 MSI（WiX 3.14），弃用 Inno Setup（2026-12-14）

- **背景**：Inno Setup 生成的安装包在本机双击即报 `Setup was unable to create the directory ...\Temp\is-XXXX.tmp / Error 5`。实测定位：本机 `%LOCALAPPDATA%\Temp` 对子进程建目录返回拒绝访问，Inno 与 Spring Boot 都死在同一个操作上（证据见 `docs/INSTALLER-ROOT-CAUSE.md`）。换安装盘无效，因为失败发生在"选择安装路径"之前。
- **选择**：改用 WiX 3.14 生成的 MSI。MSI 由 Windows Installer 解压 CAB 到目标目录，不经过用户 Temp，本机实测安装成功且 `%TEMP%` 零新增目录。
- **代价**：体积 137.6 MB（MSI 用 MSZIP，压缩率不如 LZMA）；WiX 需单独装到 `D:\WiX-Toolset-3.14`（解压版，无服务、无自启动）。
- **界面语言**：WixUIExtension 只内置 en-us。用 `-loc installer\msi\WixUI_zh_cn.wxl` 覆盖 118 条字符串，把向导改成中文；wxl 的 `Culture` 故意写 `en-us`，否则要补齐 Error0…Error1938 五百多条错误文案才能通过链接。许可协议用 ``\uN?`` 转义写进 RTF，Product 设 `Codepage="936"`。
- **换来**：卸载/修复/升级由 Windows Installer 负责，不再自写卸载器；`msiexec` 是系统签名进程，被安全软件拦截的概率低于自编安装器。
- **配套改动**：
  1. 镜像瘦身 938.3 MB → 284.8 MB（删 `Lib\site-packages` 659 MB 无关包，`numpy` 迁到顶层 `site-packages`）。
  2. 单入口 `SuperStar.exe`（C#，csc 编译）：起 java → 等健康 → 开浏览器 → 自己退出；不常驻。
  3. 后端新增页面会话与空闲退出：前端每 10 秒心跳，关页面发 close；无会话持续 5 秒即取消未结束任务并 `SpringApplication.exit`。仅 `--superstar.exit-on-idle=true` 时生效，开发时行为不变。
- **推翻条件**：需要中文安装界面或体积必须压到 100 MB 以下时，改用自解压 exe + 7za（LZMA2），或给 WiX 增加本地化 + 自定义解压动作。

## D37 文档职责收敛与状态核对（2026-12-13）

- 当前进度和验证记录统一维护在 HANDOFF.md，PLAN.md 只保留方案、协议和里程碑，README 作为入口。
- 保留既有决策编号与历史上游侦察，旧 Docker 路线由 D28/D29 取代，旧环境问题不作为现行前置条件。
- 本次仅修改文档，没有重新执行构建和测试。并发设置的生效说明、监听地址说明按现有源码纠正，相关实现问题留在 HANDOFF.md。
- 如果后续实现改变，更新对应契约和交接状态，同时追加必要的决策调整记录。

## D39 页面生命检测区分可见/隐藏会话，修复后台标签页误退出（2026-12-14）

- **现象**：用户停止任务后把页面放在后台一段时间再切回来，后端已经退出。
- **根因**：`IdleShutdown` 把所有会话一视同仁，30 秒没收到心跳就当成页面已关闭；前端 `session.ts` 只靠 `setInterval(10s)` 发心跳。浏览器会对后台标签页做定时器节流（Chrome 隐藏约 5 分钟后降到每分钟一次，冻结时完全不跑）甚至休眠标签页，心跳间隔必然超过 30 秒，于是隐藏页面被误判关闭、后端按空闲退出。任务详情页的 SSE 在任务结束后关闭，页面不再有其他网络活动，所以现象更容易在“停止任务后”出现。另外旧实现把 sessionId 存在 `sessionStorage`，刷新时新旧文档共用 id，旧文档晚到的 close 可能删掉新文档的登记。
- **选择**：会话记录增加 `hidden` 状态。前端监听 `visibilitychange`/`pageshow`/`focus`，切后台用 `keepalive` 发 `/api/session/hide`，切回前台立即 `/api/session/open`，心跳带上当前可见性；每个文档实例新生成 sessionId，不复用 `sessionStorage`。后端隐藏会话不按 `session-ttl-seconds`（30 秒）判死，改用 `hidden-session-ttl-seconds`（默认 86400 秒）兜底；可见会话逻辑不变，`close` 立即删除。
- **为什么不是只调大 TTL/心跳间隔**：调大到 2 分钟能覆盖一分钟一次的节流，但覆盖不了标签页冻结/休眠；按 SSE 连接数算存活又覆盖不了没有 SSE 的首页/账号页，且休眠标签页仍可能断开连接。
- **代价**：浏览器在页面隐藏时崩溃/被杀，后端要等 24 小时兜底才退出；正常关标签页/关窗口仍靠 `pagehide` 的 close 立即退出。
- **验证**：`SessionRegistryTest` 6 项；隔离 JAR 实测 `session-ttl-seconds=2`、`idle-grace-seconds=2` 时隐藏会话存活超过 8 秒、`close` 后退出、可见会话无心跳后退出；`npm run build` 通过。未在真实浏览器后台挂 5 分钟以上复现验证。
- **推翻条件**：浏览器厂商提供可靠的页面关闭/存活 API（如 Web Locks 在服务端可观测）时，可去掉隐藏兜底超时。

## D40 安装目录收进 app\ 子目录并补齐快捷方式图标（2026-12-14）

- **现象**：MSI 装完后安装目录根下平铺了 33 个 `.pyd` 和一批 dll / ico / python 文件，`SuperStar.exe` 混在里面很难找；用户反馈装完找不到桌面快捷方式。核对旧 MSI：Shortcut 表里确有桌面/开始菜单两项（本机 per-machine 安装也确实生成了桌面快捷方式），但启动器编译时没带 `/win32icon`，快捷方式只是默认的空白程序图标，辨识度很差。
- **选择**：`scripts\build-msi.ps1` 组装安装布局——根目录只放 `SuperStar.exe`，其余全部放进 `app\`，启动器改从 `app\` 解析 `runtime\bin\java.exe`、`app.jar`、`python.exe`、`service\worker.py`、`upstream`、`runtime\port.txt`；`main.wxs` 的 INSTALLDIR 挂到 `ProgramFiles64Folder`（per-user 时 Windows Installer 自动重定向到 `%LOCALAPPDATA%\Programs`），快捷方式组件写标准的 `DesktopFolder` / `ProgramMenuFolder`（由安装上下文重定向到当前用户或所有用户），键值根用 `HKMU`；新增 `MajorUpgrade AllowSameVersionUpgrades="yes"`；生成多尺寸 `installer\launcher\SuperStar.ico` 并用 `/win32icon` 内嵌进启动器。
- **踩过的坑**：WiX 3 的 `<Component><Condition>` 会写进 Component 表的 Condition 列（不是独立的 Condition 表，查询时别被误导）；`CommonDesktopFolder` / `CommonProgramsFolder` 不是 MSI 标准目录属性，写了会被解析成 TARGETDIR（实测 `E:\`），产生“组件已安装但快捷方式没出现”的假象——per-machine 要用 `DesktopFolder` / `ProgramMenuFolder` 自带的上下文重定向；`light.exe` 的 PDB 参数是 `-pdbout`，写 `-pdb` 会把后面当源文件报 LGHT0103；`scripts\*.ps1` 含中文时必须存成 UTF-8 with BOM（Windows PowerShell 5.1 否则按 GBK 解析报语法错）。
- **代价**：从旧包升级会换成新的安装位置（旧版在用户自选目录的文件随旧产品卸载一起清理）；同版本覆盖依赖 AllowSameVersionUpgrades。推翻条件：以后改单文件打包，或把默认改成 per-machine 时重写本条。


## D41 SSE 每个订阅者独立队列与发送线程，修复后台冻结页面卡死整条事件管线（2026-12-15）

- **现象**：用户反馈任务启动约 5 分钟后，页面日志停止滚动、进度条停止前进；Python 后端任务实际仍在运行（不是被暂停）。
- **根因**：旧实现 `JobEventHub.publishRaw` 在 `EventTailer` 线程上同步调用 `SseEmitter.send`。Chromium 会把隐藏约 5 分钟的后台标签页冻结，页面不再读取 SSE 连接，TCP 接收窗口收满后 `send` 一直阻塞；`EventTailer` 线程被卡住之后：`events.jsonl` 不再被读取、`job_event` 不再落库、`job.progress` 停更、同一任务的其他页面也收不到事件；worker 退出后终态行读不到，`JobQueue` 收尾的 `tailer.drain()` 也会卡在同一个 `send`，任务永远停在 RUNNING。另一个 `SseEmitter.send` 的调用点是 `JobQueue.onEvent` 本身（同一线程），一个被冻结的页面足以拖垮整个任务。
- **复现证据**：本地探针用原生 TCP 连上 `/api/jobs/{id}/events` 后暂停读取模拟冻结页面，假上游每秒写日志+进度。旧 JAR 下：`dbEvents` 停在 904、另一个正常读取的 SSE 客户端停在 889 条，而 worker 的 `events.jsonl` 继续增长到 12003 行，任务状态一直是 RUNNING；隔离环境停掉连接才恢复。这说明事件管线（而非任务进程）被阻塞。
- **选择**：
  1. `JobEventHub` 中每个订阅者有一个有界队列（默认 1024 帧，容得下 connected + 最多 500 条历史回放）和独立守护发送线程，emitter 的写操作只在该线程执行；`publish`/`complete`/`abort` 只在锁内非阻塞入队。
  2. 队列堆满的慢订阅者从广播名单移除并断开（`completeWithError`）；页面恢复后 EventSource 自动重连，从最近 500 条历史回放 + 前端的 `seq` 去重里补齐最新进度。
  3. 历史回放加载与实时订阅登记放在同一把锁里（`JobController.events` 传入 `() -> jobMapper.findEventRaw(id, 500)`），保证回放→实时之间不漏事件；顺序严格为 connected → 历史 → 实时 → 终态。
  4. 终态事件入队后 `complete` 通过 `COMPLETE` 哨兵让发送线程排空队列再 `emitter.complete()`；队列已满则直接断开等重连回放。
  5. 前端 `JobDetailView`：收到终态事件主动关闭 EventSource（原实现注释说会关、实际没关，导致服务端关流后 EventSource 反复重连回放）；`visibilitychange` 切回可见 / `pageshow` 从 bfcache 恢复时刷新任务状态并重建事件流，重置 `now` 计时。
- **代价**：每个打开的详情页多一个空闲守护线程（等队列的 take 阻塞）与最多 1024 帧内存；队列满时被断开的页面重连会重新收最多 500 条历史，由前端 seq 去重。被冻结的页面在浏览器层面仍然不会在后台刷新（这是浏览器行为），但后端事件管线、落库、进度、其他页面和任务终态不再受影响，切回前台时页面会立刻补齐。
- **验证**：新增 `JobEventHubTest` 4 项（publish 非阻塞 + 慢订阅者驱逐；健康订阅者不受影响；回放→实时→终态顺序；满队列 complete 不阻塞），Maven 23/23；`npm run build` 通过；修复后同一暂停读取探针：`dbEvents` 持续增长到 12005，健康订阅者持续收到事件，任务在 16 秒正常变为 SUCCESS，新订阅者回放 500 条含终态；安装版 `app.jar` + `app\runtime\bin\java.exe` 同样通过。未验证真实 Chromium 后台冻结 5 分钟以上再切回（本机 Edge CDP 在受限会话里起不来），但阻塞机制与修复由探针直接验证。
- **推翻条件**：改用 WebSocket 或消息队列时重新评估；届时仍需保证慢客户端写操作与事件读取线程解耦。
