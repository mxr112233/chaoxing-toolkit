<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import BackLink from '@/components/BackLink.vue'
import FeedbackAlert from '@/components/FeedbackAlert.vue'
import { ApiError, accountsApi, jobsApi } from '@/api/client'
import type { Account, Course } from '@/api/types'

/**
 * 新建任务页。这是 PC 端最核心的交互，也是后端 /api/jobs 该收什么参数的依据。
 *
 * 三个区块从上到下平铺，不用分步向导——参数就这么多，能一屏看完就别让人翻页。
 *
 * 课程按账号加载和选择，提交时每个账号只会收到自己选择的课程。
 */

const router = useRouter()

const accounts = ref<Account[]>([])
const accountsLoading = ref(true)
const accountsError = ref('')

/** 选中的账号 id。用数组而不是 Set，是为了 v-for / includes 在模板里读起来更直白。 */
const pickedAccounts = ref<number[]>([])
const accountCourses = ref<Record<number, Course[]>>({})
const selectedCourses = ref<Record<number, string[]>>({})
const courseLoading = ref<Record<number, boolean>>({})
const courseErrors = ref<Record<number, string>>({})

const speed = ref('1.5')
/** 手动输入，允许空字符串（清空输入框时会变成 ''），所以类型放宽后靠 chapterJobsValid 兜住 */
const chapterJobs = ref<number | ''>(4)
const notopenAction = ref<'retry' | 'continue'>('retry')
const taskType = ref<'COURSE' | 'HOMEWORK'>('COURSE')
const submitHomework = ref(true)
const homeworkMode = ref<'auto' | 'links'>('auto')
const homeworkSeed = ref('')
const homeworkLinksText = ref('')

const submitting = ref(false)
/** 提交失败的原因。后端的 message 就是能直接显示的中文，这里只补一个机器码方便排查。 */
const submitError = ref<{ title: string; code: string; raw: string | null } | null>(null)

const CHAPTER_JOBS_MIN = 1
/**
 * 上限 8 来自实测踩坑：8 并发 + 2 倍速连跑，第二天平台把进度清零了。
 * 平台对"单位时间走过多少内容"有速度判定，超过就当作弊处理。
 * 所以并发和倍速不能各自独立地开到最大，得成对约束（D19）。
 */
const CHAPTER_JOBS_MAX = 8
/** 并发超过这个值就禁止 2 倍速——两个都在高位，被判定超速的概率陡增 */
const FAST_SPEED_LOCK_AT_JOBS = 6
const chapterJobsValid = computed(() => {
  const value = chapterJobs.value
  return typeof value === 'number' && Number.isInteger(value)
    && value >= CHAPTER_JOBS_MIN && value <= CHAPTER_JOBS_MAX
})

/** 并发超过 6 时，2 倍速这条路就关掉 */
const speedLocked = computed(() =>
  typeof chapterJobs.value === 'number' && chapterJobs.value > FAST_SPEED_LOCK_AT_JOBS,
)

// 用户先选了 2 倍速、又把并发往上调时，不能假装没事——直接把倍速降回来并让他看见
watch(speedLocked, (locked) => {
  if (locked && speed.value === '2') speed.value = '1.5'
})

/**
 * 课程 ID 允许逗号、中文逗号、顿号、空格、换行混着粘：
 * 用户通常是从表格或聊天记录里复制一串，指望他手动改成统一分隔符不现实。
 */
const homeworkLinks = computed(() =>
  Array.from(new Set(homeworkLinksText.value.split(/[\s,，]+/).map((item) => item.trim()).filter(Boolean))),
)
const isHttpLink = (value: string) => /^https?:\/\//i.test(value)
const homeworkLinksValid = computed(() =>
  homeworkMode.value !== 'links' || (homeworkLinks.value.length > 0 && homeworkLinks.value.every(isHttpLink)),
)
const homeworkSeedValid = computed(() =>
  taskType.value !== 'HOMEWORK' || homeworkMode.value !== 'auto'
    || !homeworkSeed.value.trim() || isHttpLink(homeworkSeed.value.trim()),
)
const canSubmit = computed(() => {
  if (pickedAccounts.value.length === 0) return false
  if (taskType.value === 'COURSE') {
    return pickedAccounts.value.every((id) => (selectedCourses.value[id]?.length ?? 0) > 0)
      && chapterJobsValid.value
  }
  if (!homeworkLinksValid.value || !homeworkSeedValid.value) return false
  if (homeworkMode.value === 'links') return true
  return pickedAccounts.value.every((id) => (selectedCourses.value[id]?.length ?? 0) > 0)
})

