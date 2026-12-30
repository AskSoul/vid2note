<script setup lang="ts">
import { t } from '@/i18n'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Compartment, EditorState } from '@codemirror/state'
import { EditorView, keymap, placeholder as cmPlaceholder } from '@codemirror/view'
import { defaultKeymap, history, historyKeymap } from '@codemirror/commands'
import { markdown, markdownLanguage } from '@codemirror/lang-markdown'
import {
  codeFolding,
  defaultHighlightStyle,
  foldKeymap,
  syntaxHighlighting,
  unfoldAll,
} from '@codemirror/language'
import { livePreviewExtension } from '@/utils/editorLivePreview'
import { runEditorCommand, type EditorCommand } from './editorCommands'

/** 随记/总结共用 CodeMirror 6 编辑器：源码模式 / 实时预览（视图装饰，不改 Markdown 源码）。 */
const props = withDefaults(
  defineProps<{ modelValue: string; mode: 'live' | 'source'; placeholder?: string; toolsOpen?: boolean; pageFlow?: boolean }>(),
  { placeholder: '', toolsOpen: false, pageFlow: false },
)
const emit = defineEmits<{
  (e: 'update:modelValue', value: string): void
  (e: 'update:toolsOpen', value: boolean): void
  (e: 'save'): void
}>()

const hostEl = ref<HTMLElement | null>(null)
const liveCompartment = new Compartment()
let view: EditorView | null = null

const TOOLS = computed<{ cmd: EditorCommand; label: string; title: string }[]>(() => [
  { cmd: 'h2', label: 'H2', title: t('editor.c620abee') },
  { cmd: 'h3', label: 'H3', title: t('editor.f4d23c5d') },
  { cmd: 'bold', label: 'B', title: t('editor.2ccffacc') },
  { cmd: 'italic', label: 'I', title: t('editor.676a47fc') },
  { cmd: 'strike', label: 'S', title: t('editor.ec4024f3') },
  { cmd: 'inlineCode', label: '`', title: t('editor.497ff501') },
  { cmd: 'codeBlock', label: t('editor.fc370f2a'), title: t('editor.fc370f2a') },
  { cmd: 'bulletList', label: t('editor.bf492024'), title: t('editor.377d6e21') },
  { cmd: 'orderedList', label: t('editor.bad1d49e'), title: t('editor.50d2ce70') },
  { cmd: 'taskList', label: t('editor.f04b19f3'), title: t('editor.c7a80e17') },
  { cmd: 'quote', label: t('editor.5e582d13'), title: t('editor.5e582d13') },
  { cmd: 'link', label: t('editor.891f6083'), title: t('editor.891f6083') },
  { cmd: 'hr', label: '—', title: t('editor.41a52243') },
])

const editorTheme = EditorView.theme({
  '&': { color: 'var(--v2n-text, #2c3345)', backgroundColor: 'transparent', height: '100%' },
  '&.cm-focused': { outline: 'none' },
  '.cm-scroller': { overflow: 'auto', minHeight: '0' },
  '.cm-content': { padding: '12px 14px 12px 20px', caretColor: 'var(--v2n-accent, #3a6ff0)' },
  '.cm-line': { padding: '0 2px' },
  '.cm-activeLine': { backgroundColor: 'transparent' },
  '.cm-selectionBackground, &.cm-focused .cm-selectionBackground': { backgroundColor: 'rgba(58, 111, 240, 0.2)' },
})

function createState(doc: string): EditorState {
  return EditorState.create({
    doc,
    extensions: [
      history(),
      markdown({ base: markdownLanguage }),
      syntaxHighlighting(defaultHighlightStyle, { fallback: true }),
      codeFolding(),
      EditorView.lineWrapping,
      cmPlaceholder(props.placeholder || t('editor.a1c2ec6d')),
      keymap.of([
        {
          key: 'Mod-s',
          preventDefault: true,
          run: () => {
            emit('save')
            return true
          },
        },
        { key: 'Mod-b', preventDefault: true, run: () => runCmd('bold') },
        { key: 'Mod-i', preventDefault: true, run: () => runCmd('italic') },
        ...defaultKeymap,
        ...historyKeymap,
        ...foldKeymap,
      ]),
      liveCompartment.of(props.mode === 'live' ? livePreviewExtension : []),
      editorTheme,
      EditorView.updateListener.of((u) => {
        if (u.docChanged) emit('update:modelValue', u.state.doc.toString())
      }),
    ],
  })
}

function runCmd(cmd: EditorCommand): boolean {
  if (!view) return false
  runEditorCommand(view, cmd)
  return true
}

function scrollToLine(line: number): void {
  if (!view) return
  unfoldAll(view)
  const n = Math.min(Math.max(line + 1, 1), view.state.doc.lines)
  const pos = view.state.doc.line(n).from
  view.dispatch({
    selection: { anchor: pos },
    ...(props.pageFlow ? {} : { effects: EditorView.scrollIntoView(pos, { y: 'start' }) }),
  })
  if (props.pageFlow) scrollPageToPos(pos)
  view.focus()
}

