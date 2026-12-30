import { describe, expect, it } from 'vitest'
import {
  LEARN_LANG_OPTIONS,
  assignFirstLanguage,
  assignSecondLanguage,
  defaultSecondLanguage,
  normalizeLanguagePair,
} from '../learnLanguage'

describe('learnLanguage language pair helpers', () => {
  it('提供 中文/English/日本語/한국어 四个选项', () => {
    expect(LEARN_LANG_OPTIONS.map((o) => o.label)).toEqual(['中文', 'English', '日本語', '한국어'])
  })

  it('改第一语言撞第二语言自动互换', () => {
    const pair = { first: 'zh' as const, second: 'en' as const }
    expect(assignFirstLanguage(pair, 'en')).toEqual({ first: 'en', second: 'zh' })
    expect(assignFirstLanguage(pair, 'ja')).toEqual({ first: 'ja', second: 'en' })
  })

  it('改第二语言撞第一语言自动互换', () => {
    const pair = { first: 'zh' as const, second: 'en' as const }
    expect(assignSecondLanguage(pair, 'zh')).toEqual({ first: 'en', second: 'zh' })
    expect(assignSecondLanguage(pair, 'ko')).toEqual({ first: 'zh', second: 'ko' })
  })

  it('默认第二语言与第一语言不同', () => {
    expect(defaultSecondLanguage('zh')).toBe('en')
    expect(defaultSecondLanguage('en')).toBe('zh')
  })

  it('读取归一：默认 zh/en，非法值回退，相同值回退到不同默认', () => {
    expect(normalizeLanguagePair(null, null)).toEqual({ first: 'zh', second: 'en' })
    expect(normalizeLanguagePair('en', 'ja')).toEqual({ first: 'en', second: 'ja' })
    expect(normalizeLanguagePair('bogus', 'zh')).toEqual({ first: 'zh', second: 'en' })
    expect(normalizeLanguagePair('en', 'en')).toEqual({ first: 'en', second: 'zh' })
  })
})