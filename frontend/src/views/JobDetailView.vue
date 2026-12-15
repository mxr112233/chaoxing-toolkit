<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import BackLink from '@/components/BackLink.vue'
import { ApiError, jobsApi, subscribeJobEvents } from '@/api/client'
import type { Job, JobEvent, JobStatus } from '@/api/types'

/**
 * 任务详情页。整页的重点是最下面那块黑底日志——工具跑起来以后，
 * 用户判断"是在干活还是卡死了"只能靠它一直往下滚，
 * 所以自动滚动、暂停、行数上限这三件事在这里一次做掉。
 *
 * 数据全是真的：概要走 GET /api/jobs/{id}，日志走 SSE /api/jobs/{id}/events。
 * 连上时后端会先把历史事件回放一遍（最多 500 条），所以刷新页面不会看到空白日志框。
 */

const MAX_LOG_LINES = 200
/** 这三个状态到了就不会再变，取消按钮之类的操作要按它收起来 */
const TERMINAL_STATUS: JobStatus[] = ['SUCCESS', 'FAILED', 'CANCELLED']

interface LogLine {
  id: number
  time: string
  label: string
  tone: string
  text: string
}

/** 一个"任务点"：由 task.progress 事件累积出来，name 就是它的身份（同名的更新而不是新增）。 */
interface TaskPoint {
  name: string
  percent: number
  /** 首次发现的顺序，用于稳定排序 */
  order: number
  /** 最后一次出现的时间，epoch 秒 */
  at: number
}

const route = useRoute()
const jobId = String(route.params.id ?? '')

const job = ref<Job | null>(null)
const status = ref<JobStatus>('QUEUED')
const loadError = ref('')
const streamNote = ref('')

const logs = ref<LogLine[]>([])
const points = ref<TaskPoint[]>([])
const now = ref(Date.now())
/** 心跳不刷日志区（15 秒一次，刷屏没用），只拿它证明"进程还活着" */
const lastHeartbeat = ref<number | null>(null)

const paused = ref(false)
const logBox = ref<HTMLElement | null>(null)
const cancelOpen = ref(false)
const cancelling = ref(false)

let logSeq = 0
let unsubscribe: (() => void) | null = null
/** 页面切到过后台：浏览器会把后台标签页的定时器和渲染冻结（Chromium 约 5 分钟），
 * 回来后要主动对一次后端状态并重连事件流，把冻结期间漏掉的日志/进度补回来。 */
let wasHidden = false
/** 后端"先订阅、再回放"会在连接初期重复一小段事件。
 * 以最高已处理 seq 为水位，避免长期任务保存无限增长的 seq 集合。 */
let highestSeq = 0
let pointOrder = 0
let resizeObserver: ResizeObserver | null = null
let logContent: HTMLElement | null = null
let activityTimer = 0

const statusText: Record<JobStatus, string> = {
  QUEUED: '排队中',
  RUNNING: '运行中',
  SUCCESS: '已完成',
  FAILED: '失败',
  CANCELLED: '已取消',
}

const statusBadge: Record<JobStatus, string> = {
  QUEUED: 'badge badge-outline',
  RUNNING: 'badge badge-primary',
  SUCCESS: 'badge badge-success',
  FAILED: 'badge badge-error',
  CANCELLED: 'badge badge-neutral',
}

/** loguru 的等级映射到颜色；未知等级走中性色，不至于整行看不清 */
const levelTone: Record<string, string> = {
  INFO: 'text-info',
  DEBUG: 'text-neutral-content/40',
  WARNING: 'text-warning',
  ERROR: 'text-error',
}

const terminal = computed(() => TERMINAL_STATUS.includes(status.value))
const configuredConcurrency = computed(() => Math.max(1, Math.min(8, job.value?.chapterJobs ?? 4)) * 5)
const activePoints = computed(() =>
  points.value
    .filter((point) => point.percent < 100 && now.value / 1000 - point.at < 30)
    .sort((a, b) => a.order - b.order)
    .slice(0, configuredConcurrency.value),
)
const completedPoints = computed(() => points.value.filter((point) => point.percent >= 100).length)
const totalPointsPercent = computed(() =>
  points.value.length === 0 ? 0 : Math.round((completedPoints.value / points.value.length) * 100),
)

