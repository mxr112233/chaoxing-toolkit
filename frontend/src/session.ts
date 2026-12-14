/**
 * 页面存活心跳：告诉后端“还有人在看”，页面关掉时后端才能及时退出。
 *
 * 为什么不复用 SSE：只有任务详情页有 SSE，首页和账号页也会让用户以为程序还在跑。
 * 所以每个标签页一个 sessionId，独立上报。
 */
import { BASE } from './api/client'

const STORAGE_KEY = 'superstar.sessionId'
const PING_INTERVAL_MS = 10_000

let sessionId: string | null = null
let timer: number | null = null
let started = false

function createId(): string {
  const cryptoApi = globalThis.crypto
  if (cryptoApi && typeof cryptoApi.randomUUID === 'function') {
    return cryptoApi.randomUUID()
  }
  return 's-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10)
}

function readId(): string {
  try {
    const saved = window.sessionStorage.getItem(STORAGE_KEY)
    if (saved) {
      return saved
    }
    const created = createId()
    window.sessionStorage.setItem(STORAGE_KEY, created)
    return created
  } catch {
    return createId()
  }
}

async function post(path: string, keepalive = false): Promise<void> {
  if (!sessionId) {
    return
  }
  try {
    await fetch(BASE + '/api/session' + path, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ sessionId }),
      keepalive,
    })
  } catch {
    // 后端已经退出时这里必然失败，属于预期情况，不打扰用户。
  }
}

function close(): void {
  if (!sessionId) {
    return
  }
  if (timer !== null) {
    window.clearInterval(timer)
    timer = null
  }
  const payload = JSON.stringify({ sessionId })
  const beacon = globalThis.navigator?.sendBeacon
  if (typeof beacon === 'function') {
    try {
      beacon.call(globalThis.navigator, BASE + '/api/session/close', new Blob([payload], { type: 'application/json' }))
      return
    } catch {
      // 落到下面的 fetch 兜底
    }
  }
  void post('/close', true)
}

/** 应用挂载时调用一次。重复调用是安全的。 */
export function startSession(): void {
  if (started) {
    return
  }
  started = true
  sessionId = readId()
  void post('/open')
  timer = window.setInterval(() => {
    void post('/ping')
  }, PING_INTERVAL_MS)
  window.addEventListener('pagehide', close)
  window.addEventListener('beforeunload', close)
}
