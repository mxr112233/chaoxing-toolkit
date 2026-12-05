<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import ConfirmDialog from '@/components/ConfirmDialog.vue'
import FeedbackAlert from '@/components/FeedbackAlert.vue'
import { ApiError, accountsApi } from '@/api/client'
import type { Account, VerifyOutcome } from '@/api/types'

/**
 * 账号页。数据全部来自 /api/accounts。
 *
 * 三处刻意的设计：
 * 1. 删除必须二次确认——后端会连带删掉这个账号的任务与日志，不可撤销。
 * 2. 「没验证」和「验证通过」必须显示得不一样。保存不再试登录，只有「测试登录」按钮会去试，
 *    它现在对任何密码都返回 ok=true / verified=false（VERIFY_SKIPPED，见 D25）。
 *    把这两种情况显示成同一句话，用户会以为密码验过了，等真跑任务才发现是错的。
 * 3. 前端永远不持有密码明文：没有"记住的密码"这回事，"测试登录"由后端用存着的凭证去试。
 */

interface Feedback {
  tone: 'success' | 'error' | 'info'
  title: string
  detail?: string
  rawLog?: string
}

const feedback = ref<Feedback | null>(null)

function clearFeedback() {
  feedback.value = null
}

/**
 * 失败统一翻成"标题 + 人话 + 可展开原文"。
 * detail 放后端的 message（它本来就是给人看的），rawLog 放 detail 字段里的上游原文，可能没有。
 */
function failure(error: unknown, title: string): Feedback {
  if (error instanceof ApiError) {
    return { tone: 'error', title, detail: error.message, rawLog: error.raw ?? undefined }
  }
  return { tone: 'error', title, detail: String(error) }
}

/**
 * 「测试登录」（login-check）的结论翻成提示。
 * ok=false 是"试过、没过"；ok=true 但 verified=false 是"压根没试"，两者文案不能混。
 */
function outcomeFeedback(outcome: VerifyOutcome, titles: { passed?: string; skipped?: string; failed: string }): Feedback {
  if (!outcome.ok) {
    return { tone: 'error', title: titles.failed, detail: outcome.message, rawLog: outcome.raw || undefined }
  }
  if (!outcome.verified) {
    return { tone: 'info', title: titles.skipped ?? titles.failed, detail: outcome.message, rawLog: outcome.raw || undefined }
  }
  return { tone: 'success', title: titles.passed ?? titles.failed, detail: outcome.message }
}

/* ---------- 列表 ---------- */

const accounts = ref<Account[]>([])
const loading = ref(true)
const loadError = ref('')

async function reload() {
  loading.value = true
  loadError.value = ''
  try {
    accounts.value = await accountsApi.list()
  } catch (error) {
    loadError.value = error instanceof ApiError ? error.message : String(error)
  } finally {
    loading.value = false
  }
}

onMounted(reload)

/* ---------- 展示格式 ---------- */

/** 学习通登录名就是手机号，界面上不必把它完整露出来（同一台机器也可能被人瞄一眼）。 */
function maskUsername(username: string): string {
  return username.length >= 7
    ? username.slice(0, 3) + '****' + username.slice(username.length - 4)
    : username
}

/** 后端给的是 ISO 时间串（可能带纳秒），转成本地可读；解析不了就原样显示，不吞掉信息。 */
function formatTime(value: string | null, emptyText: string): string {
  if (!value) return emptyText
  const at = new Date(value)
  return Number.isNaN(at.getTime()) ? value : at.toLocaleString('zh-CN', { hour12: false })
}

/* ---------- 新增 ---------- */

const formOpen = ref(false)
const submitting = ref(false)
const formName = ref('')
const formUsername = ref('')
const formPassword = ref('')
const formError = ref('')

function resetForm() {
  formName.value = ''
  formUsername.value = ''
  formPassword.value = ''
  formError.value = ''
}

async function submitForm() {
  const name = formName.value.trim()
  const username = formUsername.value.trim()
  const password = formPassword.value

  if (!name) return (formError.value = '给它起个名字，方便区分')
  if (!username) return (formError.value = '学习通登录名不能为空，通常就是手机号')
  if (!password) return (formError.value = '密码不能为空')

  formError.value = ''
  submitting.value = true
  clearFeedback()
  try {
    // 直接存：保存是本地写库，不拿一次联网试探去挡它。密码对不对交给列表里的「测试登录」单独核。
    const created = await accountsApi.create({ name, username, password })
    resetForm()
    formOpen.value = false
    feedback.value = {
      tone: 'success',
      title: `账号「${created.name}」已保存`,
      detail: '这次没有校验密码。存好后可以点列表里的「测试登录」再核对一次。',
    }
    await reload()
  } catch (error) {
    feedback.value = failure(error, `账号「${name}」没有添加成功`)
  } finally {
    submitting.value = false
  }
}

