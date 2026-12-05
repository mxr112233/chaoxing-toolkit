<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ApiError, overviewApi } from '@/api/client'
import type { JobStatus, Overview } from '@/api/types'

/**
 * 总览页。只回答一个问题：现在有事在跑吗？
 * 所以顺序是 数字 → 正在执行 → 最近完成，越靠上越"当下"。
 *
 * 数据一次取全（/api/overview），四个数字直接用后端算好的值——
 * 页面里再 filter 一遍列表，只会制造"卡片写 3、列表只有 2 条"这种对不上的情况。
 */

const route = useRoute()

const data = ref<Overview | null>(null)
const loading = ref(true)
const errorMessage = ref('')

async function load() {
  loading.value = true
  errorMessage.value = ''
  try {
    data.value = await overviewApi.get()
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.message : String(error)
  } finally {
    loading.value = false
  }
}

onMounted(load)

/** 自测用：/overview?empty=1 强制走空态分支，不用为了看一眼空态去改数据。 */
const forceEmpty = computed(() => route.query.empty === '1')

/** 空态与"还没取回来"共用同一份零值，模板里就不必到处写 v-if */
const EMPTY: Overview = {
  runningCount: 0,
  successToday: 0,
  failedToday: 0,
  accountCount: 0,
  running: [],
  recent: [],
}

const view = computed<Overview>(() => (forceEmpty.value ? EMPTY : (data.value ?? EMPTY)))

const stats = computed(() => [
  { key: 'running', label: '运行中任务', value: view.value.runningCount, hint: '正在占用的账号数', tone: 'text-base-content' },
  { key: 'success', label: '今日完成', value: view.value.successToday, hint: '今天跑完的任务', tone: 'text-success' },
  { key: 'failed', label: '今日失败', value: view.value.failedToday, hint: '点进任务看原因', tone: 'text-error' },
  { key: 'accounts', label: '累计账号', value: view.value.accountCount, hint: '本地保存的学习通账号', tone: 'text-base-content' },
])

const headline = computed(() =>
  view.value.runningCount === 0
    ? '当前没有任务在跑，可以安心关掉窗口。'
    : String(view.value.runningCount) + ' 个任务正在执行，下面是实时进度。',
)

/** 账号被删过之后后端给 null，直接显示空白会让人以为页面坏了 */
function accountLabel(name: string | null): string {
  return name ?? '已删除的账号'
}

function formatTime(value: string | null): string {
  if (!value) return '—'
  const at = new Date(value)
  return Number.isNaN(at.getTime()) ? value : at.toLocaleString('zh-CN', { hour12: false })
}

const statusText: Record<JobStatus, string> = {
  QUEUED: '排队中',
  RUNNING: '运行中',
  SUCCESS: '完成',
  FAILED: '失败',
  CANCELLED: '已取消',
}

const statusClass: Record<JobStatus, string> = {
  QUEUED: 'badge badge-ghost badge-sm',
  RUNNING: 'badge badge-primary badge-sm',
  SUCCESS: 'badge badge-success badge-sm',
  FAILED: 'badge badge-error badge-sm',
  CANCELLED: 'badge badge-ghost badge-sm',
}
</script>