function pad(value: number): string {
  return String(value).padStart(2, '0')
}

/** 事件的 ts 是 epoch 秒（浮点），日志行按它显示本机时间，回放的历史行时间才是对的 */
function clockOf(seconds: number): string {
  const date = new Date(seconds * 1000)
  return pad(date.getHours()) + ':' + pad(date.getMinutes()) + ':' + pad(date.getSeconds())
}

/** 后端时间是 ISO-8601（UTC，结尾带 Z），转成本机时区的人话。 */
function humanTime(iso: string | null): string {
  if (!iso) return '—'
  const date = new Date(iso)
  const clock = pad(date.getHours()) + ':' + pad(date.getMinutes())
  const today = new Date()
  if (date.toDateString() === today.toDateString()) return '今天 ' + clock
  if (date.toDateString() === new Date(today.getTime() - 86400000).toDateString()) return '昨天 ' + clock
  return pad(date.getMonth() + 1) + '-' + pad(date.getDate()) + ' ' + clock
}

let scrollFrame = 0
function scrollToBottom() {
  // 合并同一帧内的多条 SSE 日志，待 Vue 更新并完成浏览器布局后再滚动。
  if (scrollFrame) cancelAnimationFrame(scrollFrame)
  void nextTick(() => {
    scrollFrame = requestAnimationFrame(() => {
      const box = logBox.value
      if (box && !paused.value) box.scrollTop = box.scrollHeight
      scrollFrame = 0
    })
  })
}

function pushLog(label: string, text: string, tone: string, at: number) {
  logs.value.push({ id: (logSeq += 1), time: clockOf(at), label, tone, text })
  // 只留最近 200 行：日志区是"看现场"不是存档，行数无限涨只会把渲染拖死
  if (logs.value.length > MAX_LOG_LINES) logs.value.splice(0, logs.value.length - MAX_LOG_LINES)
  // 暂停只停"自动滚到底"，行照样进列表——连接不能停，停下来就漏事件
  if (!paused.value) scrollToBottom()
}

/** 同名任务点更新最新百分比与时间，新名字才新增。这就是后端真有的信息，不用编章节。 */
function upsertPoint(name: string, percent: number, at: number) {
  const existing = points.value.find((point) => point.name === name)
  if (existing) {
    existing.percent = percent
    existing.at = at
    return
  }
  points.value.push({ name, percent, at, order: pointOrder++ })
}

function onEvent(event: JobEvent) {
  if (event.seq > 0) {
    if (event.seq <= highestSeq) return
    highestSeq = event.seq
  }

  switch (event.type) {
    case 'log':
      pushLog(event.level ?? 'INFO', event.msg ?? '', levelTone[(event.level ?? '').toUpperCase()] ?? 'text-neutral-content/70', event.ts)
      return
    case 'task.progress': {
      const name = event.name ?? '未命名任务点'
      const percent = Math.max(0, Math.min(100, event.percent ?? 0))
      upsertPoint(name, percent, event.ts)
      pushLog('进度', `${name} · ${percent}%${event.position && event.total ? ` · ${event.position}/${event.total}` : ''}`, 'text-info', event.ts)
      return
    }
    case 'heartbeat':
      lastHeartbeat.value = event.ts
      return
    case 'job.started':
      pushLog('事件', '已启动，日志开始回流', 'text-primary', event.ts)
      return
    case 'job.finished':
      status.value = 'SUCCESS'
      pushLog('事件', '任务已完成', 'text-success', event.ts)
      // 终态事件是最后一条：收到就关掉 EventSource，否则服务端关流后浏览器会自动重连、反复回放
      closeStream()
      void refresh()
      return
    case 'job.failed': {
      // 后端把"取消"也走 job.failed（只靠 status 区分），所以这里不能一律当失败显示
      const cancelled = (event.status ?? '').toLowerCase() === 'cancelled'
      status.value = cancelled ? 'CANCELLED' : 'FAILED'
      pushLog(
        '事件',
        cancelled ? '任务已取消' : '任务失败：' + (event.error ?? '详情见上方错误信息'),
        cancelled ? 'text-warning' : 'text-error',
        event.ts,
      )
      closeStream()
      void refresh()
      return
    }
  }
}

