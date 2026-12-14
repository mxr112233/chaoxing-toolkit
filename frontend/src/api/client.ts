/**
 * 后端接口的唯一入口。页面里不许直接写 fetch——那种写法第一次能跑，
 * 等到要加错误提示、baseURL、超时的时候就得挨个文件改一遍。
 *
 * 两个约定：
 * 1. **失败抛 {@link ApiError}**，带着后端的机器码与人话；页面按 code 分支、把 message 直接显示。
 * 2. **SSE 收到终态事件就自己关掉连接**。EventSource 默认会在服务端关闭后自动重连，
 *    而重连会重新回放整段历史日志——不关的话，一次任务结束会在页面上留下好几份重复日志。
 */
import type {
  Account, Course, ProblemDetail, CreateJobRequest, DirectoryPick, Job, JobEvent, Overview, SettingsResponse, VerifyOutcome,
} from './types'

/**
 * 接口根地址。默认空串 = 同源（开发时由 vite 把 /api 代理到后端，生产由 nginx 反代）。
 *
 * 两个来源，按优先级：
 * 1. `import.meta.env.VITE_API_BASE`——标准的打包期注入，Vite 构建时把这个空填掉。
 * 2. `window.__SUPERSTAR_API_BASE__`——运行时兜底。打包完才发现后端不在同一个地址时，
 *    不用重新构建，改 index.html 里一个全局变量就行；本机的降级构建链也能靠它工作。
 */
declare global {
  interface Window {
    __SUPERSTAR_API_BASE__?: string
  }
}

export const BASE: string =
  (import.meta.env.VITE_API_BASE as string | undefined)
  ?? (typeof window === 'undefined' ? undefined : window.__SUPERSTAR_API_BASE__)
  ?? ''

/** 后端返回的失败。status 是 HTTP 状态码，code 是业务机器码，message 是直接能给人看的话。 */
export class ApiError extends Error {
  readonly status: number
  readonly code: string
  /**
   * 上游原文/额外线索。名字**故意不叫 detail**：problem+json 里的 `detail` 是给用户看的人话
   * （已经装进 `message` 了），这里的 `raw` 才是"摊开给你自己判断"的那一段。
   */
  readonly raw: string | null

  constructor(status: number, code: string, message: string, raw: string | null) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.raw = raw
  }
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  let response: Response
  try {
    response = await fetch(BASE + path, {
      method,
      headers: body === undefined ? undefined : { 'content-type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body),
    })
  } catch (cause) {
    // 连不上（后端没起、端口不对）：给一句能指导行动的话，而不是 "Failed to fetch"
    throw new ApiError(0, 'NETWORK_ERROR', '连不上后端服务，确认它还在运行', String(cause))
  }

  if (response.status === 204) {
    return undefined as T
  }
  const text = await response.text()
  let payload: unknown = null
  if (text) {
    try {
      payload = JSON.parse(text)
    } catch {
      payload = text
    }
  }

  if (!response.ok) {
    const shaped = payload as ProblemDetail | null
    if (shaped && typeof shaped === 'object') {
      throw new ApiError(
        response.status,
        shaped.code ?? 'UNKNOWN_ERROR',
        shaped.detail ?? shaped.title ?? '后端返回了错误（' + response.status + '）',
        shaped.raw ?? null,
      )
    }
    throw new ApiError(response.status, 'UNKNOWN_ERROR', '后端返回了无法识别的内容（' + response.status + '）', text.slice(0, 500))
  }
  return payload as T
}

export const api = {
  get: <T>(path: string) => request<T>('GET', path),
  post: <T>(path: string, body?: unknown) => request<T>('POST', path, body),
  put: <T>(path: string, body?: unknown) => request<T>('PUT', path, body),
  del: <T = void>(path: string) => request<T>('DELETE', path),
}

/* ---------- 各页面用到的具体接口，集中在这里，页面只调函数 ---------- */

export const accountsApi = {
  list: () => api.get<Account[]>('/api/accounts'),
  courses: (id: number) => api.get<Course[]>('/api/accounts/' + id + '/courses'),
  create: (body: { name: string; username: string; password: string }) => api.post<Account>('/api/accounts', body),
  update: (id: number, body: { name?: string; username?: string; password?: string; enabled?: boolean }) =>
    api.put<Account>('/api/accounts/' + id, body),
  remove: (id: number) => api.del('/api/accounts/' + id),
  /** 用已保存的凭证再试一次（"测试登录"按钮）。 */
  loginCheck: (id: number) => api.post<VerifyOutcome>('/api/accounts/' + id + '/login-check'),
}

export const jobsApi = {
  list: (status?: string, limit = 100) =>
    api.get<Job[]>('/api/jobs?limit=' + limit + (status ? '&status=' + encodeURIComponent(status) : '')),
  get: (id: string) => api.get<Job>('/api/jobs/' + id),
  create: (body: CreateJobRequest) => api.post<Job[]>('/api/jobs', body),
  cancel: (id: string) => api.post<Job>('/api/jobs/' + id + '/cancel'),
}

export const overviewApi = {
  get: () => api.get<Overview>('/api/overview'),
}

export const settingsApi = {
  get: () => api.get<SettingsResponse>('/api/settings'),
  update: (values: Record<string, string>) => api.put<SettingsResponse>('/api/settings', values),
  /** 弹后端所在机器的原生目录选择框；会阻塞到用户选完，调用方要显示"等待选择…" */
  pickDirectory: () => api.post<DirectoryPick>('/api/system/pick-directory'),
}

/**
 * 订阅一个任务的实时事件。返回一个"退订"函数，页面卸载时必须调它。
 *
 * - 历史事件会先回放一遍（刷新页面不至于看到空日志框）
 * - 只在后端结束这条流时关闭连接，确保终态前已排队的日志完整送达
 */
export function subscribeJobEvents(
  jobId: string,
  handlers: { onEvent: (event: JobEvent) => void; onError?: (message: string) => void; onOpen?: () => void },
): () => void {
  const source = new EventSource(BASE + '/api/jobs/' + jobId + '/events')

  source.onopen = () => handlers.onOpen?.()

  source.onmessage = (message: MessageEvent<string>) => {
    let event: JobEvent
    try {
      event = JSON.parse(message.data) as JobEvent
    } catch {
      return  // 解析不了的行直接跳过，不能因为一行坏数据把整条日志流打断
    }
    handlers.onEvent(event)
  }

  source.onerror = () => {
    // EventSource 在服务端正常关闭时也会走到这里；此时 readyState 已经是 CLOSED，
    // 只有还处于 CONNECTING 才是真的连不上
    if (source.readyState === EventSource.CONNECTING) {
      handlers.onError?.('事件流断了，正在尝试重连…')
    }
  }

  return () => source.close()
}
