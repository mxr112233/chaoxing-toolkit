<script setup lang="ts">
import { RouterView } from 'vue-router'
import AppShell from '@/layouts/AppShell.vue'

/**
 * 应用外壳放在路由外层，切换页面时只有插槽里的内容变化。
 *
 * 这里刻意**不加** <Transition>：Vue 的过渡组件要求子组件只有一个根节点，
 * 而部分视图是多根（例如账号页 = 主内容 + 确认弹窗），配合 mode="out-in"
 * 会导致新内容挂不上来、整页空白。代价不值当——滑动感由左侧导轨自己提供。
 */
</script>

<template>
  <AppShell>
    <RouterView />
  </AppShell>
</template>
