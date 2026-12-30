import { describe, expect, it, vi } from 'vitest'
import { computed, effectScope, ref } from 'vue'

// 冷启动/覆盖率插桩下动态 import 较大依赖图可能超过默认 5s；仅放宽本文件等待，不改断言
vi.setConfig({ testTimeout: 15000 })

function stubBrowserBasics(narrow = true) {
  const map = new Map<string, string>()
  vi.stubGlobal('localStorage', {
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => { map.set(k, String(v)) },
    removeItem: (k: string) => { map.delete(k) },
    clear: () => map.clear(),
  })
  vi.stubGlobal('window', {
    matchMedia: (q: string) => ({
      matches: narrow && q.includes('max-width: 768px'),
      addEventListener: () => {},
    }),
    setTimeout: globalThis.setTimeout.bind(globalThis),
    clearTimeout: globalThis.clearTimeout.bind(globalThis),
  })
}

describe('usePlayerDownloads composable defaults', () => {
  it('onDownload 按 dlPrefs 默认值打开弹窗（确认开关开时）', async () => {
    stubBrowserBasics()
    vi.resetModules()
    const { usePlayerDownloads } = await import('../usePlayerDownloads')
    const { dlPrefs } = await import('@/stores/dlPrefs')
    dlPrefs.confirm = true
    const note = ref({ title: 'a/b:c', cues: [], taskId: 1, mapTree: { content: 'x' } } as never)
    const cues = ref([] as never[])
    const emptyMap = new Map<number, string>()
    const api = usePlayerDownloads({
      note,
      cues,
      sentences: computed(() => [{ text: '句子', startIdx: 0 }] as never[]),
      videoLang: computed(() => 'zh' as const),
      secLang: computed(() => null),
      transcriptSecLang: computed(() => null),
      i18nState: { zh: null, en: null },
      joinSentTexts: () => emptyMap,
    })
    await api.onDownload('txt')
    expect(api.dlgTxt.visible).toBe(true)
    expect(api.dlgTxt.fmt).toBe(dlPrefs.docFmt)
    expect(api.dlgTxt.bi).toBe(dlPrefs.biTxt)
    await api.onDownload('audio')
    expect(api.dlgAudio.visible).toBe(true)
    expect(api.dlgAudio.fmt).toBe(dlPrefs.audioFmt)
    await api.onDownload('map')
    expect(api.dlgMap.visible).toBe(true)
    expect(api.dlgMap.fmt).toBe(dlPrefs.mapFmt)
    expect(api.dlMultiSpk.value).toBe(false)
    expect(await api.onDownload('unknown')).toBeUndefined()
    vi.unstubAllGlobals()
  })
})

describe('usePlayerDownloads 字幕弹窗整合 PDF (#102)', () => {
  it('onDownload(srt) 打开字幕弹窗；openSrtPdf 关闭字幕弹窗并打开 PDF 弹窗；旧 pdf 命令不再生效', async () => {
    stubBrowserBasics()
    vi.resetModules()
    const { usePlayerDownloads } = await import('../usePlayerDownloads')
    const note = ref({ title: 't', cues: [], taskId: 1, srtUrl: 'http://x/sub.srt' } as never)
    const api = usePlayerDownloads({
      note,
      cues: ref([] as never[]),
      sentences: computed(() => [{ text: '句子', startIdx: 0 }] as never[]),
      videoLang: computed(() => 'zh' as const),
      secLang: computed(() => null),
      transcriptSecLang: computed(() => null),
      i18nState: { zh: null, en: null },
      joinSentTexts: () => new Map<number, string>(),
    })
    await api.onDownload('srt')
    expect(api.dlgSrt.visible).toBe(true)
    expect(api.pdfVisible.value).toBe(false)
    expect(await api.onDownload('pdf')).toBeUndefined()
    expect(api.pdfVisible.value).toBe(false)
    api.openSrtPdf()
    expect(api.dlgSrt.visible).toBe(false)
    expect(api.pdfVisible.value).toBe(true)
    vi.unstubAllGlobals()
  })
})

describe('usePlayerMobileLayout composable behavior', () => {
  it('页签文案按槽位映射，隐藏/显示视频与全屏态切换可用', async () => {
    stubBrowserBasics(true)
    vi.resetModules()
    const { usePlayerMobileLayout } = await import('../usePlayerMobileLayout')
    const slots = ref({ top: 'video', bottom: 'transcript', right: 'summary' } as const)
    const scope = effectScope()
    const api = scope.run(() => usePlayerMobileLayout({
      wideMode: ref(false),
      slots: slots as never,
      panelLabels: { video: '视频', summary: '总结', transcript: '文稿' },
      viewportH: ref(844),
      layoutVars: computed(() => ({})),
      backToWorkbench: () => {},
    }))!
    expect(api.mTabLabel(0)).toBe('字幕')
    expect(api.mTabLabel(1)).toBe('总结')
    expect(api.mobilePortrait.value).toBe(true)
    api.hideVideo()
    expect(api.videoHidden.value).toBe(true)
    api.showVideo()
    expect(api.videoHidden.value).toBe(false)
    api.enterVideoFull(true)
    expect(api.videoFull.value).toBe(true)
    expect(api.vfAuto.value).toBe(true)
    api.exitVideoFull()
    expect(api.videoFull.value).toBe(false)
    expect(api.vfAuto.value).toBe(false)
    scope.stop()
    vi.unstubAllGlobals()
  })
})
