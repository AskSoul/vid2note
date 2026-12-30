<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, defineAsyncComponent, inject, onBeforeUnmount, onMounted, ref } from 'vue'
import { QUICK_NOTE_KEY, useQuickNote } from '@/composables/useQuickNote'
import MarkdownReader from '@/components/editor/MarkdownReader.vue'
import MarkdownOutline from '@/components/editor/MarkdownOutline.vue'
import MarkdownFuncButtons from '@/components/editor/MarkdownFuncButtons.vue'

/** 随手笔记：实时预览 / 源码 / 阅读三模式 + 自动保存 + 目录 + 标题折叠 + 可点击任务框。 */
const MarkdownEditor = defineAsyncComponent(() => import('@/components/editor/MarkdownEditor.vue'))
const props = withDefaults(defineProps<{ taskId: number; externalControls?: boolean; pageFlow?: boolean }>(), { externalControls: false, pageFlow: false })
const injected = inject(QUICK_NOTE_KEY, null)
const state = injected ?? useQuickNote(() => props.taskId)
const {
  content,
  loading,
  loadError,
  mode,
  outlineOpen,
  toolsOpen,
  draftRestored,
  outline,
  readerHtml,
  hasContent,
  saveState,
  saveError,
  saving,
  cycleMode,
  toggleTask,
  discardDraft,
  reloadLatest,
  flushSave,
  retrySave,
} = state

const readerRef = ref<{ revealHeading: (index: number) => boolean } | null>(null)
const editorRef = ref<{ scrollToLine: (line: number) => void; focus: () => void } | null>(null)
const wrapEl = ref<HTMLElement>()
/** 全网页（页面内铺满）/ 全屏（系统全屏），与导图同口径（MindmapPane） */
const expanded = ref(false)
const fullscreen = ref(false)
function toggleExpanded(): void {
  expanded.value = !expanded.value
}
async function toggleFullscreen(): Promise<void> {
  const el = wrapEl.value
  if (!el) return
  try {
    if (document.fullscreenElement) await document.exitFullscreen()
    else await el.requestFullscreen()
  } catch {
    /* 内嵌浏览器/系统不允许全屏：静默失败，状态由 fullscreenchange 决定 */
  }
}
function onFsChange(): void {
  fullscreen.value = document.fullscreenElement === wrapEl.value
}
function onFullKeydown(e: KeyboardEvent): void {
  if (e.key !== 'Escape' || !expanded.value) return
  const t = e.target as HTMLElement | null
  // 编辑态 Esc 留给 CodeMirror/输入框（退出全网页改点浮层按钮）
  if (t && (t.isContentEditable || t.tagName === 'INPUT' || t.tagName === 'TEXTAREA')) return
  expanded.value = false
}
onMounted(() => {
  document.addEventListener('fullscreenchange', onFsChange)
  window.addEventListener('keydown', onFullKeydown)
})
onBeforeUnmount(() => {
  document.removeEventListener('fullscreenchange', onFsChange)
  window.removeEventListener('keydown', onFullKeydown)
})

const statusText = computed(() => {
  if (saving.value) return tr('player.18d241c0')
  if (saveState.value === 'error') return tr('player.04a52eca')
  if (saveState.value === 'dirty') return tr('player.b94f2332')
  if (saveState.value === 'saved') return tr('player.0de3c53e')
  return ''
})

function revealHeading(index: number): void {
  if (mode.value === 'read') {
    readerRef.value?.revealHeading(index)
    return
  }
  const h = outline.value[index]
  if (h) editorRef.value?.scrollToLine(h.line)
}

function onOutlineSelect(index: number): void {
  revealHeading(index)
}

defineExpose({ revealHeading, toggleExpanded, toggleFullscreen, expanded })

function onUpdateContent(value: string): void {
  content.value = value
}
</script>

