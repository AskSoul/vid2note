import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const env = vi.hoisted(() => {
  const map = new Map<string, string>()
  const storage = {
    getItem: (k: string) => (map.has(k) ? map.get(k)! : null),
    setItem: (k: string, v: string) => { map.set(k, String(v)) },
    removeItem: (k: string) => { map.delete(k) },
    clear: () => map.clear(),
  }
  globalThis.localStorage = storage as unknown as Storage
  return { map, storage }
})

const vueHooks = vi.hoisted(() => ({
  mounted: [] as Array<() => void>,
  unmounted: [] as Array<() => void>,
}))
vi.mock('vue', async (importOriginal) => {
  const actual = await importOriginal<typeof import('vue')>()
  return {
    ...actual,
    onMounted: (fn: () => void) => { vueHooks.mounted.push(fn) },
    onBeforeUnmount: (fn: () => void) => { vueHooks.unmounted.push(fn) },
  }
})

const msg = vi.hoisted(() => ({
  success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn(),
}))
const box = vi.hoisted(() => ({ confirm: vi.fn().mockResolvedValue('confirm') }))
vi.mock('element-plus', () => ({ ElMessage: msg, ElMessageBox: box }))
vi.mock('@/api/quickNote', () => ({ getQuickNoteState: vi.fn(), saveQuickNoteState: vi.fn() }))
vi.mock('@/utils/quickNoteDraft', () => ({
  readQuickNoteDraft: vi.fn(),
  writeQuickNoteDraft: vi.fn(),
  clearQuickNoteDraft: vi.fn(),
}))
vi.mock('@/api/asr', () => ({
  activateLocalExtension: vi.fn(),
  cancelLocalExtension: vi.fn(),
  fetchLocalExtensionStatus: vi.fn(),
  installLocalExtension: vi.fn(),
  startLocalSidecar: vi.fn(),
  stopLocalSidecar: vi.fn(),
  uninstallLocalExtension: vi.fn(),
  uploadLocalExtension: vi.fn(),
}))

import { effectScope, nextTick, ref } from 'vue'
import { uiPrefs } from '@/stores/uiPrefs'
import { getQuickNoteState, saveQuickNoteState } from '@/api/quickNote'
import { clearQuickNoteDraft, readQuickNoteDraft, writeQuickNoteDraft } from '@/utils/quickNoteDraft'
import * as asrApi from '@/api/asr'
import { useDialogResize } from '../useDialogResize'
import { installScopedSelectAll } from '../useScopedSelectAll'
import { useQuickNote } from '../useQuickNote'
import { useAsrExtension } from '../useAsrExtension'

const flush = async (n = 6) => {
  for (let i = 0; i < n; i++) await Promise.resolve()
  await nextTick()
}

function stubWindow(innerWidth = 1200, innerHeight = 800) {
  const listeners = new Map<string, Set<(e: unknown) => void>>()
  const win = {
    innerWidth,
    innerHeight,
    setTimeout: (fn: () => void, ms?: number) => globalThis.setTimeout(fn, ms),
    clearTimeout: (t: unknown) => globalThis.clearTimeout(t as never),
    setInterval: (fn: () => void, ms?: number) => globalThis.setInterval(fn, ms),
    clearInterval: (t: unknown) => globalThis.clearInterval(t as never),
    addEventListener: (name: string, fn: (e: unknown) => void) => {
      if (!listeners.has(name)) listeners.set(name, new Set())
      listeners.get(name)!.add(fn)
    },
    removeEventListener: (name: string, fn: (e: unknown) => void) => { listeners.get(name)?.delete(fn) },
  }
  vi.stubGlobal('window', win)
  return { win, listeners }
}

