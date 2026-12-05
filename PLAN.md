# 超星小工具 · 项目策划书 v1

> 状态：M0–M3 已完成，M3.5 与 M4 未开始。进度与偏差见第 9 节。
> 依据：`RECON.md`（上游侦察）+ 本轮六项决策

## 0 决策基线（已定，不再讨论）

| # | 议题 | 结论 |
|---|---|---|
| 1 | 架构路线 | **A 分阶段**：先包裹跑通，再逐模块抽结构化接口 |
| 2 | 使用模式 | **开源 + 自托管**，谁用谁挂；单实例可挂多账号、并发跑 |
| 3 | 安卓端 | **PWA**，与 PC 共用一套前端 |
| 4 | 第一版范围 | **视频/文档任务点 + 章节测验答题**；作业提交留接口不实现 |
| 5 | PC 技术栈 | **Spring Boot 3 + Vue3 SPA** |
| 6 | 容器形态 | **单镜像 all-in-one 主推 + docker-compose 分体** |
| 7 | 凭证存储 | **明文存本机库**（D35 改定）。原方案是自加密 AES-GCM，因"密钥与密文同目录、只防只拷 .db 一种情况、却带来密钥丢失即全废"而撤销；数据目录默认移出项目目录并带醒目提醒文件 |
| 8 | 开工顺序 | **M1 与 M0 并行**：我打 worker 桥，子代理同时搭骨架 |
| 9 | 上游代码归属 | **仓库不含上游代码**：由 `scripts/fetch-upstream.py` 按 `upstream.lock` 锁定版本拉取到 `vendor/`（gitignore） |

## 0.5 通俗版：三句话看懂

**这项目其实只有三个零件，没有你想的那么绕。**

1. **网页**（你看到的部分）：加账号、选课程、点"开始"、看进度。电脑浏览器和手机浏览器打开的是同一个网站——手机上"添加到主屏幕"，图标看着像 App，本质还是网页。**所以不需要做安卓 App，你也不需要会安卓开发。**
2. **后台**（看不见的部分）：把"点开始"翻译成一条命令，记住你加过哪些账号，把日志一条条推回网页。这部分用 Java 写。
3. **搬运工**（上游原脚本）：真正去学习通干活的那段 Python 代码，原样保留。后台只是给它派活、收工。

原来的用法是"自己改配置文件、传到 GitHub 上跑"；我们要做的是把这三步变成网页上点几下。**核心难度只有一处：那个搬运工是哑巴——它只在终端里刷字符，不会汇报"我干到哪了"。这就是策划书里 M1 要解决的事。**

关于你的技术基础：Java 和安卓这两块**不需要你动手写**。代码我写，你负责说"要什么"和"这样对不对"。每次改动我会用大白话说清这段在干什么、为什么这么写，你只要看懂逻辑，不用看懂语法。

## 1 一句话定位

把"改 ini / 改 yml / 推 Actions"的三步走，变成一条命令自托管：加账号 → 选课程 → 点运行 → 看实时日志，手机浏览器加到桌面就能用。

## 2 总体架构

```
┌──────────────────────────────────────────┐
│ PC 浏览器           安卓 PWA              │
│ Vue3 + Vite + TS + Tailwind               │
└──────────────────┬───────────────────────┘
                   │ REST + SSE
┌──────────────────▼───────────────────────┐
│ Nginx  · 静态资源 + /api 反代              │
└──────────────────┬───────────────────────┘
┌──────────────────▼───────────────────────┐
│ Spring Boot 3.3 · JDK 21                 │
│  AuthFilter          单管理员口令 + 会话    │
│  AccountService      CRUD + 并发与删除规则  │
│  JobOrchestrator     队列 + 线程池 + 并发上限│
│  WorkerLauncher      ProcessBuilder 拉起   │
│  EventBus            JSONL → SSE 环缓冲    │
│  JobStore            SQLite (jobs/accounts)│
└──────────────────┬───────────────────────┘
                   │ fork/exec，一任务一进程
┌──────────────────▼───────────────────────┐
│ Python 3.13 worker                       │
│  service/worker.py   ← 新增的唯一桥        │
│  service/events.py   ← JSONL 事件发射      │
│  main.py / api/*     ← 上游，Phase1 不动    │
└──────────────────────────────────────────┘
```