/* ---------- 测试登录 ---------- */

const testingId = ref<number | null>(null)

async function testLogin(account: Account) {
  testingId.value = account.id
  clearFeedback()
  try {
    const outcome = await accountsApi.loginCheck(account.id)
    feedback.value = outcomeFeedback(outcome, {
      passed: `「${account.name}」密码可用`,
      skipped: `「${account.name}」这次没有验证密码`,
      failed: `「${account.name}」没有通过校验`,
    })
  } catch (error) {
    feedback.value = failure(error, `「${account.name}」的测试登录没有完成`)
  } finally {
    testingId.value = null
  }
}

/* ---------- 启用 / 停用 ---------- */

const togglingId = ref<number | null>(null)

async function toggleEnabled(account: Account) {
  togglingId.value = account.id
  clearFeedback()
  try {
    const updated = await accountsApi.update(account.id, { enabled: !account.enabled })
    // 用后端返回的对象覆盖本地那条，而不是就地取反：后端不认的时候界面才不会跟库里对不上
    accounts.value = accounts.value.map((item) => (item.id === updated.id ? updated : item))
    feedback.value = {
      tone: 'info',
      title: `「${updated.name}」已${updated.enabled ? '启用' : '停用'}`,
      detail: updated.enabled ? '可以拿它建任务了' : '停用后不能再建新任务，已有的任务不受影响',
    }
  } catch (error) {
    feedback.value = failure(error, `「${account.name}」的启用状态没有改掉`)
    await reload()
  } finally {
    togglingId.value = null
  }
}

/* ---------- 删除（二次确认） ---------- */

const pendingDelete = ref<Account | null>(null)
const deleting = ref(false)

const deleteMessage = computed(() => {
  const target = pendingDelete.value
  if (!target) return ''
  return `删除后「${target.name}」的登录凭证会一并清除，它名下的历史任务记录不会保留，且不可撤销。`
})

function requestDelete(account: Account) {
  pendingDelete.value = account
}

function cancelDelete() {
  if (deleting.value) return
  pendingDelete.value = null
}

async function confirmDelete() {
  const target = pendingDelete.value
  if (!target) return
  deleting.value = true
  clearFeedback()
  try {
    await accountsApi.remove(target.id)
    feedback.value = { tone: 'success', title: `已删除「${target.name}」` }
    await reload()
  } catch (error) {
    // 账号还有任务在排队/运行时后端会回 409 ACCOUNT_BUSY，那句 message 就是给人看的
    feedback.value = failure(error, `「${target.name}」没有删掉`)
  } finally {
    deleting.value = false
    pendingDelete.value = null
  }
}
</script>

