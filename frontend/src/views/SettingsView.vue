<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ApiError, settingsApi } from '@/api/client'
import type { SettingsResponse } from '@/api/types'

/**
 * 设置页。每一项都对应上游 config.ini 的一个键，但界面上写的是"它影响什么"，
 * 不是照抄参数名——不该让用户为了用这个工具去读源码。
 *
 * 分两类：
 * 1. **真接通**：并发、倍速、章节没开放时怎么办、日志保留天数。读写 /api/settings，改完就落库。
 * 2. 题库与通知也会随任务配置写入上游 config.ini。
 *
 * 题库这块的信息是从上游 api/answer.py 读出来的，不是拍脑袋：
 * - AI 走的是 OpenAI SDK（answer.py:1114-1116），所以只要兼容 OpenAI 接口就行，不是限定某一家
 * - provider 支持逗号分隔多个，按顺序回退（answer.py:276-308）
 * - 图片题会把图片转 base64 塞进消息（answer.py:1030），所以带图的模型才有用
 * - deepseek-v4 有特例：脚本自动带 thinking=disabled（answer.py:996-1005）
 */

/**
 * 题库服务商标识。**存的直接是上游认的字符串**（upstream/api/answer.py:1367 的 PROVIDER_REGISTRY），
 * 不再做"小写标识 → 上游名"的映射——少一层转换，就少一处能悄悄对不上的地方。
 * 三个必须记住的点（都是上游源码里的硬行为）：
 * 1. 大小写敏感：'AI' 不等于 'ai'，写错了上游直接判"provider 配置无效"。
 * 2. 逗号可以串联多个、按顺序回退（answer.py:276-310），但本界面是单选，只写一个。
 * 3. 空串 = 不用题库。上游读到空 provider 会说"未找到题库配置, 已忽略题库功能"；
 *    写 'none' 反而会被当成无效值报错误日志（answer.py:268-286）。
 */
type TikuSource = 'AI' | 'TikuYanxi' | 'TikuGo' | 'TikuLike' | 'TikuAdapter' | ''

/** 上游注册表里的全部可选值，用于把存下来的值认回来（认不出就落到"不用题库"）。 */
const TIKU_SOURCES: TikuSource[] = ['AI', 'TikuYanxi', 'TikuGo', 'TikuLike', 'TikuAdapter', '']
/**
 * 通知服务商标识。**直接是上游的类名**（upstream/api/notification.py 用 globals().get(provider) 反射查类，
 * 所以写 'ServerChan'，写 'serverchan' 就查不到类）。空串 = 不推送。
 */
type NotifyProvider = 'ServerChan' | 'Qmsg' | 'Bark' | 'Telegram' | ''

const CONCURRENCY_MIN = 1
const CONCURRENCY_MAX = 8
/** 并发超过这个值就禁用 2 倍速：两个都在高位，实测会被平台判定超速并清零进度（D19） */
const FAST_SPEED_LOCK_AT_JOBS = 6
const LOG_DAYS_MIN = 1
const LOG_DAYS_MAX = 3650

/** 1–8 这类整数校验写成一处；typing 上用 number | '' 是因为清空输入框时拿到的是空串 */
function inRange(value: number | '', min: number, max: number): boolean {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max
}

/* ---------- 并发与速度 ---------- */

/** 全局并发：后端任务队列同时跑几个任务进程 */
const globalJobs = ref<number | ''>(2)
/** 同账号活跃任务目前由数据库约束为 1 */
const accountJobs = ref<number | ''>(1)
/** 章节并发：一个任务内部同时处理几个章节（上游 ini 里叫 jobs） */
const chapterJobs = ref<number | ''>(4)
const speedLimit = ref('1.5')
const notopenAction = ref('retry')

const globalJobsValid = computed(() => inRange(globalJobs.value, CONCURRENCY_MIN, CONCURRENCY_MAX))
const accountJobsValid = computed(() => accountJobs.value === 1)
const chapterJobsValid = computed(() => inRange(chapterJobs.value, CONCURRENCY_MIN, CONCURRENCY_MAX))
const logKeepDaysValid = computed(() => inRange(logKeepDays.value, LOG_DAYS_MIN, LOG_DAYS_MAX))

const speedLocked = computed(() =>
  typeof chapterJobs.value === 'number' && chapterJobs.value > FAST_SPEED_LOCK_AT_JOBS,
)

// 并发调高之后自动把 2 倍速降回 1.5：非法组合在界面上不允许存在（D19）
watch(speedLocked, (locked) => {
  if (locked && speedLimit.value === '2') speedLimit.value = '1.5'
})

/* ---------- 题库 ---------- */

interface AiPreset {
  key: string
  label: string
  endpoint: string
  model: string
  keyUrl: string
  note: string
  /** 是否适合带图片的题目（模型本身支持视觉输入） */
  vision: boolean
}