## 3 关键设计决策（每条都有代码依据）

1. **Java 主管、Python 从属**。上游 70 KB 核心逻辑是资产，重写等于重做；Java 只做编排、存储、鉴权、推送。
2. **一任务一进程**。单任务崩了不拖垮服务；"取消"= 杀进程树，干净彻底。
3. **一任务一工作目录**。上游把状态写 CWD：`cookies.txt`(`api/config.py:4`)、`cache.json`(`api/answer.py:33`)、`chaoxing.log`(`api/logger.py:13`)、`.homework_enc.json`(`do_homework.py:35`)。不做隔离就必然串号。
4. **配置全走 ini，不走 CLI**。`main.py:181-187` 证明 `-c` 与 `-u/-p/-l` **互斥**：一旦给了 `-c`，其余 CLI 参数被丢弃（只有 `-v` 例外）。所以 worker 必须生成临时 ini。
5. **stdin 必须重定向到空**。`main.py:199-200` 缺账密时走 `input()`，容器里没输入会**永久挂起**，只能 kills。这是最容易踩的坑。
6. **SSE 而非 WebSocket**。事件是单向的，Nginx 免配置、断线自动重连、iOS Safari 兼容好。

## 4 worker 协议（全项目唯一的硬契约）

**输入**：Java 写 `job-spec.json`，worker 读。

```json
{
  "jobId": "j_01HQ...",
  "workDir": "/data/jobs/j_01HQ...",
  "account": { "username": "13800138000", "password": "明文，仅进程内存" },
  "options": { "courseList": ["268741619"], "speed": 1.5, "jobs": 2,
               "notopenAction": "retry", "verbose": false },
  "tiku": { "provider": "AI", "endpoint": "https://api.deepseek.com/v1",
            "key": "sk-...", "model": "deepseek-chat",
            "submit": false, "coverRate": 0.9 },
  "notification": { "provider": "Bark", "token": "..." }
}
```

**输出**：stdout 一行一个 JSON 事件。

| type | 关键字段 | Phase |
|---|---|---|
| `job.started` | jobId, pid | P1 |
| `log` | level, msg | P1 |
| `chapter` | name, index, total | P1（日志正则抠）→ P2（真实） |
| `task.point` | name, percent | P2 |
| `quiz` | total, found, coverRate, submitted | P2 |
| `job.finished` | status, stats{} | P1 |
| `job.failed` | error, tail | P1 |

**进度在 Phase 1 就已解决（实测修正）**：`api/process.py:57` 的进度行格式固定为
`当前任务: {name} |####| 42%  01:20/03:10`，worker 把上游 stdout 转存文件 + 正则跟随，即可拿到**真实的分任务点进度**，无需改动上游一行代码。
已在 `service/tests/run_checks.py` 验证：一次 3 章节假跑产出 15 条 `task.progress` 事件。

Phase 2 仍要做，但目标变了：不是"解决进度"，而是拿到**章节级语义事件**（`quiz` 答题结果、`chapter.finished`），这些日志里没有结构化字段，只能在 `api/base.py` 关键函数出入口插 `emit()`（只加不删）。

## 5 数据模型（SQLite）

```sql
account(id, name, username, password, enabled, created_at, last_used_at)
-- password 是明文（D35）；这一列以前叫 password_enc，存 AES-GCM 密文
job(id, account_id, kind, status, spec_json, exit_code, error, stats_json,
    created_at, started_at, finished_at)
job_event(id, job_id, seq, type, payload_json, at)
setting(key, value)
```

约束：**同一账号同时只允许一个运行中任务**（串行锁），否则互踢下线。全局并发上限默认 2，可在设置页调。

## 6 REST API（第一版）

