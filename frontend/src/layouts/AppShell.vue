<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'

/**
 * 页面外壳：左侧图标导轨 + 顶栏 + 内容区。
 *
 * 导轨的选中态不是给每个按钮单独加背景色，而是**一块共用的高亮块跟着移动**：
 * 点击不同菜单时它会平移过去，而不是这边亮一下那边亮一下。
 * 每个按钮高度 h-11(44px) + 间距 gap-2(8px) = 52px 一格，高亮块按索引位移。
 *
 * 本机自用没有登录，导轨底部只放版本号。
 */

const route = useRoute()

const navItems = [
  { label: '总览', to: '/overview', path: 'M4 6a2 2 0 0 1 2-2h4v6H4V6Zm0 6h6v6H6a2 2 0 0 1-2-2v-4Zm8-8h6a2 2 0 0 1 2 2v4h-8V4Zm0 8h8v4a2 2 0 0 1-2 2h-6v-6Z' },
  { label: '账号', to: '/accounts', path: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8Zm0 2c-4 0-7 2-7 4.5V20h14v-1.5C19 16 16 14 12 14Z' },
  { label: '任务', to: '/jobs', path: 'M4 6h16M4 12h16M4 18h10' },
  { label: '设置', to: '/settings', path: 'M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6Zm8-3a8 8 0 0 0-.1-1.2l2-1.6-2-3.4-2.4 1a8 8 0 0 0-2-1.2L15 3H9l-.5 2.6a8 8 0 0 0-2 1.2l-2.4-1-2 3.4 2 1.6A8 8 0 0 0 4 12c0 .4 0 .8.1 1.2l-2 1.6 2 3.4 2.4-1a8 8 0 0 0 2 1.2L9 21h6l.5-2.6a8 8 0 0 0 2-1.2l2.4 1 2-3.4-2-1.6c.1-.4.1-.8.1-1.2Z' },
] as const

/** 一格的高度：h-11(44) + gap-2(8) */
const RAIL_STEP = 52
/** 导轨顶部 padding：pt-6(24) */
const RAIL_TOP = 24

const activeIndex = computed(() => {
  const index = navItems.findIndex((item) => route.path === item.to || route.path.startsWith(`${item.to}/`))
  return index < 0 ? 0 : index
})

// 首屏别播放动画，否则打开页面时高亮块会从最上面滑下来，像出了 bug
const animated = ref(false)
onMounted(() => nextTick(() => (animated.value = true)))

const pageTitle = computed(() => (typeof route.meta.title === 'string' ? route.meta.title : ''))
</script>

<template>
  <div class="flex min-h-screen bg-base-200">
    <!-- 导轨背景用一道极浅的纵向渐变，比纯白更有层次，又不抢内容的注意力 -->
    <aside
      class="relative flex w-16 shrink-0 flex-col items-center border-r border-base-300 bg-gradient-to-b from-base-100 via-base-100 to-primary/[0.06] py-4"
    >
      <div class="flex h-10 w-10 items-center justify-center rounded-2xl bg-primary text-sm font-semibold text-primary-content shadow-sm">
        超
      </div>

      <nav class="relative flex flex-1 flex-col items-center gap-2 pt-6">
        <!-- 共用的高亮块：按当前索引平移，代替每个按钮各自的选中背景 -->
        <span
          class="pointer-events-none absolute left-1/2 h-11 w-11 rounded-xl bg-primary/12 ring-1 ring-inset ring-primary/15"
          :class="animated ? 'transition-transform duration-300 ease-out' : ''"
          :style="{ transform: `translateX(-50%) translateY(${activeIndex * RAIL_STEP}px)`, top: `${RAIL_TOP}px` }"
        />

        <RouterLink
          v-for="(item, index) in navItems"
          :key="item.to"
          :to="item.to"
          class="relative z-10 flex h-11 w-11 items-center justify-center rounded-xl transition-colors duration-200"
          :class="activeIndex === index ? 'text-primary' : 'text-base-content/40 hover:text-base-content/70'"
          :aria-label="item.label"
          :title="item.label"
        >
          <svg class="h-5 w-5" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <path stroke-linecap="round" stroke-linejoin="round" :d="item.path" />
          </svg>
        </RouterLink>
      </nav>

      <span class="text-[10px] font-medium text-base-content/30">v0.1</span>
    </aside>

    <div class="flex min-w-0 flex-1 flex-col">
      <header class="flex h-14 shrink-0 items-center gap-3 border-b border-base-300 bg-base-100 px-6">
        <span class="text-sm font-medium text-base-content">{{ pageTitle || '工作台' }}</span>
        <span class="text-xs text-base-content/40">超星小工具</span>
      </header>

      <main class="mx-auto w-full max-w-5xl flex-1 px-6 py-8">
        <slot />
      </main>
    </div>
  </div>
</template>
