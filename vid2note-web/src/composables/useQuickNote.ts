import { computed, ref, watch, type InjectionKey } from 'vue'
import { ElMessage } from 'element-plus'
import { getQuickNote, saveQuickNote } from '@/api/quickNote'
import { renderMd } from '@/utils/markdown'

/**
 * 随手笔记状态（2026-12-16 抽出）：播放器总结区把「编辑/预览/取消/保存」提升到页签头工具行，
 * 需要与 QuickNotePane 共用同一份状态；字幕页「随手笔记」独立使用时由组件自己创建实例。
 */
export function useQuickNote(taskId: () => number | undefined | null) {
  const content = ref('')
  const savedContent = ref('')
  const loading = ref(true)
  const saving = ref(false)
  const editing = ref(false)
  const view = ref<'edit' | 'preview'>('edit')

  const html = computed(() => renderMd(content.value))
  const hasContent = computed(() => !!content.value.trim())
  let seq = 0

  async function load() {
    const id = taskId()
    if (!id) {
      loading.value = false
      return
    }
    const my = ++seq
    loading.value = true
    try {
      const c = (await getQuickNote(id)) || ''
      if (my !== seq) return
      content.value = c
      savedContent.value = c
      // 空白随记直接进编辑态；已有内容先给预览
      editing.value = !c.trim()
      view.value = editing.value ? 'edit' : 'preview'
    } catch (e) {
      if (my === seq) ElMessage.error(e instanceof Error ? e.message : '随记读取失败')
    } finally {
      if (my === seq) loading.value = false
    }
  }

  function setView(v: 'edit' | 'preview') {
    view.value = v
  }

  function startEdit() {
    editing.value = true
    view.value = 'edit'
  }

  function cancelEdit() {
    content.value = savedContent.value
    if (!content.value.trim()) {
      editing.value = true
      view.value = 'edit'
    } else {
      editing.value = false
      view.value = 'preview'
    }
  }

  async function save() {
    if (saving.value) return
    const id = taskId()
    if (!id) return
    saving.value = true
    try {
      const c = (await saveQuickNote(id, content.value)) || ''
      content.value = c
      savedContent.value = c
      editing.value = false
      view.value = 'preview'
      ElMessage.success(c.trim() ? '随记已保存' : '随记已清空')
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : '随记保存失败')
    } finally {
      saving.value = false
    }
  }

  watch(taskId, () => void load(), { immediate: true })

  return {
    content,
    savedContent,
    loading,
    saving,
    editing,
    view,
    html,
    hasContent,
    setView,
    startEdit,
    cancelEdit,
    save,
  }
}

export type QuickNoteState = ReturnType<typeof useQuickNote>

/** 播放器 provide、QuickNotePane inject；inject 不到时组件自己建实例（字幕页独立使用） */
export const QUICK_NOTE_KEY: InjectionKey<QuickNoteState> = Symbol('quickNote')
