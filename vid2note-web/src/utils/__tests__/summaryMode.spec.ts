import { describe, expect, it } from 'vitest'
import { normalizeSummaryMode, summaryFallbackNote, summaryModeOptions } from '@/utils/summaryMode'

describe('summaryMode', () => {
  it('options: 全文单次 default first, then 分段摘要', () => {
    expect(summaryModeOptions.map((o) => o.value)).toEqual(['full', 'chunked'])
    expect(summaryModeOptions.map((o) => o.label)).toEqual(['全文单次', '分段摘要'])
  })

  it('normalizeSummaryMode falls back to full for null/unknown', () => {
    expect(normalizeSummaryMode('chunked')).toBe('chunked')
    expect(normalizeSummaryMode('full')).toBe('full')
    expect(normalizeSummaryMode(undefined)).toBe('full')
    expect(normalizeSummaryMode('auto')).toBe('full')
  })

  it('summaryFallbackNote maps known reasons and generic fallback', () => {
    expect(summaryFallbackNote(null)).toBe('')
    expect(summaryFallbackNote(undefined)).toBe('')
    expect(summaryFallbackNote('context_length')).toContain('当前模型上下文不足')
    expect(summaryFallbackNote('context_length')).toContain('自动改用分段摘要')
    expect(summaryFallbackNote('context_length')).toContain('可换长上下文模型后重新生成')
    expect(summaryFallbackNote('truncated')).toContain('全文单次总结输出达到长度上限')
    expect(summaryFallbackNote('truncated')).toContain('自动改用分段摘要')
    expect(summaryFallbackNote('other')).toBe('本次总结已自动降级为分段摘要')
  })
})
