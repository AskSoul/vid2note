<script setup lang="ts">
/**
 * 「AI」字样功能图标（AI 讲解专用）：线性圆角方框 + 加粗 AI 字，与播放器线性描边风格一致。
 */
withDefaults(defineProps<{ size?: string }>(), { size: '1em' })
</script>

<template>
  <svg
    class="ai-svg"
    :style="{ width: size, height: size }"
    viewBox="0 0 24 24"
    fill="none"
    aria-hidden="true"
  >
    <rect x="3" y="3" width="18" height="18" rx="4.5" stroke="currentColor" stroke-width="1.8" />
    <text
      x="12"
      y="16.2"
      font-size="9.5"
      font-weight="800"
      font-family="inherit"
      text-anchor="middle"
      fill="currentColor"
    >AI</text>
  </svg>
</template>

<style scoped>
.ai-svg {
  display: block;
  flex-shrink: 0;
}
</style>