/**
 * 这里列的不是"脚本支持的白名单"——脚本只认 OpenAI 兼容接口，任何服务都能接。
 * 列出来的是「填好地址和默认模型就能直接用」的常用服务，省掉查文档这一步。
 * 想接别家，选「自定义」照样填。
 */
const AI_PRESETS: AiPreset[] = [
  { key: 'deepseek', label: 'DeepSeek（官方）', endpoint: 'https://api.deepseek.com/v1', model: 'deepseek-chat', keyUrl: 'https://platform.deepseek.com/api_keys', note: '纯文本题又快又便宜；图片题不擅长，建议换下面支持视觉的', vision: false },
  { key: 'siliconflow', label: '硅基流动 SiliconFlow', endpoint: 'https://api.siliconflow.cn/v1', model: 'deepseek-ai/DeepSeek-V3', keyUrl: 'https://cloud.siliconflow.cn/account/ak', note: '模型市场，把模型名换成带 VL 的即可处理图片题', vision: false },
  { key: 'zhipu', label: '智谱 GLM', endpoint: 'https://open.bigmodel.cn/api/paas/v4', model: 'glm-4v-plus', keyUrl: 'https://open.bigmodel.cn/usercenter/apikeys', note: 'glm-4v 系列支持读图，图片题可用', vision: true },
  { key: 'dashscope', label: '阿里云百炼（通义千问）', endpoint: 'https://dashscope.aliyuncs.com/compatible-mode/v1', model: 'qwen-vl-max', keyUrl: 'https://bailian.console.aliyun.com/', note: 'qwen-vl 系列支持读图，有免费额度', vision: true },
  { key: 'ark', label: '火山方舟（豆包）', endpoint: 'https://ark.cn-beijing.volces.com/api/v3', model: '填入你的接入点 ID', keyUrl: 'https://console.volcengine.com/ark', note: '模型名要填方舟里的接入点 ID（ep- 开头），不是模型名', vision: true },
  { key: 'openai', label: 'OpenAI', endpoint: 'https://api.openai.com/v1', model: 'gpt-4o-mini', keyUrl: 'https://platform.openai.com/api-keys', note: '国内直连通常不通，需要自己配代理', vision: true },
  { key: 'ollama', label: '本机 Ollama（免费）', endpoint: 'http://127.0.0.1:11434/v1', model: 'qwen2.5vl:7b', keyUrl: '', note: 'Key 随便填一个占位；本机跑不花钱，但速度取决于显卡', vision: true },
  { key: 'custom', label: '自定义（自己填地址）', endpoint: '', model: '', keyUrl: '', note: '任何兼容 OpenAI /chat/completions 的地址都能用', vision: false },
]

const tikuSource = ref<TikuSource>('AI')

const aiPreset = ref('deepseek')
const aiEndpoint = ref(AI_PRESETS[0].endpoint)
const aiModel = ref(AI_PRESETS[0].model)
const aiKey = ref('')
const aiMinInterval = ref('3')
const submitAnswers = ref(true)

const currentPreset = computed(
  () => AI_PRESETS.find((item) => item.key === aiPreset.value) ?? AI_PRESETS[AI_PRESETS.length - 1],
)

// 换服务商时把地址和默认模型一起换掉，省得用户手动改两处还容易漏
watch(aiPreset, (key) => {
  const preset = AI_PRESETS.find((item) => item.key === key)
  if (!preset) return
  if (preset.endpoint) aiEndpoint.value = preset.endpoint
  if (preset.model) aiModel.value = preset.model
})

const yanxiToken = ref('')
const goToken = ref('')
const likeToken = ref('')
const adapterUrl = ref('http://127.0.0.1:5000')

const tikuCards: { value: TikuSource; label: string; hint: string }[] = [
  { value: 'AI', label: 'AI 大模型', hint: '自己填接口和 Key，按题实时问模型，能处理图片题' },
  { value: 'TikuYanxi', label: '言溪题库', hint: '需要 Token；命中率高，受题库覆盖限制' },
  { value: 'TikuGo', label: 'GO题', hint: '需要公众号申请的 Token，有免费额度' },
  { value: 'TikuLike', label: 'LIKE 知识库', hint: '需要 Token；支持联网搜索与读图' },
  { value: 'TikuAdapter', label: 'TikuAdapter（自建）', hint: '自己部署开源适配器，不需要 Token' },
  { value: '', label: '不用题库', hint: '只刷视频和文档，跳过所有测验' },
]

/* ---------- 通知 ---------- */

/**
 * 上游四种通知的实现都只认一个完整的推送 URL（notification.py:172-290）：
 * Server酱 / Qmsg酱 / Bark 各自 POST 到自己的地址，Telegram 额外要一个 chat_id。
 * 所以这里不是让用户填"一个 token"，而是填拼好的地址——拼法写在下面的步骤里。
 */

interface NotifyPreset {
  key: NotifyProvider
  label: string
  urlLabel: string
  urlPlaceholder: string
  steps: string[]
  /** Telegram 这类需要额外参数 */
  needsChatId?: boolean
  helpUrl: string
  helpText: string
}

