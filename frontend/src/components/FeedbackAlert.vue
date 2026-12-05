<script setup lang="ts">
/**
 * 操作结果提示。
 *
 * 关键设计：错误既能给"人话"，也能给"原始日志"，两者并存。
 * 因为很多失败我们说不清原因（上游报什么就是什么），
 * 与其硬翻译成一句可能错误的结论，不如把原文摊开让人自己判断。
 */

withDefaults(
  defineProps<{
    tone: 'success' | 'error' | 'info'
    title: string
    /** 一句人话的原因，例如「密码错误」 */
    detail?: string
    /** 给不出人话时的兜底：原样展示的日志文本 */
    rawLog?: string
    /** 是否允许关闭 */
    closable?: boolean
  }>(),
  { closable: true },
)

const emit = defineEmits<{ close: [] }>()

const toneClass: Record<string, string> = {
  success: 'border-success/30 bg-success/10',
  error: 'border-error/30 bg-error/10',
  info: 'border-primary/30 bg-primary/10',
}

const toneIcon: Record<string, string> = {
  success: 'text-success',
  error: 'text-error',
  info: 'text-primary',
}
</script>

<template>
  <div class="rounded-xl border p-4" :class="toneClass[tone]">
    <div class="flex items-start gap-3">
      <svg class="mt-0.5 h-4 w-4 shrink-0" :class="toneIcon[tone]" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
        <path v-if="tone === 'success'" stroke-linecap="round" stroke-linejoin="round" d="M4 12.5 9 17.5 20 6.5" />
        <path v-else-if="tone === 'error'" stroke-linecap="round" stroke-linejoin="round" d="M12 8v5m0 3.5h.01M12 3 2.5 20h19L12 3Z" />
        <path v-else stroke-linecap="round" stroke-linejoin="round" d="M12 8v.01M11 12h1v5h1M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Z" />
      </svg>

      <div class="min-w-0 flex-1">
        <p class="text-sm font-medium text-base-content">{{ title }}</p>
        <p v-if="detail" class="mt-1 text-sm text-base-content/70">{{ detail }}</p>

        <details v-if="rawLog" class="mt-2">
          <summary class="cursor-pointer text-xs font-medium text-base-content/60 transition hover:text-base-content">
            查看原始日志
          </summary>
          <pre class="mt-2 max-h-56 overflow-auto rounded-lg bg-slate-900 p-3 font-mono text-xs leading-relaxed text-slate-200">{{ rawLog }}</pre>
        </details>
      </div>

      <button
        v-if="closable"
        type="button"
        class="shrink-0 rounded-lg p-1 text-base-content/40 transition hover:bg-base-content/10 hover:text-base-content"
        aria-label="关闭提示"
        @click="emit('close')"
      >
        <svg class="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <path stroke-linecap="round" stroke-linejoin="round" d="M6 6l12 12M18 6 6 18" />
        </svg>
      </button>
    </div>
  </div>
</template>