beforeEach(() => {
  vi.clearAllMocks()
  env.map.clear()
  vueHooks.mounted.length = 0
  vueHooks.unmounted.length = 0
  vi.mocked(readQuickNoteDraft).mockReturnValue(null)
  vi.mocked(getQuickNoteState).mockResolvedValue({ content: 'hello', revision: 'r1' } as never)
  vi.mocked(saveQuickNoteState).mockImplementation(async (_id: number, content: string, base: string | null) => ({
    content, revision: `rev-${base ?? 'null'}`,
  }) as never)
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

function fakeEl() {
    const classes = new Set<string>()
    return {
      style: { width: '', height: '' },
      classList: {
        add: (c: string) => classes.add(c),
        remove: (c: string) => classes.delete(c),
        contains: (c: string) => classes.has(c),
      },
      getBoundingClientRect: () => ({ width: 400, height: 300, top: 80, left: 100 }),
      offsetWidth: 500,
      offsetHeight: 420,
    }
  }
  const compOf = (el: unknown) => ({ dialogContentRef: { $el: el } }) as never

  it('useDialogResize attach/apply 按记忆开关读取本地尺寸、非法数据忽略、clear 清理', () => {
    const { win } = stubWindow()
    void win
    uiPrefs.dialogResizeRemember = false
    const el = fakeEl()
    const rz = useDialogResize('dlg1', { minW: 320, minH: 220 })
    rz.attach(compOf(el))
    rz.apply()
    expect(el.style.width).toBe('')
    uiPrefs.dialogResizeRemember = true
    env.map.set('v2n_dlg_sz_dlg1', JSON.stringify({ w: 520, h: 380 }))
    rz.apply()
    expect(el.style).toEqual({ width: '520px', height: '380px' })
    expect(el.classList.contains('v2n-dlg-sized')).toBe(true)
    rz.clear()
    expect(el.style).toEqual({ width: '', height: '' })
    expect(el.classList.contains('v2n-dlg-sized')).toBe(false)

    env.map.set('v2n_dlg_sz_dlg1', '{bad')
    expect(() => rz.apply()).not.toThrow()
    env.map.set('v2n_dlg_sz_dlg1', JSON.stringify({ w: 100, h: 100 }))
    rz.apply()
    expect(el.style.width).toBe('')
    rz.attach(null)
    rz.apply()
    rz.clear()
    expect(el.style.width).toBe('')
  })

  it('拖动按方向调整宽高并钳制范围，记住开关写 localStorage；卸载/异常安全', () => {
    const { listeners } = stubWindow()
    uiPrefs.dialogResizeRemember = true
    const el = fakeEl()
    const rz = useDialogResize('dlg1', { minW: 320, minH: 220 })
    rz.attach(compOf(el))
    const down = { preventDefault: vi.fn(), clientX: 100, clientY: 100 } as unknown as PointerEvent
    rz.start('se', down)
    expect(rz.resizing.value).toBe(true)
    expect(down.preventDefault).toHaveBeenCalled()
    const [move] = [...listeners.get('pointermove')!] as Array<(e: PointerEvent) => void>
    move({ clientX: 300, clientY: 250, preventDefault: vi.fn() } as unknown as PointerEvent)
    expect(el.style).toEqual({ width: '600px', height: '450px' })
    move({ clientX: 5000, clientY: 5000, preventDefault: vi.fn() } as unknown as PointerEvent)
    expect(parseFloat(el.style.width)).toBeLessThanOrEqual(1184)
    expect(parseFloat(el.style.height)).toBeLessThanOrEqual(712)
    const [up] = [...listeners.get('pointerup')!] as Array<() => void>
    up()
    expect(rz.resizing.value).toBe(false)
    expect(listeners.get('pointermove')?.size ?? 0).toBe(0)
    expect(env.map.get('v2n_dlg_sz_dlg1')).toBe(JSON.stringify({ w: 500, h: 420 }))

    rz.start('nw', down)
    const [move2] = [...listeners.get('pointermove')!] as Array<(e: PointerEvent) => void>
    move2({ clientX: 50, clientY: 60, preventDefault: vi.fn() } as unknown as PointerEvent)
    expect(el.style).toEqual({ width: '450px', height: '340px' })
    const [cancel] = [...listeners.get('pointercancel')!] as Array<() => void>
    cancel()

    const rz2 = useDialogResize('nope')
    expect(() => rz2.start('se', down)).not.toThrow()
    expect(rz2.resizing.value).toBe(false)

    const lazyEl = { ...fakeEl() }
    const comp = { dialogContentRef: { $el: null as unknown } }
    const rz3 = useDialogResize('dlg3', { minW: 320, minH: 220 })
    rz3.attach(comp as never)
    comp.dialogContentRef.$el = lazyEl
    rz3.start('e', down)
    const [move3] = [...listeners.get('pointermove')!] as Array<(e: PointerEvent) => void>
    move3({ clientX: 200, clientY: 100, preventDefault: vi.fn() } as unknown as PointerEvent)
    expect(lazyEl.style.width).toBe('500px')
    const [up3] = [...listeners.get('pointerup')!] as Array<() => void>
    up3()
  })

describe('useScopedSelectAll', () => {
  it('悬停板块 Ctrl+A 只选该板块；输入框放行；无板块/无选区安全', () => {
    const listeners = new Map<string, Set<(e: unknown) => void>>()
    const sel = { removeAllRanges: vi.fn(), addRange: vi.fn() }
    const range = { selectNodeContents: vi.fn() }
    const doc = {
      activeElement: null as unknown,
      createRange: vi.fn(() => range),
    }
    class FakeElement {
      parent: FakeElement | null
      constructor(parent: FakeElement | null = null) { this.parent = parent }
      closest(selector: string) { return selector === '[data-select-scope]' ? this.parent : null }
    }
    vi.stubGlobal('Element', FakeElement)
    vi.stubGlobal('document', doc)
    vi.stubGlobal('window', {
      addEventListener: (name: string, fn: (e: unknown) => void) => {
        if (!listeners.has(name)) listeners.set(name, new Set())
        listeners.get(name)!.add(fn)
      },
      removeEventListener: (name: string, fn: (e: unknown) => void) => { listeners.get(name)?.delete(fn) },
      getSelection: vi.fn(() => sel),
    })
    const uninstall = installScopedSelectAll()
    const moveHandler = [...listeners.get('mousemove')!][0] as (e: unknown) => void
    const keyHandler = [...listeners.get('keydown')!][0] as (e: KeyboardEvent) => void
    const scope = new FakeElement(null)
    const target = new FakeElement(scope)
    const ev = (over: Record<string, unknown> = {}) => ({
      ctrlKey: true, metaKey: false, key: 'a', preventDefault: vi.fn(), ...over,
    }) as unknown as KeyboardEvent

    moveHandler({ target })
    const allowed = ev()
    keyHandler(allowed)
    expect(allowed.preventDefault).toHaveBeenCalled()
    expect(sel.removeAllRanges).toHaveBeenCalled()
    expect(range.selectNodeContents).toHaveBeenCalledWith(scope)
    expect(sel.addRange).toHaveBeenCalledWith(range)

    const notOurKey = ev({ key: 'b' })
    keyHandler(notOurKey)
    expect(notOurKey.preventDefault).not.toHaveBeenCalled()

    doc.activeElement = { tagName: 'INPUT', isContentEditable: false }
    const inInput = ev()
    keyHandler(inInput)
    expect(inInput.preventDefault).not.toHaveBeenCalled()

    doc.activeElement = { tagName: 'DIV', isContentEditable: true }
    const editable = ev({ metaKey: true, ctrlKey: false, key: 'A' })
    keyHandler(editable)
    expect(editable.preventDefault).not.toHaveBeenCalled()

    doc.activeElement = null
    moveHandler({ target: new FakeElement(null) })
    const noScope = ev()
    keyHandler(noScope)
    expect(noScope.preventDefault).toHaveBeenCalled()
    expect(range.selectNodeContents).toHaveBeenCalledTimes(1)

    vi.stubGlobal('window', {
      getSelection: () => null,
      addEventListener: (name: string, fn: (e: unknown) => void) => listeners.get(name)?.add(fn),
      removeEventListener: (name: string, fn: (e: unknown) => void) => listeners.get(name)?.delete(fn),
    })
    const uninstall2 = installScopedSelectAll()
    const move2 = [...listeners.get('mousemove')!][0] as (e: unknown) => void
    const key2 = [...listeners.get('keydown')!][0] as (e: KeyboardEvent) => void
    move2({ target })
    const noSel = ev()
    key2(noSel)
    expect(noSel.preventDefault).toHaveBeenCalled()
    uninstall()
    uninstall2()
  })
})

function setupQuickNote(taskId = ref<number | null>(7)) {
    const scope = effectScope()
    const api = scope.run(() => useQuickNote(() => taskId.value))!
    return { api, scope, taskId }
  }

  it('加载服务端内容/自动保存/草稿联动/模式切换/勾选任务/重载/切换任务', async () => {
    vi.useFakeTimers()
    const { api, scope, taskId } = setupQuickNote()
    await flush()
    expect(api.loading.value).toBe(false)
    expect(api.content.value).toBe('hello')
    expect(api.mode.value).toBe('read')
    expect(api.hasContent.value).toBe(true)
    expect(api.outline.value).toEqual([])
    expect(api.readerHtml.value).toContain('hello')

    api.content.value = 'temp'
    await nextTick()
    api.discardDraft()
    expect(api.content.value).toBe('hello')
    expect(api.mode.value).toBe('read')
    expect(api.toolsOpen.value).toBe(false)
    expect(clearQuickNoteDraft).toHaveBeenCalledWith(7)

    api.content.value = 'hello2'
    await nextTick()
    expect(writeQuickNoteDraft).toHaveBeenCalledWith(7, 'hello2')
    await api.flushSave()
    await flush()
    expect(saveQuickNoteState).toHaveBeenCalledWith(7, 'hello2', 'r1')
    expect(api.saveState.value).toBe('saved')
    expect(clearQuickNoteDraft).toHaveBeenCalledWith(7)

    api.content.value = '- [ ] a\n- [ ] b'
    await nextTick()
    api.toggleTask(0)
    expect(api.content.value).toBe('- [x] a\n- [ ] b')
    await api.flushSave()
    await flush()
    api.toggleTask(99)
    expect(api.content.value).toBe('- [x] a\n- [ ] b')
    api.toggleTask(0)
    expect(api.content.value).toBe('- [ ] a\n- [ ] b')

    api.toolsOpen.value = true
    api.setMode('source')
    expect(api.mode.value).toBe('source')
    api.cycleMode()
    expect(api.mode.value).toBe('read')
    api.setMode('read')
    api.cycleMode()
    expect(api.mode.value).toBe('live')
    await flush()

    vi.mocked(getQuickNoteState).mockResolvedValueOnce({ content: '', revision: 'r2' } as never)
    await api.reloadLatest()
    expect(api.content.value).toBe('')
    expect(api.mode.value).toBe('live')
    expect(api.saveState.value).toBe('saved')
    expect(clearQuickNoteDraft).toHaveBeenCalledWith(7)

    taskId.value = null
    await nextTick()
    await flush()
    expect(api.loading.value).toBe(false)
    scope.stop()
  })

  it('草稿恢复/保存失败写草稿/读取失败提示', async () => {
    vi.useFakeTimers()
    vi.mocked(readQuickNoteDraft).mockReturnValueOnce({ content: 'draft' } as never)
    const { api, scope } = setupQuickNote()
    await flush()
    expect(api.content.value).toBe('draft')
    expect(api.draftRestored.value).toBe(true)
    expect(api.mode.value).toBe('live')
    expect(api.saveState.value).toBe('dirty')
    api.discardDraft()
    expect(api.content.value).toBe('hello')
    expect(api.draftRestored.value).toBe(false)
    expect(api.mode.value).toBe('read')
    expect(clearQuickNoteDraft).toHaveBeenCalledWith(7)

    vi.mocked(saveQuickNoteState).mockRejectedValueOnce(new Error('save fail'))
    api.content.value = 'will fail'
    await nextTick()
    await api.flushSave()
    await flush()
    expect(api.saveError.value).toBe('save fail')
    expect(writeQuickNoteDraft).toHaveBeenCalledWith(7, 'will fail')
    scope.stop()

    vi.mocked(getQuickNoteState).mockRejectedValueOnce(new Error('load fail'))
    const failed = setupQuickNote()
    await flush()
    expect(failed.api.loadError.value).toBe('load fail')
    expect(failed.api.loading.value).toBe(false)
    expect(msg.error).toHaveBeenCalledWith('load fail')
    failed.scope.stop()
  })

const asrStatus = (over: Record<string, unknown> = {}) => ({
  portable: true, installed: false, state: 'NOT_INSTALLED', progress: 0,
  message: '', error: null, version: null, ...over,
})

  it('状态文案/标签/字节格式化/刷新与轮询', async () => {
    vi.useFakeTimers()
    stubWindow()
    const activeTab = ref('other')
    const reloadProviders = vi.fn().mockResolvedValue(undefined)
    const api = useAsrExtension({ activeTab, reloadProviders })
    expect(api.asrExtStateText.value).toBe('')
    expect(api.asrExtTagType.value).toBe('info')
    expect(api.asrExtBusy.value).toBe(false)
    expect(api.asrExtBytes(0)).toBe('0 MB')
    expect(api.asrExtBytes(1048576)).toBe('1.0 MB')
    expect(api.asrExtBytes(1073741824)).toBe('1.00 GB')

    for (const [state, text, tag] of [
      ['DOWNLOADING', '下载中 30%', 'primary'],
      ['VERIFYING', '校验中', 'primary'],
      ['EXTRACTING', '解压安装中', 'primary'],
      ['INSTALLED', '已安装', 'success'],
      ['FAILED', '安装失败', 'danger'],
    ] as const) {
      api.asrExt.value = asrStatus({ state, progress: 30, installed: state === 'INSTALLED' }) as never
      expect(api.asrExtStateText.value).toBe(text)
      expect(api.asrExtTagType.value).toBe(tag)
      const isBusy = state === 'DOWNLOADING' || state === 'VERIFYING' || state === 'EXTRACTING'
      expect(api.asrExtBusy.value).toBe(isBusy)
      expect(api.asrExtInstalled.value).toBe(state === 'INSTALLED')
    }
    expect(api.asrExtPortable.value).toBe(true)

    vi.mocked(asrApi.fetchLocalExtensionStatus).mockResolvedValueOnce(asrStatus() as never)
    await api.refreshAsrExt()
    expect(reloadProviders).not.toHaveBeenCalled()
    vi.mocked(asrApi.fetchLocalExtensionStatus).mockResolvedValueOnce(asrStatus({ installed: true, portable: false }) as never)
    await api.refreshAsrExt()
    expect(reloadProviders).toHaveBeenCalledTimes(1)
    vi.mocked(asrApi.fetchLocalExtensionStatus).mockRejectedValueOnce(new Error('no'))
    await api.refreshAsrExt()

    activeTab.value = 'providers'
    await nextTick()
    await flush()
    expect(vi.mocked(asrApi.fetchLocalExtensionStatus).mock.calls.length).toBeGreaterThanOrEqual(3)
    api.startAsrExtPoll()
    api.startAsrExtPoll()
    vi.advanceTimersByTime(1500)
    await flush()
    const count = vi.mocked(asrApi.fetchLocalExtensionStatus).mock.calls.length
    activeTab.value = 'other'
    await nextTick()
    vi.advanceTimersByTime(3000)
    await flush()
    expect(vi.mocked(asrApi.fetchLocalExtensionStatus).mock.calls.length).toBe(count)
    api.stopAsrExtPoll()
    vueHooks.unmounted.forEach((fn) => fn())
  })

  it('安装/取消/卸载/启用/启停 sidecar/上传文件各分支', async () => {
    vi.useFakeTimers()
    stubWindow()
    const activeTab = ref('providers')
    const reloadProviders = vi.fn().mockResolvedValue(undefined)
    vi.mocked(asrApi.fetchLocalExtensionStatus).mockResolvedValue(asrStatus({ portable: false }) as never)
    const api = useAsrExtension({ activeTab, reloadProviders })
    vueHooks.mounted.forEach((fn) => fn())
    await flush()
    expect(asrApi.fetchLocalExtensionStatus).toHaveBeenCalled()

    vi.mocked(asrApi.installLocalExtension).mockResolvedValueOnce(asrStatus({ state: 'DOWNLOADING', progress: 1 }) as never)
    await api.onAsrExtInstall()
    expect(api.asrExtActing.value).toBe(false)
    api.asrExtActing.value = true
    await api.onAsrExtInstall()
    expect(asrApi.installLocalExtension).toHaveBeenCalledTimes(1)
    api.asrExtActing.value = false
    vi.mocked(asrApi.installLocalExtension).mockRejectedValueOnce(new Error('inst fail'))
    await api.onAsrExtInstall()
    expect(msg.error).toHaveBeenCalledWith('inst fail')

    vi.mocked(asrApi.cancelLocalExtension).mockResolvedValueOnce(asrStatus() as never)
    await api.onAsrExtCancel()
    vi.mocked(asrApi.cancelLocalExtension).mockRejectedValueOnce(new Error('cancel fail'))
    await api.onAsrExtCancel()
    expect(msg.error).toHaveBeenCalledWith('cancel fail')

    box.confirm.mockResolvedValueOnce('ok')
    vi.mocked(asrApi.uninstallLocalExtension).mockResolvedValueOnce(asrStatus() as never)
    await api.onAsrExtUninstall()
    expect(reloadProviders).toHaveBeenCalled()
    expect(msg.success).toHaveBeenCalledWith('已卸载本地语音识别扩展包')
    box.confirm.mockRejectedValueOnce(new Error('cancel'))
    await api.onAsrExtUninstall()
    box.confirm.mockResolvedValueOnce('ok')
    vi.mocked(asrApi.uninstallLocalExtension).mockRejectedValueOnce(new Error('un fail'))
    await api.onAsrExtUninstall()
    expect(msg.error).toHaveBeenCalledWith('un fail')

    vi.mocked(asrApi.activateLocalExtension).mockResolvedValueOnce(asrStatus() as never)
    await api.onAsrExtActivate()
    vi.mocked(asrApi.activateLocalExtension).mockRejectedValueOnce(new Error('act fail'))
    await api.onAsrExtActivate()
    expect(msg.error).toHaveBeenCalledWith('act fail')
  })

  it('启停 sidecar/上传文件各分支', async () => {
    vi.useFakeTimers()
    stubWindow()
    const activeTab = ref('providers')
    const reloadProviders = vi.fn().mockResolvedValue(undefined)
    vi.mocked(asrApi.fetchLocalExtensionStatus).mockResolvedValue(asrStatus({ portable: false }) as never)
    const api = useAsrExtension({ activeTab, reloadProviders })
    vueHooks.mounted.forEach((fn) => fn())
    await flush()

    vi.mocked(asrApi.startLocalSidecar).mockResolvedValueOnce(asrStatus() as never)
    await api.onAsrExtSidecar(true)
    vi.mocked(asrApi.stopLocalSidecar).mockResolvedValueOnce(asrStatus() as never)
    await api.onAsrExtSidecar(false)
    vi.mocked(asrApi.stopLocalSidecar).mockRejectedValueOnce(new Error('side fail'))
    await api.onAsrExtSidecar(false)
    expect(msg.error).toHaveBeenCalledWith('side fail')

    const click = vi.fn()
    api.asrExtFileInput.value = { click } as never
    api.pickAsrExtFile()
    expect(click).toHaveBeenCalled()

    const inputNoFile = { files: [], value: 'x' }
    await api.onAsrExtFileChange({ target: inputNoFile } as unknown as Event)
    expect(inputNoFile.value).toBe('')
    const inputBad = { files: [{ name: 'a.txt' }], value: 'x' }
    await api.onAsrExtFileChange({ target: inputBad } as unknown as Event)
    expect(msg.warning).toHaveBeenCalledWith('请选择扩展包 zip 文件')

    vi.mocked(asrApi.uploadLocalExtension).mockImplementationOnce(async (_file: unknown, onPct?: (p: number) => void) => {
      onPct?.(60)
      return asrStatus({ state: 'VERIFYING' }) as never
    })
    const file = { name: 'ext.ZIP' }
    await api.onAsrExtFileChange({ target: { files: [file], value: 'x' } } as unknown as Event)
    const uploadCalls = vi.mocked(asrApi.uploadLocalExtension).mock.calls
    const lastCall = uploadCalls[uploadCalls.length - 1]
    expect(lastCall[0]).toBe(file)
    expect(typeof lastCall[1]).toBe('function')
    expect(api.asrExtUploadPct.value).toBe(60)
    expect(api.asrExtUploading.value).toBe(false)
    vi.mocked(asrApi.uploadLocalExtension).mockRejectedValueOnce(new Error('up fail'))
    await api.onAsrExtFileChange({ target: { files: [file], value: 'x' } } as unknown as Event)
    expect(msg.error).toHaveBeenCalledWith('up fail')
    vueHooks.unmounted.forEach((fn) => fn())
  })

describe('useDevice', () => {
  it('模块级 matchMedia 绑定与变更回调更新响应式状态', async () => {
    const media = new Map<string, { matches: boolean; listeners: Array<(e: { matches: boolean }) => void> }>()
    vi.stubGlobal('window', {
      matchMedia: (q: string) => {
        const item = { matches: q.includes('max-width: 768px'), listeners: [] as Array<(e: { matches: boolean }) => void> }
        media.set(q, item)
        return {
          get matches() { return item.matches },
          addEventListener: (_n: string, fn: (e: { matches: boolean }) => void) => item.listeners.push(fn),
        }
      },
    })
    vi.resetModules()
    const mod = await import('../useDevice')
    const dev = mod.useDevice()
    expect(dev.isNarrow.value).toBe(true)
    expect(dev.isTouch.value).toBe(false)
    const narrow = [...media.values()].find((m) => m.matches)
    expect(narrow?.listeners.length).toBeGreaterThanOrEqual(1)
    narrow!.matches = false
    narrow!.listeners.forEach((fn) => fn({ matches: false }))
    expect(dev.isNarrow.value).toBe(false)
  })
})