async function load() {
  try {
    const data = await jobsApi.get(jobId)
    job.value = data
    status.value = data.status
  } catch (error) {
    loadError.value = error instanceof ApiError
      ? (error.code === 'JOB_NOT_FOUND' ? '这个任务已经不在了（删账号会连带删掉它的任务与日志）。' : error.message)
      : String(error)
  }
}

/** 终态事件本身不带结束时间，再查一次才能把 finishedAt 与 error 显示准。 */
async function refresh() {
  try {
    const data = await jobsApi.get(jobId)
    job.value = data
    status.value = data.status
  } catch {
    // 已经拿到"结束"这个结论了，补查失败不该把页面弄成错误态
  }
}

/** 关掉当前 SSE 连接（页面卸载、收到终态、重连前都走这里）。 */
function closeStream() {
  unsubscribe?.()
  unsubscribe = null
}

/** 建立事件流：先回放历史，再接收实时事件。切回前台时重建一次，保证后台冻结期间的进度能补齐。 */
function connectStream() {
  closeStream()
  unsubscribe = subscribeJobEvents(jobId, {
    onEvent,
    onOpen: () => { streamNote.value = '' },
    onError: (message) => {
      streamNote.value = message
    },
  })
}

/** 切到后台只记个标记；切回前台立刻刷新任务状态并重连事件流。 */
function onVisibilityChange() {
  if (document.visibilityState === 'hidden') {
    wasHidden = true
    return
  }
  if (!wasHidden) return
  wasHidden = false
  now.value = Date.now()
  // 重连后的历史回放会带回最新进度事件和终态事件；先查一次任务行，状态不怕晚
  void refresh()
  if (!terminal.value) connectStream()
}

/** 从 bfcache 恢复时也补一次（此时不会触发 visibilitychange）。 */
function onPageShow(event: PageTransitionEvent) {
  if (!event.persisted) return
  now.value = Date.now()
  void refresh()
  if (!terminal.value) connectStream()
}

async function confirmCancel() {
  if (cancelling.value) return
  cancelling.value = true
  try {
    const updated = await jobsApi.cancel(jobId)
    job.value = updated
    status.value = updated.status
    cancelOpen.value = false
    // 日志不用自己补：后端会补发一条 status="cancelled" 的 job.failed，走同一条 SSE 到页面
  } catch (error) {
    loadError.value = error instanceof ApiError ? error.message : String(error)
    cancelOpen.value = false
  } finally {
    cancelling.value = false
  }
}

function togglePause() {
  paused.value = !paused.value
  if (!paused.value) scrollToBottom()
}

function clearLogs() {
  logs.value = []
  scrollToBottom()
}

watch(logs, () => {
  if (!paused.value) scrollToBottom()
}, { flush: 'post' })

onMounted(() => {
  activityTimer = window.setInterval(() => { now.value = Date.now() }, 1000)
  const box = logBox.value
  if (box) {
    logContent = box.querySelector('[data-log-content]')
    resizeObserver = new ResizeObserver(() => {
      if (!paused.value) scrollToBottom()
    })
    if (logContent) resizeObserver.observe(logContent)
  }
  void load()
  // 连上后回放历史事件，再接收实时事件；页面卸载时关闭连接。
  connectStream()
  document.addEventListener('visibilitychange', onVisibilityChange)
  window.addEventListener('pageshow', onPageShow)
})

// 不退订会漏内存：那条事件流连接还挂在 window 上，组件销毁后它继续往里塞数据
onUnmounted(() => {
  window.clearInterval(activityTimer)
  resizeObserver?.disconnect()
  resizeObserver = null
  logContent = null
  if (scrollFrame) cancelAnimationFrame(scrollFrame)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  window.removeEventListener('pageshow', onPageShow)
  closeStream()
})
</script>