/** 手机号打码：截图或投屏时不该把完整登录名带出去。 */
function maskUsername(username: string): string {
  if (username.length <= 7) return username
  return username.slice(0, 3) + '****' + username.slice(-4)
}

function toggleAccount(id: number) {
  const wasPicked = pickedAccounts.value.includes(id)
  pickedAccounts.value = wasPicked
    ? pickedAccounts.value.filter((item) => item !== id)
    : [...pickedAccounts.value, id]
  if (!wasPicked && !accountCourses.value[id]) void loadCourses(id)
}

async function loadCourses(id: number) {
  courseLoading.value[id] = true
  delete courseErrors.value[id]
  try {
    accountCourses.value[id] = await accountsApi.courses(id)
    selectedCourses.value[id] ??= []
  } catch (error) {
    courseErrors.value[id] = error instanceof ApiError ? error.message : String(error)
  } finally {
    courseLoading.value[id] = false
  }
}

function toggleCourse(accountId: number, courseId: string) {
  const current = selectedCourses.value[accountId] ?? []
  selectedCourses.value[accountId] = current.includes(courseId)
    ? current.filter((id) => id !== courseId)
    : [...current, courseId]
}

async function loadAccounts() {
  accountsLoading.value = true
  accountsError.value = ''
  try {
    accounts.value = await accountsApi.list()
  } catch (error) {
    accountsError.value = error instanceof ApiError ? error.message : String(error)
  } finally {
    accountsLoading.value = false
  }
}

async function submit() {
  if (!canSubmit.value || submitting.value) return
  submitting.value = true
  submitError.value = null
  try {
    const created = []
    for (const accountId of pickedAccounts.value) {
      try {
        const homework = taskType.value === 'HOMEWORK'
        const linksMode = homework && homeworkMode.value === 'links'
        created.push(...await jobsApi.create({
          accountIds: [accountId],
          courseList: linksMode ? [] : (selectedCourses.value[accountId] ?? []),
          chapterJobs: typeof chapterJobs.value === 'number' ? chapterJobs.value : undefined,
          speed: Number(speed.value),
          notopenAction: notopenAction.value,
          taskType: taskType.value,
          homeworkLinks: linksMode ? homeworkLinks.value : undefined,
          homeworkSeed: homework && homeworkMode.value === 'auto' ? (homeworkSeed.value.trim() || undefined) : undefined,
          submitHomework: homework ? submitHomework.value : undefined,
        }))
      } catch (error) {
        if (created.length > 0) {
          submitError.value = error instanceof ApiError
            ? { title: `已为 ${created.length} 个账号创建任务，其余账号创建失败：${error.message}`, code: error.code, raw: error.raw }
            : { title: `已为 ${created.length} 个账号创建任务，其余账号创建失败：${String(error)}`, code: 'UNKNOWN', raw: null }
          return
        }
        throw error
      }
    }
    // 一个账号一条任务。直接进第一条的详情页，用户当场就能看到实时日志，
    // 比丢回列表再自己找一遍顺手——这正是他此刻最想确认的事。
    const first = created[0]
    await router.push(first
      ? { name: 'job-detail', params: { id: first.id } }
      : { name: 'jobs' })
  } catch (error) {
    // 409 ACCOUNT_BUSY / ACCOUNT_DISABLED、400 SPEED_LOCKED_BY_CONCURRENCY 等都走这里，
    // 区别只在后端给的 message，页面不再自己编一套话术
    submitError.value = error instanceof ApiError
      ? { title: error.message, code: error.code, raw: error.raw }
      : { title: '提交失败：' + String(error), code: 'UNKNOWN', raw: null }
  } finally {
    submitting.value = false
  }
}

onMounted(loadAccounts)
</script>

