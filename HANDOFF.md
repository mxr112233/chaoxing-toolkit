# 交接说明

> 新会话从这里开始读。目标：**不读历史对话也能接上进度**。
> **改任何代码，必须在同一次改动里更新对应文档**（COLLAB §3.2）——这个文件排在第一个，就是因为它最容易过时。
> 交接时间：M2 后端核心与前端接线完成、**前端已打进 jar 单端口托管**（D30）、容器交付线砍掉（D29）之后。

## 0 一句话说清项目

把 `github.com/lispringing/SuperStar`（一个 Python 刷课脚本）包装成**自托管的本地 Web 应用**：前端 Vue3 + daisyUI，后端 Spring Boot，中间一层 Python worker 驱动上游代码。目标是让用户「下载后打开本地端口就能用」，而不是改配置文件 + 传 GitHub Actions。

## 1 必读文件（按这个顺序）

| 文件 | 内容 |
|---|---|
| `COLLAB.md` | 协作规矩、硬边界（红线）、阶段门 |
| `PLAN.md` | 总体架构、worker 协议、里程碑 M0–M4 |
| `docs/DECISIONS.md` | **30 条已定决策**（D21–D25 是 M2 期间定的；D26/D27 是流程约束；D28–D30 是交付与打包），每条带「为什么」和「推翻条件」 |
| `docs/API.md` | **后端接口契约（M2 已实现）**，前端接线只看这一份 |
| `docs/BACKEND_STRUCTURE.md` | 后端包结构与一次任务的完整数据流（已按实际代码更新；分包规则见 D33） |
| `docs/CODE_STYLE.md` | Rust 味 Java（不可变 / 显式错误 / 无 Lombok）+ 注释规范 |
| `docs/OPEN_SOURCE.md` | 实际引用的开源项目登记 |
| `RECON.md` | 上游代码侦察报告（模块地图、可观测性现状） |

## 2 当前进度

### 已完成并验收

- **M0 后端骨架**：Spring Boot 3.3.5 / JDK 21，`GET /api/health`。
- **M1a worker 桥**：`service/worker.py` 把 job-spec 变成 config.ini、拉起上游、把日志与进度写成 `events.jsonl`。假上游 3/3 通过。
- **M2 后端核心（本轮完成）**：
  - 账号：CRUD + 去重/串行冲突 + 删账号级联删任务。**密码明文存库**（D35），只走"进库"和"进 job-spec.json"两条路，接口返回体里没有这个字段。
  - 任务：队列（全局同时 2 个进程）+ 状态机（QUEUED→RUNNING→SUCCESS/FAILED/CANCELLED）+ 取消（杀进程树）+ 同账号串行（409）。
  - worker 桥：`ProcessBuilder` 起进程、`EventTailer` 按字节跟随 `events.jsonl`、退出码判定终态、失败带 stderr 末段。
  - SSE：先订阅后回放、首帧 `:connected`、终态后关流（D24）。
  - 其他：总览 `/api/overview`、设置 `/api/settings`、系统目录选择框 `/api/system/pick-directory`、启动恢复（把上次没跑完的任务标失败）+ 超期事件清理。
  - **验证**：单元测试 11/11（并发规则 / 事件跟随；原来还有 5 条测凭证加解密的，随 D35 一起删了）；接口冒烟 **26/26**（`scripts/api-smoke.mjs`，假上游真跑一遍，含取消杀进程、进程数回落 0）。
