import { computed, nextTick, reactive, type Ref } from 'vue'
import { ChatDotRound, Star, User } from '@element-plus/icons-vue'
import type { AiChatConfig } from '@/api/aiChat'
import { t as tr } from '@/i18n'

export interface AiTipsCtx {
  activeKey: Ref<string>
  chatCfg: Ref<AiChatConfig | null>
  input: Ref<string>
  inputEl: Ref<HTMLTextAreaElement | null>
  inputFocused: Ref<boolean>
  onInputResize: () => void
}

/** 空会话欢迎语与推荐问题（2026-12-25 从 AiAssistant 拆出） */
export function useAiTips(ctx: AiTipsCtx) {
  const { activeKey, chatCfg, input, inputEl, inputFocused, onInputResize } = ctx

  const DEFAULT_AI_NAME = 'Vino'
  const aiName = computed(() => (chatCfg.value?.aiName || '').trim() || DEFAULT_AI_NAME)
  const aiSuggestionList = computed(() =>
    Array.isArray(chatCfg.value?.aiSuggestions) ? chatCfg.value!.aiSuggestions : [tr('ai.f346b176')],
  )
  const aiTipsUsed = reactive<Record<string, number[]>>({})
  const activeTipsUsed = computed(() => aiTipsUsed[activeKey.value] || [])
  const visibleAiTips = computed(() =>
    aiSuggestionList.value
      .map((text, index) => ({ text, index }))
      .filter((t) => !!t.text && !activeTipsUsed.value.includes(t.index))
      .slice(0, 3),
  )
  function greetingOfDay(): string {
    const h = new Date().getHours()
    if (h < 5 || h >= 23) return tr('ai.73fdede2')
    if (h < 9) return tr('ai.87b478a2')
    if (h < 12) return tr('ai.64b19115')
    if (h < 14) return tr('ai.f01def49')
    if (h < 18) return tr('ai.b43642f8')
    return tr('ai.7116b961')
  }
  function aiTipIcon(index: number) {
    return [Star, User, ChatDotRound][index % 3]
  }
  function onAiTipClick(tip: { text: string; index: number }) {
    const key = activeKey.value
    const used = aiTipsUsed[key] ? [...aiTipsUsed[key]] : []
    if (!used.includes(tip.index)) used.push(tip.index)
    aiTipsUsed[key] = used
    input.value = tip.text
    void nextTick(() => {
      inputFocused.value = true
      const el = inputEl.value
      el?.focus({ preventScroll: true })
      try {
        el?.setSelectionRange(tip.text.length, tip.text.length)
      } catch {
        /* ignore */
      }
      onInputResize()
    })
  }
  /** 清空/新建会话后推荐问题重新从最前面展示 */
  function resetTips(key: string) {
    delete aiTipsUsed[key]
  }

  return {
    aiName,
    aiSuggestionList,
    aiTipsUsed,
    activeTipsUsed,
    visibleAiTips,
    greetingOfDay,
    aiTipIcon,
    onAiTipClick,
    resetTips,
  }
}
