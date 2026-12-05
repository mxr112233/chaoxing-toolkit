# 超星小工具

一句话：把 [lispringing/SuperStar](https://github.com/lispringing/SuperStar) 那个 Python 命令行脚本，包成本机的 Web 应用——浏览器里加账号、选课程、点运行、看实时日志。

## 项目进度

| 里程碑 | 状态 |
|---|---|
| M0 后端骨架 | 已完成：Spring Boot 3.3.5 / JDK 21，`GET /api/health` |
| M1a worker 桥 | 已完成：`service/worker.py` 把 job-spec 变成 config.ini、拉起上游、把日志与进度写成 `events.jsonl` |
| M2 后端核心 + 前端接线 | 已完成：账号 / 任务队列与状态机 / 取消 / SSE / 总览 / 设置 / 启动恢复；前端构建产物打进 jar 的 `static/`，单端口托管 |
| 测试现状 | 单元测试 11/11（并发规则、事件跟随）；接口冒烟 26/26（`scripts/api-smoke.mjs`，假上游真跑一遍链路） |
| M3.5、M4 | 未开工 |
| 作业提交 | 只留接口，未实现 |
| 容器交付线 | 已砍（D29）：目标是"下载后打开本地端口就能用"，不是部署到服务器 |

## 技术栈

| 层 | 选型 |
|---|---|
| 前端 | Vue 3.5 + Vite 5 + TypeScript 5.6 + TailwindCSS 3.4 + daisyUI 4（PWA，`manifest.webmanifest` + service worker） |
| 后端 | Spring Boot 3.3.5 / JDK 21，Web + Actuator + Validation + JdbcTemplate |
| 存储 | SQLite（`sqlite-jdbc`）+ MyBatis（SQL 写在 Mapper 注解的文本块里） |
| 上游驱动 | Python 3.13+ worker 子进程（`service/worker.py`），只用标准库 |
| 前端构建 | `vue-tsc --noEmit` + Vite；受限环境可退到 `build:sandbox` |

## 目录结构

```
.
├─ backend/                 Spring Boot 服务（JDK 21）
│  └─ src/main/java/com/superstar/api/
│     ├─ account/           账号：领域对象 / mapper / service / dto / web
│     ├─ job/               任务：队列、状态机、并发规则、job-spec 落盘
│     ├─ worker/            ProcessBuilder 起 Python、EventTailer 跟事件文件
│     ├─ sse/               JobEventHub（先订阅后回放，终态关流）
│     ├─ report/ setting/ system/ store/ config/ common/
│     └─ resources/application.yml
├─ frontend/                Vue3 SPA（PWA）
│  ├─ src/views/            总览 / 账号 / 任务 / 新建任务 / 任务详情 / 设置
│  └─ scripts/              build.mjs（受限环境降级构建）、gen-icons.mjs、serve-dist.mjs
├─ service/                 Python 适配层
│  ├─ worker.py             读 job-spec → 生成 config.ini → 跑上游 → 写 events.jsonl
│  ├─ events.py             JSONL 事件发射
│  └─ ini_writer.py         job-spec → config.ini
├─ scripts/                 fetch-upstream.py（拉上游）/ api-smoke.mjs（接口冒烟）/ preview.mjs（本机预览）
├─ docs/                    API 契约、后端结构、决策记录、代码风格、开源依赖登记
├─ upstream.lock            上游仓库 + commit + 归档 sha256
├─ maven-settings.xml       把本地 Maven 仓库钉在项目内（可选）
├─ COLLAB.md PLAN.md HANDOFF.md RECON.md   协作约定 / 策划书 / 交接说明 / 上游侦察
```

运行时目录不进库：`vendor/`（上游代码）、`frontend/node_modules`、`frontend/dist`、`backend/target`、`.tmp/`、`.m2repo/`、`.archive/`。

## 数据与隐私

- 账号密码**明文存 SQLite**（D35）：省掉"密钥和密文放一起"的假安全，代价是数据目录本身就是敏感目录。
- 数据目录默认放在项目**之外**（Windows `%LOCALAPPDATA%\SuperStar`，其它 `$XDG_DATA_HOME/superstar`），可用 `SUPERSTAR_DATA_DIR` 覆盖；启动时会在里面写一个 `!请先读我-这里存着账号密码.txt`（删了会再写回）。
- 接口返回体里没有密码字段；密码只走两条路：进库、进 `job-spec.json`。
- 任务工作目录按任务隔离——上游会把 `cookies.txt`、`cache.json`、`chaoxing.log` 写在 CWD，不隔离就串号。
- 只用于你本人有权访问的账号；别把数据目录、也别把带账号的后台截图外发。

## 文档

| 文件 | 内容 |
|---|---|
| [`HANDOFF.md`](HANDOFF.md) | 交接说明：当前进度、下一步、环境坑（新会话从这里读） |
| [`PLAN.md`](PLAN.md) | 策划书：架构、worker 协议、里程碑 |
| [`COLLAB.md`](COLLAB.md) | 协作约定与硬边界 |
| [`docs/API.md`](docs/API.md) | 后端接口契约（字段、状态码、错误码表） |
| [`docs/BACKEND_STRUCTURE.md`](docs/BACKEND_STRUCTURE.md) | 后端包结构 + 一次任务的完整数据流 |
| [`docs/DECISIONS.md`](docs/DECISIONS.md) | 决策记录（每条带"为什么"和"推翻条件"） |
| [`docs/CODE_STYLE.md`](docs/CODE_STYLE.md) | 代码风格（不可变 / 显式错误 / 无 Lombok） |
| [`docs/OPEN_SOURCE.md`](docs/OPEN_SOURCE.md) | 实际生效的开源依赖登记 |
| [`RECON.md`](RECON.md) | 上游代码侦察报告 |