const NOTIFY_PRESETS: NotifyPreset[] = [
  { key: 'ServerChan', label: 'Server酱（推到微信）', urlLabel: '推送地址', urlPlaceholder: 'https://sctapi.ftqq.com/SCT123456Txxxxxxxx.send', helpUrl: 'https://sct.ftqq.com/', helpText: 'sct.ftqq.com',
    steps: ['打开 sct.ftqq.com，用微信扫码登录', '在「SendKey」页面复制那串 Key（旧版叫 SCKEY）', '把 Key 拼进去：https://sctapi.ftqq.com/<Key>.send，整条填到上面'] },
  { key: 'Qmsg', label: 'Qmsg酱（推到 QQ）', urlLabel: '推送地址', urlPlaceholder: 'https://qmsg.zendee.cn/send/xxxxxxxxxxxxxxxx', helpUrl: 'https://qmsg.zendee.cn/', helpText: 'qmsg.zendee.cn',
    steps: ['打开 qmsg.zendee.cn，用 QQ 登录并在后台添加接收消息的 QQ 号', '在「我的」页面复制专属 key', '拼成 https://qmsg.zendee.cn/send/<key> 填到上面'] },
  { key: 'Bark', label: 'Bark（推到 iPhone）', urlLabel: '推送地址', urlPlaceholder: 'https://api.day.app/你的设备Key', helpUrl: 'https://bark.day.app/', helpText: 'bark.day.app',
    steps: ['App Store 搜索 Bark 安装（免费、开源）', '打开 App，首页会显示一条以 https://api.day.app/ 开头的地址', '保留域名、去掉后面的示例文字，只留 https://api.day.app/<你的Key>'] },
  { key: 'Telegram', label: 'Telegram', urlLabel: '推送地址（含 bot token）', urlPlaceholder: 'https://api.telegram.org/bot123456:ABC-DEF/sendMessage', helpUrl: 'https://core.telegram.org/bots#how-do-i-create-a-bot', helpText: '官方说明', needsChatId: true,
    steps: ['在 Telegram 里找 @BotFather，发送 /newbot，按提示起名，得到一个 bot token', '拼成 https://api.telegram.org/bot<token>/sendMessage 填到上面', '再找 @userinfobot 发一条消息，它会回你的 chat id，填到下面 chat_id 框', '注意：国内直连 Telegram 通常不通，需要自己解决网络'] },
]

const notifyProvider = ref<NotifyProvider>('')
const notifyUrl = ref('')
const tgChatId = ref('')

const currentNotify = computed(
  () => NOTIFY_PRESETS.find((item) => item.key === notifyProvider.value) ?? null,
)

/**
 * 换渠道时清掉上一个渠道填的内容，避免把 Bark 的地址留在 Telegram 里发出去。
 * 挂在 select 的 @change 上而不是 watch：watch 在回填设置时也会触发，会把刚读出来的地址清掉。
 */
function resetNotifyInput() {
  notifyUrl.value = ''
  tgChatId.value = ''
}

/* ---------- 数据 ---------- */

/** 后端返回的数据目录：只读，它由启动参数决定，改它必须重启进程（D20） */
const dataDir = ref('')
const logKeepDays = ref<number | ''>(30)
const pickedPath = ref('')

/* ---------- 读写设置 ---------- */

const loading = ref(true)
const loadError = ref('')
const saving = ref(false)
const savedHint = ref('')
const saveError = ref('')
const picking = ref(false)
const pickHint = ref('')
const pickError = ref('')
/** 后端给的两句生效时机说明，直接显示，不在前端另编一套 */
const serverNotes = ref<Record<string, string>>({})

/** 后端把结构化设置存成 JSON 文本；内容坏了就当没配过，不让设置页打不开。 */
function jsonObject(raw: string | undefined): Record<string, unknown> {
  if (!raw) return {}
  try {
    const parsed: unknown = JSON.parse(raw)
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : {}
  } catch {
    return {}
  }
}

const asText = (value: unknown): string => (typeof value === 'string' ? value : '')

