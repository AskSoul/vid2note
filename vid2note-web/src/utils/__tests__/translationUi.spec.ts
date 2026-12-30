import { describe, expect, it } from 'vitest'
import type { TranslationState } from '@/api/types'
import {
  activeToggleSide,
  effectiveSecondLang,
  langBadgeOf,
  langFullName,
  nextToggleLang,
  pickMapTranslation,
  pickSummaryTranslation,
  pickTranslationLang,
  resolveDisplayLang,
  resolveLangToggleClick,
  toggleShownLangCode,
  type LangToggleState,
} from '../translationUi'

function stateWith(over: Partial<TranslationState> = {}): TranslationState {
  return {
    lang: 'en',
    langLabel: 'English',
    summarySourceLang: 'zh',
    mapSourceLang: 'zh',
    summaryVersions: {},
    mapVersions: {},
    summaryTrans: null,
    summaryTransRevision: null,
    summaryOutOfSync: false,
    summarySourceChanged: false,
    summaryTransChanged: false,
    summaryBothChanged: false,
    summarySourceUpdatedAt: null,
    summaryTransUpdatedAt: null,
    mapTransTree: null,
    mapTransRevision: null,
    ...over,
  }
}

function toggleState(over: Partial<LangToggleState> = {}): LangToggleState {
  return {
    displayLang: 'source',
    sourceLang: 'zh',
    versions: {},
    first: 'zh',
    second: 'en',
    ...over,
  }
}

describe('translationUi 显示语言与语言对解析', () => {
  it('显示语言：请求的译文版本存在则显示该语言，缺失/失效回退原文', () => {
    expect(resolveDisplayLang('source', { en: {} })).toBe('source')
    expect(resolveDisplayLang('en', { en: {} })).toBe('en')
    expect(resolveDisplayLang('zh', { en: {} })).toBe('source')
    expect(resolveDisplayLang('en', {})).toBe('source')
    expect(resolveDisplayLang('en', undefined)).toBe('source')
  })

  it('实际第二语言：视频语言在第一/第二内或无法识别用配置第二语言；两者之外用视频语言替代', () => {
    expect(effectiveSecondLang('zh', 'en', 'zh')).toBe('en')
    expect(effectiveSecondLang('zh', 'en', 'en')).toBe('en')
    expect(effectiveSecondLang('zh', 'en', null)).toBe('en')
    expect(effectiveSecondLang('zh', 'en', undefined)).toBe('en')
    expect(effectiveSecondLang('zh', 'en', 'ja')).toBe('ja')
    expect(effectiveSecondLang('zh', 'en', 'ko')).toBe('ko')
    expect(effectiveSecondLang('zh', 'ja', 'en')).toBe('en')
    expect(effectiveSecondLang('zh', 'ja', 'ko')).toBe('ko')
    // 非法值/等于第一语言 → 回退配置第二语言
    expect(effectiveSecondLang('zh', 'en', 'fr')).toBe('en')
    expect(effectiveSecondLang('zh', 'en', 'zh')).toBe('en')
  })

  it('单按钮状态：徽标取当前显示语言；点击总切另一端（视频语言替代时在 first/videoLang 间切换）', () => {
    // 原文中文（第一语言）
    const zhSource = toggleState()
    expect(toggleShownLangCode(zhSource)).toBe('zh')
    expect(activeToggleSide(zhSource)).toBe('first')
    expect(nextToggleLang(zhSource)).toBe('en')
    expect(resolveLangToggleClick(zhSource)).toEqual({ kind: 'translate', lang: 'en' })

    // 原文英文（第二语言）
    const enSource = toggleState({ sourceLang: 'en' })
    expect(toggleShownLangCode(enSource)).toBe('en')
    expect(activeToggleSide(enSource)).toBe('second')
    expect(nextToggleLang(enSource)).toBe('zh')
    expect(resolveLangToggleClick(enSource)).toEqual({ kind: 'translate', lang: 'zh' })

    // 显示英文译文时点击 → 第一语言是源语言 → 直接回原文
    expect(activeToggleSide(toggleState({ displayLang: 'en', versions: { en: {} } }))).toBe('second')
    expect(resolveLangToggleClick(toggleState({ displayLang: 'en', versions: { en: {} } })))
      .toEqual({ kind: 'show', lang: 'source' })

    // 原文日语（视频语言替代配置第二语言 en → 实际第二 ja）：日→中，再点回原文
    const jaVideo = toggleState({ sourceLang: 'ja', second: 'ja' })
    expect(toggleShownLangCode(jaVideo)).toBe('ja')
    expect(activeToggleSide(jaVideo)).toBe('second')
    expect(nextToggleLang(jaVideo)).toBe('zh')
    expect(resolveLangToggleClick(jaVideo)).toEqual({ kind: 'translate', lang: 'zh' })
    const jaVideoZh = toggleState({ sourceLang: 'ja', second: 'ja', displayLang: 'zh', versions: { zh: {} } })
    expect(activeToggleSide(jaVideoZh)).toBe('first')
    expect(resolveLangToggleClick(jaVideoZh)).toEqual({ kind: 'show', lang: 'source' })

    // 总结原文中文（第一语言）但视频语言是 ja：中 → 日翻译；已有 ja 缓存直接切
    const zhWithJaVideo = toggleState({ sourceLang: 'zh', second: 'ja' })
    expect(toggleShownLangCode(zhWithJaVideo)).toBe('zh')
    expect(resolveLangToggleClick(zhWithJaVideo)).toEqual({ kind: 'translate', lang: 'ja' })
    expect(resolveLangToggleClick({ ...zhWithJaVideo, versions: { ja: {} } })).toEqual({ kind: 'show', lang: 'ja' })

    // 原文语言未知：按钮显示原文徽标（null），点击先翻第一语言
    const unknown = toggleState({ sourceLang: null })
    expect(toggleShownLangCode(unknown)).toBeNull()
    expect(activeToggleSide(unknown)).toBe('second')
    expect(resolveLangToggleClick(unknown)).toEqual({ kind: 'translate', lang: 'zh' })
  })

  it('语言简称徽标与全名', () => {
    expect(langBadgeOf('zh')).toBe('中')
    expect(langBadgeOf('en')).toBe('EN')
    expect(langBadgeOf('ja')).toBe('日')
    expect(langBadgeOf('ko')).toBe('한')
    expect(langFullName('zh')).toBe('中文')
    expect(langFullName('en')).toBe('English')
    expect(langFullName('ja')).toBe('日本語')
    expect(langFullName('ko')).toBe('한국어')
    expect(langBadgeOf(null)).toBe('')
  })
})

