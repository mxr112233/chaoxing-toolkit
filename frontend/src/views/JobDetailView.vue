<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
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
const currentTask = ref<string | null>(null)
const progress = ref(0)
/** 心跳不刷日志区（15 秒一次，刷屏没用），只拿它证明"进程还活着" */
const lastHeartbeat = ref<number | null>(null)

const paused = ref(false)
const logBox = ref<HTMLElement | null>(null)
const cancelOpen = ref(false)
const cancelling = ref(false)

let logSeq = 0
let unsubscribe: (() => void) | null = null
/**
 * 后端"先订阅、再回放"是为了不漏事件，代价是连接初期可能同一条事件到两次。
 * 用 worker 写的 seq 去重；补发的终态事件 seq 固定是 0，不能进这个集合，否则第二条会被吞。
 */
const seenSeqs = new Set<number>()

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
const donePoints = computed(() => points.value.filter((point) => point.percent >= 100).length)
const donePercent = computed(() =>
  points.value.length === 0 ? 0 : Math.round((donePoints.value / points.value.length) * 100),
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

function scrollToBottom() {
  // 新的一行要等 Vue 渲染完 DOM 才真正撑高容器，所以滚动放进 nextTick
  nextTick(() => {
    const box = logBox.value
    if (box) box.scrollTop = box.scrollHeight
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
  points.value.push({ name, percent, at })
}

function onEvent(event: JobEvent) {
  if (event.seq > 0) {
    if (seenSeqs.has(event.seq)) return
    seenSeqs.add(event.seq)
  }

  switch (event.type) {
    case 'log':
      pushLog(event.level ?? 'INFO', event.msg ?? '', levelTone[(event.level ?? '').toUpperCase()] ?? 'text-neutral-content/70', event.ts)
      return
    case 'task.progress': {
      const name = event.name ?? '未命名任务点'
      const percent = Math.max(0, Math.min(100, event.percent ?? 0))
      currentTask.value = name
      progress.value = percent
      upsertPoint(name, percent, event.ts)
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
    progress.value = data.progress
    currentTask.value = data.currentTask
  } catch (error) {
    loadError.value = error instanceof ApiError
      ? (error.code === 'JOB_NOT_FOUND' ? '这个任务已经不在了（删账号会连带删掉它的任务与日志）。' : error.message)
      : String(error)
  }
}

/** 终态事件本身不带结束时间，再查一次才能把 finishedAt 与 error 显示准。 */
async function refresh() {
  try {
    job.value = await jobsApi.get(jobId)
  } catch {
    // 已经拿到"结束"这个结论了，补查失败不该把页面弄成错误态
  }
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

onMounted(() => {
  void load()
  // 连上先回放历史事件；收到终态时 client.ts 会自己 close()，不会重连把历史再放一遍
  unsubscribe = subscribeJobEvents(jobId, {
    onEvent,
    onError: (message) => {
      streamNote.value = message
    },
  })
})

// 不退订会漏内存：那条事件流连接还挂在 window 上，组件销毁后它继续往里塞数据
onUnmounted(() => {
  unsubscribe?.()
  unsubscribe = null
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

    <!-- 当前任务点与整体完成度 -->
    <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <div class="flex flex-wrap items-baseline justify-between gap-2">
        <h3 class="text-sm font-medium text-base-content">当前任务点</h3>
        <p class="text-sm text-base-content/60">
          已完成
          <span class="font-semibold text-base-content">{{ donePoints }}</span>
          / 共 {{ points.length }} 个任务点
        </p>
      </div>
      <p class="mt-2 text-sm text-base-content/70">
        当前任务：<span class="font-medium text-base-content">{{ currentTask ?? '暂无' }}</span>
        <span class="ml-1 text-xs tabular-nums text-base-content/50">{{ progress }}%</span>
      </p>
      <progress class="progress progress-primary mt-3 h-2 w-full" :value="progress" max="100" />
      <progress class="progress progress-success mt-2 h-1.5 w-full" :value="donePercent" max="100" />
      <p class="mt-2 text-xs text-base-content/40">
        两条进度条不一样：上面是「当前这个任务点」走到哪了（后端 progress 字段就是这个意思），
        下面是「有多少个任务点已经到了 100%」（{{ donePercent }}%）。
      </p>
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
            <progress class="progress progress-primary h-2 w-20" :value="point.percent" max="100" />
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
        <p v-if="logs.length === 0" class="text-neutral-content/40">等待日志…（刷新页面会重放历史日志）</p>
        <p v-for="line in logs" :key="line.id" class="whitespace-pre-wrap break-words">
          <span class="text-neutral-content/40">{{ line.time }}</span>
          <span class="mx-2 inline-block w-16 font-semibold" :class="line.tone">{{ line.label }}</span>
          <span class="text-neutral-content/80">{{ line.text }}</span>
        </p>
      </div>
    </section>
  </div>
</template>