<template>
  <div class="space-y-6">
    <header class="space-y-1">
      <h2 class="text-2xl font-semibold tracking-tight text-base-content">总览</h2>
      <p class="text-sm text-base-content/60">{{ headline }}</p>
    </header>

    <!-- 取不回来时先给一句能指导行动的话，数字卡停在零值不装作正常 -->
    <div v-if="errorMessage" class="rounded-xl border border-error/30 bg-error/10 p-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <p class="text-sm font-medium text-base-content">{{ errorMessage }}</p>
        <button
          type="button"
          class="rounded-lg border border-base-300 px-3 py-1.5 text-xs font-medium text-base-content/70 transition hover:bg-base-200"
          @click="load"
        >
          重试
        </button>
      </div>
    </div>

    <!-- 四张统计卡 -->
    <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
      <div
        v-for="item in stats"
        :key="item.key"
        class="rounded-2xl border border-base-300 bg-base-100 p-5"
      >
        <p class="text-xs font-medium text-base-content/50">{{ item.label }}</p>
        <p class="mt-2 text-2xl font-semibold tabular-nums" :class="item.tone">
          <span v-if="loading" class="loading loading-spinner loading-sm"></span>
          <template v-else>{{ item.value }}</template>
        </p>
        <p class="mt-1 text-xs text-base-content/40">{{ item.hint }}</p>
      </div>
    </div>

    <!-- 正在执行 -->
    <section class="space-y-3">
      <div class="flex items-baseline justify-between gap-4">
        <h3 class="text-sm font-medium text-base-content">正在执行</h3>
        <RouterLink to="/jobs" class="text-xs text-base-content/50 transition hover:text-base-content">
          全部任务 →
        </RouterLink>
      </div>

      <div
        v-if="view.running.length === 0"
        class="rounded-2xl border border-dashed border-base-300 bg-base-100 px-5 py-12 text-center"
      >
        <p class="text-sm font-medium text-base-content/80">现在没有任务在跑</p>
        <p class="mx-auto mt-1 max-w-xs text-sm leading-relaxed text-base-content/50">
          去「新建任务」挑个账号和课程，点开始就会出现在这里。
        </p>
        <RouterLink
          to="/jobs/new"
          class="mt-5 inline-block rounded-xl bg-primary px-4 py-2 text-sm font-medium text-primary-content transition hover:bg-primary/90"
        >
          新建任务
        </RouterLink>
      </div>

      <div v-else class="space-y-3">
        <RouterLink
          v-for="job in view.running"
          :key="job.id"
          :to="{ name: 'job-detail', params: { id: job.id } }"
          class="block rounded-2xl border border-base-300 bg-base-100 p-5 transition hover:border-primary/40 hover:bg-base-200/40"
        >
          <div class="flex flex-wrap items-start justify-between gap-3">
            <div class="min-w-0">
              <div class="flex items-center gap-2">
                <span class="badge badge-primary badge-sm">运行中</span>
                <p class="truncate text-sm font-medium text-base-content">{{ accountLabel(job.accountName) }}</p>
              </div>
              <p class="mt-1 truncate text-xs text-base-content/50">{{ job.currentTask ?? '正在准备，还没有上报任务点' }}</p>
            </div>
            <span class="shrink-0 text-xs font-medium text-primary">查看详情 →</span>
          </div>

          <div class="mt-4 flex items-center gap-3">
            <progress class="progress progress-primary h-2 flex-1" :value="job.progress" max="100" />
            <span class="w-10 shrink-0 text-right text-xs tabular-nums text-base-content/50">{{ job.progress }}%</span>
          </div>
          <div class="mt-2 flex flex-wrap items-center justify-between gap-2 text-xs text-base-content/50">
            <span class="min-w-0 truncate">进度是当前任务点的百分比，不是整个任务</span>
            <span class="shrink-0 tabular-nums">开始于 {{ formatTime(job.startedAt) }}</span>
          </div>
        </RouterLink>
      </div>
    </section>

    <!-- 最近完成 -->
    <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <div class="flex items-baseline justify-between gap-4">
        <h3 class="text-sm font-medium text-base-content">最近完成</h3>
        <span class="text-xs text-base-content/40">最新在上面</span>
      </div>

      <p v-if="view.recent.length === 0" class="mt-6 pb-2 text-center text-sm text-base-content/50">
        还没有执行记录。跑完第一个任务后，这里会留一条。
      </p>

      <ul v-else class="mt-3 divide-y divide-base-300">
        <li v-for="job in view.recent" :key="job.id">
          <RouterLink
            :to="{ name: 'job-detail', params: { id: job.id } }"
            class="flex flex-wrap items-center gap-3 py-3 transition hover:text-primary"
          >
            <span :class="statusClass[job.status]">{{ statusText[job.status] }}</span>
            <span class="text-sm font-medium text-base-content">{{ accountLabel(job.accountName) }}</span>
            <span class="text-xs text-base-content/50">{{ job.courseCount }} 门课程</span>
            <span class="ml-auto text-xs tabular-nums text-base-content/40">{{ formatTime(job.finishedAt) }}</span>
          </RouterLink>
        </li>
      </ul>
    </section>

    <p class="text-xs text-base-content/40">
      想单独看一眼空态：在地址后面加 <code>?empty=1</code>，数据不会被改动。
    </p>
  </div>
</template>
