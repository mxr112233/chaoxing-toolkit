<script setup lang="ts">
import { ref, watch } from 'vue'

/**
 * 二次确认弹窗。删除这类不可撤销的操作必须先过这一关。
 *
 * 用原生 `<dialog>` + `showModal()`，不是自己拿 div 拼遮罩：
 * 原生 dialog 自带焦点陷阱、Esc 关闭、以及把背景内容标成 aria-hidden，
 * 这些无障碍行为自己实现要写几十行还容易漏。
 */

const props = withDefaults(
  defineProps<{
    open: boolean
    title: string
    message?: string
    confirmText?: string
    cancelText?: string
    /** 危险操作用红色确认键，普通操作主色 */
    danger?: boolean
  }>(),
  { confirmText: '确认', cancelText: '取消', danger: false },
)

const emit = defineEmits<{ confirm: []; cancel: [] }>()

const dialog = ref<HTMLDialogElement | null>(null)

watch(
  () => props.open,
  (visible) => {
    const el = dialog.value
    if (!el) return
    if (visible && !el.open) el.showModal()
    if (!visible && el.open) el.close()
  },
)
</script>

<template>
  <dialog ref="dialog" class="modal" @cancel.prevent="emit('cancel')">
    <div class="modal-box max-w-sm rounded-2xl">
      <h3 class="text-base font-semibold text-base-content">{{ title }}</h3>
      <p v-if="message" class="mt-2 text-sm leading-relaxed text-base-content/60">{{ message }}</p>

      <div class="modal-action mt-6">
        <button
          type="button"
          class="rounded-xl border border-base-300 px-4 py-2 text-sm font-medium text-base-content/70 transition hover:bg-base-200"
          @click="emit('cancel')"
        >
          {{ cancelText }}
        </button>
        <button
          type="button"
          class="rounded-xl px-4 py-2 text-sm font-medium transition"
          :class="danger
            ? 'bg-error text-error-content hover:bg-error/90'
            : 'bg-primary text-primary-content hover:bg-primary/90'"
          @click="emit('confirm')"
        >
          {{ confirmText }}
        </button>
      </div>
    </div>

    <!-- 点空白处关闭；daisyUI 的 modal-backdrop 需要放在 dialog 内 -->
    <form method="dialog" class="modal-backdrop">
      <button type="button" aria-label="关闭" @click="emit('cancel')">close</button>
    </form>
  </dialog>
</template>
