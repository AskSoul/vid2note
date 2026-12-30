<script setup lang="ts">
import type { QuickAction } from '@/utils/taskQuickActions'

/** 右键菜单顶部快捷操作条（参考 Windows 11 右键菜单顶部图标行）：图标在上、文字在下，分隔线分隔 */
const props = defineProps<{ actions: QuickAction[] }>()
const emit = defineEmits<{ done: [] }>()

async function onClick(a: QuickAction): Promise<void> {
  if (a.disabled) return
  try {
    await a.action?.()
  } finally {
    emit('done')
  }
}
</script>

<template>
  <div v-if="props.actions.length" class="ctx-quick" role="toolbar">
    <template v-for="(a, i) in props.actions" :key="a.key">
      <span v-if="i > 0" class="ctx-quick-sep" />
      <button
        type="button"
        class="ctx-quick-btn"
        :class="{ disabled: a.disabled }"
        :title="a.title || a.label"
        :disabled="a.disabled"
        @click.stop="onClick(a)"
      >
        <el-icon class="ctx-quick-ico"><component :is="a.icon" /></el-icon>
        <span class="ctx-quick-label">{{ a.label }}</span>
      </button>
    </template>
  </div>
</template>

<style scoped>
.ctx-quick {
  display: flex;
  align-items: stretch;
  gap: 2px;
  padding: 2px 0 6px;
  margin-bottom: 4px;
  border-bottom: 1px solid var(--v2n-border);
}
.ctx-quick-btn {
  flex: 1 1 0;
  min-width: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
  padding: 6px 2px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--v2n-text);
  font-size: 11px;
  line-height: 1.2;
  cursor: pointer;
  white-space: nowrap;
}
.ctx-quick-btn:hover {
  background: var(--v2n-panel-2, rgba(127, 127, 127, 0.12));
}
.ctx-quick-btn.disabled {
  opacity: 0.45;
  cursor: default;
}
.ctx-quick-ico {
  font-size: 18px;
}
.ctx-quick-label {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
}
.ctx-quick-sep {
  flex: none;
  width: 1px;
  margin: 4px 0;
  background: var(--v2n-border);
}
</style>