describe('translationUi 下载译文语言选择', () => {
  it('优先当前查看的译文语言，其次第一语言 > 实际第二语言，无译文返回 null', () => {
    const versions = { zh: {}, en: {} }
    expect(pickTranslationLang(versions, 'en', 'zh', 'en')).toBe('en')
    expect(pickTranslationLang(versions, 'source', 'zh', 'en')).toBe('zh')
    expect(pickTranslationLang(versions, null, 'zh', 'en')).toBe('zh')
    expect(pickTranslationLang(versions, 'en', 'ja', 'en')).toBe('en')
    expect(pickTranslationLang({ en: {} }, 'source', 'zh', 'en')).toBe('en')
    // 视频语言替代第二语言（ja）：按第一 > ja 选择，不再看配置 en
    expect(pickTranslationLang({ ja: {} }, 'source', 'zh', 'ja')).toBe('ja')
    expect(pickTranslationLang({ ja: {} }, 'source', 'zh', 'en')).toBeNull()
    expect(pickTranslationLang({}, 'source', 'zh', 'en')).toBeNull()
    expect(pickTranslationLang(undefined, 'en', 'zh', 'en')).toBeNull()
  })

  it('总结/导图译文选择返回文本与树并按实际语言标签展示', () => {
    const tr = stateWith({
      summaryVersions: {
        zh: {
          lang: 'zh', langLabel: '中文', text: '# 中文', revision: 'z1',
          outOfSync: false, sourceChanged: false, transChanged: false, bothChanged: false,
          sourceUpdatedAt: null, transUpdatedAt: null,
        },
        en: {
          lang: 'en', langLabel: 'English', text: '# EN', revision: 'e1',
          outOfSync: false, sourceChanged: false, transChanged: false, bothChanged: false,
          sourceUpdatedAt: null, transUpdatedAt: null,
        },
      },
      mapVersions: {
        zh: { lang: 'zh', langLabel: '中文', tree: { content: '中文根' }, revision: 'mz', updatedAt: null },
        en: { lang: 'en', langLabel: 'English', tree: { content: 'EN root' }, revision: 'me', updatedAt: null },
      },
    })
    expect(pickSummaryTranslation(tr, 'en', 'zh', 'en')).toEqual({ lang: 'en', langLabel: 'English', text: '# EN' })
    expect(pickSummaryTranslation(tr, 'source', 'en', 'ja')).toEqual({ lang: 'en', langLabel: 'English', text: '# EN' })
    expect(pickSummaryTranslation(tr, 'source', 'ja', 'ko')).toBeNull()
    expect(pickMapTranslation(tr, 'en', 'zh', 'en')).toEqual({ lang: 'en', langLabel: 'English', tree: { content: 'EN root' } })
    expect(pickMapTranslation(stateWith(), 'source', 'zh', 'en')).toBeNull()
  })
})
