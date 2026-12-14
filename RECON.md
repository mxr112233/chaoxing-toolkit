# SuperStar 上游侦察报告（历史快照）

本文保留早期取码与分析记录，版本、文件行号和网络故障不代表当前状态。当前锁定版本见 upstream.lock，开发进度见 HANDOFF.md。

> 对象：github.com/lispringing/SuperStar（main 分支，codeload 归档）
> 取得方式：本机 git/curl 的 TLS 被系统凭据链阻断（schannel SEC_E_NO_CREDENTIALS），改走 Node https 栈取归档；GitHub API 返回 200。
> 工作副本：`E:\超星小工具\upstream`（仅用于只读分析）

## 1 仓库事实
| 项 | 值 |
|---|---|
| 文件数 / 源码体量 | 30 个文件；源码约 200 KB，另 `resource/font_map_table.json` 1.5 MB |
| 语言 | Python >= 3.13（`pyproject.toml:9`） |
| 版本 | 3.1.3（`pyproject.toml:3`） |
| 许可证 | `pyproject.toml:6` 声明 `license = { file = "LICENSE" }`，**但归档里没有 LICENSE 文件** |
| 测试 | 无 |
| 现有 CI | 仅 `.github/workflows/main.yml`：装依赖后直接 `python main.py -u/-p/-l` |

## 2 模块地图
| 文件 | 大小 | 职责 |
|---|---|---|
| `main.py` | 23 KB | CLI 入口；`parse_args()` 在 :50-106，`load_config_from_file()` 在 :109 |
| `api/base.py` | 49 KB | 核心：登录 / 课程 / 章节 / 任务点 |
| `api/answer.py` | 56 KB | 题库与答题 |
| `do_homework.py` | 25 KB | 作业（独立入口） |
| `multi_run.py` | 8 KB | 多账号编排，`run_one()` 在 :147，每账号起一个子进程 |
| `api/notification.py` | 9.5 KB | ServerChan / Qmsg / Bark / Telegram |
| `api/cxsecret_font.py` + `font_decoder.py` + 字体表 | 1.5 MB | 字体反爬解码 |
| `api/live.py` / `live_process.py` | 5 KB | 直播任务点 |
| `app.py` | 0.8 KB | **flask + celery 空壳**：只有初始化，没有任何路由或任务 |
| `Dockerfile` | 17 行 | 单阶段 `python:3.13-slim`，挂 `/config`，`ENTRYPOINT python3 main.py -c /config/config.ini` |

## 3 配置面
`config_template.ini` 共 124 行、3 段：
- `[common]`：`use_cookies`、`username`、`password`、`course_list`、`speed`、`jobs`、`notopen_action`
- `[tiku]`：`provider`（6 种，可逗号回退）、`check_llm_connection`、`submit`、`cover_rate`、`delay`、`tokens`、`likeapi_*`、`url`、`go_*`、`endpoint/key/model`、`min_interval_seconds`、`http_proxy`、`siliconflow_*`、`true_list/false_list`
- `[notification]`：`provider`（4 种）

CLI 与 ini 是**两套入口**（`main.py:57-99`）：`--use-cookies`、`-c`、`-u`、`-p`、`-l`、`-s`、`-j`、`-v`、`-a retry|ask|continue`、`--auto-sign`、`--no-cache`、`--redo-finished`。两者同时给出时的覆盖顺序 **待验证**。

## 4 可观测性现状（Web 化最难的一环）
- 日志：loguru → stdout（经 `tqdm.write`）+ `chaoxing.log`（10 MB 轮转），见 `api/logger.py:11-13`；**无结构化字段**
- 进度：`show_progress()` 直接往终端刷 `\r` 进度条（`api/process.py:25-60`），不是事件
- 没有 HTTP API、没有任务状态机、没有暂停/取消钩子

## 5 部署现状
- Dockerfile 单阶段，无多阶段构建、非 root、无 healthcheck；`ENTRYPOINT` 直接跑 `main.py` → 是"一容器跑一次"，不是常驻服务
- Actions 把账号密码通过 secrets 注入到命令行参数
- README 开头三段警告自述：默认 fork 是公开仓库，**已发生过明文账号密码泄露被盗**

## 6 可直接复用的东西
- `multi_run.py` 的 `accounts.json` 已是多任务雏形：`name/username/password/courses/mode/speed/jobs/start_delay/no_cache/homework_submit/homework_seed`（见 `accounts.example.json`）
- 子进程模型天然适配"一任务一 worker"

## 7 动手前必须知道的三个硬约束
1. **进度不可观测**：上游是同步阻塞脚本。要实时进度条，只能解析 stdout，或改造核心代码——这是架构分叉点。
2. **凭证必须可还原**：登录需要明文密码（`api/config.py:4` 的 AESKey 用于登录加密），存储层不能只做哈希，必须自己做可解密加密。
3. **无 LICENSE 文件、无测试**：对外分发前许可证存疑；任何改造都得自带验证。