```
POST   /api/auth/login              {password} → token
GET    /api/accounts                账号列表
POST   /api/accounts                新增（含密码）
PUT    /api/accounts/{id}
DELETE /api/accounts/{id}
POST   /api/accounts/{id}/login-check   连通性自检
POST   /api/jobs                    {accountIds[], options} → jobIds
GET    /api/jobs?status=
GET    /api/jobs/{id}
POST   /api/jobs/{id}/cancel
GET    /api/jobs/{id}/events        SSE 实时流
GET    /api/settings  PUT /api/settings
GET    /api/health
```

## 7 前端页面（Vue3）

| 页面 | 内容 |
|---|---|
| 登录 | 单口令，记住设备 30 天 |
| 总览 | 运行中任务卡片 + 进度 + 今日成功/失败统计 |
| 账号 | 列表 / 新增 / 测试登录 / 启停 / 删除 |
| 任务 | 新建向导（选账号→选课程→参数）/ 列表 / 详情（实时日志流） |
| 设置 | 题库、通知、并发上限、默认倍速 |

**交付顺序：PC 先，安卓后**（见 DECISIONS.md D14）。因此 M3 只按桌面 1280px 验收；但**布局结构必须提前给手机留位**：
- 导航不用"顶栏下拉菜单"，用可折叠侧栏——窄屏时自动收成底部 tab，不需要重写；
- 页面主体用单列栅格，桌面加宽时补右侧信息栏，而不是桌面双列、手机再拆；
- 触控目标最小 44px 见方，桌面也照此做，避免 M3.5 返工。

之所以现在提，是因为等到 M3.5 再改布局等于把五个页面重排一遍——预留结构的成本几乎为零。

## 8 目录结构

```
superstar/
├─ service/                 # 新增：Python 适配层（唯一碰上游边界之处）
│   ├─ worker.py            # 单任务入口：spec → ini → 跑上游 → JSONL
│   ├─ events.py            # 事件定义与 JSONL 发射
│   └─ ini_writer.py        # job-spec → config.ini
├─ scripts/
│   └─ fetch-upstream.py    # 按 upstream.lock 拉取上游到 vendor/（不入库）
├─ vendor/upstream/         # 上游代码落地处（.gitignore，P2 在此加 emit 钩子）
├─ upstream.lock            # 锁定上游 commit SHA + sha256，保证可复现
├─ backend/                 # Spring Boot 3.3 / JDK 21 / Maven
├─ frontend/                # Vue3 + Vite + TS + Tailwind
├─ .archive/docker-deploy/   # 已停用的容器交付（D29 砍掉），仅备查
└─ docs/                    # README / DECISIONS.md / API.md
```

## 9 里程碑

| 阶段 | 原定产出 | 验收标准 | 状态 |
|---|---|---|---|
| **M0 骨架** | 仓库结构、Spring Boot 空壳 + `/api/health`、Vue 空壳 + 登录页、Dockerfile 雏形 | `docker run` 能打开登录页，health 返回 200 | 🟡 **部分完成**。Spring Boot 骨架与 `/api/health` 已验收（实测编译、启动、打接口、杀进程）。"登录页"随 D18 取消，`docker run` 那条**从未验证**，已并入 M4 |
| **M1 worker 桥** ★关键路径 | `service/worker.py`：spec→ini→跑上游→JSONL | 单跑 worker 输出合法 JSONL；kill 后无残留进程；缺账密不挂起 | 🟡 **拆成两半**：M1a 已完成（假上游 3/3 通过，三条约束都有回归用例）；**M1b 未做**——接真上游缺测试账号 |
| **M2 后端核心** | 账号 CRUD（明文凭证，见 D35）、任务队列、账号并发上限、SSE | Web 建任务 → 日志实时滚 → 能取消 | ✅ **完成**。实际多做了总览/设置/目录选择接口与启动恢复；单元测试 11/11、接口冒烟 26/26 |
| **M3 PC Web** ★交付点 | 五页面 + 桌面布局 + 基础响应式 | PC 1280px 下完整可用 | ✅ **超额完成**。实际做了**六个页面并接上真接口**（原定只有页面、不接后端），调用层收敛在 `frontend/src/api/` |
| **M3.5 安卓 PWA** | 360px 竖屏、底部导航、安全区、添加到主屏幕、离线壳 | 手机安装到主屏后能完整操作 | ⬜ **未开始**。决策推迟（D14），相关取舍见 D17 |
| **M4 交付与文档** | **Windows 安装包（jpackage）** + README | 没装任何运行时的机器，装一次安装包就能用 | ⬜ **未开始**。容器交付线已砍掉（D29），只剩安装包一条路（D28） |

