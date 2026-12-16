<script setup lang="ts">
/**
 * 弹窗拖边/四角调整尺寸的 8 个热区（#22②，useDialogResize 配套）。
 * 放进 el-dialog 默认槽首位（绝对定位锚到 .el-dialog 根节点），触屏 touch-action:none + 热区 7px（角 14px）。
 * 顶部中段避开右上角 ✕（48×48）与 DialogMaxBtn（right 48~76px）：n 带 left:12/right:96。
 */
const emit = defineEmits<{ (e: 'start', zone: string, ev: PointerEvent): void }>()
const ZONES = ['n', 's', 'e', 'w', 'ne', 'nw', 'se', 'sw'] as const

function down(z: string, ev: PointerEvent) {
  emit('start', z, ev)
}
</script>

<template>
  <div class="dlg-rz-root" aria-hidden="true">
    <div
      v-for="z in ZONES"
      :key="z"
      class="dlg-rz"
      :class="'dlg-rz-' + z"
      @pointerdown.stop.prevent="down(z, $event)"
    />
  </div>
</template>

<style scoped>
.dlg-rz-root {
  position: absolute;
  inset: 0;
  pointer-events: none;
  z-index: 10;
}
.dlg-rz {
  position: absolute;
  pointer-events: auto;
  touch-action: none;
}
.dlg-rz-n {
  top: 0;
  left: 12px;
  right: 96px; /* 避开 ✕（right 0~48）与 DialogMaxBtn（right 48~76） */
  height: 7px;
  cursor: ns-resize;
}
.dlg-rz-s {
  bottom: 0;
  left: 12px;
  right: 12px;
  height: 7px;
  cursor: ns-resize;
}
.dlg-rz-e {
  right: 0;
  top: 12px;
  bottom: 12px;
  width: 7px;
  cursor: ew-resize;
}
.dlg-rz-w {
  left: 0;
  top: 12px;
  bottom: 12px;
  width: 7px;
  cursor: ew-resize;
}
.dlg-rz-ne {
  top: 0;
  right: 0;
  width: 14px;
  height: 14px;
  cursor: nesw-resize;
}
.dlg-rz-nw {
  top: 0;
  left: 0;
  width: 14px;
  height: 14px;
  cursor: nwse-resize;
}
.dlg-rz-se {
  bottom: 0;
  right: 0;
  width: 14px;
  height: 14px;
  cursor: nwse-resize;
}
.dlg-rz-sw {
  bottom: 0;
  left: 0;
  width: 14px;
  height: 14px;
  cursor: nesw-resize;
}
</style>
