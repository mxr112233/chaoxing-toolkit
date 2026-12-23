# 超星小工具（SuperStar）

![Platform](https://img.shields.io/badge/platform-Windows%20x64-lightgrey)
![Version](https://img.shields.io/badge/version-1.0.2-blue)
![Installer](https://img.shields.io/badge/installer-MSI-4B8BBE)
![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.5-6DB33F)
![Vue](https://img.shields.io/badge/Vue-3-42B883)
![Python](https://img.shields.io/badge/Python-3.14-3776AB)
![License](https://img.shields.io/badge/license-MIT%20%28project%20only%29-green)

![Release](https://img.shields.io/github/v/release/mxr112233/chaoxing-toolkit)
![Stars](https://img.shields.io/github/stars/mxr112233/chaoxing-toolkit)

把上游的 Python 脚本项目 [SuperStar](https://github.com/lispringing/SuperStar) 包装成本机 Web 应用：Vue 3 前端 + Spring Boot 后端 + Python worker，一个 MSI 装完，双击即用，关掉网页后端自动退出。

## 上游项目声明

本项目封装的是下面这个 Python 脚本项目，上游的抓取、提交等核心逻辑都来自它：

| 项 | 值 |
|---|---|
| 仓库 | [lispringing/SuperStar](https://github.com/lispringing/SuperStar) |
| 固定版本 | commit `6f2efe6f90e2598abe14e982b9b775e22c3a0a53`（2026-11-29，见 `upstream.lock`） |
| 本项目做了什么 | 在 `service/` 里用 Python 包一层适配（ini 生成、进度与日志 JSONL 事件、job-spec 协议），Java 负责任务队列与接口，Vue 负责页面 |

## 使用许可

- 本项目自身编写的代码（`backend/`、`frontend/`、`service/` 适配层、`installer/`、`scripts/`、`docs/`）采用 **MIT License**，全文见 [LICENSE](LICENSE)。
- **本项目的 MIT 许可不包括所使用的上游项目**：[lispringing/SuperStar](https://github.com/lispringing/SuperStar) 未提供 LICENSE 文件，其代码版权归原作者所有，本项目不代为授权。
- 安装包中包含的上游脚本（`upstream/`、`vendor/upstream/` 及适配调用涉及的上游代码）同样不在 MIT 许可范围内。
- 分发、商用或再发布安装包前，请自行确认上游的许可条件。

## 功能

- **账号**：增删改查、启停、真实登录检查、读取课程
- **任务**：课程任务 / 作业任务（填作业链接，可选预览或提交）、批量创建、取消、队列、并发限制
- **实时**：日志与进度 SSE 推送、历史回放、详情页实时进度条
- **页面**：总览、账号、任务列表、新建任务、任务详情、设置
- **安装版**：中文 MSI 向导、可选安装目录、根目录只放 `SuperStar.exe`（运行环境都在 `app\`）、桌面与开始菜单快捷方式、关掉页面后端自动退出

## 安装

1. 到 [Releases](https://github.com/mxr112233/chaoxing-toolkit/releases) 下载 `SuperStar-Setup-1.0.2.msi`
2. 双击，按中文向导走：选择安装目录 → 安装 → 完成
   - 默认按当前用户装到 `%LOCALAPPDATA%\Programs\SuperStar`（不需要管理员权限）；以管理员权限安装时落到 `C:\Program Files\SuperStar`，向导里也可以改到任意目录
   - 安装目录根目录只有 `SuperStar.exe`，Java / Python / 脚本 / 上游等运行文件全部在 `app\` 子目录
   - 已经装过同版本的旧包时，直接双击新包会自动卸载旧版再安装，不需要先手动卸载
3. 装完桌面和开始菜单都有 **SuperStar** 快捷方式（按当前用户安装时放当前用户的桌面/开始菜单，按机器安装时放所有用户的公共桌面/开始菜单），也可以直接双击安装目录里的 `SuperStar.exe`
4. 浏览器自动打开 `http://127.0.0.1:18080/`（端口被占用会自动往后找）

安装包自带 Java 运行时和 Python 3.14，不需要另外装环境。

### 使用流程

1. 打开页面后先到 **账号** 页添加账号（保存后可点「检查登录」）
2. 到 **新建任务** 选账号和课程，或填作业链接，创建任务
3. 在 **任务列表** 看状态，点进详情看实时进度和日志
4. 不想跑了可以在详情页点取消

### 关闭程序

把打开的 SuperStar 页面全部关掉就行：后端会在约 5 秒内把未结束的任务标成「已取消」并退出。切到后台或最小化的页面不会被当成已关闭：页面会主动上报隐藏状态，后端对隐藏会话不按 30 秒心跳判死（后台标签页的定时器会被浏览器节流甚至冻结）。浏览器异常崩溃收不到关闭通知时，可见页面 30 秒、隐藏页面 24 小时没有心跳后兜底清理。启动后前 3 分钟内不会触发这个退出判断，避免浏览器还没打开就把自己关了。

### 卸载

Windows「设置 → 应用 → SuperStar → 卸载」。

账号与任务数据在 `%LOCALAPPDATA%\SuperStar`，卸载默认保留；要一起删就手动删掉这个目录。

## 反馈问题

使用过程中遇到问题，请到项目仓库的 [Issues](https://github.com/mxr112233/chaoxing-toolkit/issues) 提交，并尽可能附上日志或操作过程：

- 做了什么操作、期望什么结果、实际发生了什么（能稳定复现的步骤最好）
- 安装包版本（如 1.0.2）与 Windows 版本
- 相关日志（都在 `%LOCALAPPDATA%\SuperStar` 下）：
  - `launcher.log`：启动器日志
  - `application.log`：后端日志
  - `jobs\<任务ID>\stderr.log`、`jobs\<任务ID>\events.jsonl`：单个任务的错误输出与事件流
- 任务详情页上的报错信息或截图

提交前请把日志里的账号、密码、Cookie 等敏感信息删掉。

## 数据与安全

- 数据目录：`%LOCALAPPDATA%\SuperStar`（SQLite 数据库、任务工作目录、日志）
- 账号密码**明文**存在 SQLite 与任务配置里，这个目录不要外发、不要传到网盘
- 服务只监听 `127.0.0.1`，没有登录鉴权，不要对公网开放
- 只处理你有权使用的账号与数据

## 从源码运行

需要 Java 21、Maven、Node.js、Python 3.13+。

```powershell
mvn -s maven-settings.xml -f backend/pom.xml -B test
npm --prefix frontend run build
mvn -s maven-settings.xml -f backend/pom.xml -B -DskipTests package
```

启动（显式绑定本机回环地址）：

```powershell
java -jar backend/target/superstar-api-0.0.1-SNAPSHOT.jar --server.address=127.0.0.1 --server.port=18081
```

浏览器打开 `http://127.0.0.1:18081`。

开发调试也可以直接用脚本同时拉起前端和后端：

```powershell
powershell -ExecutionPolicy Bypass -File scripts\dev-up.ps1
```

脚本会传入 `--superstar.exit-on-idle=true`，关闭全部页面后取消未结束任务并退出，行为与安装版一致；在会被回收子进程的环境里用 `-KeepAlive` 前台托管。

## 从源码打 MSI

需要 WiX Toolset 3.14（可用解压版，脚本默认找 `D:\WiX-Toolset-3.14`）：

```powershell
powershell -ExecutionPolicy Bypass -File scripts\build-msi.ps1
```

产物：`dist\SuperStar-Setup-1.0.2.msi`（约 138 MB）。

脚本做的五件事：用 `csc` 编译 `SuperStar.exe` 启动器（图标来自 `installer\launcher\SuperStar.ico`，可用 `scripts\make-launcher-icon.ps1` 从 `frontend/public/icons/icon-512.png` 重新生成）→ 把镜像里除启动器外的全部内容放进 `app\` 组装安装布局（根目录只留 `SuperStar.exe`）→ `heat` 生成文件清单 → `candle` / `light` 链接 MSI（中文界面，语言包在 `installer\msi\WixUI_zh_cn.wxl`）。

## 目录

| 目录 | 职责 |
|---|---|
| `backend/` | Java 21、Spring Boot 3.3.5、SQLite、MyBatis |
| `frontend/` | Vue 3、TypeScript、Vite、TailwindCSS、daisyUI |
| `service/` | Python worker、ini 生成、JSONL 事件 |
| `installer/` | MSI 定义、中文语言包、许可协议、启动器源码 |
| `scripts/` | `build-msi.ps1`、接口冒烟、预览脚本 |
| `docs/` | 接口、结构、决策、根因记录 |

`frontend/dist`、`backend/target`、`.tmp/`、`.m2repo/`、`.archive/`、`dist/` 是构建产物或临时目录。

## 文档

| 文档 | 用途 |
|---|---|
| [HANDOFF.md](HANDOFF.md) | 当前进度、验证记录、已知缺口 |
| [PLAN.md](PLAN.md) | 架构、worker 协议、里程碑 |
| [COLLAB.md](COLLAB.md) | 协作约定与使用边界 |
| [docs/API.md](docs/API.md) | 接口契约 |
| [docs/BACKEND_STRUCTURE.md](docs/BACKEND_STRUCTURE.md) | 后端职责与数据流 |
| [docs/INSTALLER-ROOT-CAUSE.md](docs/INSTALLER-ROOT-CAUSE.md) | 安装器踩坑根因记录 |
| [docs/DECISIONS.md](docs/DECISIONS.md) | 技术决策记录 |
| [docs/OPEN_SOURCE.md](docs/OPEN_SOURCE.md) | 开源依赖登记 |

## 已知限制

- 只提供 Windows x64 安装包
- 作业任务的批量拉取未交作业（`--all`）模式尚未接入
- 手机 PWA 未验收
- 安装向导的维护模式（更改 / 修复 / 删除）与个别异常页仍是英文
- 上游项目许可证未确认
