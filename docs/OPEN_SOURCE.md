# 引用的开源项目

> 只登记**实际装进项目、在构建或运行中真正生效**的开源项目。
> 新增依赖要在这里加一行；评估过但没用上的不记。
> 最后更新：M3 前端阶段。

## 一、核心脚本

| 项目 | 版本 | 许可 | 说明 |
|---|---|---|---|
| [lispringing/SuperStar](https://github.com/lispringing/SuperStar) | commit `6f2efe6`（2026-11-29） | **缺失**（`pyproject.toml` 声明了 LICENSE，仓库里没有该文件） | 真正的执行核心：登录、课程、任务点推进、章节测验答题。**代码不入库**，由 `scripts/fetch-upstream.py` 按 `upstream.lock` 下载到 `vendor/` 并校验 sha256 |

## 二、前端依赖

| 项目 | 版本 | 许可 | 在本项目里的作用 |
|---|---|---|---|
| [daisyUI](https://github.com/saadeghi/daisyui) | 4.12.14 | MIT | 组件层与主题。`tailwind.config.js` 里的 `pcl` 主题全部是它的 CSS 变量 |
| [TailwindCSS](https://tailwindcss.com) | 3.4.17 | MIT | 原子类，页面布局与间距 |
| [Vue](https://github.com/vuejs/core) | 3.5.13 | MIT | 前端框架 |
| [vue-router](https://github.com/vuejs/router) | 4.5.0 | MIT | 路由：总览 / 账号 / 任务 / 新建任务 / 任务详情 / 设置 |
| [Vite](https://github.com/vitejs/vite) | 5.4.11 | MIT | 构建与开发服务器 |
| [@vitejs/plugin-vue](https://github.com/vitejs/vite-plugin-vue) | 5.2.1 | MIT | 编译 `.vue` 单文件组件 |
| [TypeScript](https://github.com/microsoft/TypeScript) | 5.6.3 | Apache-2.0 | 类型检查（`vue-tsc --noEmit`） |
| [terser](https://terser.org) | 5.37.0 | BSD-2-Clause | 仅受限环境下的降级构建链 `build:sandbox` 使用 |

## 三、后端依赖

| 项目 | 版本 | 许可 | 在本项目里的作用 |
|---|---|---|---|
| [Spring Boot](https://github.com/spring-projects/spring-boot) | 3.3.5 | Apache-2.0 | 后端框架（`spring-boot-starter-parent`），提供 Web 容器与 REST |

## 四、上游附带的 Python 依赖

这些不是我们直接引用的，是上游 `requirements.txt` 里的，随 `fetch-upstream.py` 一起装进 `vendor/`：

`requests`、`beautifulsoup4`、`lxml`、`loguru`、`celery`、`flask`、`fonttools`、`openai`、`tqdm`、`httpx`、`urllib3`、`chardet`、`pyaes`

我们的 `service/` 适配层只使用 Python 标准库，不额外引入依赖。

## 五、登记规范

1. 新增依赖必须先在本文档登记：仓库、版本、许可、作用。缺一项不算完成。
2. 版本号以 `package.json` / `pom.xml` 里的实际值为准，不从记忆里写。
3. **许可证红线**：GPL / AGPL 类不进主代码路径；MIT / Apache-2.0 / BSD 可以。
4. 上游代码不入库的原因见 `DECISIONS.md` D8；UI 组件库选型见 D16。