### 与原计划的偏差

1. **M0 的容器验收被推后**：原计划 M0 就要 `docker run` 能打开页面，但 Docker 一直不可用，实际只验到 Spring Boot 能启动。容器验证整体并入 M4。
2. **M1 拆成了 M1a/M1b**：协议能冻死（M1a）和真能跑通（M1b）是两件事，前者不依赖任何外部条件，后者卡在测试账号上。
3. **M3 的范围比原定大**：原定只做页面不接后端，实际把六个页面全部接到真实接口。这符合 D26 的推进顺序——页面定稿后顺势就把接口对齐并接线了。
4. **原估 22 个工作日不再作参考**：M3.5 与 M4 的实际工作量取决于 Docker 环境能否修好，与最初的线性估算无关。

### 当前真正卡住的两件事

| 卡点 | 影响的阶段 | 解除条件 |
|---|---|---|
| 缺学习通测试账号 | M1b | 用户提供一个可联调的账号 |
| Docker Desktop 不可用 | M0 剩余的容器验收 + M4 全部 | 用户启动 Docker，或换一台有 Docker 的机器 |

## 10 并行拆分

- **我做（Lead-Core）**：worker 协议 + Python 适配层（M1）。全项目最耦合、最难，也是唯一需要逐行读上游的部分。
- **子代理 A**：Spring Boot 后端（账号/任务/SSE/SQLite）
- **子代理 B**：Vue3 前端（五页面 + PWA）
- **子代理 C**：Dockerfile / compose / CI / 文档

M1 先把协议冻死，A/B/C 才能并行开工——这就是为什么 M1 排在最前。

**实际执行**：这个拆分走过一遍，但顺序和上面写的不同。真实路径是 M0 骨架与 M1a 并行起步 → M2 后端 → M3 前端六页 → 接线。而且后端与前端都由同一条线推进，没有真的派三个子代理并行——子代理只用在两个骨架页面和任务详情页上。

## 11 验收标准（整体）

1. 一条 `docker run` 起服务，浏览器打开即用，无需改任何文件
2. 加账号 → 测试登录通过 → 建任务 → 实时日志滚动 → 完成有通知
3. 手机浏览器"添加到主屏幕"后可正常操作
4. 跑 20 个任务后容器内 Python 进程数回落到 0，无泄漏
5. 停容器再起，历史任务与账号都还在

## 12 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 上游**无 LICENSE 文件**（`pyproject.toml:6` 指向不存在的文件） | 开源发布有法律风险 | 开工前先联系作者确认，或按"仅分发适配层、不分发上游"的方式组织仓库 |
| 上游无测试 | 改造无法回归 | 自建最小回归：mock 掉 HTTP 层跑一遍章节流程 |
| 同账号并发互踢 | 任务莫名失败 | 账号级串行锁（已列入数据模型约束） |
| `input()` 挂起 | 容器假死 | stdin 重定向 /dev/null + 超时守护 |
| Phase 1 进度不真实 | 用户误判 | UI 明说这是"活动日志"不是"准确进度" |
| 平台接口变更 | 上游直接挂 | 登录失败单独分类 + 明确报错 + 版本探针 |
| 本机 TLS 故障（schannel） | 无法 clone/push | 开工第一件事修，否则 CI 走不通 |

## 13 需要你提供

1. **一个可用于联调的测试账号**（M1 要真跑一遍，否则协议验证不了）
2. **你的 fork 私有仓库地址**（我只拿了公开上游，你的 fork 我没访问权限）
3. 确认 **LICENSE 这条怎么处理**——它决定仓库怎么组织