<template>
  <div ref="wrapEl" class="quick-note" :class="{ 'is-embedded': props.externalControls, 'is-page-flow': props.pageFlow, expanded }" data-select-scope>
    <div v-if="loading" class="qn-state muted">{{ $t('player.6a6dd472') }}</div>
    <template v-else>
      <!-- 全网页/全屏态浮层工具行：外层页签工具行被全屏铺满层遮住，模式/目录/工具栏与退出入口集中在此 -->
      <div v-if="expanded || fullscreen" class="qn-full-bar">
        <MarkdownFuncButtons
          :mode="mode"
          :outline-available="hasContent"
          :tools-available="mode !== 'read'"
          :tools-open="toolsOpen"
          :outline-open="outlineOpen"
          @cycle-mode="cycleMode()"
          @open-outline="outlineOpen = !outlineOpen"
          @toggle-tools="toolsOpen = !toolsOpen"
        />
        <span class="qn-full-spacer" />
        <button
          v-if="!fullscreen"
          type="button"
          class="qn-tool-btn"
          :title="expanded ? $t('player.172c487d') : $t('player.756ece7e')"
          @click="toggleExpanded"
        >{{ expanded ? $t('player.5bb0c56e') : $t('player.559867ca') }}</button>
        <button
          type="button"
          class="qn-tool-btn"
          :title="fullscreen ? $t('player.3a9583f2') : $t('player.9ebc5039')"
          @click="toggleFullscreen"
        >{{ fullscreen ? $t('player.934521a8') : $t('player.1d8babbe') }}</button>
      </div>
      <div v-if="!props.externalControls" class="qn-inline-bar">
        <MarkdownFuncButtons
          :mode="mode"
          :outline-available="hasContent"
          :tools-available="mode !== 'read'"
          :tools-open="toolsOpen"
          :outline-open="outlineOpen"
          @cycle-mode="cycleMode()"
          @open-outline="outlineOpen = !outlineOpen"
          @toggle-tools="toolsOpen = !toolsOpen"
        />
      </div>

      <div v-if="loadError" class="qn-banner is-error">
        <span>{{ loadError }}</span>
      </div>
      <div v-if="saveState === 'error'" class="qn-banner is-error">
        <span class="qn-banner-text">{{ saveError || $t('player.04a52eca') }}</span>
        <button type="button" class="qn-link" @click="retrySave()">{{ $t('player.5aade599') }}</button>
        <button type="button" class="qn-link" :title="$t('player.b75a796e')" @click="reloadLatest()">
          {{ $t('player.ccd84e5a') }}
        </button>
      </div>
      <div v-if="draftRestored" class="qn-banner is-draft">
        <span class="qn-banner-text">{{ $t('player.0892e2e7') }}</span>
        <button type="button" class="qn-link" @click="discardDraft()">{{ $t('player.55389d55') }}</button>
      </div>

      <div v-if="mode === 'read'" class="qn-preview">
        <MarkdownReader
          v-if="hasContent"
          ref="readerRef"
          class="qn-prose"
          :html="readerHtml"
          :interactive-tasks="true"
          @toggle-task="toggleTask"
        />
        <div v-else class="qn-state muted">{{ $t('player.a80deee4') }}</div>
      </div>
      <div v-else class="qn-editor-wrap">
        <Suspense>
          <MarkdownEditor
            ref="editorRef"
            :model-value="content"
            :mode="mode === 'source' ? 'source' : 'live'"
            :tools-open="toolsOpen"
            :page-flow="props.pageFlow"
            :placeholder="$t('player.699c0700')"
            @update:model-value="onUpdateContent"
            @update:tools-open="toolsOpen = $event"
            @save="flushSave"
          />
          <template #fallback>
            <div class="qn-state muted">{{ $t('player.401c79d5') }}</div>
          </template>
        </Suspense>
      </div>

      <span v-if="statusText" class="qn-status-badge" :class="`is-${saveState}`">{{ statusText }}</span>

      <MarkdownOutline
        v-if="!props.externalControls || expanded || fullscreen"
        v-model:open="outlineOpen"
        class="qn-outline"
        :headings="outline"
        @select="onOutlineSelect"
      />
    </template>
  </div>
</template>

