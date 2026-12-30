<script setup lang="ts">
import { t } from '@/i18n'
import { computed, type Component } from 'vue'
import { Document, EditPen, Operation, Reading } from '@element-plus/icons-vue'

export type MarkdownViewMode = 'live' | 'source' | 'read'

/** 随记/总结功能区按钮：工具栏、模式循环（编辑/源码/阅读）、目录；复刻历史/编辑/重构的文字按钮样式。 */

const props = withDefaults(
  defineProps<{
    mode?: MarkdownViewMode | null
    outlineAvailable?: boolean
    toolsAvailable?: boolean
    toolsOpen?: boolean
    outlineOpen?: boolean
  }>(),
  {
    mode: null,
    outlineAvailable: true,
    toolsAvailable: true,
    toolsOpen: false,
    outlineOpen: false,
  },
)

const emit = defineEmits<{
  (e: 'cycle-mode'): void
  (e: 'open-outline'): void
  (e: 'toggle-tools'): void
}>()

const MODE_ORDER: MarkdownViewMode[] = ['live', 'source', 'read']
const META: Record<MarkdownViewMode, { icon: Component; labelKey: string; fullKey: string }> = {
  live: { icon: EditPen, labelKey: 'editor.d062fb42', fullKey: 'editor.f0bd2fd3' },
  source: { icon: Document, labelKey: 'editor.636fc147', fullKey: 'editor.636fc147' },
  read: { icon: Reading, labelKey: 'editor.e4d1349a', fullKey: 'editor.e4d1349a' },
}

const modeInfo = computed(() => {
  if (!props.mode) return null
  const m = META[props.mode]
  return { icon: m.icon, label: t(m.labelKey), full: t(m.fullKey) }
})
const modeTitle = computed(() => {
  if (!props.mode) return ''
  const idx = MODE_ORDER.indexOf(props.mode)
  const next = MODE_ORDER[(idx + 1) % MODE_ORDER.length]
  return t('editor.5e70aa9a', [t(META[props.mode].fullKey), t(META[next].labelKey)])
})
</script>

<template>
  <el-button
    v-if="props.toolsAvailable"
    text
    size="small"
    class="md-func-btn md-func-tools"
    :class="{ 'is-active': props.toolsOpen }"
    data-action="tools"
    data-md-tools-toggle
    :title="props.toolsOpen ? $t('editor.162e57db') : $t('editor.a896c968')"
    :aria-label="props.toolsOpen ? $t('editor.162e57db') : $t('editor.a896c968')"
    :aria-pressed="props.toolsOpen"
    :icon="Operation"
    @click="emit('toggle-tools')"
  >{{ $t('editor.d797bf43') }}</el-button>
  <el-button
    v-if="props.mode"
    text
    size="small"
    class="md-func-btn md-func-mode"
    :data-mode="props.mode"
    data-action="mode"
    :title="modeTitle"
    :aria-label="modeTitle"
    :icon="modeInfo!.icon"
    @click="emit('cycle-mode')"
  >{{ modeInfo!.label }}</el-button>
  <el-button
    v-if="props.outlineAvailable"
    text
    size="small"
    class="md-func-btn md-func-outline"
    :class="{ 'is-active': props.outlineOpen }"
    data-action="outline"
    :title="$t('editor.69cb8433')"
    :aria-label="$t('editor.69cb8433')"
    @click="emit('open-outline')"
  >
    <template #icon>
      <el-icon class="md-func-outline-icon">
        <svg viewBox="0 0 24 24" width="1em" height="1em" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M4.5 6.5h.01M8.5 6.5h11M4.5 12h.01M8.5 12h11M4.5 17.5h.01M8.5 17.5h11" />
        </svg>
      </el-icon>
    </template>
    {{ $t('editor.69cb8433') }}
  </el-button>
</template>

<style scoped>
/* Element Plus 默认给相邻 .el-button 加 margin-left；本组件按钮与历史/编辑/重构同排，间距只由父容器 gap 控制 */
.md-func-btn.el-button {
  padding: 5px 4px;
}
.md-func-btn.el-button + .md-func-btn.el-button {
  margin-left: 0;
}
.md-func-btn.is-active {
  color: var(--v2n-accent, #3a6ff0);
  background: var(--v2n-panel-2, #eef1f7);
}
.md-func-outline-icon svg {
  display: block;
}
@media (max-width: 768px) {
  .md-func-btn.el-button {
    padding: 5px 0;
  }
}
</style>