/** 反序列化题库 JSON 回表单。键名来自 service/ini_writer.py 的 TIKU_MAP。 */
function applyTiku(raw: string | undefined) {
  const tiku = jsonObject(raw)
  // 上游支持逗号串联多个题库，界面是单选：取第一个认得的；认不出就显示"不用题库"，
  // 不让界面假装选了个其实上游不认识的值
  const stored = typeof tiku.provider === 'string' ? tiku.provider.split(',')[0].trim() : ''
  tikuSource.value = (TIKU_SOURCES as string[]).includes(stored) ? (stored as TikuSource) : ''
  const rawSubmit = tiku.submit
  submitAnswers.value = typeof rawSubmit === 'boolean'
    ? rawSubmit
    : !['false', '0', 'no', 'off'].includes(String(rawSubmit ?? 'true').trim().toLowerCase())
  if (asText(tiku.endpoint)) aiEndpoint.value = asText(tiku.endpoint)
  if (asText(tiku.model)) aiModel.value = asText(tiku.model)
  aiKey.value = asText(tiku.key)
  if (tiku.min_interval_seconds !== undefined && tiku.min_interval_seconds !== null) {
    aiMinInterval.value = String(tiku.min_interval_seconds)
  }
  if (asText(tiku.url)) adapterUrl.value = asText(tiku.url)

  // 上游这几个键各管一家：tokens 给言溪/LIKE，go_authorization 给GO题
  const tokens = asText(tiku.tokens)
  if (tikuSource.value === 'TikuYanxi') yanxiToken.value = tokens
  else if (tikuSource.value === 'TikuLike') likeToken.value = tokens
  goToken.value = asText(tiku.go_authorization)

  // 地址认得出来就顺手把「服务商」下拉对上，认不出就落到「自定义」
  const matched = AI_PRESETS.find((preset) => preset.endpoint && preset.endpoint === aiEndpoint.value)
  aiPreset.value = matched ? matched.key : 'custom'
}

/** 反序列化通知 JSON 回表单。键名就是 [notification] 段的键名（provider / url / tg_chat_id）。 */
function applyNotify(raw: string | undefined) {
  const notify = jsonObject(raw)
  notifyUrl.value = asText(notify.url)
  tgChatId.value = asText(notify.tg_chat_id)
  const stored = asText(notify.provider).trim()
  const known: string[] = ['ServerChan', 'Qmsg', 'Bark', 'Telegram']
  // 认不出（比如手写成小写）就当没配，免得界面显示一个上游不认识的 provider
  notifyProvider.value = (known.includes(stored) ? stored : '') as NotifyProvider
}

function applySettings(response: SettingsResponse) {
  const values = response.values
  dataDir.value = response.dataDir
  serverNotes.value = response.notes

  globalJobs.value = Number(values.globalConcurrency ?? 4)
  accountJobs.value = 1
  chapterJobs.value = Number(values.defaultChapterJobs ?? 4)
  speedLimit.value = values.defaultSpeed ?? '1.5'
  notopenAction.value = values.defaultNotopenAction ?? 'retry'
  logKeepDays.value = Number(values.logRetentionDays ?? 30)

  applyTiku(values.tiku)
  applyNotify(values.notification)
}

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    applySettings(await settingsApi.get())
  } catch (error) {
    loadError.value = error instanceof ApiError ? error.message : String(error)
  } finally {
    loading.value = false
  }
}

onMounted(load)

/* ---------- 保存 ---------- */

const asNumber = (value: number | ''): number => (typeof value === 'number' ? value : 0)

/**
 * 题库表单 → **[tiku] 段的键名原样**（upstream/config_template.ini 就是权威）。
 * 这里不做"我们的字段名 → 上游键名"的映射：多一层转换就多一处能悄悄对不上的地方，
 * 所以存储层直接用上游的键，service/ini_writer.py 也改成原样透传。
 *
 * 三个容易写错的键（都是上游模板里明写的）：
 * - 言溪 / LIKE 的 Token 共用 `tokens`（上游允许逗号分隔多个，按顺序用）
 * - GO题的 Token 叫 `go_authorization`，不是 tokens
 * - TikuAdapter 的地址叫 `url`
 * 表单里没有的项（如 check_llm_connection、cover_rate）一个字都不编。
 */
function tikuPayload(): Record<string, unknown> {
  const interval = Number(aiMinInterval.value)
  return {
    provider: tikuSource.value,
    submit: submitAnswers.value,
    tokens: tikuSource.value === 'TikuYanxi' ? yanxiToken.value.trim()
      : tikuSource.value === 'TikuLike' ? likeToken.value.trim()
        : '',
    go_authorization: tikuSource.value === 'TikuGo' ? goToken.value.trim() : '',
    url: tikuSource.value === 'TikuAdapter' ? adapterUrl.value.trim() : '',
    endpoint: tikuSource.value === 'AI' ? aiEndpoint.value.trim() : '',
    key: tikuSource.value === 'AI' ? aiKey.value.trim() : '',
    model: tikuSource.value === 'AI' ? aiModel.value.trim() : '',
    min_interval_seconds: Number.isFinite(interval) && interval > 0 ? interval : 3,
  }
}

/**
 * 通知表单 → **[notification] 段的键名原样**。
 * 上游那四个类读的都是同两个键：`url`（整条推送地址）和 `tg_chat_id`（仅 Telegram）。
 * 所以界面上填什么就存什么，不再拆 key——之前拆成 bark_key 那种写法上游根本不认。
 */
function notifyPayload(): Record<string, unknown> {
  return {
    provider: notifyProvider.value,
    url: notifyUrl.value.trim(),
    tg_chat_id: notifyProvider.value === 'Telegram' ? tgChatId.value.trim() : '',
  }
}

