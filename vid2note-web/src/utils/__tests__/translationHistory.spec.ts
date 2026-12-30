import { describe, expect, it } from 'vitest'
import {
  isMapTransType,
  isSummaryTransType,
  isTranslationHistoryType,
  translationHistoryMeta,
} from '../translationHistory'

describe('translationHistory', () => {
  it('总结/导图译文历史类型带语言标签与样式类', () => {
    expect(translationHistoryMeta('summary_trans_en')).toEqual({ label: '总结译文（English）', cls: 't-summary-trans' })
    expect(translationHistoryMeta('summary_trans_ja')).toEqual({ label: '总结译文（日本語）', cls: 't-summary-trans' })
    expect(translationHistoryMeta('map_trans_ko')).toEqual({ label: '导图译文（한국어）', cls: 't-map-trans' })
    expect(translationHistoryMeta('map_trans_zh')).toEqual({ label: '导图译文（中文）', cls: 't-map-trans' })
    // 未知语言码保留原码，不丢信息
    expect(translationHistoryMeta('summary_trans_fr')?.label).toBe('总结译文（fr）')
  })

  it('非译文类型返回 null，基础类型判断互斥', () => {
    expect(translationHistoryMeta('summary')).toBeNull()
    expect(translationHistoryMeta('map')).toBeNull()
    expect(translationHistoryMeta('cues')).toBeNull()
    expect(translationHistoryMeta('vocab')).toBeNull()
    expect(isSummaryTransType('summary_trans_en')).toBe(true)
    expect(isSummaryTransType('summary')).toBe(false)
    expect(isMapTransType('map_trans_en')).toBe(true)
    expect(isMapTransType('map')).toBe(false)
    expect(isTranslationHistoryType('summary_trans_en')).toBe(true)
    expect(isTranslationHistoryType('map_trans_en')).toBe(true)
    expect(isTranslationHistoryType('summary')).toBe(false)
  })
})