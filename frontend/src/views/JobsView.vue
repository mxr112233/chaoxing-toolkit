<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ApiError, jobsApi } from '@/api/client'
import type { Job, JobStatus } from '@/api/types'
import ConfirmDialog from '@/components/ConfirmDialog.vue'

/**
 * 任务列表。
 *
 * 状态筛选走服务端 query（GET /api/jobs?status=），不是把全部拉回来再前端 filter：
 * 任务会一直攒下去，全量拉取的代价随使用时间线性增长，而"只看失败的"这种筛选
 * 恰恰是最需要它便宜的地方。
 */

const router = useRouter()

/** ALL 就是"不传 status"。后端认大写也认小写，前端统一用大写省得对不上。 */
const filters: { key: string; label: string }[] = [
  { key: 'ALL', label: '全部' },
  { key: 'QUEUED', label: '排队中' },
  { key: 'RUNNING', label: '运行中' },
  { key: 'SUCCESS', label: '已完成' },
  { key: 'FAILED', label: '失败' },
  { key: 'CANCELLED', label: '已取消' },
]

const statusFilter = ref('ALL')
const jobs = ref<Job[]>([])
const loading = ref(true)
const loadError = ref('')
/** 取消会真的杀掉正在跑的进程，所以先弹一次确认 */
const cancelTarget = ref<Job | null>(null)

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

/** 秒级时钟。只用来让"运行中"的耗时一直往前走，不产生任何任务数据。 */
const clockTick = ref(Date.now())
let clockTimer: ReturnType<typeof setInterval> | null = null

/** 耗时不摆秒表（00:18:32），那个精度对"跑了多久"没有信息量。 */
function humanSpan(ms: number): string {
  const total = Math.max(0, Math.floor(ms / 1000))
  const hours = Math.floor(total / 3600)
  const minutes = Math.floor((total % 3600) / 60)
  if (hours > 0) return hours + ' 小时 ' + minutes + ' 分'
  if (minutes > 0) return minutes + ' 分 ' + (total % 60) + ' 秒'
  return total + ' 秒'
}

/** 起止时间都给全才叫"耗时"；运行中的用当前时钟兜末尾。 */
function elapsedOf(job: Job): string {
  if (!job.startedAt) return '未开始'
  const start = new Date(job.startedAt).getTime()
  const end = job.finishedAt ? new Date(job.finishedAt).getTime() : clockTick.value
  return humanSpan(end - start)
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    jobs.value = await jobsApi.list(statusFilter.value === 'ALL' ? undefined : statusFilter.value)
  } catch (error) {
    // ApiError 的 message 就是后端写给人看的中文，直接显示比翻译一遍更准
    loadError.value = error instanceof ApiError ? error.message : String(error)
  } finally {
    loading.value = false
  }
}

function selectFilter(key: string) {
  if (statusFilter.value === key) return
  statusFilter.value = key
  void load()
}

function openDetail(job: Job) {
  void router.push({ name: 'job-detail', params: { id: job.id } })
}

let cancelling = false

async function confirmCancel() {
  const target = cancelTarget.value
  if (!target || cancelling) return
  cancelling = true
  cancelTarget.value = null
  try {
    await jobsApi.cancel(target.id)
    await load()
  } catch (error) {
    loadError.value = error instanceof ApiError ? error.message : String(error)
  } finally {
    cancelling = false
  }
}

onMounted(() => {
  void load()
  clockTimer = setInterval(() => {
    clockTick.value = Date.now()
  }, 1000)
})

// 定时器不会跟着组件被回收，不显式清掉的话每进出一次这一页就多一个在后台跑的循环
onUnmounted(() => {
  if (clockTimer !== null) clearInterval(clockTimer)
})
</script>

<template>
  <div class="space-y-6">
    <header class="flex flex-wrap items-start justify-between gap-4">
      <div class="space-y-1">
        <h2 class="text-2xl font-semibold tracking-tight text-base-content">任务</h2>
        <p class="text-sm text-base-content/60">选账号和课程，点开始就会在后台跑。</p>
      </div>
      <RouterLink
        to="/jobs/new"
        class="shrink-0 rounded-xl bg-primary px-4 py-2.5 text-sm font-medium text-primary-content transition hover:bg-primary/90"
      >
        新建任务
      </RouterLink>
    </header>

    <div class="tabs tabs-boxed tabs-sm w-fit">
      <button
        v-for="item in filters"
        :key="item.key"
        type="button"
        class="tab"
        :class="statusFilter === item.key ? 'tab-active' : ''"
        @click="selectFilter(item.key)"
      >
        {{ item.label }}
      </button>
    </div>

    <p
      v-if="loadError"
      class="rounded-xl border border-error/30 bg-error/10 px-4 py-3 text-sm text-error"
    >
      {{ loadError }}
    </p>

    <section class="overflow-hidden rounded-2xl border border-base-300 bg-base-100">
      <p v-if="loading" class="px-5 py-8 text-center text-sm text-base-content/50">正在读取任务…</p>

      <div v-else-if="jobs.length === 0" class="space-y-1 px-5 py-10 text-center">
        <p class="text-sm text-base-content/60">
          {{ statusFilter === 'ALL' ? '还没有任务。' : '这个状态下没有任务。' }}
        </p>
        <p class="text-xs text-base-content/40">点右上角「新建任务」，选好账号和课程就会开始跑。</p>
      </div>

      <ul v-else class="divide-y divide-base-300">
        <li
          v-for="job in jobs"
          :key="job.id"
          class="flex cursor-pointer flex-wrap items-center gap-3 px-5 py-3.5 transition hover:bg-base-200/50"
          @click="openDetail(job)"
        >
          <span :class="statusBadge[job.status]">{{ statusText[job.status] }}</span>
          <span class="text-sm font-medium text-base-content">{{ job.accountName ?? '已删除的账号' }}</span>
          <span class="text-xs text-base-content/50">{{ job.courseList.length }} 门课程</span>
          <span class="min-w-0 flex-1 truncate text-xs text-base-content/40" :title="job.currentTask ?? ''">
            {{ job.currentTask ?? '暂无当前任务点' }}
          </span>
          <div class="flex w-32 items-center gap-2">
            <progress class="progress progress-primary h-2 w-20" :value="job.progress" max="100" />
            <span class="text-xs tabular-nums text-base-content/50">{{ job.progress }}%</span>
          </div>
          <span class="w-24 text-right text-xs tabular-nums text-base-content/40">{{ elapsedOf(job) }}</span>

          <button
            v-if="job.status === 'RUNNING'"
            type="button"
            class="rounded-lg border border-error/40 px-3 py-1.5 text-xs font-medium text-error transition hover:bg-error/10"
            @click.stop="cancelTarget = job"
          >
            取消
          </button>
          <button
            v-else
            type="button"
            class="rounded-lg border border-base-300 px-3 py-1.5 text-xs font-medium text-base-content/70 transition hover:bg-base-200"
            @click.stop="openDetail(job)"
          >
            详情
          </button>
        </li>
      </ul>
    </section>

    <p class="text-xs text-base-content/40">
      进度是「当前任务点」的百分比，不是整个任务的完成度；点任意一行看实时日志。
    </p>

    <ConfirmDialog
      :open="cancelTarget !== null"
      title="取消这个任务？"
      :message="cancelTarget
        ? '「' + (cancelTarget.accountName ?? '已删除的账号') + '」的任务会被中断，已完成的任务点进度保留。'
        : ''"
      confirm-text="确定取消"
      cancel-text="再想想"
      danger
      @confirm="confirmCancel"
      @cancel="cancelTarget = null"
    />
  </div>
</template>
