<script setup lang="ts">
import { useRouter } from 'vue-router'

/**
 * 页面左上角的返回按钮。
 *
 * 之前各处用的是纯文字链接（text-xs + hover 只变色），点得到但看着不像能点。
 * 统一成一个组件：有尺寸、有图标、悬停出蓝底，鼠标放上去就知道这里能按。
 * 做成组件而不是复制样式，是为了以后新增页面不用再抄一遍、也不会慢慢走形。
 */
const props = withDefaults(
  defineProps<{
    /** 给定时跳到该路径；不给就退回上一页 */
    to?: string
    label?: string
  }>(),
  { label: '返回任务列表' },
)

const router = useRouter()

function go() {
  if (props.to) router.push(props.to)
  else router.back()
}
</script>

<template>
  <!-- -ml-2.5 让文字左边缘和下方的标题对齐，否则会比标题往里缩一截 -->
  <button
    type="button"
    class="group -ml-2.5 inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-sm font-medium text-base-content/60 transition-colors hover:bg-primary/10 hover:text-primary focus-visible:bg-primary/10 focus-visible:text-primary focus-visible:outline-none"
    @click="go"
  >
    <svg
      class="h-4 w-4 transition-transform duration-200 group-hover:-translate-x-0.5"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      stroke-width="2"
    >
      <path stroke-linecap="round" stroke-linejoin="round" d="M15 6l-6 6 6 6" />
    </svg>
    {{ label }}
  </button>
</template>
