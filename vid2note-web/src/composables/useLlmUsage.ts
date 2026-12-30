import { computed, inject, ref, type InjectionKey } from 'vue'
import { ElMessage } from 'element-plus'
import { getLlmUsage, type LlmUsageVO } from '@/api/llmUsage'
import { t as tr } from '@/i18n'

export type LlmUsageRange = '24h' | '7d' | '30d' | '90d' | 'custom'

/** Token 用量（2026-12-18）：设置→大模型板块，统计每次成功调用大模型服务商返回的 usage */
export function useLlmUsage() {
  const LLM_USAGE_RANGES: { key: LlmUsageRange; label: string }[] = [
    { key: '24h', label: tr('ui.55d56442') },
    { key: '7d', label: tr('ui.787fb982') },
    { key: '30d', label: tr('ui.48d2a286') },
    { key: '90d', label: tr('ui.c77309ab') },
    { key: 'custom', label: tr('ui.4310c13d') },
  ]
  const llmUsage = ref<LlmUsageVO | null>(null)
  const llmUsageLoading = ref(false)
  const llmUsageRange = ref<LlmUsageRange>('7d')
  const llmUsageFrom = ref('')
  const llmUsageTo = ref('')
  const llmUsageProvider = ref('all')

  function usageYmd(d: Date) {
    const p = (n: number) => String(n).padStart(2, '0')
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
  }

  async function loadLlmUsage() {
    const params = llmUsageRange.value === 'custom'
      ? { from: llmUsageFrom.value, to: llmUsageTo.value }
      : { range: llmUsageRange.value }
    if (llmUsageRange.value === 'custom' && (!params.from || !params.to)) return
    llmUsageLoading.value = true
    try {
      const res = await getLlmUsage(params)
      llmUsage.value = res
      if (llmUsageProvider.value !== 'all' && !res.providers.some((p) => p.provider === llmUsageProvider.value)) {
        llmUsageProvider.value = 'all'
      }
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.2092ed04'))
    } finally {
      llmUsageLoading.value = false
    }
  }

  function setLlmUsageRange(r: LlmUsageRange) {
    llmUsageRange.value = r
    if (r === 'custom') {
      if (!llmUsageFrom.value || !llmUsageTo.value) {
        const to = new Date()
        const from = new Date()
        from.setDate(from.getDate() - 6)
        llmUsageFrom.value = usageYmd(from)
        llmUsageTo.value = usageYmd(to)
      }
    }
    void loadLlmUsage()
  }

  function toggleLlmUsageProvider(p: string) {
    llmUsageProvider.value = llmUsageProvider.value === p ? 'all' : p
  }

  const llmUsageRangeLabel = computed(() => {
    const u = llmUsage.value
    if (!u) return ''
    const f = new Date(u.from.replace(' ', 'T'))
    const t = new Date(u.to.replace(' ', 'T'))
    if (Number.isNaN(f.getTime()) || Number.isNaN(t.getTime())) return ''
    const fl = tr('ui.de22131a', [f.getMonth() + 1, f.getDate()])
    const today = new Date()
    const isToday = t.getFullYear() === today.getFullYear() && t.getMonth() === today.getMonth() && t.getDate() === today.getDate()
    const tl = isToday ? tr('ui.7fd3ebe5') : tr('ui.de22131a', [t.getMonth() + 1, t.getDate()])
    return fl === tl ? fl : `${fl} - ${tl}`
  })

  function fmtUsageTokens(n: number | null | undefined): string {
    const v = Math.max(0, Number(n) || 0)
    if (v >= 1e8) return tr('ui.666b0b8e', [(v / 1e8).toFixed(2).replace(/\.?0+$/, '')])
    if (v >= 1e4) return tr('ui.8eb426ca', [(v / 1e4).toFixed(v >= 1e6 ? 0 : 1).replace(/\.0$/, '')])
    if (v >= 1e3) return `${(v / 1e3).toFixed(1).replace(/\.0$/, '')}K`
    return String(Math.round(v))
  }

  function usageShare(v: number, total: number): number {
    if (!total || total <= 0 || !v || v <= 0) return 0
    return Math.max(0, Math.min(100, Math.round((v / total) * 100)))
  }

  const llmUsageMax = computed(() => {
    const bs = llmUsage.value?.buckets || []
    let m = 1
    for (const b of bs) m = Math.max(m, b.totalTokens || 0)
    return m
  })

  function usageBarPct(v: number): number {
    if (!v || v <= 0) return 0
    return Math.max(4, Math.round((v / llmUsageMax.value) * 100))
  }

  function usageBucketLabel(i: number): string {
    const u = llmUsage.value
    if (!u || !u.buckets[i]) return ''
    const n = u.buckets.length
    const mid = Math.floor((n - 1) / 2)
    if (i !== 0 && i !== mid && i !== n - 1) return ''
    const b = u.buckets[i]
    if (i === n - 1 && u.granularity === 'day' && b.key === usageYmd(new Date())) return tr('ui.7fd3ebe5')
    return b.label
  }

  const llmUsageModels = computed(() => {
    const u = llmUsage.value
    if (!u) return []
    const p = llmUsageProvider.value
    return p === 'all' ? u.models : u.models.filter((m) => m.provider === p)
  })

  return {
    LLM_USAGE_RANGES,
    llmUsage,
    llmUsageLoading,
    llmUsageRange,
    llmUsageFrom,
    llmUsageTo,
    llmUsageProvider,
    loadLlmUsage,
    setLlmUsageRange,
    toggleLlmUsageProvider,
    llmUsageRangeLabel,
    fmtUsageTokens,
    usageShare,
    llmUsageMax,
    usageBarPct,
    usageBucketLabel,
    llmUsageModels,
  }
}

export type LlmUsageApi = ReturnType<typeof useLlmUsage>
export const LLM_USAGE_KEY: InjectionKey<LlmUsageApi> = Symbol('llmUsage')

export function injectLlmUsage(): LlmUsageApi {
  const api = inject(LLM_USAGE_KEY)
  if (!api) throw new Error(tr('ui.87e0540d'))
  return api
}
