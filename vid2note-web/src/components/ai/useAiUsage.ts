import { computed, ref, type ComputedRef, type Ref } from 'vue'
import { fetchAiChatUsage, type AiChatConfig, type AiChatUsageVO } from '@/api/aiChat'
import { listMemories } from '@/api/aiMemory'
import { getChatContext } from '@/composables/chatContext'
import type { ChatMsg } from './types'
import AiUsageSheet from './AiUsageSheet.vue'
import { USAGE_WINDOW_TOKENS, estTokens, fmtTok } from './usage'
import { t as tr } from '@/i18n'

export interface AiUsageCtx {
  activeKey: Ref<string>
  msgs: ComputedRef<ChatMsg[]>
  chatCfg: Ref<AiChatConfig | null>
  historyOpen: Ref<boolean>
  sheetKind: Ref<'usage' | 'plus' | 'model' | null>
  plusView: Ref<'main' | 'perm'>
}

/**
 * 对话用量与上下文弹层（2026-12-25 从 AiAssistant 拆出）：
 * 本地字符估算（上下文构成）+ 后端真实 usage（按当前 pageKey 累计）与记忆 token 估算。
 */
export function useAiUsage(ctx: AiUsageCtx) {
  const { activeKey, msgs, chatCfg, historyOpen, sheetKind, plusView } = ctx

  /* 2026-12-18：对话用量面板改为读取后端真实 usage（按当前 pageKey 累计；本地字符估算仅保留作上下文构成参考） */
  const usageReal = ref<AiChatUsageVO | null>(null)
  const usageRealLoading = ref(false)
  let usageRealSeq = 0
  async function loadUsageReal() {
    const key = activeKey.value
    const seq = ++usageRealSeq
    usageRealLoading.value = true
    try {
      const res = await fetchAiChatUsage(key)
      if (seq === usageRealSeq) usageReal.value = res
    } catch {
      if (seq === usageRealSeq) usageReal.value = null
    } finally {
      if (seq === usageRealSeq) usageRealLoading.value = false
    }
  }
  const usageSheetRef = ref<InstanceType<typeof AiUsageSheet> | null>(null)
  function resetUsageDrag() {
    usageSheetRef.value?.resetDrag()
  }
  const usageMemoriesTok = ref(0)
  const usage = computed(() => {
    let inputTok = 0
    let outputTok = 0
    let imageTok = 0
    for (const m of msgs.value) {
      if (m.role === 'user') inputTok += estTokens(m.content)
      else outputTok += estTokens(m.content) + estTokens(m.reasoning || '')
      if (m.images?.length) imageTok += m.images.length * 800
    }
    const ctxData = getChatContext()?.data
    const ctxTok = ctxData ? estTokens(JSON.stringify(ctxData)) : 0
    const sysTok = 420 + ctxTok
    const recent = msgs.value.slice(-10)
    const historyTok = recent.reduce((a, m) => a + estTokens(m.content) + estTokens(m.reasoning || ''), 0)
    const memoryTok = usageMemoriesTok.value
    const runtimeTok = 180
    const requestTotal = sysTok + historyTok + memoryTok + imageTok + runtimeTok
    const totalTok = inputTok + outputTok + imageTok
    return { inputTok, outputTok, imageTok, totalTok, sysTok, historyTok, memoryTok, runtimeTok, requestTotal }
  })
  const usageSegments = computed(() => {
    const u = usage.value
    return [
      { key: 'sys', label: tr('ai.11879054'), tok: u.sysTok, color: '#4c8df6' },
      { key: 'history', label: tr('ai.e0ee99b3'), tok: u.historyTok, color: '#e0742f' },
      { key: 'memory', label: tr('ai.a36690b8'), tok: u.memoryTok, color: '#3fa66a' },
      { key: 'tools', label: tr('ai.65ba4be0'), tok: u.imageTok, color: '#8a92a5' },
      { key: 'runtime', label: tr('ai.7b9e7039'), tok: u.runtimeTok, color: '#d5dae3' },
    ]
  })
  const usageSegTotal = computed(() => usageSegments.value.reduce((a, s) => a + s.tok, 0) || 1)
  function usagePct(tok: number): number {
    return Math.round((tok / usageSegTotal.value) * 100)
  }
  /** 「+」面板「本对话 → 上下文」：估算占用 / 上下文窗口（与对话用量弹层同一口径） */
  const ctxUsedPct = computed(() => {
    const pct = Math.round((usage.value.requestTotal / USAGE_WINDOW_TOKENS) * 100)
    return Math.max(0, Math.min(100, pct))
  })
  /* 真实用量展示（2026-12-18）：本对话汇总与最近一次主模型请求来自后端 ai_chat_usage（服务商返回的 usage） */
  const usageReported = computed(() => {
    const u = usageReal.value
    return !!u && u.summary.calls > u.summary.unreportedCalls
  })
  const usageTotalText = computed(() => {
    const u = usageReal.value
    if (!u) return usageRealLoading.value ? tr('ai.02d3abc2') : tr('ai.58751904')
    const s = u.summary
    if (s.calls > s.unreportedCalls) return tr('ai.d53d808a', [fmtTok(s.totalTokens)])
    if (s.calls > 0) return tr('ai.a07e8456')
    return tr('ai.58751904')
  })
  const usageTotalTitle = computed(() => {
    const u = usageReal.value
    return u && usageReported.value ? tr('ai.734ad960', [u.summary.totalTokens.toLocaleString()]) : ''
  })
  const usageInputText = computed(() => (usageReported.value && usageReal.value ? fmtTok(usageReal.value.summary.promptTokens) : '—'))
  const usageOutputText = computed(() => (usageReported.value && usageReal.value ? fmtTok(usageReal.value.summary.completionTokens) : '—'))
  const usageCacheRateText = computed(() => {
    const u = usageReal.value
    if (!usageReported.value || !u || u.summary.promptTokens <= 0) return '—'
    const pct = Math.max(0, Math.min(100, Math.round((u.summary.cacheHitTokens / u.summary.promptTokens) * 100)))
    return `${pct}%`
  })
  const usageCacheRateTitle = computed(() => {
    const u = usageReal.value
    return usageReported.value && u
      ? tr('ai.5ae2348a', [u.summary.cacheHitTokens.toLocaleString(), u.summary.promptTokens.toLocaleString()])
      : ''
  })
  const usageLast = computed(() => usageReal.value?.last ?? null)
  const usageModelLabel = computed(() => chatCfg.value?.model || usageLast.value?.model || tr('ai.9cb4dadd'))
  const usageProviderLabel = computed(() => chatCfg.value?.providerName || usageLast.value?.providerName || tr('ai.14fd2833'))
  function openUsage() {
    historyOpen.value = false
    resetUsageDrag()
    usageReal.value = null
    plusView.value = 'main'
    sheetKind.value = 'usage'
    void loadUsageReal()
    void listMemories()
      .then((list) => {
        const arr = Array.isArray(list) ? list : []
        usageMemoriesTok.value = arr.reduce((a, m) => a + estTokens(m.title) + estTokens(m.content), 0)
      })
      .catch(() => { /* 记忆估算失败按 0 显示 */ })
  }

  return {
    usageSheetRef,
    resetUsageDrag,
    openUsage,
    usageReal,
    usageRealLoading,
    usage,
    usageSegments,
    usagePct,
    ctxUsedPct,
    usageReported,
    usageTotalText,
    usageTotalTitle,
    usageInputText,
    usageOutputText,
    usageCacheRateText,
    usageCacheRateTitle,
    usageLast,
    usageModelLabel,
    usageProviderLabel,
  }
}
