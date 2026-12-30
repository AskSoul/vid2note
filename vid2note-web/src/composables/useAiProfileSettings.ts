import { inject, ref, type InjectionKey } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { clearMemories, deleteMemory, listMemories, updateMemory, type MemoryItem } from '@/api/aiMemory'
import { saveSettings } from '@/api/settings'
import { t as tr } from '@/i18n'

export interface LoadedAiProfile {
  aiPersona?: string | null
  aiName?: string
  aiSuggestions?: string[]
}

/** AI 助手名称 / 空会话推荐问题 / 人设 / 长期记忆（设置→供应商页签） */
export function useAiProfileSettings() {
  /* ---------- AI 助手人设草稿（#65 L3）：从账号设置载入，点保存写回；aiPersona 是已落库值 ---------- */
  const aiPersona = ref<string | null>(null)
  const personaDraft = ref('')
  const personaSaving = ref(false)
  const personaSavedHint = ref('')

  /* ---------- AI 助手名称与空会话推荐问题（2026-12-18 用户需求） ----------
   * 名称默认 Vino；推荐问题默认只有一条（GitHub star 寻址）；空会话最多展示前 3 条；
   * 左侧 ⠿ 指针拖拽排序（桌面 + 触屏），松手即保存顺序；添加/编辑/删除后点「保存推荐问题」。 */
  const AI_NAME_DEFAULT = 'Vino'
  const aiTipsDefault = () => [tr('settings.9dfae6ed')]
  const aiNameDraft = ref(AI_NAME_DEFAULT)
  const aiNameSaving = ref(false)
  const aiNameSavedHint = ref('')
  const aiSuggestionsDraft = ref<string[]>([...aiTipsDefault()])
  const aiSuggestionsSaving = ref(false)
  const aiSuggestionsSavedHint = ref('')
  const aiTipsDragIndex = ref<number | null>(null)
  const aiTipsListEl = ref<HTMLElement | null>(null)

  async function savePersona() {
    personaSaving.value = true
    try {
      await saveSettings({ aiPersona: personaDraft.value.trim() })
      aiPersona.value = personaDraft.value.trim() || null
      personaSavedHint.value = tr('settings.2a0ae125')
      setTimeout(() => (personaSavedHint.value = ''), 3000)
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.8fcfcdd3'))
    } finally {
      personaSaving.value = false
    }
  }

  async function resetPersona() {
    personaDraft.value = ''
    await savePersona()
  }

  async function saveAiName() {
    const name = aiNameDraft.value.trim() || AI_NAME_DEFAULT
    aiNameSaving.value = true
    try {
      await saveSettings({ aiName: name })
      aiNameDraft.value = name
      aiNameSavedHint.value = tr('settings.53f6bad5')
      setTimeout(() => (aiNameSavedHint.value = ''), 3000)
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.459dc7e1'))
    } finally {
      aiNameSaving.value = false
    }
  }
  async function resetAiName() {
    aiNameDraft.value = AI_NAME_DEFAULT
    await saveAiName()
  }
  async function saveAiSuggestions() {
    const list = aiSuggestionsDraft.value.map((s) => s.trim()).filter(Boolean).slice(0, 20)
    aiSuggestionsSaving.value = true
    try {
      await saveSettings({ aiSuggestions: list })
      aiSuggestionsDraft.value = [...list]
      aiSuggestionsSavedHint.value = tr('settings.53f6bad5')
      setTimeout(() => (aiSuggestionsSavedHint.value = ''), 3000)
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.8ad2794b'))
    } finally {
      aiSuggestionsSaving.value = false
    }
  }
  async function resetAiSuggestions() {
    aiSuggestionsDraft.value = [...aiTipsDefault()]
    await saveAiSuggestions()
  }
  function addAiSuggestion() {
    if (aiSuggestionsDraft.value.length >= 20) {
      ElMessage.warning(tr('settings.fe17430b'))
      return
    }
    aiSuggestionsDraft.value.push('')
  }
  function removeAiSuggestion(i: number) {
    aiSuggestionsDraft.value.splice(i, 1)
  }
  /** 指针事件拖拽排序（桌面 + 触屏）：按住 ⠿ 上下拖动实时重排草稿，松手保存顺序 */
  function onAiTipGrabDown(e: PointerEvent, index: number) {
    if (e.pointerType === 'mouse' && e.button !== 0) return
    e.preventDefault()
    const startY = e.clientY
    let dragIdx = index
    let moved = false
    aiTipsDragIndex.value = dragIdx
    const list = aiTipsListEl.value
    const rowEls = () => (list ? Array.from(list.querySelectorAll<HTMLElement>('.ai-tip-edit-row')) : [])
    const move = (ev: PointerEvent) => {
      ev.preventDefault()
      const rows = rowEls()
      if (rows.length < 2) return
      if (!moved && Math.abs(ev.clientY - startY) < 4) return
      moved = true
      let over = dragIdx
      for (let i = 0; i < rows.length; i++) {
        const r = rows[i].getBoundingClientRect()
        const mid = r.top + r.height / 2
        if (i < dragIdx && ev.clientY < mid) {
          over = i
          break
        }
        if (i > dragIdx && ev.clientY > mid) over = i
      }
      if (over !== dragIdx) {
        const arr = [...aiSuggestionsDraft.value]
        const [it] = arr.splice(dragIdx, 1)
        arr.splice(over, 0, it)
        aiSuggestionsDraft.value = arr
        dragIdx = over
        aiTipsDragIndex.value = over
      }
    }
    const finish = () => {
      window.removeEventListener('pointermove', move)
      window.removeEventListener('pointerup', finish)
      window.removeEventListener('pointercancel', finish)
      aiTipsDragIndex.value = null
      if (moved) void saveAiSuggestions()
    }
    window.addEventListener('pointermove', move)
    window.addEventListener('pointerup', finish)
    window.addEventListener('pointercancel', finish)
  }

  /* ---------- #65 长期记忆面板：L2 记忆条目列表与增删改 ---------- */
  const memories = ref<MemoryItem[]>([])
  const memLoading = ref(false)
  function memScopeLabel(scope: string) {
    if (scope === 'global') return tr('settings.d6a100da')
    if (scope.startsWith('task:')) return tr('settings.55e5c848') + scope.slice(5)
    if (scope.startsWith('page:')) return tr('settings.5984a623') + scope.slice(5)
    if (scope.startsWith('topic:')) return tr('settings.07dac31c') + scope.slice(6)
    return scope
  }
  async function loadMemories() {
    memLoading.value = true
    try {
      memories.value = await listMemories()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.31703fbb'))
    } finally {
      memLoading.value = false
    }
  }
  async function removeMemory(m: MemoryItem) {
    try {
      await deleteMemory(m.id)
      memories.value = memories.value.filter((x) => x.id !== m.id)
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('settings.8ca302bb'))
    }
  }
  async function clearAllMemories() {
    try {
      await ElMessageBox.confirm(tr('settings.b7528f75'), tr('settings.0f65eab9'), {
        confirmButtonText: tr('settings.ccc0e66e'), cancelButtonText: tr('settings.0764d69a'), type: 'warning',
      })
      await clearMemories()
      memories.value = []
      ElMessage.success(tr('settings.050f1f9c'))
    } catch { /* 取消 */ }
  }
  async function editMemory(m: MemoryItem) {
    try {
      const r = await ElMessageBox.prompt(tr('settings.11318a33'), tr('settings.dce2309c'), {
        inputValue: m.content, inputType: 'textarea',
        inputValidator: (v: string) => (v && v.trim() ? true : tr('settings.14abaaed')),
        confirmButtonText: tr('settings.26a6641a'), cancelButtonText: tr('settings.0764d69a'),
      })
      const updated = await updateMemory(m.id, { content: String(r.value).trim() })
      const i = memories.value.findIndex((x) => x.id === m.id)
      if (i >= 0) memories.value[i] = updated
    } catch { /* 取消 */ }
  }

  /** 把 getSettings 返回的 AI 资料写回草稿（load() 调用） */
  function applyLoadedProfile(s: LoadedAiProfile) {
    aiPersona.value = s.aiPersona ?? null
    personaDraft.value = s.aiPersona ?? ''
    aiNameDraft.value = s.aiName || AI_NAME_DEFAULT
    aiSuggestionsDraft.value = Array.isArray(s.aiSuggestions) ? [...s.aiSuggestions] : [...aiTipsDefault()]
  }

  return {
    aiPersona,
    personaDraft,
    personaSaving,
    personaSavedHint,
    aiNameDraft,
    aiNameSaving,
    aiNameSavedHint,
    aiSuggestionsDraft,
    aiSuggestionsSaving,
    aiSuggestionsSavedHint,
    aiTipsDragIndex,
    aiTipsListEl,
    savePersona,
    resetPersona,
    saveAiName,
    resetAiName,
    saveAiSuggestions,
    resetAiSuggestions,
    addAiSuggestion,
    removeAiSuggestion,
    onAiTipGrabDown,
    memories,
    memLoading,
    memScopeLabel,
    loadMemories,
    removeMemory,
    clearAllMemories,
    editMemory,
    applyLoadedProfile,
  }
}

export type AiProfileSettingsApi = ReturnType<typeof useAiProfileSettings>
export const AI_PROFILE_SETTINGS_KEY: InjectionKey<AiProfileSettingsApi> = Symbol('aiProfileSettings')

export function injectAiProfileSettings(): AiProfileSettingsApi {
  const api = inject(AI_PROFILE_SETTINGS_KEY)
  if (!api) throw new Error(tr('settings.07af6d4c'))
  return api
}