- **D35 落地：账号密码改明文，数据目录移出项目**（这一版的实际改动清单，便于新会话对照）
  | 动作 | 位置 |
  |---|---|
  | 删除 | `account/CredentialCipher.java`、`test/.../CredentialCipherTest.java`（连同上轮留下的 5 条加解密测试） |
  | 字段/列改名 | `Account.passwordCipher` → `password`；`account` 表 `password_cipher` → `password` |
  | 去掉加解密 | `AccountService`（建/改账号直接存明文，`credentialsOf` 直接取库里的值）、`AccountMapper`、`SchemaInitializer` |
  | 新增 | `store/DataDirectoryNotice.java`：启动时在数据目录写 `!请先读我-这里存着账号密码.txt`（删了会再写回） |
  | 默认路径 | `AppProperties.defaultDataDir()`：Windows `%LOCALAPPDATA%\SuperStar`，其它系统 `$XDG_DATA_HOME/superstar`；`application.yml` 里 `data-dir` 默认留空 |
  | 前端文案 | 账号页与设置页原本写着"加密保存/不会明文落盘"（假话），已改成实话 + 提醒别外发目录 |
  | 文档 | `PLAN.md` #7 与数据模型、`docs/DECISIONS.md` D35、`docs/BACKEND_STRUCTURE.md`、`docs/API.md`、`COLLAB.md` 硬边界第 5 条、`docs/CODE_STYLE.md` 示例 |
  | 数据 | `backend/data/`（`v1:` 密文测试库）已删除；**没有写迁移代码**，下次启动生成全新明文库 |

- **并发正确性（D36，本轮完成）**：「同账号只跑一个」从应用层检查升级为**数据库部分唯一索引**；建任务（多账号批量）与删账号（事件→任务→账号）加事务；起进程挪到 `afterCommit`。
  实测：6 个并发请求打同一账号 → 恰好 1 个成功、5 个 409；绕过应用层硬插第二条活跃任务被数据库拒绝；终态后名额自动释放；两个空账号一次建两条都能跑起来。
- **前端六个页面接真接口（本轮完成）**：六个页面全部改成调 `/api/*`，页面内不再有任何演示数据；调用层集中在 `frontend/src/api/{client,types}.ts`（页面里不许出现裸 `fetch` / `EventSource`）。
  - 账号页：**直接保存，不再先验一次**（D31 已删 `POST /api/accounts/verify`）；"测试登录"走 `/{id}/login-check`，`verified=false` 单独提示（D25）；停用开关、删除二次确认。
  - 总览页：一次 `/api/overview` 拿全，四个数字直接用后端算好的值。
  - 设置页：并发/倍速/日志/章节没开放时怎么办真读写；数据目录只读 + `/api/system/pick-directory`；题库/通知存成 JSON（**还没接进 ini，见下**）。
  - 任务列表：状态筛选走服务端 query；排队中的行只能进详情取消。
  - 新建任务：账号来自接口，**课程 ID 手填**（没有课程列表接口），D19 规则前后端各执行一次。
  - 任务详情：SSE 实时日志（暂停=只停自动滚动）、任务点列表由 `task.progress` 累积、取消走接口。
  - **构建门禁**：`npm run build:sandbox` 退出码 0（37 modules，dist 12 个产物含 `client-*.js`）。M2 期间补了降级链路的 `import.meta.env` 预替换（D15 维护清单）。
- ~~**deploy/ 七件套（Docker 交付线）**~~：**已砍掉**（D28/D29）。原 7 个文件移到 `.archive/docker-deploy/`（gitignore），不在项目树里。交付路径只剩 Windows 安装包一条。
- **前端打进 jar，后端托管界面（D30，本轮完成）**——不再需要任何静态服务器：
  - `backend/pom.xml` 的 `<resources>` 在 package 时把 `../frontend/dist` 拷进 jar 的 `static/`；前端没构建过时 Maven 跳过，不影响只跑后端。
  - 新增 `backend/config/SpaWebConfig.java`：命中 `classpath:/static/` 的文件就发文件，对不上且不属于 `/api/**` 就回退 `index.html`（history 路由刷新不 404）。
  - **顺带修掉一个 bug**：Spring 6.1 对"既不是接口也不是静态文件"的路径抛 `NoResourceFoundException`，原先掉进 `handleUnexpected` 兜底被报成 **500**，现已加专用处理器返回 **404** JSON。
  - **实测**（单个 jar 直接跑，端口 18082）：
    | 请求 | 结果 |
    |---|---|
    | `/` | 200 HTML |
    | `/accounts` | 200 HTML（SPA 回退生效） |
    | `/api/health` | 200 `{"status":"ok"}` |
    | `/api/does-not-exist` | **404**（修复前 500） |
    | `/actuator/health` | 200 `{"status":"UP"}` |
  - jar 体积 37.7 MB，`BOOT-INF/classes/static/index.html` 确认在内。