<style scoped>
.quick-note {
  --md-live-line-height: 1.85;
  position: relative;
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  padding: 10px 14px 14px;
  box-sizing: border-box;
}
.quick-note.is-embedded {
  padding: 0;
}
.quick-note.is-page-flow {
  height: auto;
  min-height: 0;
  padding: 10px 14px 16px;
}
.quick-note.is-page-flow .qn-preview,
.quick-note.is-page-flow .qn-editor-wrap {
  flex: none;
  min-height: 0;
  overflow: visible;
}
/* 全网页/全屏（与导图 MindmapPane 同口径）：页面内 fixed 铺满或系统全屏，内容内部滚动 */
.quick-note.expanded {
  position: fixed;
  inset: 0;
  z-index: 3000;
  height: 100vh !important; /* fallback：旧浏览器无 dvh */
  height: 100dvh !important;
  width: 100vw;
  padding: 10px 18px 14px;
  background: var(--v2n-panel, #fff);
}
.quick-note:fullscreen {
  height: 100vh !important;
  width: 100vw;
  padding: 10px 18px 14px;
  background: var(--v2n-panel, #fff);
}
.quick-note.expanded .qn-preview,
.quick-note:fullscreen .qn-preview {
  flex: 1;
  min-height: 0;
  overflow: auto;
}
.quick-note.expanded .qn-editor-wrap,
.quick-note:fullscreen .qn-editor-wrap {
  flex: 1;
  min-height: 0;
  overflow: hidden;
}
.qn-full-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
  margin-bottom: 6px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--v2n-border, #d9dee8);
}
.qn-full-spacer {
  flex: 1;
}
.qn-tool-btn {
  background: var(--v2n-panel-2);
  color: var(--v2n-text);
  border: 1px solid var(--v2n-border);
  border-radius: 6px;
  font-size: 12px;
  padding: 4px 10px;
  cursor: pointer;
  white-space: nowrap;
}
.qn-tool-btn:hover {
  border-color: var(--v2n-accent);
  color: var(--v2n-accent);
}
.qn-outline {
  top: 38px;
  left: 10px;
  right: 10px;
  max-height: min(65%, 420px);
}
.quick-note.expanded .qn-outline,
.quick-note:fullscreen .qn-outline {
  top: 52px;
  left: 18px;
  right: 18px;
}
.qn-inline-bar {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: 2px;
  margin: -4px 0 4px;
  flex-shrink: 0;
}
.qn-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 8px;
  padding: 6px 10px;
  border-radius: 6px;
  font-size: 12px;
  line-height: 1.5;
  flex-shrink: 0;
}
.qn-banner.is-error {
  background: rgba(245, 108, 108, 0.12);
  color: var(--el-color-danger, #f56c6c);
}
.qn-banner.is-draft {
  background: rgba(245, 158, 11, 0.12);
  color: #b45309;
}
.qn-banner-text {
  flex: 1;
  min-width: 120px;
  word-break: break-word;
}
.qn-link {
  border: 0;
  background: transparent;
  color: inherit;
  font-size: 12px;
  text-decoration: underline;
  cursor: pointer;
  padding: 0;
}
.qn-editor-wrap {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.qn-preview {
  flex: 1;
  min-height: 0;
  overflow: auto;
}
.qn-prose {
  font-size: 14px;
  line-height: 1.85;
}
.qn-state {
  padding: 24px 0;
  font-size: 13px;
}
.qn-status-badge {
  position: absolute;
  right: 18px;
  bottom: 14px;
  z-index: 2;
  font-size: 11px;
  line-height: 1.2;
  color: var(--v2n-text-dim, #6b7386);
  pointer-events: none;
  white-space: nowrap;
}
.qn-status-badge.is-error {
  color: var(--el-color-danger, #f56c6c);
}
.qn-status-badge.is-saving {
  color: var(--v2n-accent, #3a6ff0);
}
@media (max-width: 768px) {
  .quick-note {
    padding: 8px 10px 12px;
  }
  .quick-note.is-page-flow {
    padding: 8px 10px 14px;
  }
  .quick-note.expanded,
  .quick-note:fullscreen {
    padding: 8px 10px 14px;
  }
  .quick-note.expanded .qn-outline,
  .quick-note:fullscreen .qn-outline {
    top: 50px;
    left: 10px;
    right: 10px;
  }
}
</style>
