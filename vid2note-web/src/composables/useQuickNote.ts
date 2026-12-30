import { computed, ref, watch, type InjectionKey, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getQuickNoteState, saveQuickNoteState } from '@/api/quickNote'
import { renderReaderMd } from '@/utils/markdown'
import { parseOutline, type OutlineHeading } from '@/utils/markdownOutline'
import { toggleTaskAt } from '@/utils/taskList'
import {
  clearQuickNoteDraft,
  readQuickNoteDraft,
  writeQuickNoteDraft,
} from '@/utils/quickNoteDraft'
import { useAutoSave } from './useAutoSave'
import { t as tr } from '@/i18n'

export type QuickNoteMode = 'live' | 'source' | 'read'

interface QuickNoteCtx {
  content: Ref<string>
  saved: Ref<string>
  revision: Ref<string | null>
  loading: Ref<boolean>
  loadError: Ref<string>
  mode: Ref<QuickNoteMode>
  outlineOpen: Ref<boolean>
  toolsOpen: Ref<boolean>
  draftRestored: Ref<boolean>
  activeTaskId: Ref<number | null>
  autoSave: ReturnType<typeof useAutoSave>
}

async function loadQuickNote(ctx: QuickNoteCtx, id: number): Promise<void> {
  ctx.loading.value = true
  ctx.loadError.value = ''
  try {
    const st = await getQuickNoteState(id)
    const draft = readQuickNoteDraft(id)
    const server = st.content || ''
    const restored = !!draft && draft.content !== server
    ctx.activeTaskId.value = id
    ctx.saved.value = server
    ctx.revision.value = st.revision
    ctx.content.value = restored ? draft!.content : server
    ctx.draftRestored.value = restored
    ctx.mode.value = restored || !ctx.content.value.trim() ? 'live' : 'read'
    ctx.outlineOpen.value = false
    ctx.toolsOpen.value = false
    ctx.autoSave.state.value = restored ? 'dirty' : 'saved'
    ctx.autoSave.error.value = ''
  } catch (e) {
    ctx.loadError.value = e instanceof Error ? e.message : tr('ui.f2783f76')
    ElMessage.error(ctx.loadError.value)
  } finally {
    ctx.loading.value = false
  }
}

async function switchQuickTask(ctx: QuickNoteCtx, id?: number | null, prev?: number | null): Promise<void> {
  if (prev) await ctx.autoSave.flush()
  if (id) await loadQuickNote(ctx, id)
  else {
    ctx.loading.value = false
    ctx.activeTaskId.value = null
  }
}

function toggleQuickTask(ctx: QuickNoteCtx, index: number): void {
  const next = toggleTaskAt(ctx.content.value, index)
  if (next === ctx.content.value) return
  ctx.content.value = next
  if (ctx.mode.value === 'read') void ctx.autoSave.flush()
}

const MODE_ORDER: QuickNoteMode[] = ['live', 'source', 'read']

function setQuickMode(ctx: QuickNoteCtx, next: QuickNoteMode): void {
  if (ctx.mode.value === next) return
  if (next === 'read') {
    ctx.toolsOpen.value = false
    void ctx.autoSave.flush()
  }
  ctx.mode.value = next
}

function cycleQuickMode(ctx: QuickNoteCtx): void {
  const idx = MODE_ORDER.indexOf(ctx.mode.value)
  setQuickMode(ctx, MODE_ORDER[(idx + 1) % MODE_ORDER.length])
}

function discardQuickDraft(ctx: QuickNoteCtx): void {
  const id = ctx.activeTaskId.value
  if (id) clearQuickNoteDraft(id)
  ctx.content.value = ctx.saved.value
  ctx.draftRestored.value = false
  ctx.autoSave.state.value = 'saved'
  ctx.autoSave.error.value = ''
  ctx.toolsOpen.value = false
  ctx.mode.value = ctx.saved.value.trim() ? 'read' : 'live'
}

