# 超星小工具 · 前端

Vue 3 + Vite + TypeScript + TailwindCSS 3.4 的前端骨架，不含 UI 组件库，不连后端。

## 目录

```
frontend/
├── index.html              入口（引用 manifest.webmanifest 与 sw.js 注册）
├── public/
│   ├── manifest.webmanifest
│   ├── sw.js               最小 service worker（仅缓存应用外壳）
│   ├── favicon.ico         站点图标（16 / 32 / 48）
│   ├── apple-touch-icon.png
│   └── icons/              PWA 图标（192 / 512 / maskable 512，来自 scripts/app-icon.jpg）
├── src/
│   ├── main.ts
│   ├── App.vue
│   ├── style.css           Tailwind 入口
│   ├── router/index.ts     路由 + 登录守卫
│   ├── stores/auth.ts      口令假校验 + localStorage 会话
│   ├── layouts/AppShell.vue  侧栏 + 顶栏（< md 折叠为抽屉）
│   └── views/
│       ├── LoginView.vue   /login
│       └── OverviewView.vue /overview
└── scripts/
    ├── build.mjs           构建入口（见下）
    └── serve-dist.mjs      本地预览 dist
```

## 命令

```bash
npm install          # 本机需加 --cache <可写目录>
npm run dev          # 开发服务器
npm run type-check   # vue-tsc 类型检查
npm run build        # 类型检查 + 构建到 dist/
npm run build:vite   # 官方 vite build（需要本机能创建子进程）
npm run preview      # 预览构建产物
npm run icons        # 从 scripts/app-icon.jpg 重新生成 PWA 图标（需要 Python + Pillow）
```

## 关于构建脚本

`scripts/build.mjs` 先探测本机能否创建"带管道 stdio"的子进程：

- 能：走官方链路（Vite + @vitejs/plugin-vue + esbuild）。
- 不能（如受限沙箱）：改用无子进程链路 —— SFC 由 `@vue/compiler-sfc` 编译、
  TS 由 `typescript.transpileModule` 转译、terser 压缩；产物结构不变。
  同时在启动 Vite 前规避其 Windows `net use` 探测（该探测会 exec 子进程）。

## 约定

- 登录为纯前端假校验：口令非空即通过，只写入 `localStorage`（键名 `cx.auth.token`）。
- `/overview` 需要登录，未登录访问会跳转 `/login?redirect=...`。
- 所有依赖在 `package.json` 中钉死版本，不使用 `^`。

---

## 构建命令（补充说明）

```bash
npm run build          # 标准链路：vue-tsc + vite build（Docker / CI / 普通机器用这个）
npm run build:sandbox  # 降级链路：scripts/build.mjs，无子进程版本
```

**为什么有两条**：某些受限环境禁止创建"带管道 stdio"的子进程（`spawn EPERM`），
会让 esbuild 与 Vite 的 Windows 路径探测直接失败。降级链路用 `@vue/compiler-sfc` +
`typescript.transpileModule` + terser 手搓出等价产物。

它是**逃生口，不是主路**。没有这个限制的环境一律用 `npm run build`；
若哪天不需要了，删掉 `scripts/build.mjs` 与 `build:sandbox` 这个 script 即可。