<template>
  <div class="space-y-6">
    <BackLink to="/jobs" />

    <!-- 概要：状态、账号、起止时间，非终态才给取消 -->
    <header class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <div class="flex flex-wrap items-start justify-between gap-4">
        <div class="min-w-0 space-y-2">
          <div class="flex flex-wrap items-center gap-2">
            <span :class="statusBadge[status]">{{ statusText[status] }}</span>
            <h2 class="text-xl font-semibold tracking-tight text-base-content">
              {{ job?.accountName ?? '已删除的账号' }}
            </h2>
            <span class="text-xs text-base-content/40">任务 {{ jobId }}</span>
          </div>
          <p class="text-xs text-base-content/50">
            {{ job?.courseList.length ?? 0 }} 门课程 · 开始 {{ humanTime(job?.startedAt ?? null) }} ·
            结束 {{ humanTime(job?.finishedAt ?? null) }}
          </p>
          <p v-if="lastHeartbeat !== null" class="text-xs text-base-content/40">
            最后心跳 {{ clockOf(lastHeartbeat) }}
          </p>
        </div>

        <div v-if="!terminal" class="shrink-0">
          <button
            v-if="!cancelOpen"
            type="button"
            class="rounded-xl border border-error/40 px-4 py-2 text-sm font-medium text-error transition hover:bg-error/10"
            @click="cancelOpen = true"
          >
            取消任务
          </button>
          <div v-else class="flex gap-2">
            <button
              type="button"
              class="rounded-xl bg-error px-4 py-2 text-sm font-medium text-error-content transition hover:bg-error/90 disabled:opacity-50"
              :disabled="cancelling"
              @click="confirmCancel"
            >
              {{ cancelling ? '正在取消…' : '确定取消' }}
            </button>
            <button
              type="button"
              class="rounded-xl border border-base-300 px-4 py-2 text-sm font-medium text-base-content/70 transition hover:bg-base-200"
              @click="cancelOpen = false"
            >
              再想想
            </button>
          </div>
        </div>
      </div>

      <p v-if="cancelOpen" class="mt-3 text-xs text-error">
        取消会中断当前任务点，已完成的任务点进度保留。
      </p>

      <p v-if="loadError" class="mt-3 rounded-xl border border-error/30 bg-error/10 px-4 py-3 text-sm text-error">
        {{ loadError }}
      </p>

      <!-- 失败原因里含 worker 的 stderr 末段：太长，折叠起来当原始日志看 -->
      <details v-if="job?.error" class="mt-3">
        <summary class="cursor-pointer text-xs font-medium text-base-content/60 transition hover:text-base-content">
          查看原始日志（失败原因，含 stderr 末段）
        </summary>
        <pre class="mt-2 max-h-56 overflow-auto whitespace-pre-wrap break-words rounded-lg bg-neutral p-3 font-mono text-xs leading-relaxed text-neutral-content/80">{{ job.error }}</pre>
      </details>
    </header>

    <!-- 每个并发任务点各自显示进度，避免单条进度在不同任务点间跳动 -->
    <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <div class="flex flex-wrap items-baseline justify-between gap-2">
        <h3 class="text-sm font-medium text-base-content">并发任务进度</h3>
        <p class="text-sm text-base-content/60">进行中 {{ activePoints.length }} 个任务点</p>
      </div>

      <p class="mt-1 text-xs text-base-content/40">最多显示约 {{ configuredConcurrency }} 个活跃任务点。章节并发数乘以上游每章最多 5 个任务点线程。</p>
      <p v-if="activePoints.length === 0" class="mt-3 text-sm text-base-content/50">
        {{ points.length === 0 ? '等待任务进度事件…' : '当前没有进行中的任务点' }}
      </p>
      <ul v-else class="mt-3 space-y-3">
        <li v-for="point in activePoints" :key="point.name" class="space-y-1.5">
          <div class="flex items-center justify-between gap-3 text-sm">
            <span class="min-w-0 truncate text-base-content">{{ point.name }}</span>
            <span class="shrink-0 text-xs tabular-nums text-base-content/60">{{ point.percent }}%</span>
          </div>
          <div class="h-2 w-full overflow-hidden rounded-full bg-primary/15" role="progressbar" :aria-valuenow="point.percent" aria-valuemin="0" aria-valuemax="100" :aria-label="point.name">
            <div class="h-full rounded-full bg-primary transition-[width] duration-300" :style="{ width: point.percent + '%' }" />
          </div>
        </li>
      </ul>
      <div class="mt-5 border-t border-base-300 pt-4">
        <div class="flex items-center justify-between gap-2 text-xs text-base-content/60">
          <span>已发现任务点完成数（分母仅含已发现项）</span>
          <span class="tabular-nums">{{ completedPoints }} / {{ points.length }} · {{ totalPointsPercent }}%</span>
        </div>
        <div class="mt-2 h-2 w-full overflow-hidden rounded-full bg-success/15" role="progressbar" :aria-valuenow="totalPointsPercent" aria-valuemin="0" aria-valuemax="100" aria-label="任务点总进度">
          <div class="h-full rounded-full bg-success transition-[width] duration-300" :style="{ width: totalPointsPercent + '%' }" />
        </div>
      </div>
    </section>

    <!-- 任务点清单：从 task.progress 事件累积，同名更新、新名新增 -->
    <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <div class="flex flex-wrap items-baseline justify-between gap-2">
        <h3 class="text-sm font-medium text-base-content">任务点</h3>
        <span class="text-xs text-base-content/40">来自实时进度事件，按首次出现的顺序累积</span>
      </div>

      <p v-if="points.length === 0" class="mt-3 text-sm text-base-content/50">
        还没有进度事件。任务开始跑起来以后，这里会一个个冒出来。
      </p>

      <ul v-else class="mt-3 divide-y divide-base-300">
        <li
          v-for="point in points"
          :key="point.name"
          class="flex flex-wrap items-center gap-3 py-2.5"
        >
          <span
            class="w-16 justify-center"
            :class="point.percent >= 100 ? 'badge badge-success badge-sm' : 'badge badge-primary badge-sm'"
          >{{ point.percent >= 100 ? '完成' : '进行中' }}</span>
          <span
            class="min-w-0 flex-1 truncate text-sm"
            :class="point.percent >= 100 ? 'text-base-content/50' : 'text-base-content'"
          >{{ point.name }}</span>
          <div class="flex w-32 items-center gap-2">
            <div class="h-2 w-20 shrink-0 overflow-hidden rounded-full bg-primary/15" role="progressbar" :aria-valuenow="point.percent" aria-valuemin="0" aria-valuemax="100" :aria-label="point.name">
              <div class="h-full rounded-full bg-primary transition-[width] duration-300" :style="{ width: point.percent + '%' }" />
            </div>
            <span class="text-xs tabular-nums text-base-content/40">{{ point.percent }}%</span>
          </div>
          <span class="w-20 text-right text-xs tabular-nums text-base-content/40">{{ clockOf(point.at) }}</span>
        </li>
      </ul>
    </section>

    <!-- 实时日志：黑底等宽、自动滚到底、上限 200 行 -->
    <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="flex flex-wrap items-baseline gap-2">
          <h3 class="text-sm font-medium text-base-content">实时日志</h3>
          <span class="text-xs text-base-content/40">
            {{ paused ? '已暂停滚动' : terminal ? '已结束' : '实时推送中' }} · 最多保留 {{ MAX_LOG_LINES }} 行
          </span>
        </div>
        <div class="flex gap-2">
          <button
            type="button"
            class="rounded-lg border border-base-300 px-3 py-1.5 text-xs font-medium text-base-content/70 transition hover:bg-base-200 disabled:cursor-not-allowed disabled:text-base-content/30"
            :disabled="terminal"
            @click="togglePause"
          >
            {{ paused ? '继续滚动' : '暂停滚动' }}
          </button>
          <button
            type="button"
            class="rounded-lg border border-base-300 px-3 py-1.5 text-xs font-medium text-base-content/70 transition hover:bg-base-200"
            @click="clearLogs"
          >
            清空
          </button>
        </div>
      </div>

      <p v-if="streamNote" class="mt-2 text-xs text-warning">{{ streamNote }}</p>

      <div
        ref="logBox"
        class="mt-3 h-80 overflow-y-auto rounded-xl bg-neutral px-4 py-3 font-mono text-xs leading-relaxed"
      >
        <div data-log-content class="min-h-full">
        <p v-if="logs.length === 0" class="text-neutral-content/40">等待日志…（刷新页面会重放历史日志）</p>
        <p v-for="line in logs" :key="line.id" class="whitespace-pre-wrap break-words">
          <span class="text-neutral-content/40">{{ line.time }}</span>
          <span class="mx-2 inline-block w-16 font-semibold" :class="line.tone">{{ line.label }}</span>
          <span class="text-neutral-content/80">{{ line.text }}</span>
        </p>
        </div>
      </div>
    </section>
  </div>
</template>