<template>
  <div class="space-y-6">
    <header class="space-y-1">
      <BackLink class="mb-2" />
      <h2 class="text-2xl font-semibold tracking-tight text-base-content">新建任务</h2>
      <p class="text-sm text-base-content/60">选好账号和课程就能开始，参数不懂就保持默认。</p>
    </header>

    <!-- ① 账号 -->
    <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <div class="flex items-baseline justify-between">
        <h3 class="text-sm font-medium text-base-content">① 用哪些账号</h3>
        <span class="text-xs text-base-content/40">可多选，会按顺序排队执行</span>
      </div>

      <p v-if="accountsLoading" class="mt-4 text-sm text-base-content/50">正在读取账号…</p>

      <p v-else-if="accountsError" class="mt-4 rounded-xl border border-error/30 bg-error/10 px-4 py-3 text-sm text-error">
        {{ accountsError }}
      </p>

      <p v-else-if="accounts.length === 0" class="mt-4 rounded-xl border border-dashed border-base-300 px-4 py-6 text-sm text-base-content/60">
        还没有账号。先去
        <RouterLink to="/accounts" class="text-primary hover:underline">账号页</RouterLink>
        加一个学习通账号。
      </p>

      <div v-else class="mt-4 grid gap-3 sm:grid-cols-2">
        <label
          v-for="account in accounts"
          :key="account.id"
          class="flex items-center gap-3 rounded-xl border p-3 transition"
          :class="!account.enabled
            ? 'cursor-not-allowed border-base-300 opacity-60'
            : pickedAccounts.includes(account.id)
              ? 'cursor-pointer border-primary bg-primary/5'
              : 'cursor-pointer border-base-300 hover:bg-base-200/60'"
        >
          <input
            type="checkbox"
            class="checkbox checkbox-primary checkbox-sm rounded"
            :checked="pickedAccounts.includes(account.id)"
            :disabled="!account.enabled"
            @change="toggleAccount(account.id)"
          />
          <span class="min-w-0 flex-1">
            <span class="block truncate text-sm font-medium text-base-content">{{ account.name }}</span>
            <span class="block text-xs text-base-content/50">{{ maskUsername(account.username) }}</span>
          </span>
          <span v-if="!account.enabled" class="badge badge-ghost badge-sm">已停用</span>
        </label>
      </div>

      <p class="mt-3 text-xs text-base-content/40">
        同一个账号同时只跑一个任务：它已经在跑时，后端会拒绝这次的创建并把原因告诉你。
      </p>
    </section>

    <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <h3 class="text-sm font-medium text-base-content">任务类型</h3>
      <div class="mt-3 flex gap-2">
        <button type="button" class="btn btn-sm" :class="taskType === 'COURSE' ? 'btn-primary' : 'btn-ghost'" @click="taskType = 'COURSE'">课程进度</button>
        <button type="button" class="btn btn-sm" :class="taskType === 'HOMEWORK' ? 'btn-primary' : 'btn-ghost'" @click="taskType = 'HOMEWORK'">作业处理</button>
      </div>
      <div v-if="taskType === 'HOMEWORK'" class="mt-4 space-y-4">
        <div>
          <span class="mb-2 block text-xs font-medium text-base-content/70">作业范围</span>
          <div class="flex flex-wrap gap-2">
            <button type="button" class="btn btn-sm" :class="homeworkMode === 'auto' ? 'btn-primary' : 'btn-ghost'" @click="homeworkMode = 'auto'">自动查找所选课程</button>
            <button type="button" class="btn btn-sm" :class="homeworkMode === 'links' ? 'btn-primary' : 'btn-ghost'" @click="homeworkMode = 'links'">处理指定作业链接</button>
          </div>
        </div>

        <template v-if="homeworkMode === 'auto'">
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">种子作业链接（可选，首次使用建议填写）</span>
            <textarea
              v-model="homeworkSeed"
              rows="2"
              class="textarea textarea-bordered w-full font-mono text-xs"
              :class="homeworkSeedValid ? '' : 'textarea-error'"
              placeholder="https://mooc1.chaoxing.com/mooc-ans/mooc2/work/dowork?courseId=...&enc=...&workId=..."
            />
            <span v-if="homeworkSeedValid" class="mt-1 block text-xs leading-relaxed text-base-content/50">
              从所选课程里点开任意一份作业，复制浏览器地址栏链接。链接里带 enc 时会直接缓存给整门课程；没有 enc 时首次需勾选「确认后实际提交作业」获取。已有缓存后留空即可。
            </span>
            <span v-else class="mt-1 block text-xs text-error">种子作业链接必须以 http:// 或 https:// 开头</span>
          </label>
          <p class="text-xs leading-relaxed text-base-content/50">
            自动查找所选课程中未交或待重做的作业。首次使用且没有 enc 缓存又没填种子链接时，任务会直接提示缺少缓存，不会空跑。
          </p>
        </template>

        <label v-else class="block">
          <span class="mb-2 block text-xs font-medium text-base-content/70">作业链接（至少一条，每行一条）</span>
          <textarea
            v-model="homeworkLinksText"
            rows="3"
            class="textarea textarea-bordered w-full font-mono text-xs"
            :class="homeworkLinksValid ? '' : 'textarea-error'"
            placeholder="https://mooc1.chaoxing.com/mooc-ans/mooc2/work/dowork?courseId=...&enc=...&workId=..."
          />
          <span v-if="homeworkLinksValid" class="mt-1 block text-xs leading-relaxed text-base-content/50">
            只处理上面列出的作业，不需要选课。第一次实际提交成功后会自动缓存 enc，之后就能改用「自动查找所选课程」。
          </span>
          <span v-else class="mt-1 block text-xs text-error">至少填一条以 http:// 或 https:// 开头的作业链接</span>
        </label>

        <label class="flex cursor-pointer items-center gap-2 text-sm">
          <input v-model="submitHomework" type="checkbox" class="checkbox checkbox-primary checkbox-sm" />
          确认后实际提交作业
        </label>
      </div>
    </section>

    <!-- ② 课程 -->
    <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <div class="flex flex-wrap items-baseline justify-between gap-2">
        <h3 class="text-sm font-medium text-base-content">② 学哪些课程</h3>
        <span class="text-xs text-base-content/40">课程列表按所选账号分别读取{{ taskType === 'HOMEWORK' && homeworkMode === 'links' ? '（指定链接模式可不选课）' : '' }}</span>
      </div>
      <p v-if="pickedAccounts.length === 0" class="mt-4 text-sm text-base-content/50">先选择账号以读取它的课程。</p>
      <div v-for="accountId in pickedAccounts" :key="accountId" class="mt-4 rounded-xl border border-base-300 p-4">
        <h4 class="text-sm font-medium">{{ accounts.find((account) => account.id === accountId)?.name }}</h4>
        <p v-if="courseLoading[accountId]" class="mt-3 text-sm text-base-content/50">正在读取课程…</p>
        <div v-else-if="courseErrors[accountId]" class="mt-3 space-y-2">
          <p class="text-sm text-error">{{ courseErrors[accountId] }}</p>
          <button class="btn btn-sm" type="button" @click="loadCourses(accountId)">重试</button>
        </div>
        <p v-else-if="accountCourses[accountId]?.length === 0" class="mt-3 text-sm text-base-content/50">该账号没有可用课程。</p>
        <div v-else class="mt-3 grid gap-2 sm:grid-cols-2">
          <label v-for="course in accountCourses[accountId]" :key="course.courseId + ':' + course.clazzId" class="flex cursor-pointer items-start gap-3 rounded-lg border border-base-300 p-3">
            <input type="checkbox" class="checkbox checkbox-primary checkbox-sm" :checked="selectedCourses[accountId]?.includes(course.courseId)" @change="toggleCourse(accountId, course.courseId)" />
            <span class="min-w-0"><span class="block text-sm">{{ course.title }}</span><span class="block text-xs text-base-content/50">{{ course.teacher }}</span></span>
          </label>
        </div>
        <p v-if="selectedCourses[accountId]?.length" class="mt-2 text-xs text-base-content/50">已选 {{ selectedCourses[accountId].length }} 门</p>
      </div>
    </section>

    <!-- ③ 参数 -->
    <section v-if="taskType === 'COURSE'" class="rounded-2xl border border-base-300 bg-base-100 p-5">
      <h3 class="text-sm font-medium text-base-content">③ 运行参数</h3>
      <div class="mt-4 grid gap-4 sm:grid-cols-3">
        <label class="block">
          <span class="mb-2 block text-xs font-medium text-base-content/70">视频倍速</span>
          <select v-model="speed" class="select select-bordered w-full">
            <option value="1">1.0 倍（最稳）</option>
            <option value="1.25">1.25 倍</option>
            <option value="1.5">1.5 倍</option>
            <option value="2" :disabled="speedLocked">2.0 倍{{ speedLocked ? '（并发过高，已禁用）' : '' }}</option>
          </select>
          <span v-if="speedLocked" class="mt-1 block text-xs text-warning">
            并发超过 {{ FAST_SPEED_LOCK_AT_JOBS }} 时禁用 2 倍速
          </span>
        </label>
        <label class="block">
          <span class="mb-2 block text-xs font-medium text-base-content/70">章节并发</span>
          <input
            v-model.number="chapterJobs"
            type="number"
            :min="CHAPTER_JOBS_MIN"
            :max="CHAPTER_JOBS_MAX"
            step="1"
            class="input input-bordered w-full"
            :class="chapterJobsValid ? '' : 'input-error'"
            placeholder="4"
          />
          <span v-if="chapterJobsValid" class="mt-1 block text-xs text-base-content/40">
            1–{{ CHAPTER_JOBS_MAX }}，默认 4
          </span>
          <span v-else class="mt-1 block text-xs text-error">请填 1–{{ CHAPTER_JOBS_MAX }} 的整数</span>
        </label>
        <div>
          <span class="mb-2 block text-xs font-medium text-base-content/70">遇到关闭的任务点</span>
          <div class="flex gap-2">
            <label class="flex flex-1 cursor-pointer items-center justify-center rounded-xl border px-3 py-2.5 text-xs transition" :class="notopenAction === 'retry' ? 'border-primary bg-primary/5 text-primary' : 'border-base-300 text-base-content/60'">
              <input v-model="notopenAction" type="radio" value="retry" class="hidden" />重试
            </label>
            <label class="flex flex-1 cursor-pointer items-center justify-center rounded-xl border px-3 py-2.5 text-xs transition" :class="notopenAction === 'continue' ? 'border-primary bg-primary/5 text-primary' : 'border-base-300 text-base-content/60'">
              <input v-model="notopenAction" type="radio" value="continue" class="hidden" />跳过
            </label>
          </div>
        </div>
      </div>
      <p class="mt-3 text-xs leading-relaxed text-base-content/40">
        「章节并发」指一个账号内部同时处理几个章节。数字越大越快，但同一时间打太多请求更容易触发平台限流。
        <br />
        <span class="text-warning">并发开到 8 又配 2 倍速，实测出现过第二天进度被平台清零，所以并发超过 {{ FAST_SPEED_LOCK_AT_JOBS }} 时二倍速直接禁用。</span>
      </p>
    </section>

    <!-- 提交 -->
    <div class="space-y-3 rounded-2xl border border-base-300 bg-base-100 p-5">
      <FeedbackAlert
        v-if="submitError"
        tone="error"
        :title="submitError.title"
        :detail="'错误码 ' + submitError.code"
        :raw-log="submitError.raw ?? undefined"
        @close="submitError = null"
      />

      <div class="flex flex-wrap items-center justify-between gap-3">
        <p class="text-sm text-base-content/60">
          已选 <span class="font-medium text-base-content">{{ pickedAccounts.length }}</span> 个账号、
          <span class="font-medium text-base-content">{{ pickedAccounts.reduce((count, id) => count + (selectedCourses[id]?.length ?? 0), 0) }}</span> 门课程
        </p>
        <div class="flex gap-2">
          <button type="button" class="rounded-xl border border-base-300 px-4 py-2.5 text-sm font-medium text-base-content/70 transition hover:bg-base-200" @click="router.back()">
            取消
          </button>
          <button
            type="button"
            class="rounded-xl bg-primary px-5 py-2.5 text-sm font-medium text-primary-content transition hover:bg-primary/90 disabled:cursor-not-allowed disabled:bg-primary/40"
            :disabled="!canSubmit || submitting"
            @click="submit"
          >
            {{ submitting ? '正在创建…' : '开始执行' }}
          </button>
        </div>
      </div>

      <p class="text-xs text-base-content/40">
        提交后直接跳到第一个账号的任务详情页——实时日志在那里，不用再自己找一遍。
      </p>
    </div>
  </div>
</template>
