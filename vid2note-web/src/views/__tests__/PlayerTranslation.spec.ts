import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'
import type {
  MapTranslationVersion,
  NoteVO,
  SummarySyncResult,
  SummaryTranslationVersion,
  TranslationState,
} from '@/api/types'
import type { PlayerCtx } from '@/components/player/PlayerTypes'

const taskApi = vi.hoisted(() => ({
  translateTaskSummary: vi.fn(),
  translateTaskMap: vi.fn(),
  syncTaskSummaryTranslation: vi.fn(),
}))
vi.mock('@/api/tasks', () => taskApi)

const settingsApi = vi.hoisted(() => ({ saveSettings: vi.fn() }))
vi.mock('@/api/settings', () => settingsApi)

const learnPrefsMock = vi.hoisted(() => ({
  nativeLang: 'zh',
  secondLang: 'en',
  translationAutoSync: false,
}))
const applyLearnPrefsMock = vi.hoisted(() =>
  vi.fn((p: { translationAutoSync?: boolean }) => {
    if (p.translationAutoSync !== undefined) learnPrefsMock.translationAutoSync = p.translationAutoSync
  }),
)
vi.mock('@/stores/learnPrefs', () => ({ learnPrefs: learnPrefsMock, applyLearnPrefs: applyLearnPrefsMock }))

const msg = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: msg }))

import { initTranslation } from '@/views/PlayerTranslation'

function sumVer(over: Partial<SummaryTranslationVersion> = {}): SummaryTranslationVersion {
  return {
    lang: 'en',
    langLabel: 'English',
    text: '# EN',
    revision: 'tr1',
    outOfSync: false,
    sourceChanged: false,
    transChanged: false,
    bothChanged: false,
    sourceUpdatedAt: '2026-12-29T10:00:00',
    transUpdatedAt: '2026-12-29T10:00:00',
    ...over,
  }
}

function mapVer(over: Partial<MapTranslationVersion> = {}): MapTranslationVersion {
  return {
    lang: 'en',
    langLabel: 'English',
    tree: { content: 'EN 根', children: [] },
    revision: 'mr1',
    updatedAt: '2026-12-29T10:00:00',
    ...over,
  }
}

