import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    host: '127.0.0.1',
    port: 5173,
    // 开发时把 /api 转到本机后端，前端代码里就永远写同源路径，生产环境由 nginx 反代。
    // 端口跟 application.yml 的 server.port 一致；本机 8080 被 IDE 占用时用 VITE_DEV_API 覆盖。
    proxy: {
      '/api': {
        target: process.env.VITE_DEV_API ?? 'http://127.0.0.1:8080',
        changeOrigin: true,
      },
    },
  },
})