async function reloadQuickNote(ctx: QuickNoteCtx): Promise<void> {
  const id = ctx.activeTaskId.value
  if (!id) return
  try {
    const st = await getQuickNoteState(id)
    const server = st.content || ''
    ctx.content.value = server
    ctx.saved.value = server
    ctx.revision.value = st.revision
    ctx.draftRestored.value = false
    ctx.autoSave.state.value = 'saved'
    ctx.autoSave.error.value = ''
    clearQuickNoteDraft(id)
    ctx.toolsOpen.value = false
    ctx.mode.value = server.trim() ? 'read' : 'live'
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('ui.3b859e54'))
  }
}

interface QuickNoteSaveRefs {
  content: Ref<string>
  saved: Ref<string>
  revision: Ref<string | null>
  loading: Ref<boolean>
  activeTaskId: Ref<number | null>
  draftRestored: Ref<boolean>
}

function createQuickAutoSave(r: QuickNoteSaveRefs) {
  return useAutoSave({
    enabled: () => !r.loading.value,
    value: r.content,
    saved: r.saved,
    revision: r.revision,
    save: async (text, baseRev) => {
      if (!r.activeTaskId.value) throw new Error(tr('ui.bf21d40a'))
      return saveQuickNoteState(r.activeTaskId.value, text, baseRev)
    },
    onSaved: (text) => {
      const id = r.activeTaskId.value
      if (!id) return
      if (r.content.value === text) {
        clearQuickNoteDraft(id)
        r.draftRestored.value = false
      } else {
        writeQuickNoteDraft(id, r.content.value)
      }
    },
    onError: () => {
      if (r.activeTaskId.value) writeQuickNoteDraft(r.activeTaskId.value, r.content.value)
    },
  })
}

/**
 * 随手笔记状态（2026-12-27 自动保存版）：播放器总结区「随记」与字幕页「随手笔记」共用。
 * 三模式 live/source/read；内容自动保存；阅读模式点任务框立即保存；本地草稿只在失败/异常关闭时兜底。
 */
export function useQuickNote(taskId: () => number | undefined | null) {
  const content = ref('')
  const saved = ref('')
  const revision = ref<string | null>(null)
  const loading = ref(true)
  const loadError = ref('')
  const mode = ref<QuickNoteMode>('live')
  const outlineOpen = ref(false)
  const toolsOpen = ref(false)
  const draftRestored = ref(false)
  const activeTaskId = ref<number | null>(null)
  const outline = computed<OutlineHeading[]>(() => parseOutline(content.value))
  const readerHtml = computed(() => renderReaderMd(content.value, { interactiveTasks: true }).html)
  const hasContent = computed(() => content.value.trim().length > 0)
  const autoSave = createQuickAutoSave({ content, saved, revision, loading, activeTaskId, draftRestored })
  const ctx: QuickNoteCtx = {
    content,
    saved,
    revision,
    loading,
    loadError,
    mode,
    outlineOpen,
    toolsOpen,
    draftRestored,
    activeTaskId,
    autoSave,
  }
  watch(taskId, (id, prev) => void switchQuickTask(ctx, id, prev), { immediate: true })
  watch(content, (val) => {
    const id = activeTaskId.value
    if (loading.value || !id) return
    if (val === saved.value) clearQuickNoteDraft(id)
    else writeQuickNoteDraft(id, val)
  })
  return {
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
    saveState: autoSave.state,
    saveError: autoSave.error,
    lastSavedAt: autoSave.lastSavedAt,
    saving: computed(() => autoSave.state.value === 'saving'),
    setMode: (next: QuickNoteMode) => setQuickMode(ctx, next),
    cycleMode: () => cycleQuickMode(ctx),
    toggleTask: (index: number) => toggleQuickTask(ctx, index),
    discardDraft: () => discardQuickDraft(ctx),
    reloadLatest: () => reloadQuickNote(ctx),
    flushSave: autoSave.flush,
    retrySave: autoSave.retry,
  }
}

export type QuickNoteState = ReturnType<typeof useQuickNote>

/** 播放器 provide、QuickNotePane inject；inject 不到时组件自己建实例（字幕页独立使用） */
export const QUICK_NOTE_KEY: InjectionKey<QuickNoteState> = Symbol('quickNote')