function trans(over: Partial<TranslationState> = {}): TranslationState {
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

function makeCtx(over: Partial<NoteVO> = {}) {
  const note = ref({
    taskId: 7,
    summaryMd: '# 原文',
    mapTree: { content: '原文根', children: [] },
    translation: trans(),
    ...over,
  } as unknown as NoteVO)
  const ctx = { note, taskId: 7 } as unknown as PlayerCtx
  initTranslation(ctx)
  return { ctx, note }
}

beforeEach(() => {
  vi.clearAllMocks()
  learnPrefsMock.nativeLang = 'zh'
  learnPrefsMock.secondLang = 'en'
  learnPrefsMock.translationAutoSync = false
})

describe('PlayerTranslation 单按钮语言切换', () => {
  it('原文中文（第一语言）：单按钮显示中；点击翻译成 English（loading 防连点）；再点回原文；再点命中缓存', async () => {
    const { ctx, note } = makeCtx()
    expect(ctx.effectiveSecondLang.value).toBe('en')
    expect(ctx.sumToggleBadge.value).toBe('中')
    expect(ctx.sumToggleTip.value).toContain('当前：中文')
    expect(ctx.sumToggleTip.value).toContain('English')

    let resolve!: (v: TranslationState) => void
    taskApi.translateTaskSummary.mockReturnValueOnce(new Promise((r) => (resolve = r)))
    const p = ctx.onSummaryLangClick()
    expect(taskApi.translateTaskSummary).toHaveBeenCalledWith(7, 'en')
    expect(ctx.sumTranslating.value).toBe(true)
    expect(ctx.sumToggleTip.value).toContain('正在翻译为English')
    await ctx.onSummaryLangClick()
    expect(taskApi.translateTaskSummary).toHaveBeenCalledTimes(1)
    resolve(trans({ summaryVersions: { en: sumVer() } }))
    await p
    expect(ctx.sumTranslating.value).toBe(false)
    expect(ctx.sumDisplayLang.value).toBe('en')
    expect(ctx.sumToggleBadge.value).toBe('EN')
    expect(ctx.sumDisplayMd.value).toBe('# EN')
    expect(msg.success).toHaveBeenCalledWith('已翻译为English')

    await ctx.onSummaryLangClick()
    expect(ctx.sumDisplayLang.value).toBe('source')
    expect(ctx.sumDisplayMd.value).toBe('# 原文')
    expect(ctx.sumToggleBadge.value).toBe('中')
    await ctx.onSummaryLangClick()
    expect(ctx.sumDisplayLang.value).toBe('en')
    await ctx.onSummaryLangClick()
    expect(ctx.sumDisplayLang.value).toBe('source')
    expect(taskApi.translateTaskSummary).toHaveBeenCalledTimes(1)
    expect(note.value.translation?.summaryVersions?.en?.text).toBe('# EN')
  })

  it('原文英文（第二语言）：单按钮显示 EN；点击翻译成中文（lang=zh）；再点回原文不请求', async () => {
    const { ctx } = makeCtx({
      summaryMd: '# EN source',
      translation: trans({ summarySourceLang: 'en' }),
    })
    expect(ctx.effectiveSecondLang.value).toBe('en')
    expect(ctx.sumToggleBadge.value).toBe('EN')
    expect(ctx.sumToggleTip.value).toContain('中文')
    taskApi.translateTaskSummary.mockResolvedValueOnce(
      trans({ summarySourceLang: 'en', summaryVersions: { zh: sumVer({ lang: 'zh', langLabel: '中文', text: '# 中文' }) } }),
    )
    await ctx.onSummaryLangClick()
    expect(taskApi.translateTaskSummary).toHaveBeenCalledWith(7, 'zh')
    expect(ctx.sumDisplayLang.value).toBe('zh')
    expect(ctx.sumToggleBadge.value).toBe('中')
    expect(ctx.sumDisplayMd.value).toBe('# 中文')
    expect(msg.success).toHaveBeenCalledWith('已翻译为中文')
    await ctx.onSummaryLangClick()
    expect(ctx.sumDisplayLang.value).toBe('source')
    expect(ctx.sumDisplayMd.value).toBe('# EN source')
    expect(ctx.sumToggleBadge.value).toBe('EN')
    expect(taskApi.translateTaskSummary).toHaveBeenCalledTimes(1)
  })

})

describe('PlayerTranslation 视频语言替代第二语言', () => {
  it('视频语言既非第一也非第二（日语替代第二语言 en）：原文日语时点击翻成中文，不再请求英文', async () => {
    const { ctx } = makeCtx({
      summaryMd: '# 日本語原文',
      translation: trans({ lang: 'ja', langLabel: '日本語', summarySourceLang: 'ja' }),
    })
    expect(ctx.effectiveSecondLang.value).toBe('ja')
    expect(ctx.sumToggleBadge.value).toBe('日')
    taskApi.translateTaskSummary.mockResolvedValueOnce(
      trans({
        lang: 'ja', langLabel: '日本語', summarySourceLang: 'ja',
        summaryVersions: { zh: sumVer({ lang: 'zh', langLabel: '中文', text: '# 中文' }) },
      }),
    )
    await ctx.onSummaryLangClick()
    expect(taskApi.translateTaskSummary).toHaveBeenCalledWith(7, 'zh')
    expect(ctx.sumDisplayLang.value).toBe('zh')
    expect(ctx.sumToggleBadge.value).toBe('中')
    expect(ctx.sumDisplayMd.value).toBe('# 中文')
    await ctx.onSummaryLangClick()
    expect(ctx.sumDisplayLang.value).toBe('source')
    expect(ctx.sumToggleBadge.value).toBe('日')
    expect(ctx.sumDisplayMd.value).toBe('# 日本語原文')
    await ctx.onSummaryLangClick()
    expect(ctx.sumDisplayLang.value).toBe('zh')
    expect(taskApi.translateTaskSummary).toHaveBeenCalledTimes(1)
    expect(taskApi.translateTaskSummary.mock.calls.every((c) => c[1] !== 'en')).toBe(true)
  })

  it('视频语言为日语但总结原文是中文（第一语言）：点击翻译成日语（lang=ja），再点回中文原文', async () => {
    const { ctx } = makeCtx({
      summaryMd: '# 中文原文',
      translation: trans({ lang: 'ja', langLabel: '日本語', summarySourceLang: 'zh' }),
    })
    expect(ctx.effectiveSecondLang.value).toBe('ja')
    expect(ctx.sumToggleBadge.value).toBe('中')
    taskApi.translateTaskSummary.mockResolvedValueOnce(
      trans({
        lang: 'ja', langLabel: '日本語', summarySourceLang: 'zh',
        summaryVersions: { ja: sumVer({ lang: 'ja', langLabel: '日本語', text: '## 概要\n\n日本語訳' }) },
      }),
    )
    await ctx.onSummaryLangClick()
    expect(taskApi.translateTaskSummary).toHaveBeenCalledWith(7, 'ja')
    expect(ctx.sumDisplayLang.value).toBe('ja')
    expect(ctx.sumToggleBadge.value).toBe('日')
    expect(ctx.sumDisplayMd.value).toContain('日本語訳')
    await ctx.onSummaryLangClick()
    expect(ctx.sumDisplayLang.value).toBe('source')
    expect(ctx.sumDisplayMd.value).toBe('# 中文原文')
    expect(ctx.sumToggleBadge.value).toBe('中')
    expect(taskApi.translateTaskSummary).toHaveBeenCalledTimes(1)
  })

  it('翻译失败提示错误、保持当前显示并复位 loading；版本失效时自动回落原文', async () => {
    const { ctx, note } = makeCtx()
    taskApi.translateTaskSummary.mockRejectedValueOnce(new Error('缺少内容总结，无法翻译'))
    await ctx.onSummaryLangClick()
    expect(msg.error).toHaveBeenCalledWith('缺少内容总结，无法翻译')
    expect(ctx.sumTranslating.value).toBe(false)
    expect(ctx.sumTranslatingLang.value).toBeNull()
    expect(ctx.sumDisplayLang.value).toBe('source')
    expect(ctx.sumDisplayMd.value).toBe('# 原文')
    expect(ctx.sumToggleBadge.value).toBe('中')

    note.value.translation = trans({ summaryVersions: { en: sumVer() } })
    ctx.sumDisplayLang.value = 'en'
    expect(ctx.sumDisplayMd.value).toBe('# EN')
    expect(ctx.sumToggleBadge.value).toBe('EN')
    note.value.translation = trans({ summaryVersions: {} })
    expect(ctx.sumDisplayLang.value).toBe('en')
    expect(ctx.sumShownLang.value).toBe('source')
    expect(ctx.sumDisplayMd.value).toBe('# 原文')
    expect(ctx.sumToggleBadge.value).toBe('中')
  })
})

describe('PlayerTranslation 导图单按钮切换', () => {
  it('导图共享同一语言对：视频语言日语时在中文与日语间切换，请求带 lang 且切树不重复请求', async () => {
    const { ctx } = makeCtx({
      mapTree: { content: '日本語根', children: [] },
      translation: trans({ lang: 'ja', langLabel: '日本語', mapSourceLang: 'ja' }),
    })
    expect(ctx.effectiveSecondLang.value).toBe('ja')
    expect(ctx.mapToggleBadge.value).toBe('日')
    taskApi.translateTaskMap.mockResolvedValueOnce(
      trans({
        lang: 'ja', langLabel: '日本語', mapSourceLang: 'ja',
        mapVersions: { zh: mapVer({ lang: 'zh', langLabel: '中文', tree: { content: '中文根', children: [] } }) },
      }),
    )
    await ctx.onMapLangClick()
    expect(taskApi.translateTaskMap).toHaveBeenCalledWith(7, 'zh')
    expect(ctx.mapDisplayTree.value?.content).toBe('中文根')
    expect(ctx.mapToggleBadge.value).toBe('中')
    await ctx.onMapLangClick()
    expect(ctx.mapDisplayTree.value?.content).toBe('日本語根')
    expect(ctx.mapToggleBadge.value).toBe('日')
    await ctx.onMapLangClick()
    expect(ctx.mapDisplayTree.value?.content).toBe('中文根')
    expect(taskApi.translateTaskMap).toHaveBeenCalledTimes(1)
  })

  it('导图源中文（第一语言）：点击翻译成实际第二语言 English 并切树', async () => {
    const { ctx } = makeCtx()
    expect(ctx.mapToggleBadge.value).toBe('中')
    taskApi.translateTaskMap.mockResolvedValueOnce(
      trans({
        mapSourceLang: 'zh',
        mapVersions: { en: mapVer({ tree: { content: 'Translated root', children: [] } }) },
      }),
    )
    await ctx.onMapLangClick()
    expect(taskApi.translateTaskMap).toHaveBeenCalledWith(7, 'en')
    expect(ctx.mapDisplayTree.value?.content).toBe('Translated root')
    expect(ctx.mapToggleBadge.value).toBe('EN')
    await ctx.onMapLangClick()
    expect(ctx.mapDisplayTree.value?.content).toBe('原文根')
    expect(ctx.mapToggleBadge.value).toBe('中')
  })
})

describe('PlayerTranslation 按语言同步与冲突', () => {
  it('当前显示译文 outOfSync 时显示同步图标；同步请求带当前语言 lang，成功更新状态并按语言 toast', async () => {
    const outSync = trans({
      summaryVersions: { en: sumVer({ outOfSync: true, sourceChanged: true }) },
    })
    const { ctx, note } = makeCtx({ translation: outSync })
    ctx.sumDisplayLang.value = 'en'
    expect(ctx.sumSyncVisible.value).toBe(true)
    const next = trans({ summaryVersions: { en: sumVer({ text: '# EN 同步' }) } })
    let resolve!: (v: SummarySyncResult) => void
    taskApi.syncTaskSummaryTranslation.mockReturnValueOnce(new Promise((r) => (resolve = r)))
    const p = ctx.syncSummaryTranslate()
    expect(ctx.sumSyncBusy.value).toBe(true)
    expect(taskApi.syncTaskSummaryTranslation).toHaveBeenCalledWith(7, undefined, 'en')
    await ctx.syncSummaryTranslate()
    expect(taskApi.syncTaskSummaryTranslation).toHaveBeenCalledTimes(1)
    resolve({ conflict: false, synced: true, side: 'source', summaryMd: '# 原文 2', summaryRevision: 'sr2', translation: next })
    await p
    expect(ctx.sumSyncBusy.value).toBe(false)
    expect(note.value.summaryMd).toBe('# 原文 2')
    expect(note.value.summaryRevision).toBe('sr2')
    expect(note.value.translation).toEqual(next)
    expect(ctx.sumSyncVisible.value).toBe(false)
    expect(msg.success).toHaveBeenCalledWith('已按原文同步English译文')
  })

  it('两侧都改：冲突弹窗记录当前译文语言；勾选自动同步写设置并按所选侧+语言同步', async () => {
    const both = trans({
      summaryVersions: { en: sumVer({ outOfSync: true, sourceChanged: true, transChanged: true, bothChanged: true }) },
    })
    const { ctx, note } = makeCtx({ translation: both })
    ctx.sumDisplayLang.value = 'en'
    taskApi.syncTaskSummaryTranslation.mockResolvedValueOnce({
      conflict: true, synced: false, side: null, summaryMd: '# 原文', summaryRevision: 'sr1', translation: both,
    })
    await ctx.syncSummaryTranslate()
    expect(ctx.sumSyncConflictVisible.value).toBe(true)
    expect(ctx.sumSyncConflictLang.value).toBe('en')
    expect(ctx.sumSyncConflictLangLabel.value).toBe('English')
    expect(ctx.sumSyncConflictSide.value).toBe('source')
    expect(ctx.sumSyncBusy.value).toBe(false)

    settingsApi.saveSettings.mockResolvedValueOnce(undefined)
    const after = trans({ summaryVersions: { en: sumVer({ text: '# EN 2' }) } })
    taskApi.syncTaskSummaryTranslation.mockResolvedValueOnce({
      conflict: false, synced: true, side: 'translation', summaryMd: '# 译文回写原文', summaryRevision: 'sr9', translation: after,
    })
    await ctx.onSyncConflictConfirm({ side: 'translation', auto: true })
    expect(settingsApi.saveSettings).toHaveBeenCalledWith({ translationAutoSync: true })
    expect(applyLearnPrefsMock).toHaveBeenCalledWith({ translationAutoSync: true })
    expect(learnPrefsMock.translationAutoSync).toBe(true)
    expect(taskApi.syncTaskSummaryTranslation).toHaveBeenLastCalledWith(7, 'translation', 'en')
    expect(ctx.sumSyncConflictVisible.value).toBe(false)
    expect(note.value.summaryMd).toBe('# 译文回写原文')
    expect(note.value.summaryRevision).toBe('sr9')
    expect(note.value.translation).toEqual(after)
    expect(msg.success).toHaveBeenCalledWith('已按English译文同步原文')
  })

  it('冲突弹窗不勾选自动同步则不保存设置；显示原文时同步不触发请求', async () => {
    const { ctx } = makeCtx({
      translation: trans({ summaryVersions: { en: sumVer({ outOfSync: true }) } }),
    })
    await ctx.syncSummaryTranslate()
    expect(taskApi.syncTaskSummaryTranslation).not.toHaveBeenCalled()
    ctx.sumDisplayLang.value = 'en'
    ctx.sumSyncConflictVisible.value = true
    ctx.sumSyncConflictLang.value = 'en'
    taskApi.syncTaskSummaryTranslation.mockResolvedValueOnce({
      conflict: false, synced: false, side: null, summaryMd: null, summaryRevision: null, translation: trans(),
    })
    await ctx.onSyncConflictConfirm({ side: 'source', auto: false })
    expect(settingsApi.saveSettings).not.toHaveBeenCalled()
    expect(applyLearnPrefsMock).not.toHaveBeenCalled()
    expect(ctx.sumSyncConflictVisible.value).toBe(false)
    expect(taskApi.syncTaskSummaryTranslation).toHaveBeenCalledWith(7, 'source', 'en')
  })
})
