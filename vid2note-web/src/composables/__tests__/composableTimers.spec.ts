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
  const listeners = new Map<string, Set<(e: unknown) => void>>()
  const win = {
    setTimeout: (fn: () => void, ms?: number) => globalThis.setTimeout(fn, ms),
    clearTimeout: (t: unknown) => globalThis.clearTimeout(t as never),
    addEventListener: (name: string, fn: (e: unknown) => void) => {
      if (!listeners.has(name)) listeners.set(name, new Set())
      listeners.get(name)!.add(fn)
    },
    removeEventListener: (name: string, fn: (e: unknown) => void) => { listeners.get(name)?.delete(fn) },
  }
  const docListeners = new Map<string, Set<(e: unknown) => void>>()
  const doc = {
    visibilityState: 'visible',
    addEventListener: (name: string, fn: (e: unknown) => void) => {
      if (!docListeners.has(name)) docListeners.set(name, new Set())
      docListeners.get(name)!.add(fn)
    },
    removeEventListener: (name: string, fn: (e: unknown) => void) => { docListeners.get(name)?.delete(fn) },
  }
  return { map, storage, win, doc, docListeners, listeners }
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

const msg = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: msg, ElMessageBox: { confirm: vi.fn(), prompt: vi.fn() } }))
vi.mock('@/api/settings', () => ({ saveSettings: vi.fn(), getSettings: vi.fn() }))
vi.mock('@/utils/template', () => ({ workbenchTemplateId: vi.fn(() => 3) }))

import { effectScope, nextTick, ref } from 'vue'
import { saveSettings } from '@/api/settings'
import { workbenchTemplateId } from '@/utils/template'
import { subPrefs } from '@/stores/subPrefs'
import { uiPrefs } from '@/stores/uiPrefs'
import { useAutoSave } from '../useAutoSave'
import { usePendingTitleRefresh } from '../usePendingTitleRefresh'
import { useProgressiveList } from '../useProgressiveList'
import { createScrollFollower } from '../useScrollFollower'
import { usePageFullscreen } from '../usePageFullscreen'
import { useFollowTemplatePick } from '../useFollowTemplatePick'
import { useTaskPrefs } from '../useTaskPrefs'

const flushMicrotasks = async () => {
  await Promise.resolve()
  await Promise.resolve()
}

