import { t as tr, trMap } from '@/i18n'
/** 历史版本译文快照类型（#105）：summary_trans_<lang> / map_trans_<lang>，带语言标签、只读 */
export interface TranslationHistoryMeta {
  label: string
  cls: string
}

const SUMMARY_TRANS_PREFIX = 'summary_trans_'
const MAP_TRANS_PREFIX = 'map_trans_'
const LANG_LABELS: Record<string, string> = trMap({ zh: 'ui.4825102b', en: 'English', ja: 'ui.37caf5c9', ko: '한국어' })

export const isSummaryTransType = (t: string): boolean => t.startsWith(SUMMARY_TRANS_PREFIX)
export const isMapTransType = (t: string): boolean => t.startsWith(MAP_TRANS_PREFIX)
export const isTranslationHistoryType = (t: string): boolean => isSummaryTransType(t) || isMapTransType(t)

function langLabel(code: string): string {
  return LANG_LABELS[code] ?? code
}

/** 译文快照类型标签/样式；非译文类型返回 null 由调用方回落基础 TYPE_META */
export function translationHistoryMeta(type: string): TranslationHistoryMeta | null {
  if (isSummaryTransType(type)) {
    return { label: tr('ui.8ab70ba4', [langLabel(type.slice(SUMMARY_TRANS_PREFIX.length))]), cls: 't-summary-trans' }
  }
  if (isMapTransType(type)) {
    return { label: tr('ui.e6ec27ab', [langLabel(type.slice(MAP_TRANS_PREFIX.length))]), cls: 't-map-trans' }
  }
  return null
}