### 没做 / 待验证

| 项 | 状态 |
|---|---|
| M1b 接真上游 | 缺用户的学习通测试账号；`AccountProbe` 现在如实返回 `VERIFY_SKIPPED`（D25） |
| 课程列表接口 | 没有。自动拉课程要登录上游（M1b）；现在新建任务只能手填课程 ID |
| 题库/通知接进上游 ini | 设置页已经把两条 JSON 存成**上游的键名与取值**（D21⑤），`ini_writer` 原样透传、映射表已删。**还差一步**：`JobSpecWriter` 目前只把这两块塞进 job-spec，而建任务时的 spec 里确实带上了——也就是说链路已通，但**没在真上游上验证过**（缺 M1b 测试账号） |
| 硬杀进程会留下孤儿 Python | 已知缺口。正常退出会杀干净（`@PreDestroy`），但 JVM 被强杀时子进程可能存活，而库里没有存 pid，下次启动只能把任务标成 FAILED、杀不掉那些进程。要补的话：建任务时把 pid 落库，启动时按 pid 清理 |
| toast、骨架屏 | 未做 |

## 3 环境坑（不踩这些会浪费一整天）

| 现象 | 原因 | 解法 |
|---|---|---|
| Maven 报 `AccessDeniedException: ~/.m2/repository` | 沙箱不许写用户目录 | 命令必须带 `-s E:\超星小工具\maven-settings.xml` |
| npm 报写日志/缓存失败 | 默认缓存目录在沙箱外 | 命令必须带 `--cache E:\超星小工具\.tmp\npm-cache` |
| `npm run build` 报 `spawn EPERM` | 沙箱禁止带管道 stdio 的子进程 | 用 `npm run build:sandbox`；正式机器/CI 用标准命令 |
| `git clone` / `curl` 报 `schannel SEC_E_NO_CREDENTIALS` | 本机 TLS 中间代理 | 用 Node 的 https（`rejectUnauthorized:false`）；`fetch-upstream.py` 支持 `SKIP_TLS_VERIFY=1` |
| PowerShell 重定向的日志读出来是 `c o m m a n d` | `*>` 写 UTF-16 | 用 PowerShell 自己读，或让 Node 按 `utf16le` 解析 |
| 本机 8080 被 IDE 的 CEF 占用 | 见 D13 | 本机验证一律 `--server.port=18xxx` |
| 启动报 `AccessDenied`、数据目录建不出来 | 沙箱不许写 `%LOCALAPPDATA%` 等用户目录 | 验证时把环境变量指到工作目录内：`$env:LOCALAPPDATA='E:\超星小工具\.tmp\fakeLocalAppData'`，**代码路径完全一样**；真机上不用管 |
| 起 java -jar 后 `curl` 打不通 | 进程还没起完 | 起完等 `/api/health` 返回 200 再发请求（实测约 4 秒） |

**Java 21.0.12 / Maven 3.9.16 / Node 24.21.0 / Python 3.14.7 已装。Docker 装了但没启动——已经不影响了，容器交付线已砍（D29）。**

## 4 目录职责

```
E:\超星小工具\
├─ COLLAB.md / PLAN.md / RECON.md / upstream.lock   根级文档与上游版本锁
├─ maven-settings.xml        把 Maven 本地仓库指到工程内（沙箱必需）
├─ docs/                     决策、接口契约、后端结构、代码风格、开源登记
├─ backend/                  Spring Boot：M2 核心已实现（见 docs/BACKEND_STRUCTURE.md）
├─ frontend/                 Vue3 + daisyUI（六页面，正在接真接口）
├─ service/                  ★唯一碰上游边界的 Python 适配层
│   ├─ worker.py             单任务入口：spec → ini → 跑上游 → events.jsonl
│   ├─ events.py             JSONL 事件发射器（带 fsync）
│   ├─ ini_writer.py         job-spec → config.ini
│   └─ tests/run_checks.py   三条硬约束的回归检查
├─ scripts/
│   ├─ fetch-upstream.py     按 upstream.lock 拉上游到 vendor/
│   └─ api-smoke.mjs         后端接口冒烟（26 项，不需要真账号）
├─ vendor/upstream/          上游代码落地处（gitignore，仓库不含上游代码）
└─ .archive/docker-deploy/   已停用的容器交付（D29 砍掉），仅备查，不在项目树里
```

