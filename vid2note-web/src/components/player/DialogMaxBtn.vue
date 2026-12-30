<script setup lang="ts">
import { FullScreen, ScaleToOriginal } from '@element-plus/icons-vue'

/**
 * 弹窗右上角的「全屏 / 还原」按钮（像软件窗口的最大化按钮）。
 * 固定落在 el-dialog 关闭 ✕（48×48 贴右上角）左侧，故 absolute 相对 .el-dialog 定位；
 * 用法：放进 el-dialog 的 #header 插槽，或在模板里直接用（需在 dialog 内）。
 */
const props = defineProps<{
  /** 当前是否全屏（铺满窗口）态，决定图标与提示文案 */
  full: boolean
}>()
const emit = defineEmits<{ (e: 'toggle'): void }>()
</script>

<template>
  <button
    class="dlg-max"
    type="button"
    :title="props.full ? $t('player.68f6cc8b') : $t('player.c300f488')"
    @click="emit('toggle')"
  >
    <el-icon :size="15"><ScaleToOriginal v-if="props.full" /><FullScreen v-else /></el-icon>
  </button>
</template>

<style scoped>
.dlg-max {
  position: absolute;
  top: 10px;
  right: 48px; /* 关闭 ✕ 占右上角 48×48，让到它左边 */
  z-index: 1;
  width: 28px;
  height: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: none;
  border-radius: 6px;
  background: none;
  color: var(--el-text-color-placeholder, #a8abb2);
  cursor: pointer;
  transition: color 0.15s, background 0.15s;
}
.dlg-max:hover {
  color: var(--el-color-primary, #409eff);
  background: rgba(91, 140, 255, 0.12);
}
</style>
