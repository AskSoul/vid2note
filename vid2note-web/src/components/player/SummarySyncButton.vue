<script setup lang="ts">
import { Refresh } from '@element-plus/icons-vue'

/** 总结内容区右上角悬浮同步图标（#105；#113 当前显示译文语言）：原文/该语言译文不一致时显示，同步中禁用并旋转 */
defineProps<{ busy?: boolean; langLabel?: string | null }>()
defineEmits<{ (e: 'sync'): void }>()
</script>

<template>
  <button
    type="button"
    class="sum-sync-btn"
    :disabled="busy"
    :aria-label="busy ? $t('player.feb4d9c6') : $t('player.syncLangAria', [langLabel || ''])"
    :title="busy ? $t('player.e1f30299') : $t('player.syncLangTip', [langLabel || ''])"
    @click="$emit('sync')"
  >
    <el-icon :class="{ 'is-loading': busy }"><Refresh /></el-icon>
  </button>
</template>

<style scoped>
.sum-sync-btn {
  position: absolute;
  top: 8px;
  right: 14px;
  z-index: 4;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  padding: 0;
  border: 1px solid var(--v2n-border, #e5e7eb);
  border-radius: 50%;
  background: var(--v2n-panel, #fff);
  color: var(--v2n-accent, #3a6ff0);
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.14);
  cursor: pointer;
  transition: transform 0.15s ease, box-shadow 0.15s ease;
}
.sum-sync-btn:hover:not(:disabled) {
  transform: scale(1.06);
  box-shadow: 0 3px 10px rgba(15, 23, 42, 0.2);
}
.sum-sync-btn:disabled {
  opacity: 0.65;
  cursor: not-allowed;
}
.sum-sync-btn .el-icon {
  font-size: 16px;
}
</style>
