#!/usr/bin/env node
/**
 * 本机预览：一个端口同时提供前端静态文件与 /api 反向代理。
 *
 * 为什么不直接开两个服务：前端调 /api 是相对路径，端口不同就是跨域，
 * 得开后端 CORS 或者改前端配置。这里做一次反代，和将来 nginx 的行为完全一致，
 * 也顺便验证了"同源部署"这条路是通的。
 *
 * 用法：node scripts/preview.mjs [端口] [后端地址]
 *   默认 4175 → http://127.0.0.1:18080
 */
import fs from 'node:fs'
import http from 'node:http'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const ROOT = fileURLToPath(new URL('..', import.meta.url))
const DIST = path.join(ROOT, 'frontend', 'dist')
const PORT = Number(process.argv[2] || 4175)
const BACKEND = new URL(process.argv[3] || 'http://127.0.0.1:18080')

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.json': 'application/json; charset=utf-8',
  '.webmanifest': 'application/manifest+json; charset=utf-8',
}

/** 把 /api 的请求整条转给后端，响应原样流回来（SSE 靠的就是不缓冲）。 */
function proxy(req, res) {
  const upstream = http.request(
    {
      hostname: BACKEND.hostname,
      port: BACKEND.port,
      path: req.url,
      method: req.method,
      headers: { ...req.headers, host: BACKEND.host },
    },
    (upstreamRes) => {
      res.writeHead(upstreamRes.statusCode ?? 502, upstreamRes.headers)
      upstreamRes.pipe(res)
    },
  )

  upstream.on('error', (err) => {
    if (res.headersSent) {
      res.end()
      return
    }
    res.writeHead(502, { 'content-type': 'application/json; charset=utf-8' })
    res.end(JSON.stringify({ code: 'BACKEND_UNREACHABLE', message: '连不上后端：' + err.message }))
  })

  req.pipe(upstream)
}

function serveStatic(req, res) {
  const urlPath = decodeURIComponent((req.url || '/').split('?')[0])
  let file = path.join(DIST, urlPath)

  if (!file.startsWith(DIST)) {
    res.writeHead(403).end('forbidden')
    return
  }
  // 单页应用：找不到的路径一律回 index.html，交给前端路由处理
  if (!fs.existsSync(file) || fs.statSync(file).isDirectory()) {
    file = path.join(DIST, 'index.html')
  }

  res.writeHead(200, {
    'content-type': MIME[path.extname(file)] ?? 'application/octet-stream',
    'cache-control': 'no-store',
  })
  fs.createReadStream(file).pipe(res)
}

http
  .createServer((req, res) => {
    if ((req.url || '').startsWith('/api/')) proxy(req, res)
    else serveStatic(req, res)
  })
  .listen(PORT, '127.0.0.1', () => {
    console.log(`预览服务 http://127.0.0.1:${PORT}  →  后端 ${BACKEND.origin}`)
  })