<template>
  <div class="space-y-6">
    <header class="flex items-start justify-between gap-4">
      <div class="space-y-1">
        <h2 class="text-2xl font-semibold tracking-tight text-base-content">账号</h2>
        <p class="text-sm text-base-content/60">
          这里放学习通账号。密码以<strong>明文</strong>存在本机的数据目录里（不出本机、不上传），
          前端不回显也不保留。数据目录里有一份明确的提醒文件，别把那个目录发给别人。
        </p>
      </div>
      <button
        type="button"
        class="shrink-0 rounded-xl bg-primary px-4 py-2.5 text-sm font-medium text-primary-content transition hover:bg-primary/90"
        @click="formOpen = !formOpen; formError = ''"
      >
        {{ formOpen ? '取消' : '添加账号' }}
      </button>
    </header>

    <!-- 操作结果：成功给结论，失败给原因 + 可展开的原始日志 -->
    <FeedbackAlert
      v-if="feedback"
      :tone="feedback.tone"
      :title="feedback.title"
      :detail="feedback.detail"
      :raw-log="feedback.rawLog"
      @close="clearFeedback"
    />

    <form
      v-if="formOpen"
      class="space-y-4 rounded-2xl border border-base-300 bg-base-100 p-5"
      @submit.prevent="submitForm"
    >
      <div class="grid gap-4 sm:grid-cols-2">
        <label class="form-control">
          <span class="mb-2 block text-sm font-medium text-base-content/80">名称</span>
          <input v-model="formName" class="input input-bordered w-full" placeholder="例如：主账号" :disabled="submitting" />
        </label>
        <label class="form-control">
          <span class="mb-2 block text-sm font-medium text-base-content/80">学习通登录名</span>
          <input v-model="formUsername" class="input input-bordered w-full" placeholder="通常就是手机号" :disabled="submitting" />
        </label>
      </div>
      <label class="form-control block">
        <span class="mb-2 block text-sm font-medium text-base-content/80">密码</span>
        <input v-model="formPassword" type="password" class="input input-bordered w-full" placeholder="学习通登录密码" :disabled="submitting" />
      </label>
      <p v-if="formError" class="text-sm text-error">{{ formError }}</p>

      <div class="flex items-center gap-3">
        <button
          type="submit"
          class="inline-flex items-center gap-2 rounded-xl bg-primary px-4 py-2.5 text-sm font-medium text-primary-content transition hover:bg-primary/90 disabled:cursor-not-allowed disabled:bg-primary/50"
          :disabled="submitting"
        >
          <span v-if="submitting" class="loading loading-spinner loading-sm"></span>
          {{ submitting ? '正在提交…' : '保存' }}
        </button>
        <button
          type="button"
          class="rounded-xl border border-base-300 px-4 py-2.5 text-sm font-medium text-base-content/70 transition hover:bg-base-200 disabled:opacity-50"
          :disabled="submitting"
          @click="formOpen = false; resetForm()"
        >
          取消
        </button>
        <span class="text-xs text-base-content/40">保存只写本地库，不会先去试登录；密码对不对用列表里的「测试登录」单独核对。</span>
      </div>
    </form>

    <section class="overflow-hidden rounded-2xl border border-base-300 bg-base-100">
      <div v-if="loading" class="flex items-center justify-center gap-2 px-6 py-16 text-sm text-base-content/50">
        <span class="loading loading-spinner loading-sm"></span>
        正在读取账号…
      </div>

      <div v-else-if="loadError" class="px-6 py-16 text-center">
        <p class="text-sm font-medium text-error">{{ loadError }}</p>
        <button
          type="button"
          class="mt-4 rounded-xl border border-base-300 px-4 py-2 text-sm font-medium text-base-content/70 transition hover:bg-base-200"
          @click="reload"
        >
          重试
        </button>
      </div>

      <div v-else-if="accounts.length === 0" class="px-6 py-16 text-center">
        <p class="text-sm font-medium text-base-content/80">还没有账号</p>
        <p class="mt-1 text-sm text-base-content/50">点右上角"添加账号"，先挂一个上去。</p>
      </div>

      <ul v-else class="divide-y divide-base-300">
        <li
          v-for="account in accounts"
          :key="account.id"
          class="flex flex-wrap items-center gap-4 px-5 py-4 transition hover:bg-base-200/60"
        >
          <div class="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-primary/10 text-sm font-semibold text-primary">
            {{ account.name.slice(0, 1) }}
          </div>
          <div class="min-w-0 flex-1">
            <p class="truncate text-sm font-medium text-base-content">{{ account.name }}</p>
            <p class="mt-0.5 text-xs text-base-content/50">{{ maskUsername(account.username) }}</p>
          </div>

          <label class="flex shrink-0 items-center gap-2 text-xs text-base-content/50">
            <input
              type="checkbox"
              class="toggle toggle-sm"
              :checked="account.enabled"
              :disabled="togglingId === account.id"
              @change="toggleEnabled(account)"
            />
            {{ account.enabled ? '已启用' : '已停用' }}
          </label>

          <span class="w-40 shrink-0 text-right text-xs text-base-content/40">
            {{ formatTime(account.lastUsedAt, '从未使用') }}
          </span>

          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-medium text-base-content/50 transition hover:bg-base-200 hover:text-base-content disabled:opacity-60"
            :disabled="testingId === account.id"
            @click="testLogin(account)"
          >
            <span v-if="testingId === account.id" class="loading loading-spinner loading-xs"></span>
            {{ testingId === account.id ? '测试中…' : '测试登录' }}
          </button>
          <button
            type="button"
            class="rounded-lg px-3 py-1.5 text-xs font-medium text-base-content/50 transition hover:bg-error/10 hover:text-error"
            @click="requestDelete(account)"
          >
            删除
          </button>
        </li>
      </ul>
    </section>

    <p class="text-xs text-base-content/40">
      "最后使用"由后端在真正跑任务时更新；从未跑过就显示"从未使用"。
    </p>
  </div>

  <ConfirmDialog
    :open="pendingDelete !== null"
    title="确定删除这个账号？"
    :message="deleteMessage"
    confirm-text="删除"
    danger
    @cancel="cancelDelete"
    @confirm="confirmDelete"
  />
</template>
