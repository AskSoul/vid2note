<script setup lang="ts">
import { t as i18nT } from '@/i18n'
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getNote, saveTaskSummary, saveTaskSummaryTranslation } from '@/api/tasks'
import type { MapNode, TranslationState } from '@/api/types'
import { useAutoSave } from '@/composables/useAutoSave'
import { renderReaderMd } from '@/utils/markdown'
import { parseOutline, type OutlineHeading } from '@/utils/markdownOutline'
import { langFullName } from '@/utils/translationUi'
import MarkdownReader from '@/components/editor/MarkdownReader.vue'

/** 总结编辑：与随记共用编辑器/阅读/目录，自动保存首次提交归档一次历史快照，避免每次保存都刷历史。 */
const MarkdownEditor = defineAsyncComponent(() => import('@/components/editor/MarkdownEditor.vue'))
const props = withDefaults(
  defineProps<{
    taskId: number
    initialMd?: string | null
    baseRevision?: string | null
    mode?: 'live' | 'source' | 'read'
    toolsOpen?: boolean
    /** #105/#113：编辑对象 source=原文（默认）/ translation=译文（译文自动保存走译文接口，不触发导图过期） */
    target?: 'source' | 'translation'
    /** #113：编辑译文时的目标语言码（译文接口定位语言版本） */
    lang?: string | null
  }>(),
  { initialMd: '', baseRevision: null, mode: 'live', toolsOpen: false, target: 'source', lang: null },
)
const emit = defineEmits<{
  (e: 'saved', payload: {
    md: string
    target: 'source' | 'translation'
    lang?: string | null
    mapTree?: MapNode | null
    revision?: string | null
    mapStale?: boolean
    translation?: TranslationState | null
  }): void
  (e: 'done'): void
  (e: 'outlineChange', headings: OutlineHeading[]): void
  (e: 'update:toolsOpen', value: boolean): void
}>()

const content = ref(props.initialMd || '')
const saved = ref(props.initialMd || '')
const revision = ref<string | null>(props.baseRevision ?? null)
const snapshotPending = ref(true)
const lastMapTree = ref<MapNode | null>(null)
const lastMapStale = ref(false)
const lastTranslation = ref<TranslationState | null>(null)
const readerRef = ref<{ revealHeading: (index: number) => boolean } | null>(null)
const editorRef = ref<{ scrollToLine: (line: number) => void; focus: () => void } | null>(null)
const outline = computed(() => parseOutline(content.value))
const readerHtml = computed(() => renderReaderMd(content.value, { interactiveTasks: false }).html)
const emptyDraft = computed(() => !content.value.trim())

const autoSave = useAutoSave({
  enabled: () => !emptyDraft.value,
  value: content,
  saved,
  revision,
  save: async (text, baseRev) => {
    if (props.target === 'translation') {
      const tr = await saveTaskSummaryTranslation(props.taskId, text, { baseRevision: baseRev, lang: props.lang })
      lastMapTree.value = null
      lastMapStale.value = false
      lastTranslation.value = tr
      return { content: text, revision: (props.lang && tr.summaryVersions?.[props.lang]?.revision) ?? baseRev ?? '' }
    }
    const res = await saveTaskSummary(props.taskId, text, {
      snapshot: snapshotPending.value,
      baseRevision: baseRev,
    })
    snapshotPending.value = false
    lastMapTree.value = res.mapTree
    lastMapStale.value = res.mapStale ?? true
    lastTranslation.value = res.translation ?? null
    return { content: text, revision: res.revision ?? baseRev ?? '' }
  },
  onSaved: (text) => {
    if (props.target === 'translation') {
      const lang = props.lang ?? ''
      emit('saved', {
        md: text,
        target: 'translation',
        lang: props.lang ?? null,
        revision: (lang && lastTranslation.value?.summaryVersions?.[lang]?.revision) || revision.value,
        translation: lastTranslation.value,
      })
      return
    }
    emit('saved', {
      md: text,
      target: 'source',
      mapTree: lastMapTree.value,
      revision: revision.value,
      mapStale: lastMapStale.value,
      translation: lastTranslation.value,
    })
  },
})

const statusText = computed(() => {
  if (emptyDraft.value) return i18nT('player.8c2d17a0')
  if (autoSave.state.value === 'saving') return i18nT('player.18d241c0')
  if (autoSave.state.value === 'error') return i18nT('player.04a52eca')
  if (autoSave.state.value === 'dirty') return i18nT('player.b94f2332')
  if (autoSave.state.value === 'saved') return i18nT('player.0de3c53e')
  return ''
})

const statusClass = computed(() => (emptyDraft.value ? 'is-error' : `is-${autoSave.state.value}`))

watch(
  () => props.mode,
  (next) => {
    if (next === 'read') {
      emit('update:toolsOpen', false)
      if (!emptyDraft.value) void autoSave.flush()
    }
  },
)

function revealHeading(index: number): void {
  if (props.mode === 'read') {
    readerRef.value?.revealHeading(index)
    return
  }
  const h = outline.value[index]
  if (h) editorRef.value?.scrollToLine(h.line)
}