beforeEach(() => {
  vi.clearAllMocks()
  vueHooks.mounted.length = 0
  vueHooks.unmounted.length = 0
  env.map.clear()
  vi.stubGlobal('window', env.win)
  vi.stubGlobal('document', env.doc)
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

function autoSaveSetup(opts: Partial<Parameters<typeof useAutoSave>[0]> = {}) {
    const value = ref('')
    const saved = ref('')
    const revision = ref<string | null>('rev-0')
    const enabled = opts.enabled ?? (() => true)
    const save = opts.save ?? vi.fn(async (content: string) => ({ content, revision: 'rev-1' }))
    const onSaved = vi.fn()
    const onError = vi.fn()
    const scope = effectScope()
    const api = scope.run(() => useAutoSave({
      enabled,
      value,
      saved,
      revision,
      save,
      debounceMs: 50,
      onSaved,
      onError,
      ...opts,
    }))!
    return { api, value, saved, revision, save, onSaved, onError, scope }
  }

  it('输入变更防抖后保存，成功后更新 revision/saved 并进入 saved', async () => {
    vi.useFakeTimers()
    const s = autoSaveSetup()
    s.value.value = 'hello'
    await nextTick()
    expect(s.api.state.value).toBe('dirty')
    vi.advanceTimersByTime(49)
    expect(s.save).not.toHaveBeenCalled()
    vi.advanceTimersByTime(1)
    await flushMicrotasks()
    expect(s.save).toHaveBeenCalledWith('hello', 'rev-0')
    expect(s.api.state.value).toBe('saved')
    expect(s.saved.value).toBe('hello')
    expect(s.revision.value).toBe('rev-1')
    expect(s.onSaved).toHaveBeenCalledWith('hello')
    expect(s.api.lastSavedAt.value).not.toBeNull()
    s.scope.stop()
  })

  it('保存失败进入 error 并保留旧 saved 值；enabled=false 不保存；值等于 saved 直接 saved', async () => {
    vi.useFakeTimers()
    const failing = vi.fn().mockRejectedValue(new Error('disk full'))
    const s = autoSaveSetup({ save: failing })
    s.value.value = 'changed'
    await nextTick()
    await s.api.flush()
    await flushMicrotasks()
    expect(s.api.state.value).toBe('error')
    expect(s.api.error.value).toBe('disk full')
    expect(s.saved.value).toBe('')
    expect(s.onError).toHaveBeenCalledWith('disk full')

    const scoped = autoSaveSetup({ enabled: () => false })
    scoped.value.value = 'x'
    await scoped.api.flush()
    expect(scoped.save).not.toHaveBeenCalled()
    scoped.value.value = ''
    await nextTick()
    expect(scoped.api.state.value).toBe('idle')
    s.scope.stop()
    scoped.scope.stop()
  })

  it('保存期间再次修改的值在保存完成后识别为 dirty 并重新调度', async () => {
    vi.useFakeTimers()
    let release: ((v: { content: string; revision: string }) => void) | null = null
    const save = vi.fn(() => new Promise<{ content: string; revision: string }>((resolve) => { release = resolve }))
    const s = autoSaveSetup({ save })
    s.value.value = 'v1'
    await nextTick()
    const flushing = s.api.flush()
    s.value.value = 'v2'
    await nextTick()
    release!({ content: 'v1', revision: 'r1' })
    await flushing
    await flushMicrotasks()
    expect(s.api.state.value).toBe('dirty')
    vi.advanceTimersByTime(50)
    await flushMicrotasks()
    expect(save).toHaveBeenCalledTimes(2)
    expect(save).toHaveBeenLastCalledWith('v2', 'r1')
    s.scope.stop()
  })

  it('保存进行中再次 flush 排队，完成后按 0ms 补跑', async () => {
    vi.useFakeTimers()
    let release: ((v: { content: string; revision: string }) => void) | null = null
    const save = vi.fn()
      .mockImplementationOnce(() => new Promise<{ content: string; revision: string }>((resolve) => { release = resolve }))
      .mockResolvedValueOnce({ content: 'v1', revision: 'r2' })
    const s = autoSaveSetup({ save })
    s.value.value = 'v1'
    await nextTick()
    const first = s.api.flush()
    const second = s.api.flush()
    release!({ content: 'v0', revision: 'r1' })
    await Promise.all([first, second])
    await vi.advanceTimersByTimeAsync(1)
    await flushMicrotasks()
    expect(save).toHaveBeenCalledTimes(2)
    expect(save).toHaveBeenLastCalledWith('v1', 'r1')
    s.scope.stop()
  })

describe('usePendingTitleRefresh', () => {
  it('按间隔刷新直到无待校正条目/次数用完；失败静默继续；stop/卸载取消定时器', async () => {
    vi.useFakeTimers()
    let pending = true
    const reload = vi.fn().mockResolvedValue(undefined)
    const api = usePendingTitleRefresh({
      reload,
      hasPending: () => pending,
      intervalMs: 100,
      maxTimes: 2,
    })
    api.start()
    await vi.advanceTimersByTimeAsync(100)
    expect(reload).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(100)
    expect(reload).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(500)
    expect(reload).toHaveBeenCalledTimes(2)

    pending = true
    reload.mockRejectedValueOnce(new Error('net')).mockResolvedValue(undefined)
    api.start()
    await vi.advanceTimersByTimeAsync(100)
    expect(reload).toHaveBeenCalledTimes(3)
    pending = false
    await vi.advanceTimersByTimeAsync(100)
    expect(reload).toHaveBeenCalledTimes(4)
    await vi.advanceTimersByTimeAsync(200)
    expect(reload).toHaveBeenCalledTimes(4)

    pending = true
    api.start()
    api.stop()
    await vi.advanceTimersByTimeAsync(200)
    expect(reload).toHaveBeenCalledTimes(4)

    api.start()
    vueHooks.unmounted.forEach((fn) => fn())
    await vi.advanceTimersByTimeAsync(200)
    expect(reload).toHaveBeenCalledTimes(4)
  })
})

describe('useProgressiveList', () => {
  it('首屏 initial 行后按 chunk 自动补齐；sourceCount 变化重置；卸载清理定时器', async () => {
    vi.useFakeTimers()
    const source = ref(500)
    const { limit } = useProgressiveList(source, 240, 120)
    expect(limit.value).toBe(120)
    vi.advanceTimersByTime(149)
    expect(limit.value).toBe(120)
    vi.advanceTimersByTime(1)
    expect(limit.value).toBe(360)
    vi.advanceTimersByTime(120)
    expect(limit.value).toBe(500)
    vi.advanceTimersByTime(500)
    expect(limit.value).toBe(500)

    source.value = 50
    await nextTick()
    expect(limit.value).toBe(50)
    source.value = 400
    await nextTick()
    expect(limit.value).toBe(120)
    vueHooks.unmounted.forEach((fn) => fn())
    vi.advanceTimersByTime(500)
    expect(limit.value).toBe(120)
  })
})

describe('createScrollFollower', () => {
  it('指数趋近滚动到目标并吸附；长距离瞬时直达；jump/cancel/无容器分支', () => {
    const rafQueue: Array<FrameRequestCallback> = []
    const raf = vi.fn((cb: FrameRequestCallback) => { rafQueue.push(cb); return rafQueue.length })
    const caf = vi.fn()
    vi.stubGlobal('requestAnimationFrame', raf)
    vi.stubGlobal('cancelAnimationFrame', caf)
    vi.stubGlobal('performance', { now: () => 1000 })
    const container = {
      scrollTop: 0,
      scrollHeight: 1000,
      clientHeight: 100,
    }
    const f = createScrollFollower(() => container as unknown as HTMLElement)
    f.followTo(-10)
    expect(raf).toHaveBeenCalledTimes(1)
    let now = 1016
    for (let i = 0; i < 80 && rafQueue.length; i++) {
      const cb = rafQueue.shift()!
      cb(now)
      now += 16
    }
    expect(container.scrollTop).toBe(0)
    rafQueue.length = 0

    f.followTo(300)
    expect(raf).toHaveBeenCalledTimes(2)
    let t = 2000
    for (let i = 0; i < 120 && rafQueue.length; i++) {
      const cb = rafQueue.shift()!
      cb(t)
      t += 16
    }
    expect(container.scrollTop).toBe(300)
    expect(rafQueue).toHaveLength(0)

    f.followTo(900)
    expect(container.scrollTop).toBe(900)
    expect(rafQueue).toHaveLength(0)

    f.followTo(800)
    expect(rafQueue.length).toBe(1)
    f.cancel()
    expect(caf).toHaveBeenCalled()
    rafQueue.length = 0

    f.jumpTo(9999)
    expect(container.scrollTop).toBe(900)
    const empty = createScrollFollower(() => null)
    empty.followTo(10)
    empty.jumpTo(20)
    empty.cancel()
  })
})

describe('usePageFullscreen', () => {
  it('同步 fullscreen 状态与 html class、切换进入/退出并吞掉异常、卸载监听', async () => {
    const listeners = new Map<string, Set<() => void>>()
    const classList = { toggled: [] as boolean[], toggle: vi.fn((_c: string, v: boolean) => { classList.toggled.push(v) }) }
    const doc = {
      fullscreenElement: null as unknown,
      documentElement: {
        classList,
        requestFullscreen: vi.fn().mockResolvedValue(undefined),
      },
      exitFullscreen: vi.fn().mockResolvedValue(undefined),
      addEventListener: (name: string, fn: () => void) => {
        if (!listeners.has(name)) listeners.set(name, new Set())
        listeners.get(name)!.add(fn)
      },
      removeEventListener: (name: string, fn: () => void) => { listeners.get(name)?.delete(fn) },
    }
    vi.stubGlobal('document', doc)
    const api = usePageFullscreen()
    expect(api.active.value).toBe(false)
    vueHooks.mounted.forEach((fn) => fn())
    expect(doc.addEventListener).toBeDefined()
    expect(listeners.get('fullscreenchange')?.size).toBe(1)

    doc.documentElement.requestFullscreen.mockResolvedValueOnce(undefined)
    await api.toggle()
    expect(doc.documentElement.requestFullscreen).toHaveBeenCalledTimes(1)

    doc.fullscreenElement = doc.documentElement
    listeners.get('fullscreenchange')!.forEach((fn) => fn())
    expect(api.active.value).toBe(true)
    expect(classList.toggled.at(-1)).toBe(true)

    await api.toggle()
    expect(doc.exitFullscreen).toHaveBeenCalledTimes(1)

    doc.documentElement.requestFullscreen.mockRejectedValueOnce(new Error('denied'))
    doc.fullscreenElement = null
    await expect(api.toggle()).resolves.toBeUndefined()
    vueHooks.unmounted.forEach((fn) => fn())
    expect(listeners.get('fullscreenchange')?.size).toBe(0)
  })
})

describe('useFollowTemplatePick', () => {
  it('开关关闭直接沿用工作台模板；开启时弹窗选择/确认/取消', async () => {
    uiPrefs.followTemplatePick = false
    const api = useFollowTemplatePick()
    const next = vi.fn().mockResolvedValue(undefined)
    api.askTemplateThen(next)
    expect(next).toHaveBeenCalledWith(workbenchTemplateId())
    expect(api.tplPickVisible.value).toBe(false)

    uiPrefs.followTemplatePick = true
    api.askTemplateThen(next)
    expect(api.tplPickVisible.value).toBe(true)
    await api.onTplPickConfirm(77)
    expect(next).toHaveBeenLastCalledWith(77)
    await api.onTplPickConfirm(88)
    expect(next).toHaveBeenCalledTimes(2)

    api.askTemplateThen(next)
    api.onTplPickCancel()
    await api.onTplPickConfirm(99)
    expect(next).toHaveBeenCalledTimes(2)
  })
})

describe('useTaskPrefs', () => {
  it('applyLoadedPrefs 归一默认值并同步子字幕关联', () => {
    const api = useTaskPrefs()
    api.applyLoadedPrefs({
      llmNoThinking: true,
      noSummary: true,
      regenOldHintOff: true,
      bilingualSubAuto: true,
      summaryTsMode: 'range',
      summaryMode: 'bad',
      regenClearLearn: false,
      regenClearPrompt: false,
    })
    expect(api.pref).toMatchObject({
      noThinking: true,
      noSummary: true,
      regenOldHintOff: true,
      bilingualSubAuto: true,
      summaryTsMode: 'range',
      summaryMode: 'full',
      regenClearLearn: false,
      regenClearPrompt: false,
      subBilingualLink: true,
      speakerDiarization: false,
      chunkAnnotation: true,
      punctPreferAsr: false,
    })
    expect(subPrefs.link).toBe(true)
    expect(api.genSummary.value).toBe(false)
  })

  it('开关 setter 与 genSummary 触发保存；保存成功/失败提示', async () => {
    const api = useTaskPrefs()
    vi.mocked(saveSettings).mockResolvedValue(undefined as never)
    await api.savePrefs()
    expect(msg.success).toHaveBeenCalledWith('已保存')

    await api.setSubBilingualLink(true)
    subPrefs.dual = true
    await api.setSubBilingualLink(true)
    expect(subPrefs.transcriptDual).toBe(true)
    await api.setSubBilingualLink(false)
    expect(subPrefs.link).toBe(false)
    expect(subPrefs.transcriptDual).toBe(true)

    await api.setTsMode(true)
    expect(api.pref.summaryTsMode).toBe('range')
    await api.setTsMode(false)
    expect(api.pref.summaryTsMode).toBe('point')
    await api.setSummaryMode('chunked')
    expect(api.pref.summaryMode).toBe('chunked')
    await api.setSummaryMode('full')
    expect(api.pref.summaryMode).toBe('full')

    api.genSummary.value = false
    await flushMicrotasks()
    expect(api.pref.noSummary).toBe(true)
    expect(saveSettings).toHaveBeenCalled()

    vi.mocked(saveSettings).mockRejectedValueOnce(new Error('save fail'))
    await api.savePrefs()
    expect(msg.error).toHaveBeenCalledWith('save fail')
  })
})