async function save() {
  saveError.value = ''
  savedHint.value = ''
  if (!globalJobsValid.value || !accountJobsValid.value || !chapterJobsValid.value || !logKeepDaysValid.value) {
    saveError.value = '先把标红的几项改对：并发是 1–8 的整数，日志保留是 1–3650 天'
    return
  }
  saving.value = true
  try {
    // 一次全提交：后端会先全部校验再写库，不会留下"改了一半"的状态
    const response = await settingsApi.update({
      globalConcurrency: String(asNumber(globalJobs.value)),
      perAccountConcurrency: String(asNumber(accountJobs.value)),
      defaultChapterJobs: String(asNumber(chapterJobs.value)),
      defaultSpeed: speedLimit.value,
      defaultNotopenAction: notopenAction.value,
      logRetentionDays: String(asNumber(logKeepDays.value)),
      tiku: JSON.stringify(tikuPayload()),
      notification: JSON.stringify(notifyPayload()),
    })
    serverNotes.value = response.notes
    savedHint.value = '已保存'
  } catch (error) {
    saveError.value = error instanceof ApiError ? error.message : String(error)
  } finally {
    saving.value = false
  }
}

/* ---------- 目录选择 ---------- */

/**
 * 「浏览…」必须由后端弹原生选择框：浏览器拿不到本地绝对路径（D20）。
 * 这个调用会一直阻塞到用户选完（最长 5 分钟），所以按钮期间要禁用并写明"等待选择…"，
 * 否则用户会以为点坏了，连点好几次弹出一堆框。
 */
async function pickDirectory() {
  picking.value = true
  pickHint.value = ''
  pickError.value = ''
  try {
    const result = await settingsApi.pickDirectory()
    if (result.cancelled) {
      // 用户点了取消不是错误，照常提示一句就行
      pickHint.value = result.message || '已取消选择，数据目录没变'
      return
    }
    if (result.path) {
      pickedPath.value = result.path
      pickHint.value = '已选：' + result.path
    }
  } catch (error) {
    pickError.value = error instanceof ApiError ? error.message : String(error)
  } finally {
    picking.value = false
  }
}
</script>