watch(outline, (list) => emit('outlineChange', list), { immediate: true })

function onUpdateContent(value: string): void {
  content.value = value
}

function onEditorSave(): void {
  void autoSave.flush()
}

async function reloadLatest(): Promise<void> {
  try {
    const note = await getNote(props.taskId)
    const isTrans = props.target === 'translation'
    const version = isTrans && props.lang ? note.translation?.summaryVersions?.[props.lang] : undefined
    const md = isTrans ? (version?.text || '') : (note.summaryMd || '')
    content.value = md
    saved.value = md
    revision.value = isTrans ? (version?.revision ?? null) : (note.summaryRevision ?? null)
    snapshotPending.value = !isTrans
    autoSave.state.value = md ? 'saved' : 'idle'
    autoSave.error.value = ''
    lastMapTree.value = note.mapTree
    lastMapStale.value = !!note.mapStale
    lastTranslation.value = note.translation ?? null
    emit('saved', {
      md,
      target: props.target,
      lang: props.lang ?? null,
      mapTree: note.mapTree,
      revision: revision.value,
      mapStale: lastMapStale.value,
      translation: lastTranslation.value,
    })
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : i18nT('player.ba4269a6'))
  }
}

async function finish(): Promise<void> {
  if (emptyDraft.value) {
    ElMessage.warning(i18nT('player.2d5b29f3'))
    return
  }
  await autoSave.flush()
  if (autoSave.state.value === 'error') {
    ElMessage.error(autoSave.error.value || i18nT('player.04a52eca'))
    return
  }
  emit('done')
}

defineExpose({ finish, revealHeading })
</script>

<template>
  <div class="sum-edit-pane">
    <div v-if="emptyDraft" class="sum-edit-banner">{{ $t('player.0b751365') }}</div>
    <div v-if="autoSave.state.value === 'error'" class="sum-edit-banner is-error">
      <span>{{ autoSave.error.value || $t('player.04a52eca') }}</span>
      <button type="button" class="sum-link" @click="autoSave.retry()">{{ $t('player.5aade599') }}</button>
      <button type="button" class="sum-link" @click="reloadLatest()">{{ $t('player.ccd84e5a') }}</button>
    </div>
    <div v-if="props.mode === 'read'" class="sum-edit-reader-wrap">
      <MarkdownReader
        v-if="!emptyDraft"
        ref="readerRef"
        :html="readerHtml"
        :interactive-tasks="false"
      />
      <div v-else class="sum-edit-empty">{{ $t('player.a2c4e6ee') }}</div>
    </div>
    <div v-else class="sum-edit-editor-wrap">
      <Suspense>
        <MarkdownEditor
          ref="editorRef"
          :model-value="content"
          :mode="props.mode === 'source' ? 'source' : 'live'"
          :tools-open="props.toolsOpen"
          :placeholder="props.target === 'translation' ? $t('player.editTransPlaceholder', [langFullName(props.lang)]) : $t('player.146d3c82')"
          @update:model-value="onUpdateContent"
          @update:tools-open="emit('update:toolsOpen', $event)"
          @save="onEditorSave"
        />
        <template #fallback>
          <div class="sum-edit-empty">{{ $t('player.401c79d5') }}</div>
        </template>
      </Suspense>
    </div>
    <span v-if="statusText" class="sum-edit-status" :class="statusClass">{{ statusText }}</span>
  </div>
</template>

<style scoped>
.sum-edit-pane {
  --md-live-line-height: 1.75;
  position: relative;
  display: flex;
  flex-direction: column;
  min-height: 260px;
  height: 100%;
  padding: 4px 0 8px;
  box-sizing: border-box;
}
.sum-edit-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 8px;
  padding: 6px 10px;
  border-radius: 6px;
  background: rgba(245, 158, 11, 0.12);
  color: #b45309;
  font-size: 12px;
  line-height: 1.5;
  flex-shrink: 0;
}
.sum-edit-banner.is-error {
  background: rgba(245, 108, 108, 0.12);
  color: var(--el-color-danger, #f56c6c);
}
.sum-link {
  border: 0;
  background: transparent;
  color: inherit;
  font-size: 12px;
  text-decoration: underline;
  cursor: pointer;
  padding: 0;
}
.sum-edit-editor-wrap,
.sum-edit-reader-wrap {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.sum-edit-reader-wrap {
  overflow: auto;
}
.sum-edit-empty {
  padding: 24px 0;
  color: var(--v2n-text-dim, #6b7386);
  font-size: 13px;
}
.sum-edit-status {
  position: absolute;
  right: 8px;
  bottom: 12px;
  z-index: 2;
  font-size: 11px;
  line-height: 1.2;
  color: var(--v2n-text-dim, #6b7386);
  pointer-events: none;
  white-space: nowrap;
}
.sum-edit-status.is-error {
  color: var(--el-color-danger, #f56c6c);
}
.sum-edit-status.is-saving {
  color: var(--v2n-accent, #3a6ff0);
}
@media (max-width: 768px) {
  .sum-edit-pane {
    min-height: 200px;
  }
}
</style>