**注意：项目里已经没有 `deploy/` 目录了。** 前端构建产物在 `mvn package` 时进 jar，界面和接口由同一个 java 进程从同一个端口提供。

## 5 关键契约（动这些之前先想清楚）

1. **worker 协议是前后端唯一硬契约**：Java 写 `job-spec.json`，worker 写 `events.jsonl`（一行一个 JSON，逐条 fsync）。stdout/stderr 是上游的自由活动区，**后端不解析**。
2. **进度靠正则**：`api/process.py:57` 的 `当前任务: {name} |####| 42%  01:20/03:10` 格式固定，`service/worker.py` 的 `PROGRESS_RE` 跟着它。上游改文案要同步改正则。
3. **配置全走 ini**：`main.py:181-187` 证明 `-c` 与 `-u/-p/-l` 互斥。
4. **stdin 必须重定向到 devnull**：`main.py:199-200` 缺账密会走 `input()`，容器里会永久挂起。Java 侧关掉子进程 stdin，worker 侧再 dup2 一次（两道保险）。
5. **一任务一工作目录**：上游把 `cookies.txt`、`cache.json`、`chaoxing.log` 写成相对路径，共用目录必然串号。
6. **事件流强制 UTF-8**：Windows 默认 GBK 写重定向 stdout，正则读出来是乱码（已修，别改回去）。
7. **错误返回统一 problem+json**（RFC 9457，D32）：`{title,status,detail,code,raw}`，**前端只准用 `code` 分支**、`detail` 显示、`raw` 折叠；不带 `type` 网址。
8. **SQL 只在 `<模块>/mapper/` 里**（MyBatis 注解式，D34）。三个自定义类型处理器（Instant / List<String> / Path）注册在 `config/MyBatisConfig`，新增字段类型要先加处理器，否则错误要到运行期才暴露。
9. **SSE 数据体是 text/plain 的一行 JSON 原文**：不是 `application/json`（否则 Spring 会把字符串再序列化一层），前端自己 `JSON.parse`。
8. **前端由后端托管，只有一个端口**（D30）：`SpaWebConfig` 负责静态资源与 SPA 回退。**新加页面不用改这里**；但如果将来加了新的同源静态目录或要排除某类路径，改的是这个文件的 `isApiPath` 判断。

## 6 写死的产品规则

| 规则 | 值 | 依据 |
|---|---|---|
| 章节并发 | **1–8**，默认 4 | 实测 8 并发 + 2 倍速第二天进度被平台清零 |
| 并发 > 6 | **禁用 2 倍速**，自动降回 1.5 | 同上。服务端 `ConcurrencyRules` 才是防线，前端只是体验 |
| 同账号并发 | **1**（第二个直接 409） | 多开等于多登录一次，可能互踢会话 |
| 登录口令 | **无**。默认只监听 127.0.0.1 | 本机自用（D17/D18） |
| 安卓端 | PWA，**决策全部推迟** | 先把 PC 做好（D14） |

## 7 下一步（按顺序）

> **两条硬性流程约束**（`COLLAB.md` §4.1 / §4.2）：
> 1. 每个模块**先出前端页面 → 据页面反推接口契约 → 再写后端**。不许先写后端再让页面迁就。
>    例外：无页面对应的纯后端能力（worker 桥）先写契约文档。
> 2. **不做需求外的"顺手美化"**——已经因为擅自加路由过渡动画导致整页白屏一次。想加先说。

