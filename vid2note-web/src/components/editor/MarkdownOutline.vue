<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import type { OutlineHeading } from '@/utils/markdownOutline'

/** 标题目录：在总结/随记面板内容区上方覆盖展开（不推正文、无遮罩弹窗）；点击项跳到对应标题。 */
const props = defineProps<{ open: boolean; headings: OutlineHeading[] }>()
const emit = defineEmits<{
  (e: 'update:open', value: boolean): void
  (e: 'select', index: number): void
}>()

const panelEl = ref<HTMLElement | null>(null)

function close(): void {
  emit('update:open', false)
}

function choose(index: number): void {
  emit('select', index)
  close()
}

function onDocPointerDown(e: PointerEvent): void {
  const target = e.target as HTMLElement | null
  if (panelEl.value?.contains(target)) return
  // 目录图标自己处理开关，避免 pointerdown 先关闭、click 又打开
  if (target?.closest?.('.md-func-outline')) return
  close()
}

function onDocKeydown(e: KeyboardEvent): void {
  if (e.key === 'Escape') close()
}

function bindDocListeners(open: boolean): void {
  if (open) {
    document.addEventListener('pointerdown', onDocPointerDown, true)
    document.addEventListener('keydown', onDocKeydown)
    return
  }
  document.removeEventListener('pointerdown', onDocPointerDown, true)
  document.removeEventListener('keydown', onDocKeydown)
}

watch(() => props.open, bindDocListeners, { immediate: true })
onBeforeUnmount(() => bindDocListeners(false))
</script>

<template>
  <div v-if="props.open" ref="panelEl" class="md-outline-panel" role="region" :aria-label="$t('editor.69cb8433')">
    <div class="md-outline-head">
      <span>{{ $t('editor.69cb8433') }}</span>
      <button type="button" class="md-outline-close" :aria-label="$t('editor.9d1fe8d6')" @click="close">×</button>
    </div>
    <ul v-if="props.headings.length" class="md-outline-list">
      <li v-for="h in props.headings" :key="h.index">
        <button
          type="button"
          class="md-outline-item"
          :style="{ paddingLeft: `${12 + (h.level - 1) * 14}px` }"
          @click="choose(h.index)"
        >
          {{ h.text || $t('editor.a0a4c8fb') }}
        </button>
      </li>
    </ul>
    <div v-else class="md-outline-empty">{{ $t('editor.a2ac5e5c') }}</div>
  </div>
</template>

<style scoped>
.md-outline-panel {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  z-index: 12;
  max-height: min(62%, 460px);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid var(--v2n-border, #d9dee8);
  border-radius: 10px;
  background: var(--v2n-panel, #fff);
  color: var(--v2n-text, #2c3345);
  box-shadow: 0 12px 32px rgba(0, 0, 0, 0.18);
}
.md-outline-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
  padding: 10px 12px;
  border-bottom: 1px solid var(--v2n-border, #d9dee8);
  font-size: 13px;
  font-weight: 600;
}
.md-outline-close {
  width: 28px;
  height: 28px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--v2n-text-dim, #6b7386);
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
}
.md-outline-close:hover {
  background: var(--v2n-panel-2, #eef1f7);
  color: var(--v2n-text, #2c3345);
}
.md-outline-list {
  margin: 0;
  padding: 6px 0;
  overflow-y: auto;
  list-style: none;
}
.md-outline-item {
  display: block;
  width: 100%;
  padding-top: 7px;
  padding-right: 12px;
  padding-bottom: 7px;
  border: 0;
  background: transparent;
  color: var(--v2n-text, #2c3345);
  font-size: 13px;
  line-height: 1.45;
  text-align: left;
  cursor: pointer;
  white-space: normal;
  word-break: break-word;
}
.md-outline-item:hover {
  background: var(--v2n-panel-2, #eef1f7);
  color: var(--v2n-accent, #3a6ff0);
}
.md-outline-empty {
  padding: 24px 12px;
  color: var(--v2n-text-dim, #6b7386);
  font-size: 13px;
  text-align: center;
}
@media (max-width: 768px) {
  .md-outline-panel {
    max-height: min(70%, 420px);
  }
}
</style>
