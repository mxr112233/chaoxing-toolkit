/**
 * 构建入口。
 *
 * 标准环境：优先使用官方链路（Vite + @vitejs/plugin-vue + esbuild）。
 * 受限沙箱：本机 workspace-write 沙箱禁止创建"带管道 stdio"的子进程，
 *   esbuild 服务、Vite 的 Windows realpath 探测（exec "net use"）、
 *   @vitejs/plugin-vue 的 TS 转译都会因此报 spawn EPERM。
 *   此时自动降级为无子进程链路：
 *     - SFC 由 @vue/compiler-sfc 直接编译
 *     - TS 由 typescript.transpileModule 转译
 *     - 压缩由 terser（纯 JS）完成
 *   产物结构与官方构建一致（dist/index.html + assets）。
 */
import { createRequire } from 'node:module'
import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import ts from 'typescript'

// 只走 CJS 入口：ESM 的 'node:child_process' 会在模块加载时快照导出函数。
const require_ = createRequire(import.meta.url)
const childProcess = require_('node:child_process')

const root = fileURLToPath(new URL('..', import.meta.url))
const srcDir = path.join(root, 'src')

function canSpawnWithPipes() {
  try {
    const probe = childProcess.spawnSync(process.execPath, ['-e', 'process.stdout.write("1")'], {
      encoding: 'utf8',
    })
    return !probe.error && probe.stdout === '1'
  } catch {
    return false
  }
}

const pipesAvailable = canSpawnWithPipes()
const useNativeToolchain = pipesAvailable && process.env.CX_NATIVE_ESBUILD !== '0'

if (!pipesAvailable) {
  // Vite 在 Windows 上用 exec("net use") 探测网络盘映射，失败会同步抛 EPERM。
  // 预置成"无网络盘"的结果，等价于 net use 无输出。
  childProcess.exec = function execUnavailable(_command, callback) {
    if (typeof callback === 'function') {
      process.nextTick(() => callback(new Error('child_process.exec is unavailable')))
    }
    return { on: () => undefined, unref: () => undefined }
  }
}

const tsCompilerOptions = {
  target: ts.ScriptTarget.ES2020,
  module: ts.ModuleKind.ESNext,
  moduleResolution: ts.ModuleResolutionKind.Bundler,
  isolatedModules: true,
  esModuleInterop: true,
  sourceMap: false,
}

function transpileTs(code, fileName) {
  return ts.transpileModule(code, { fileName, compilerOptions: tsCompilerOptions }).outputText
}

function defineReplacePlugin() {
  // Vite 的 define 替换走 esbuild。pre 阶段先替换同样的常量，Vite 就不会再调 esbuild。
  const replacements = [
    [/\bprocess\.env\.NODE_ENV\b/g, JSON.stringify('production')],
    // import.meta.env.* 也要在这里先填掉。漏了它，Vite 的 vite:define 一见到就会去调 esbuild，
    // 而本机沙箱禁止带管道 stdio 的子进程，于是 build:sandbox 直接 spawn EPERM。
    // 填 undefined 与 Vite 对「没定义的 env 键」的处理一致（读出来就是 undefined），语义不变。
    [/\bimport\.meta\.env\.[A-Za-z0-9_]+\b/g, 'undefined'],
    // 兜底：万一有人直接写 import.meta.env（不带键），也别把它留给 vite:define
    [/\bimport\.meta\.env\b/g, '({})'],
    [/\b__VUE_OPTIONS_API__\b/g, 'true'],
    [/\b__VUE_PROD_DEVTOOLS__\b/g, 'false'],
    [/\b__VUE_PROD_HYDRATION_MISMATCH_DETAILS__\b/g, 'false'],
    [/\b__DEV__\b/g, 'false'],
  ]

  return {
    name: 'cx:define-replace',
    enforce: 'pre',
    transform(code, id) {
      const file = id.split('?')[0]
      if (id.includes('\0') || /\.(css|html|json|webmanifest|svg|png)$/.test(file)) return null
      let out = code
      for (const [pattern, value] of replacements) out = out.replace(pattern, value)
      return out === code ? null : { code: out, map: null }
    },
  }
}

function tsTranspilePlugin() {
  return {
    name: 'cx:ts-transpile',
    enforce: 'pre',
    transform(code, id) {
      const file = id.split('?')[0]
      if (!/\.(m?ts)$/.test(file) || file.includes('node_modules')) return null
      return { code: transpileTs(code, file), map: null }
    },
  }
}

function vueSfcPlugin() {
  let compiler
  const loadCompiler = async () => {
    compiler ??= await import('@vue/compiler-sfc')
    return compiler
  }

  return {
    name: 'cx:vue-sfc',
    enforce: 'pre',
    async load(id) {
      const file = id.split('?')[0]
      if (!file.endsWith('.vue')) return null
      return fs.readFileSync(file, 'utf8')
    },
    async transform(code, id) {
      const file = id.split('?')[0]
      if (!file.endsWith('.vue') || id.includes('?')) return null

      const { parse, compileScript } = await loadCompiler()
      const { descriptor, errors } = parse(code, { filename: file })
      if (errors.length > 0) this.error(errors[0])
      if (descriptor.styles.length > 0) this.warn('\u0040vue/compiler-sfc: 组件内 <style> 未处理：' + file)

      const scopeId = crypto.createHash('sha256').update(file).digest('hex').slice(0, 8)
      const compiled =
        descriptor.script || descriptor.scriptSetup
          ? compileScript(descriptor, { id: scopeId, inlineTemplate: true }).content
          : 'export default {}'

      return { code: transpileTs(compiled, file.replace(/\.vue$/, '.ts')), map: null }
    },
  }
}

async function runBuild() {
  const { build } = await import('vite')

  console.log(
    `[build] 子进程管道能力: ${pipesAvailable ? '可用' : '不可用'}；构建链路: ${
      useNativeToolchain ? 'Vite + esbuild' : 'Vite + TypeScript 转译（无子进程）'
    }`,
  )

  const plugins = []
  if (useNativeToolchain) {
    const vue = (await import('@vitejs/plugin-vue')).default
    plugins.push(vue())
  } else {
    plugins.push(defineReplacePlugin(), vueSfcPlugin(), tsTranspilePlugin())
  }

  await build({
    configFile: false,
    root,
    base: '/',
    publicDir: path.join(root, 'public'),
    resolve: {
      alias: { '@': srcDir },
    },
    plugins,
    esbuild: useNativeToolchain ? undefined : { include: /$^/ },
    build: {
      outDir: path.join(root, 'dist'),
      emptyOutDir: true,
      target: 'esnext',
      minify: 'terser',
      cssMinify: false,
      sourcemap: false,
      reportCompressedSize: false,
      rollupOptions: {
        input: path.join(root, 'index.html'),
      },
    },
    logLevel: 'info',
  })
}

runBuild().catch((error) => {
  console.error('[build] 构建失败：', error)
  process.exitCode = 1
})
