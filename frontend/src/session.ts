/**
 * 页面存活心跳：告诉后端“还有人在看”，页面关掉时后端才能及时退出。
 *
 * 为什么不复用 SSE：只有任务详情页有 SSE，首页和账号页也会让用户以为程序还在跑。
 * 所以每个页面实例一个 sessionId，独立上报。
 *
 * 两个浏览器坑：
 * 1. 后台标签页的 setInterval 会被节流（Chrome 隐藏 5 分钟后最多一分钟一次，冻结时完全不跑），
 *    按 10 秒心跳判断存活必然误杀。所以用 visibilitychange 明确上报隐藏/可见，
 *    隐藏期间后端不按短超时判死；切回前台马上再报到一次。
 * 2. 同一个标签页刷新时旧文档发 close、新文档发 open；如果两个文档共用一个 id，
 *    晚到的 close 会把新页面的登记删掉。所以每个文档新开一个 id，不复用 sessionStorage。
 */
import { BASE } from './api/client'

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

function isHidden(): boolean {
  return typeof document !== 'undefined' && document.visibilityState === 'hidden'
}

async function post(path: string, keepalive = false): Promise<void> {
  if (!sessionId) {
    return
  }
  try {
    await fetch(BASE + '/api/session' + path, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ sessionId, hidden: isHidden() }),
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
  const payload = JSON.stringify({ sessionId, hidden: isHidden() })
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

/** 切到后台时用 keepalive 发，页面随后被冻结也不影响这个请求出门。 */
function reportVisibility(): void {
  if (!sessionId) {
    return
  }
  if (isHidden()) {
    void post('/hide', true)
  } else {
    void post('/open')
  }
}

function startHeartbeat(): void {
  if (timer === null) {
    timer = window.setInterval(() => {
      void post('/ping')
    }, PING_INTERVAL_MS)
  }
}

/** 从 bfcache 恢复或刷新回来时立刻重新报到并恢复心跳（pagehide 里的 close 会清掉定时器）。 */
function reportVisible(): void {
  if (!isHidden()) {
    startHeartbeat()
    void post('/open')
  }
}

/** 应用挂载时调用一次。重复调用是安全的。 */
export function startSession(): void {
  if (started) {
    return
  }
  started = true
  sessionId = createId()
  void post('/open')
  startHeartbeat()
  document.addEventListener('visibilitychange', reportVisibility)
  window.addEventListener('pageshow', reportVisible)
  window.addEventListener('focus', reportVisible)
  window.addEventListener('pagehide', close)
  window.addEventListener('beforeunload', close)
}