1. **在浏览器里把主链路手点一遍**：接线完成、构建通过、静态托管已验证（D30），但**没人用浏览器走过"加账号 → 建任务 → 看日志 → 取消"**。现在只需要一个命令：打完 jar 后 `java -jar` 起起来，浏览器开 `http://127.0.0.1:18xxx`，界面和接口都在同一个端口上（见 §9）。
2. **M1b 真上游联调**：需要一个学习通测试账号。接上后 `AccountProbe` 换成真实现，课程列表才有接口。
3. 题库/通知在真上游上验证一次：链路已通（设置页存 JSON → `JobSpecWriter` 塞进 spec → `ini_writer` 原样透传），但没在真上游跑过。
4. **Windows 安装包**（D28）——前端打进 jar **这一步已完成**（D30），剩下的：
   - 启动时探测空闲端口 + 自动打开浏览器（8080 常被占）
   - 数据目录默认落到 `%LOCALAPPDATA%\SuperStar`（不能写安装目录）
   - `jlink` 裁 JRE（`jlink` / `jpackage` 在 JDK 21 里已经装好）
   - 组装便携版 Python 3.13（embeddable + `pip --target`；记得改 `python313._pth`，否则 `import lxml` 直接失败）
   - `jpackage` 出 exe
   - **这条链路一次都没跑过**，预计第一次会踩 wheel 兼容与 `._pth` 两个坑

## 8 等用户决策（都不阻塞当前工作）

原来 §8 列的五个日志决策点，M2 期间已按 D21 的默认值落地（每条都可逆）。现在真正等你的只有：

1. **M1b 的测试账号**（一个你本人有权使用、可以随便跑的学习通账号）——没有它，登录校验、课程列表、真上游联调都动不了。
2. **LICENSE 怎么处理**（PLAN §13 第三条）：上游没有许可证文件，现在的做法是「仓库不含上游代码，谁用谁拉」。

## 9 验证命令（复制即用）

```powershell
# 后端：单元测试 + 打包
cd E:\超星小工具\backend
mvn -s E:\超星小工具\maven-settings.xml -B test                 # 11/11
mvn -s E:\超星小工具\maven-settings.xml -B -DskipTests package   # 出 jar

# 后端：用假上游起一个实例（不需要真账号），然后跑接口冒烟
$env:FAKE_MODE='normal'
java -jar target\superstar-api-0.0.1-SNAPSHOT.jar --server.port=18080 `
  --superstar.data-dir=..\.tmp\smoke --superstar.worker-script=..\service\worker.py `
  --superstar.upstream-dir=..\service\tests\fake_upstream
# 另开一个窗口：
cd E:\超星小工具; node scripts\api-smoke.mjs http://127.0.0.1:18080   # 26/26
# 测取消要把 FAKE_MODE 改成 hang，再 node scripts\api-smoke.mjs http://127.0.0.1:18080 --cancel

# 验证 D35（明文存储 + 数据目录默认位置）两条
# 1) 数据目录落在哪：启动后打这个接口看 dataDir
curl http://127.0.0.1:18080/api/meta
# 2) 密码是不是真明文：直接翻库（库文件在 dataDir 下）
python -c "import sqlite3;print(sqlite3.connect(r'<dataDir>\superstar.db').execute('select username,password from account').fetchall())"

# 前端：类型检查 + 构建（必须用 sandbox 链路）
cd E:\超星小工具\frontend
npm --cache E:\超星小工具\.tmp\npm-cache run build:sandbox

# 【推荐】一个 jar 同时提供界面和接口（D30）
cd E:\超星小工具\backend
mvn -s E:\超星小工具\maven-settings.xml -B -DskipTests package
java -jar target\superstar-api-0.0.1-SNAPSHOT.jar --server.port=18081 --superstar.data-dir=..\.tmp\jar-test-data
# 浏览器开 http://127.0.0.1:18081 —— / 和 /accounts 是前端页面，/api/* 是接口

# 只想快速看界面、不跑后端时（此时 /api 不可用，页面里的按钮会报错，属于预期）
node scripts/serve-dist.mjs 4175     # http://127.0.0.1:4175

# worker 三条硬约束回归
cd E:\超星小工具; python service\tests\run_checks.py
```

## 10 红线（不做的）

- 不增强「刷学习时长 / 代签 / 代考 / 自动交卷」这类能力，不绕平台风控
- 不做多租户、不对外提供服务
- GPL / AGPL 代码不进主代码路径
- 上游代码不入库（无许可证文件，见 D8）
- 凭证**明文存本机库**（D35），但三条纪律不许破：不进日志、不进接口返回体、数据目录默认不在项目里且带提醒文件