<template>
  <div class="space-y-6">
    <header class="space-y-1">
      <h2 class="text-2xl font-semibold tracking-tight text-base-content">设置</h2>
      <p class="text-sm text-base-content/60">这些参数决定跑得快不快、稳不稳。</p>
    </header>

    <div v-if="loading" class="flex items-center gap-2 rounded-2xl border border-base-300 bg-base-100 px-5 py-16 text-sm text-base-content/50">
      <span class="loading loading-spinner loading-sm"></span>
      正在读取设置…
    </div>

    <!-- 读不到就不显示表单：拿一份默认值盖上去，会把用户已经存好的设置冲掉 -->
    <div v-else-if="loadError" class="rounded-2xl border border-error/30 bg-error/10 px-5 py-10 text-center">
      <p class="text-sm font-medium text-base-content">{{ loadError }}</p>
      <button type="button" class="mt-4 rounded-xl border border-base-300 px-4 py-2 text-sm font-medium text-base-content/70 transition hover:bg-base-200" @click="load">
        重试
      </button>
    </div>

    <template v-else>
      <!-- 并发与速度 -->
      <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
        <h3 class="text-sm font-medium text-base-content">并发与速度</h3>
        <p class="mt-1 text-xs leading-relaxed text-base-content/50">
          <span class="text-base-content/70">章节并发</span>＝一个任务内部同时处理几个章节；
          <span class="text-base-content/70">单账号并发</span>＝目前每个账号最多一个活跃任务；
          <span class="text-base-content/70">全局并发</span>＝后端同时运行的任务数上限，保存后立即生效。
          <br />
          <span class="text-warning">并发上限 8；章节并发超过 6 时禁用 2 倍速——8 并发 + 2 倍速实测会出现第二天进度被平台清零。</span>
        </p>
        <div class="mt-4 grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">全局并发</span>
            <input v-model.number="globalJobs" type="number" :min="CONCURRENCY_MIN" :max="CONCURRENCY_MAX" step="1" class="input input-bordered w-full" :class="globalJobsValid ? '' : 'input-error'" placeholder="2" />
            <span class="mt-1 block text-xs" :class="globalJobsValid ? 'text-base-content/40' : 'text-error'">
              {{ globalJobsValid ? '1–8，默认 4' : '请填 1–8 的整数' }}
            </span>
          </label>
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">单账号并发</span>
            <input v-model.number="accountJobs" type="number" min="1" max="1" step="1" disabled class="input input-bordered w-full" placeholder="1" />
            <span class="mt-1 block text-xs" :class="accountJobsValid ? 'text-base-content/40' : 'text-error'">
              目前固定为 1
            </span>
          </label>
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">默认章节并发</span>
            <input v-model.number="chapterJobs" type="number" :min="CONCURRENCY_MIN" :max="CONCURRENCY_MAX" step="1" class="input input-bordered w-full" :class="chapterJobsValid ? '' : 'input-error'" placeholder="4" />
            <span class="mt-1 block text-xs" :class="chapterJobsValid ? 'text-base-content/40' : 'text-error'">
              {{ chapterJobsValid ? '1–8，默认 4' : '请填 1–8 的整数' }}
            </span>
          </label>
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">默认倍速</span>
            <select v-model="speedLimit" class="select select-bordered w-full">
              <option value="1.5">1.5 倍</option>
              <option value="2" :disabled="speedLocked">2 倍{{ speedLocked ? '（章节并发过高，已禁用）' : '（上游上限）' }}</option>
            </select>
            <span v-if="speedLocked" class="mt-1 block text-xs text-warning">章节并发超过 6 时禁用 2 倍速</span>
          </label>
        </div>

        <label class="mt-4 block sm:w-64">
          <span class="mb-2 block text-xs font-medium text-base-content/70">章节没开放时</span>
          <select v-model="notopenAction" class="select select-bordered w-full">
            <option value="retry">等一会儿重试</option>
            <option value="continue">跳过这一节，先做后面</option>
          </select>
        </label>

        <p class="mt-3 text-xs text-base-content/40">{{ serverNotes.concurrency ?? '并发类改动在下次建任务时生效。' }}</p>
      </section>

      <!-- 题库 -->
      <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
        <div class="flex flex-wrap items-center gap-2">
          <h3 class="text-sm font-medium text-base-content">题库</h3>
        </div>
        <p class="mt-1 text-xs leading-relaxed text-base-content/50">遇到章节测验时去哪里找答案。不选题库就只刷视频和文档，测验会被跳过。</p>

        <div class="mt-4 grid gap-2 sm:grid-cols-2">
          <label
            v-for="card in tikuCards"
            :key="card.value"
            class="cursor-pointer rounded-xl border p-3 transition"
            :class="tikuSource === card.value ? 'border-primary bg-primary/5' : 'border-base-300 hover:bg-base-200/60'"
          >
            <input v-model="tikuSource" type="radio" :value="card.value" class="hidden" />
            <span class="block text-sm font-medium text-base-content">{{ card.label }}</span>
            <span class="mt-0.5 block text-xs text-base-content/50">{{ card.hint }}</span>
          </label>
        </div>

        <label v-if="tikuSource" class="mt-4 flex cursor-pointer items-start gap-2 rounded-xl border border-base-300 p-3">
          <input v-model="submitAnswers" type="checkbox" class="checkbox checkbox-primary checkbox-sm mt-0.5" />
          <span>
            <span class="block text-sm font-medium text-base-content">答题后自动提交</span>
            <span class="mt-0.5 block text-xs leading-relaxed text-base-content/50">开启后，题目覆盖率达到 90% 会自动提交测验；关闭后只保存答案，不提交。</span>
          </span>
        </label>

        <!-- AI -->
        <div v-if="tikuSource === 'AI'" class="mt-5 space-y-4 rounded-xl border border-base-300 p-4">
          <div class="grid gap-4 sm:grid-cols-2">
            <label class="block">
              <span class="mb-2 block text-xs font-medium text-base-content/70">服务商</span>
              <select v-model="aiPreset" class="select select-bordered w-full">
                <option v-for="preset in AI_PRESETS" :key="preset.key" :value="preset.key">{{ preset.label }}</option>
              </select>
            </label>
            <label class="block">
              <span class="mb-2 block text-xs font-medium text-base-content/70">模型</span>
              <input v-model="aiModel" class="input input-bordered w-full" placeholder="模型名" />
            </label>
          </div>

          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">接口地址（可改）</span>
            <input v-model="aiEndpoint" class="input input-bordered w-full font-mono text-xs" placeholder="https://.../v1" />
          </label>

          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">API Key</span>
            <input v-model="aiKey" type="password" class="input input-bordered w-full" placeholder="sk-..." />
            <span v-if="currentPreset.keyUrl" class="mt-1 block text-xs text-base-content/50">
              到 <a :href="currentPreset.keyUrl" target="_blank" rel="noreferrer" class="link link-primary">{{ currentPreset.keyUrl }}</a> 创建
            </span>
          </label>

          <div class="rounded-lg bg-base-200/70 p-3 text-xs leading-relaxed text-base-content/60">
            <p>{{ currentPreset.note }}</p>
            <p class="mt-1">
              <span :class="currentPreset.vision ? 'text-success' : 'text-warning'">
                {{ currentPreset.vision ? '这个预设能读图，图片题可用。' : '这个预设不带视觉，遇到图片题会答不出。' }}
              </span>
              脚本会把题目图片转成 base64 一起发过去，所以模型本身得支持读图。
            </p>
            <p class="mt-1 text-base-content/40">脚本走的是 OpenAI 兼容接口，上面只是一批填好就用的常用服务；接别家选「自定义」照样能连。</p>
          </div>

          <label class="block sm:w-40">
            <span class="mb-2 block text-xs font-medium text-base-content/70">请求最小间隔（秒）</span>
            <input v-model="aiMinInterval" class="input input-bordered w-full" placeholder="3" />
          </label>
        </div>

        <!-- 言溪 -->
        <div v-if="tikuSource === 'TikuYanxi'" class="mt-5 space-y-3 rounded-xl border border-base-300 p-4">
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">题库 Token</span>
            <input v-model="yanxiToken" type="password" class="input input-bordered w-full" placeholder="多个用英文逗号分隔" />
          </label>
          <div class="rounded-lg bg-base-200/70 p-3 text-xs leading-relaxed text-base-content/60">
            <p class="font-medium text-base-content/80">怎么拿 Token</p>
            <p class="mt-1">
              1. 打开 <a href="https://tk.enncy.cn/" target="_blank" rel="noreferrer" class="link link-primary">tk.enncy.cn</a> 注册并登录；
              2. 进入用户中心的 Token / 密钥页面复制；
              3. 粘到上面。可以填多个，用英文逗号分隔，程序会按顺序轮换使用。
            </p>
          </div>
        </div>

        <!-- GO题 -->
        <div v-if="tikuSource === 'TikuGo'" class="mt-5 space-y-3 rounded-xl border border-base-300 p-4">
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">GO题 Token</span>
            <input v-model="goToken" type="password" class="input input-bordered w-full" placeholder="可留空，留空按免费额度跑" />
          </label>
          <div class="rounded-lg bg-base-200/70 p-3 text-xs leading-relaxed text-base-content/60">
            <p class="font-medium text-base-content/80">怎么拿 Token</p>
            <p class="mt-1">
              1. 打开 <a href="https://q.icodef.com/" target="_blank" rel="noreferrer" class="link link-primary">q.icodef.com</a>；
              2. 按站内说明关注公众号「一之哥哥」申请解除限流的 Token；
              3. 不填也能用，但请求频率会被限得比较死。
            </p>
          </div>
        </div>

        <!-- LIKE -->
        <div v-if="tikuSource === 'TikuLike'" class="mt-5 space-y-3 rounded-xl border border-base-300 p-4">
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">LIKE 知识库 Token</span>
            <input v-model="likeToken" type="password" class="input input-bordered w-full" placeholder="多个用英文逗号分隔，查询时随机选一个" />
          </label>
          <div class="rounded-lg bg-base-200/70 p-3 text-xs leading-relaxed text-base-content/60">
            <p class="font-medium text-base-content/80">怎么拿 Token</p>
            <p class="mt-1">
              1. 打开 <a href="https://www.datam.site/" target="_blank" rel="noreferrer" class="link link-primary">datam.site</a> 注册；
              2. 在控制台生成 API Token（同时也能看到可用模型和价格）；
              3. 它底层是模型答题，可以在模型列表里选便宜或支持读图的。
            </p>
          </div>
        </div>

        <!-- TikuAdapter -->
        <div v-if="tikuSource === 'TikuAdapter'" class="mt-5 space-y-3 rounded-xl border border-base-300 p-4">
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">适配器地址</span>
            <input v-model="adapterUrl" class="input input-bordered w-full font-mono text-xs" placeholder="http://127.0.0.1:5000" />
          </label>
          <div class="rounded-lg bg-base-200/70 p-3 text-xs leading-relaxed text-base-content/60">
            <p class="font-medium text-base-content/80">这是什么</p>
            <p class="mt-1">
              一个开源的题库聚合服务，需要你自己部署，所以没有 Token 也不需要注册。
              仓库：<a href="https://github.com/DokiDoki1103/tikuAdapter" target="_blank" rel="noreferrer" class="link link-primary">DokiDoki1103/tikuAdapter</a>。部署好把地址填上面即可。
            </p>
          </div>
        </div>
      </section>

      <!-- 通知 -->
      <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
        <div class="flex flex-wrap items-center gap-2">
          <h3 class="text-sm font-medium text-base-content">完成通知</h3>
        </div>
        <p class="mt-1 text-xs leading-relaxed text-base-content/50">跑完之后推一条消息到手机，不用守着屏幕。</p>
        <div class="mt-4 grid gap-4 sm:grid-cols-2">
          <label class="block">
            <span class="mb-2 block text-xs font-medium text-base-content/70">方式</span>
            <select v-model="notifyProvider" class="select select-bordered w-full" @change="resetNotifyInput">
              <option value="none">不通知</option>
              <option v-for="preset in NOTIFY_PRESETS" :key="preset.key" :value="preset.key">{{ preset.label }}</option>
            </select>
          </label>
        </div>

        <div v-if="currentNotify" class="mt-4 space-y-3 rounded-xl border border-base-300 p-4">
          <div class="grid gap-4" :class="currentNotify.needsChatId ? 'sm:grid-cols-2' : ''">
            <label class="block">
              <span class="mb-2 block text-xs font-medium text-base-content/70">{{ currentNotify.urlLabel }}</span>
              <input v-model="notifyUrl" class="input input-bordered w-full font-mono text-xs" :placeholder="currentNotify.urlPlaceholder" />
            </label>
            <label v-if="currentNotify.needsChatId" class="block">
              <span class="mb-2 block text-xs font-medium text-base-content/70">chat_id</span>
              <input v-model="tgChatId" class="input input-bordered w-full font-mono text-xs" placeholder="数字，例如 123456789" />
            </label>
          </div>

          <div class="rounded-lg bg-base-200/70 p-3 text-xs leading-relaxed text-base-content/60">
            <p class="font-medium text-base-content/80">怎么拿到这条地址</p>
            <ol class="mt-1 list-decimal space-y-1 pl-4">
              <li v-for="(step, index) in currentNotify.steps" :key="index">{{ step }}</li>
            </ol>
            <p class="mt-2 text-base-content/40">
              参考：<a :href="currentNotify.helpUrl" target="_blank" rel="noreferrer" class="link link-primary">{{ currentNotify.helpText }}</a>（第三方服务的地址格式可能调整，以官网为准）
            </p>
          </div>
        </div>
      </section>

      <!-- 数据 -->
      <section class="rounded-2xl border border-base-300 bg-base-100 p-5">
        <h3 class="text-sm font-medium text-base-content">数据</h3>
        <div class="mt-4 space-y-4">
          <div>
            <span class="mb-2 block text-xs font-medium text-base-content/70">数据目录（只读）</span>
            <div class="flex gap-2">
              <input :value="dataDir" readonly class="input input-bordered w-full bg-base-200 font-mono text-xs" placeholder="由后端启动参数决定" spellcheck="false" />
              <button
                type="button"
                class="inline-flex shrink-0 items-center gap-1.5 rounded-xl border border-base-300 px-3.5 py-2 text-sm font-medium text-base-content/70 transition hover:border-primary/40 hover:bg-primary/10 hover:text-primary disabled:cursor-not-allowed disabled:opacity-60"
                :disabled="picking"
                @click="pickDirectory"
              >
                <span v-if="picking" class="loading loading-spinner loading-xs"></span>
                <svg v-else class="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
                  <path stroke-linecap="round" stroke-linejoin="round" d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7Z" />
                </svg>
                {{ picking ? '等待选择…' : '浏览…' }}
              </button>
            </div>
            <span v-if="pickError" class="mt-1 block text-xs text-error">{{ pickError }}</span>
            <span v-else-if="pickHint" class="mt-1 block text-xs text-warning">{{ pickHint }}</span>
            <span v-else class="mt-1 block text-xs text-base-content/40">它由后端启动参数决定，页面上只能看不能改。</span>
            <span v-if="pickedPath" class="mt-1 block text-xs text-base-content/50">
              改数据目录需要重启后端生效：重启时把 --superstar.data-dir 指到上面选的目录（当前生效的仍是 {{ dataDir }}）。
            </span>
          </div>

          <label class="block sm:w-56">
            <span class="mb-2 block text-xs font-medium text-base-content/70">日志保留</span>
            <input v-model.number="logKeepDays" type="number" :min="LOG_DAYS_MIN" :max="LOG_DAYS_MAX" step="1" class="input input-bordered w-full" :class="logKeepDaysValid ? '' : 'input-error'" placeholder="30" />
            <span class="mt-1 block text-xs" :class="logKeepDaysValid ? 'text-base-content/40' : 'text-error'">
              {{ logKeepDaysValid ? '1–3650 天，默认 30' : '请填 1–3650 的整数' }}
            </span>
          </label>
        </div>
        <p class="mt-3 text-xs text-base-content/40">
          {{ serverNotes.logRetentionDays ?? '日志保留天数在下次启动时生效。' }}
          账号密码以<strong>明文</strong>存放在数据目录里（不出本机、不上传）。备份就整个目录一起拷，
          但别把这个目录发给别人——它就是一本密码本。
        </p>
      </section>

      <div class="flex flex-wrap items-center gap-3">
        <button
          type="button"
          class="inline-flex items-center gap-2 rounded-xl bg-primary px-5 py-2.5 text-sm font-medium text-primary-content transition hover:bg-primary/90 disabled:cursor-not-allowed disabled:bg-primary/50"
          :disabled="saving"
          @click="save"
        >
          <span v-if="saving" class="loading loading-spinner loading-sm"></span>
          {{ saving ? '保存中…' : '保存设置' }}
        </button>
        <span v-if="saveError" class="text-sm text-error">{{ saveError }}</span>
        <span v-else-if="savedHint" class="text-sm text-success">{{ savedHint }}</span>
        <span v-else class="text-xs text-base-content/40">并发类改动下次建任务生效；日志保留天数下次启动生效。</span>
      </div>
    </template>
  </div>
</template>