function scrollPageToPos(pos: number): void {
  requestAnimationFrame(() => {
    if (!view || !hostEl.value) return
    const coords = view.coordsAtPos(pos)
    const container = hostEl.value.closest('.page-scroll') as HTMLElement | null
    if (!coords) return
    if (!container) {
      window.scrollTo({ top: window.scrollY + coords.top - 96, behavior: 'smooth' })
      return
    }
    const head = container.querySelector('.tab-bar')?.getBoundingClientRect()
    const offset = (head?.height ?? 0) + 16
    const top = coords.top - container.getBoundingClientRect().top + container.scrollTop - offset
    container.scrollTo({ top: Math.max(0, top), behavior: 'smooth' })
  })
}

function focus(): void {
  view?.focus()
}

function onDocPointerDown(e: PointerEvent): void {
  if (!props.toolsOpen) return
  const el = e.target instanceof Element ? e.target : null
  if (el?.closest('.md-toolbar-float, [data-md-tools-toggle], .md-editor')) return
  emit('update:toolsOpen', false)
}

function onDocKeydown(e: KeyboardEvent): void {
  if (e.key === 'Escape' && props.toolsOpen) emit('update:toolsOpen', false)
}

function bindOutsideListeners(): void {
  document.addEventListener('pointerdown', onDocPointerDown, true)
  document.addEventListener('keydown', onDocKeydown)
}

function unbindOutsideListeners(): void {
  document.removeEventListener('pointerdown', onDocPointerDown, true)
  document.removeEventListener('keydown', onDocKeydown)
}

onMounted(() => {
  if (!hostEl.value) return
  view = new EditorView({ state: createState(props.modelValue || ''), parent: hostEl.value })
  if (props.toolsOpen) bindOutsideListeners()
})

watch(
  () => props.mode,
  (mode) => {
    if (!view) return
    view.dispatch({
      effects: liveCompartment.reconfigure(mode === 'live' ? livePreviewExtension : []),
    })
  },
)

watch(
  () => props.toolsOpen,
  (open) => {
    if (open) bindOutsideListeners()
    else unbindOutsideListeners()
  },
)

watch(
  () => props.modelValue,
  (val) => {
    if (!view) return
    const next = val ?? ''
    if (next === view.state.doc.toString()) return
    view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: next } })
  },
)

onBeforeUnmount(() => {
  unbindOutsideListeners()
  view?.destroy()
  view = null
})

defineExpose({ scrollToLine, focus })
</script>

<template>
  <div class="md-editor" :class="[props.mode === 'live' ? 'is-live' : 'is-source', { 'tools-open': props.toolsOpen }]">
    <div
      v-if="props.toolsOpen"
      class="md-toolbar-float"
      role="toolbar"
      :aria-label="$t('editor.819666f9')"
      @mousedown.prevent
    >
      <button
        v-for="tool in TOOLS"
        :key="tool.cmd"
        type="button"
        class="md-editor-tool"
        :title="tool.title"
        :aria-label="tool.title"
        @click="runCmd(tool.cmd)"
      >
        {{ tool.label }}
      </button>
    </div>
    <div ref="hostEl" class="md-editor-host" />
  </div>
</template>

<style scoped>
.md-editor {
  position: relative;
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 180px;
  height: 100%;
  color: var(--v2n-text, #2c3345);
}
.md-editor.is-live {
  font-family: -apple-system, 'Segoe UI', Roboto, 'Helvetica Neue', Arial, 'MiSans VF', 'PingFang SC', 'Microsoft YaHei', sans-serif;
  font-size: var(--md-live-font-size, 14px);
  line-height: var(--md-live-line-height, 1.75);
  word-break: break-word;
}
.md-editor.is-source {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, 'Liberation Mono', monospace;
  font-size: 13.5px;
  line-height: 1.7;
}
.md-editor-host {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  background: var(--el-fill-color-blank);
}
.md-editor-host:focus-within {
  border-color: var(--el-color-primary);
}
.md-toolbar-float {
  position: absolute;
  top: 8px;
  left: 10px;
  right: 10px;
  z-index: 6;
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 5px 8px;
  overflow-x: auto;
  scrollbar-width: none;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  background: var(--el-bg-color-overlay, var(--v2n-panel, #fff));
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.14);
  box-sizing: border-box;
}
.md-toolbar-float::-webkit-scrollbar {
  display: none;
}
.md-editor-tool {
  flex-shrink: 0;
  min-width: 28px;
  height: 28px;
  padding: 0 7px;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
  background: transparent;
  color: var(--v2n-text, var(--el-text-color-regular));
  font-size: 12px;
  line-height: 1;
  cursor: pointer;
  white-space: nowrap;
}
.md-editor-tool:hover {
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
@media (max-width: 768px) {
  .md-editor {
    min-height: 160px;
  }
  .md-editor-host {
    min-height: 150px;
  }
}


</style>
