# 项目方案与后续计划

2026-12-13 整理。当前进度以 HANDOFF.md 为准，历史取舍以 docs/DECISIONS.md 为准。

## 产品范围

本机 Web 应用，优先 PC。Vue 页面由 Spring Boot 同端口托管，Java 负责本地数据和任务管理，Python 适配层负责上游交互。交付目标为包含必要运行时的 Windows 安装包，容器交付已取消。手机 PWA 延后处理。

使用边界见 COLLAB.md。作业任务已接入 Java 任务队列，复用现有账号、队列、取消、日志与 SSE 生命周期。当前支持用户提供作业链接列表，题库配置用于生成答案，创建任务时可选择预览或实际提交。批量拉取课程未交作业的 `--all` 模式暂未接入。

## 架构

```text
Vue 页面 → /api → Spring Boot → SQLite
                         ↓
                  job-spec.json
                         ↓
                   Python worker → 上游
                         ↓
                    events.jsonl
                         ↓
                 EventTailer → 存储与 SSE → 页面
```

后端职责见 docs/BACKEND_STRUCTURE.md，HTTP 字段与事件格式见 docs/API.md。

## 4 worker 协议

保留本节编号，兼容源码中的 PLAN §4 引用。

Java 在任务私有工作目录生成 job-spec.json，主要字段如下。

| 字段 | 内容 |
|---|---|
| jobId、workDir | 任务 ID 与工作目录 |
| account | username、password，包含明文凭证 |
| options | taskType、courseList 或 homeworkLinks、submitHomework、speed、jobs、notopenAction |
| tiku、notification | 可选对象，键名与上游 ini 一致 |

课程任务由 ini_writer 将课程数组按逗号拼接，options.jobs 写入 common.jobs，notopenAction 写入 notopen_action。作业任务由 worker 调用 `do_homework.py` 链接模式，作业链接写入任务私有目录文件，并通过 Python 函数参数传入账号凭证。题库与通知字段写入 ini，供上游脚本读取。

worker 输出 UTF-8 events.jsonl，逐行 JSON。Java 从文件消费事件，不依赖解析子进程 stdout。每个任务独立工作目录，标准输入关闭，取消时终止进程树。

任务状态为 QUEUED → RUNNING → SUCCESS / FAILED / CANCELLED，排队任务也可直接取消。启动时对未结束任务执行恢复处理。

## 运行约束

- 全局进程数默认 4，设置页修改后立即调整执行上限；缩容不打断正在运行的任务。
- 同账号最多一条活跃任务，由数据库部分唯一索引保证。
- 章节并发允许 1–8，默认 4。并发大于 6 时不允许 2 倍速。
- 数据默认位于项目外，密码明文存 SQLite 与任务配置，接口不得返回密码，日志不得泄露凭证。
- 无应用登录鉴权，使用时显式绑定本机回环地址。

## 里程碑

| 阶段 | 状态与剩余工作 |
|---|---|
| M0 后端骨架 | 已实现 |
| M1a worker 协议与假上游 | 已实现，有历史回归记录 |
| M1b 真实上游 | 登录检查、课程读取接口及新建任务课程选择已实现；隔离验证通过，待用户使用真实账号验收应用接口 |
| M2 后端核心 | 已实现并完成回归；动态全局并发、扩缩容和运行任务取消验证通过 |
| M3 PC 页面 | 隔离验收完成；六个路由可访问，浏览器验证账号添加、任务创建、详情实时进度与日志、任务列表状态筛选和详情页取消。账号启停/删除、登录检查及设置读写通过隔离 API 验证 |
| 作业任务 | 已接入按链接预览与提交的 Java 队列流程；Maven、worker 隔离验证及前端构建通过，真实上游效果待统一联调 |
| M3.5 手机 PWA | 未开始验收 |
| M4 Windows 交付 | MSI 安装包（WiX 3.14）已完成：可选安装目录、单入口 SuperStar.exe、关页面后端退出、卸载清理，本机实测通过 |

## 完成交付的判定

- 在隔离测试数据上完成构建、回归与 M3 浏览器主流程验收。M2 并发/取消集成回归已通过。
- 本人授权账号的真实联调已完成；新增作业任务尚待统一真实上游联调。
- 在未预装开发运行时的 Windows 环境安装并启动成功。
- 文档明确实际依赖、数据位置、敏感文件与尚未支持的功能。
- 发布前复核上游及分发依赖的许可条件。
