import { t as tr } from '@/i18n'
/** 总结方式（2026-12-28）：full=全文单次（默认），chunked=分段摘要 */
export type SummaryMode = 'full' | 'chunked'

export interface SummaryModeOption {
  value: SummaryMode
  label: string
}

export const summaryModeOptions: SummaryModeOption[] = [
  { value: 'full', get label() { return tr('ui.60cc4892') } },
  { value: 'chunked', get label() { return tr('ui.cdd852f9') } },
]

/** 归一总结方式：只认 chunked，其余（含空/非法）按默认 full */
export function normalizeSummaryMode(v: unknown): SummaryMode {
  return v === 'chunked' ? 'chunked' : 'full'
}

/** 总结页签降级提示文案：全文单次自动降级到分段摘要时展示 */
export function summaryFallbackNote(reason?: string | null): string {
  if (!reason) return ''
  if (reason === 'context_length') {
    return tr('ui.5c2cbc4e')
  }
  if (reason === 'truncated') {
    return tr('ui.fa4b1f3e')
  }
  return tr('ui.47567e27')
}
