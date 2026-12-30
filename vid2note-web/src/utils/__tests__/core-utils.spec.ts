import { describe, expect, it, vi, afterEach } from 'vitest'
import { parseResetAtLocal } from '../modelHealth'
import { stripOptionalHeadingMarkers } from '../markdown'
import { stripTsTokens } from '../timestamp'

describe('parseResetAtLocal', () => {
  afterEach(() => vi.useRealTimers())
  it('parses reset time and rolls to next year when already passed', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-12-25T00:00:00Z'))
    const future = parseResetAtLocal('reset at 12-26 08:00:00 UTC')
    expect(future).toBe(Date.UTC(2026, 11, 26, 8, 0, 0))
    const passed = parseResetAtLocal('reset at 01-02 03:04:05 UTC')
    expect(passed).toBe(Date.UTC(2027, 0, 2, 3, 4, 5))
    expect(parseResetAtLocal('no reset info')).toBeUndefined()
  })
})

describe('stripOptionalHeadingMarkers', () => {
  it('removes optional markers at heading tail only', () => {
    expect(stripOptionalHeadingMarkers('## 内容总结（可选）')).toBe('## 内容总结')
    expect(stripOptionalHeadingMarkers('## 内容总结(可选)')).toBe('## 内容总结')
    expect(stripOptionalHeadingMarkers('## 核心要点')).toBe('## 核心要点')
    expect(stripOptionalHeadingMarkers('正文中提到（可选）不处理')).toBe('正文中提到（可选）不处理')
  })
})

describe('stripTsTokens', () => {
  it('strips timestamp tokens and protects code fences / markdown links', () => {
    expect(stripTsTokens('看这里【1:23】和[2:05](https://x.test)')).toBe('看这里和[2:05](https://x.test)')
    expect(stripTsTokens('```\n【1:23】\n```')).toBe('```\n【1:23】\n```')
    expect(stripTsTokens('没有时间戳 1:23')).toBe('没有时间戳 1:23')
  })
})
