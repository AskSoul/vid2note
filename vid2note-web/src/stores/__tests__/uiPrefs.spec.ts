import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'

function memoryStorage(initial: Record<string, string> = {}) {
  const map = new Map(Object.entries(initial))
  return {
    map,
    getItem: (k: string) => (map.has(k) ? map.get(k)! : null),
    setItem: (k: string, v: string) => { map.set(k, String(v)) },
    removeItem: (k: string) => { map.delete(k) },
    clear: () => map.clear(),
    key: (i: number) => [...map.keys()][i] ?? null,
    get length() { return map.size },
  }
}

describe('uiPrefs', () => {
  beforeEach(() => vi.resetModules())
  afterEach(() => vi.unstubAllGlobals())

  it('默认值：分组/说话人/自动粘贴开，难度 off，卡片时间 published 且 follow 继承', async () => {
    const storage = memoryStorage()
    vi.stubGlobal('localStorage', storage)
    const { uiPrefs, speakerHintsOn } = await import('../uiPrefs')
    expect(uiPrefs.showGroups).toBe(true)
    expect(uiPrefs.speakerHints).toBe(true)
    expect(speakerHintsOn()).toBe(true)
    expect(uiPrefs.autoPasteLink).toBe(true)
    expect(uiPrefs.cardTitleOpenSource).toBe(false)
    expect(uiPrefs.levelDisplay).toBe('off')
    expect(uiPrefs.showLevel).toBe(false)
    expect(uiPrefs.workbenchView).toBe('card')
    expect(uiPrefs.cardTimeMode).toBe('published')
    expect(uiPrefs.cardTimeModeFollow).toBe('published')
    expect(uiPrefs.textScaleSub).toBe(1)
    expect(uiPrefs.showCollectionInFollow).toBe(false)
    expect('showSubscribedTasks' in uiPrefs).toBe(false)
    expect('showCollectionTasks' in uiPrefs).toBe(false)
    expect(uiPrefs.mobileTailscaleUrl).toBe('')
  })

  it('Tailscale 手动地址不落 localStorage（服务端 uiPrefs 单一数据源）', async () => {
    const storage = memoryStorage()
    vi.stubGlobal('localStorage', storage)
    const { uiPrefs } = await import('../uiPrefs')
    uiPrefs.mobileTailscaleUrl = 'https://my-pc.tail1234.ts.net'
    await nextTick()
    expect(storage.getItem('v2n_mobile_tailscale_url')).toBeNull()
  })

  it('旧 show_level=1 迁移到 level_display 并清理旧键；follow 时间继承旧 cardTimeMode', async () => {
    const storage = memoryStorage({
      v2n_show_level: '1',
      v2n_level_display: 'star',
      v2n_card_time_mode: 'created',
      v2n_text_scale_sub: '1.25',
      v2n_text_scale_summary: '9',
      v2n_ai_stream_send_mode: 'guide',
      v2n_workbench_view: 'gallery',
    })
    vi.stubGlobal('localStorage', storage)
    const { uiPrefs } = await import('../uiPrefs')
    expect(uiPrefs.levelDisplay).toBe('star')
    expect(uiPrefs.showLevel).toBe(true)
    expect(storage.getItem('v2n_show_level')).toBeNull()
    expect(uiPrefs.cardTimeMode).toBe('created')
    expect(uiPrefs.cardTimeModeFollow).toBe('created')
    expect(uiPrefs.textScaleSub).toBe(1.25)
    expect(uiPrefs.textScaleSummary).toBe(1)
    expect(uiPrefs.aiStreamSendMode).toBe('guide')
    expect(uiPrefs.workbenchView).toBe('gallery')
  })

  it('显式 follow 时间优先；修改字段会持久化到 localStorage', async () => {
    const storage = memoryStorage({ v2n_card_time_mode: 'created', v2n_card_time_mode_follow: 'published' })
    vi.stubGlobal('localStorage', storage)
    const { uiPrefs } = await import('../uiPrefs')
    expect(uiPrefs.cardTimeModeFollow).toBe('published')
    uiPrefs.cardTitleOpenSource = true
    uiPrefs.autoCheckFollow = false
    uiPrefs.showCollectionInFollow = true
    await nextTick()
    expect(storage.getItem('v2n_card_title_open_source')).toBe('1')
    expect(storage.getItem('v2n_auto_check_follow')).toBe('0')
    expect(storage.getItem('v2n_show_collection_tasks')).toBeNull()
    expect(storage.getItem('v2n_show_collection_in_follow')).toBe('1')
  })
})

describe('uiPrefs 清理旧工作台显示开关', () => {
  beforeEach(() => vi.resetModules())
  afterEach(() => vi.unstubAllGlobals())

  it('旧 localStorage 键被清理且不影响其它偏好', async () => {
    const storage = memoryStorage({
      v2n_show_subscribed_tasks: '1',
      v2n_show_collection_tasks: '1',
      v2n_show_collection_in_follow: '1',
    })
    vi.stubGlobal('localStorage', storage)
    const { uiPrefs } = await import('../uiPrefs')
    expect(storage.getItem('v2n_show_subscribed_tasks')).toBeNull()
    expect(storage.getItem('v2n_show_collection_tasks')).toBeNull()
    expect(storage.getItem('v2n_show_collection_in_follow')).toBe('1')
    expect(uiPrefs.showCollectionInFollow).toBe(true)
  })
})

describe('uiPrefs 系统语言', () => {
  beforeEach(() => vi.resetModules())
  afterEach(() => vi.unstubAllGlobals())

  it('默认 zh，非法值归一 zh；切换持久化并立即切换 i18n locale', async () => {
    const storage = memoryStorage({ v2n_ui_lang: 'fr' })
    vi.stubGlobal('localStorage', storage)
    const { uiPrefs } = await import('../uiPrefs')
    const { getLocale } = await import('@/i18n')
    expect(uiPrefs.uiLang).toBe('zh')
    expect(getLocale()).toBe('zh')
    uiPrefs.uiLang = 'en'
    await nextTick()
    expect(storage.getItem('v2n_ui_lang')).toBe('en')
    expect(getLocale()).toBe('en')
    uiPrefs.uiLang = 'zh'
    await nextTick()
    expect(getLocale()).toBe('zh')
  })
})
