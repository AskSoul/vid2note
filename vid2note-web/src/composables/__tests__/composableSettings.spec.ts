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
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
  info: vi.fn(),
}))
const box = vi.hoisted(() => ({
  confirm: vi.fn().mockResolvedValue('confirm'),
  prompt: vi.fn(),
}))
vi.mock('element-plus', () => ({ ElMessage: msg, ElMessageBox: box }))

vi.mock('@/api/device', () => ({
  getDeviceAuthStatus: vi.fn(),
  listPairedDevices: vi.fn(),
  pairDevice: vi.fn(),
  revokeAllPairedDevices: vi.fn(),
  revokePairedDevice: vi.fn(),
  createDevicePairingCode: vi.fn(),
}))
vi.mock('@/utils/devicePairing', () => ({
  clearDeviceToken: vi.fn(),
  isValidPairCode: vi.fn(),
  loadDeviceToken: vi.fn(),
  normalizePairCode: vi.fn(),
  saveDeviceToken: vi.fn(),
  shouldShowPairGate: vi.fn(),
  stripPairParam: vi.fn(),
}))
vi.mock('@/api/llmUsage', () => ({ getLlmUsage: vi.fn() }))
vi.mock('@/api/providers', () => ({ setProviderRole: vi.fn() }))
vi.mock('@/presets/providers', () => ({ presetLogo: vi.fn((p: string) => `logo-${p}`) }))
vi.mock('@/api/learn', () => ({
  deleteDict: vi.fn(),
  downloadBuiltinDict: vi.fn(),
  generateLlmDict: vi.fn(),
  listDicts: vi.fn(),
  setDictDefault: vi.fn(),
  setDictEnabled: vi.fn(),
  uploadDict: vi.fn(),
  lookupWord: vi.fn(),
}))
vi.mock('@/stores/learnPrefs', () => ({ applyLearnPrefs: vi.fn() }))
vi.mock('@/api/settings', () => ({
  checkCookie: vi.fn(),
  getCookieCards: vi.fn(),
  pollCookieQr: vi.fn(),
  saveCookieMeta: vi.fn(),
  saveSettings: vi.fn(),
  startCookieQr: vi.fn(),
}))
vi.mock('@/api/aiMemory', () => ({
  clearMemories: vi.fn(),
  deleteMemory: vi.fn(),
  listMemories: vi.fn(),
  updateMemory: vi.fn(),
}))
vi.mock('qrcode', () => ({ toDataURL: vi.fn().mockResolvedValue('data:image/png;base64,qq') }))

import { computed, nextTick, ref } from 'vue'
import * as deviceApi from '@/api/device'
import * as pairingUtil from '@/utils/devicePairing'
import { getLlmUsage } from '@/api/llmUsage'
import { setProviderRole } from '@/api/providers'
import * as learnApi from '@/api/learn'
import { applyLearnPrefs } from '@/stores/learnPrefs'
import * as settingsApi from '@/api/settings'
import * as memoryApi from '@/api/aiMemory'
import { shortcuts } from '@/stores/shortcuts'
import {
  completePairing,
  createPairingCodeForDisplay,
  currentDeviceToken,
  deviceAuth,
  deviceAuthGateVisible,
  handleDeviceUnauthorized,
  initDeviceAuth,
  refreshPairedDevices,
  revokeAllDevices,
  revokeDeviceById,
} from '../useDeviceAuth'
import { useLlmUsage } from '../useLlmUsage'
import { useRolePicker } from '../useRolePicker'
import { useLearnSettings } from '../useLearnSettings'
import { useCookieSettings } from '../useCookieSettings'
import { useShortcutSettings } from '../useShortcutSettings'
import { useAiProfileSettings } from '../useAiProfileSettings'

const flushMicrotasks = async () => {
  await Promise.resolve()
  await Promise.resolve()
}

function stubWindow() {
  const listeners = new Map<string, Set<(e: unknown) => void>>()
  const win = {
    setTimeout: (fn: () => void, ms?: number) => globalThis.setTimeout(fn, ms),
    clearTimeout: (t: unknown) => globalThis.clearTimeout(t as never),
    setInterval: (fn: () => void, ms?: number) => globalThis.setInterval(fn, ms),
    clearInterval: (t: unknown) => globalThis.clearInterval(t as never),
    addEventListener: (name: string, fn: (e: unknown) => void) => {
      if (!listeners.has(name)) listeners.set(name, new Set())
      listeners.get(name)!.add(fn)
    },
    removeEventListener: (name: string, fn: (e: unknown) => void) => { listeners.get(name)?.delete(fn) },
    location: { href: 'https://127.0.0.1:8443/login?pair=12345678&x=1', search: '?pair=12345678&x=1' },
    history: { state: null as unknown, replaceState: vi.fn() },
  }
  vi.stubGlobal('window', win)
  return { win, listeners }
}

let winEnv: ReturnType<typeof stubWindow>

beforeEach(() => {
  vi.clearAllMocks()
  env.map.clear()
  vueHooks.mounted.length = 0
  vueHooks.unmounted.length = 0
  for (const k of Object.keys(shortcuts.custom)) delete shortcuts.custom[k]
  Object.assign(deviceAuth, {
    ready: false, checking: false, loopback: false, paired: false,
    deviceId: null, deviceName: null, error: '', notice: '', devices: [], devicesLoading: false,
  })
  winEnv = stubWindow()
  vi.mocked(pairingUtil.shouldShowPairGate).mockReturnValue(false)
  vi.mocked(pairingUtil.normalizePairCode).mockImplementation((raw: string | null | undefined) => String(raw ?? '').trim())
  vi.mocked(pairingUtil.stripPairParam).mockReturnValue('https://127.0.0.1:8443/login')
  vi.mocked(pairingUtil.loadDeviceToken).mockReturnValue('token-old')
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

it('useDeviceAuth：initDeviceAuth 成功/未配对清凭证/异常/已就绪幂等', async () => {
    vi.mocked(deviceApi.getDeviceAuthStatus).mockResolvedValueOnce({
      loopback: false, paired: true, deviceId: 'd1', deviceName: '手机',
    } as never)
    await initDeviceAuth()
    expect(deviceAuth).toMatchObject({ ready: true, checking: false, loopback: false, paired: true, deviceId: 'd1', deviceName: '手机' })
    expect(pairingUtil.clearDeviceToken).not.toHaveBeenCalled()
    await initDeviceAuth()
    expect(deviceApi.getDeviceAuthStatus).toHaveBeenCalledTimes(1)

    Object.assign(deviceAuth, { ready: false, checking: false })
    vi.mocked(deviceApi.getDeviceAuthStatus).mockResolvedValueOnce({ loopback: true, paired: false } as never)
    await initDeviceAuth()
    expect(pairingUtil.clearDeviceToken).toHaveBeenCalledTimes(1)
    expect(deviceAuth.loopback).toBe(true)

    Object.assign(deviceAuth, { ready: false, checking: false })
    vi.mocked(deviceApi.getDeviceAuthStatus).mockRejectedValueOnce(new Error('offline'))
    await initDeviceAuth()
    expect(deviceAuth).toMatchObject({ ready: true, error: 'offline', loopback: false, paired: false })
  })

  it('completePairing 校验配对码、成功保存并清理 URL、失败提示', async () => {
    vi.mocked(pairingUtil.isValidPairCode).mockReturnValue(false)
    expect(await completePairing('bad', '')).toBe(false)
    expect(deviceAuth.error).toContain('请输入正确的配对码')

    vi.mocked(pairingUtil.isValidPairCode).mockReturnValue(true)
    vi.mocked(deviceApi.pairDevice).mockResolvedValueOnce({ token: 't1', deviceId: 'd1', deviceName: '平板' } as never)
    expect(await completePairing(' 12345678 ', '  ')).toBe(true)
    expect(deviceApi.pairDevice).toHaveBeenCalledWith('12345678', '手机/平板')
    expect(pairingUtil.saveDeviceToken).toHaveBeenCalledWith('t1')
    expect(deviceAuth).toMatchObject({ paired: true, deviceId: 'd1', deviceName: '平板' })
    expect(winEnv.win.history.replaceState).toHaveBeenCalledWith(null, '', 'https://127.0.0.1:8443/login')

    vi.mocked(deviceApi.pairDevice).mockRejectedValueOnce(new Error('expired'))
    expect(await completePairing('12345678', '手机')).toBe(false)
    expect(deviceAuth.error).toBe('expired')
    expect(await createPairingCodeForDisplay()).toBeUndefined()
    expect(deviceApi.createDevicePairingCode).toHaveBeenCalled()
  })

  it('refresh/revoke 单设备与全部失效/40101 门禁/状态判断', async () => {
    vi.mocked(deviceApi.listPairedDevices).mockResolvedValueOnce([{ id: 'd1' }] as never)
    await refreshPairedDevices()
    expect(deviceAuth.devices).toEqual([{ id: 'd1' }])
    vi.mocked(deviceApi.listPairedDevices).mockRejectedValueOnce(new Error('net'))
    await refreshPairedDevices()
    expect(deviceAuth.error).toBe('net')

    Object.assign(deviceAuth, { deviceId: 'd1', paired: true, deviceName: '手机' })
    vi.mocked(deviceApi.revokePairedDevice).mockResolvedValueOnce([] as never)
    expect(await revokeDeviceById('d1')).toBe(true)
    expect(pairingUtil.clearDeviceToken).toHaveBeenCalled()
    expect(deviceAuth.paired).toBe(false)
    expect(deviceAuth.deviceId).toBeNull()
    Object.assign(deviceAuth, { deviceId: 'd2', paired: true })
    vi.mocked(deviceApi.revokePairedDevice).mockResolvedValueOnce([] as never)
    expect(await revokeDeviceById('d9')).toBe(true)
    expect(deviceAuth.paired).toBe(true)
    vi.mocked(deviceApi.revokePairedDevice).mockRejectedValueOnce(new Error('fail'))
    expect(await revokeDeviceById('d2')).toBe(false)
    expect(deviceAuth.error).toBe('fail')

    vi.mocked(deviceApi.revokeAllPairedDevices).mockResolvedValueOnce({ revoked: 2, devices: [] } as never)
    Object.assign(deviceAuth, { loopback: false, paired: true, deviceId: 'd1', deviceName: 'x' })
    expect(await revokeAllDevices(false)).toBe(2)
    expect(deviceAuth.paired).toBe(false)
    vi.mocked(deviceApi.revokeAllPairedDevices).mockResolvedValueOnce({ revoked: 1, devices: [] } as never)
    Object.assign(deviceAuth, { loopback: true, paired: true, deviceId: 'd1', deviceName: 'x' })
    await revokeAllDevices(false)
    expect(deviceAuth.paired).toBe(true)
    vi.mocked(deviceApi.revokeAllPairedDevices).mockResolvedValueOnce({ revoked: 1, devices: [] } as never)
    await revokeAllDevices(true)
    vi.mocked(deviceApi.revokeAllPairedDevices).mockRejectedValueOnce(new Error('boom'))
    expect(await revokeAllDevices(true)).toBe(-1)
    expect(deviceAuth.error).toBe('boom')

    deviceAuth.ready = true
    deviceAuth.loopback = true
    handleDeviceUnauthorized()
    expect(deviceAuth.paired).toBe(true)
    deviceAuth.loopback = false
    deviceAuth.paired = true
    deviceAuth.notice = ''
    handleDeviceUnauthorized()
    expect(deviceAuth.paired).toBe(false)
    expect(deviceAuth.notice).toContain('设备凭证已失效')
    deviceAuth.ready = true
    vi.mocked(pairingUtil.shouldShowPairGate).mockReturnValueOnce(true)
    expect(deviceAuthGateVisible()).toBe(true)
    expect(currentDeviceToken()).toBe('token-old')
  })

describe('useLlmUsage', () => {
  const usageVO = {
    summary: { totalTokens: 100, promptTokens: 60, completionTokens: 40, cacheHitTokens: 0, calls: 1, unreportedCalls: 0 },
    buckets: [
      { key: 'd1', label: '12月20日', totalTokens: 20 },
      { key: 'd2', label: '12月21日', totalTokens: 100 },
      { key: 'd3', label: '12月22日', totalTokens: 50 },
    ],
    providers: [{ provider: 'deepseek' }],
    models: [{ provider: 'deepseek', model: 'm1' }, { provider: 'openai', model: 'm2' }],
    from: '2026-12-20 00:00:00',
    to: '2026-12-22 23:59:59',
    granularity: 'day',
  }

  it('加载/范围切换/提供商过滤/异常提示', async () => {
    vi.mocked(getLlmUsage).mockResolvedValue(usageVO as never)
    const api = useLlmUsage()
    await api.loadLlmUsage()
    expect(getLlmUsage).toHaveBeenCalledWith({ range: '7d' })
    expect(api.llmUsage.value).toEqual(usageVO)
    expect(api.llmUsageMax.value).toBe(100)
    expect(api.llmUsageModels.value).toHaveLength(2)
    api.toggleLlmUsageProvider('deepseek')
    expect(api.llmUsageModels.value).toHaveLength(1)
    api.toggleLlmUsageProvider('deepseek')
    expect(api.llmUsageProvider.value).toBe('all')

    api.llmUsageProvider.value = 'missing'
    await api.loadLlmUsage()
    expect(api.llmUsageProvider.value).toBe('all')

    const custom = useLlmUsage()
    custom.llmUsageFrom.value = ''
    custom.llmUsageRange.value = 'custom'
    await custom.loadLlmUsage()
    expect(getLlmUsage).toHaveBeenCalledTimes(2)
    custom.setLlmUsageRange('custom')
    expect(custom.llmUsageFrom.value).toMatch(/^\d{4}-\d{2}-\d{2}$/)
    expect(custom.llmUsageTo.value).toMatch(/^\d{4}-\d{2}-\d{2}$/)
    await flushMicrotasks()
    expect(getLlmUsage).toHaveBeenCalledWith({ from: custom.llmUsageFrom.value, to: custom.llmUsageTo.value })

    vi.mocked(getLlmUsage).mockRejectedValueOnce(new Error('usage fail'))
    await api.loadLlmUsage()
    expect(msg.error).toHaveBeenCalledWith('usage fail')
  })

  it('标签/Token 格式化/占比/柱高/桶标签/日期范围文案', () => {
    const api = useLlmUsage()
    expect(api.fmtUsageTokens(0)).toBe('0')
    expect(api.fmtUsageTokens(-5)).toBe('0')
    expect(api.fmtUsageTokens(999)).toBe('999')
    expect(api.fmtUsageTokens(1500)).toBe('1.5K')
    expect(api.fmtUsageTokens(15000)).toBe('1.5 万')
    expect(api.fmtUsageTokens(2500000)).toBe('250 万')
    expect(api.fmtUsageTokens(200000000)).toBe('2 亿')
    expect(api.usageShare(25, 100)).toBe(25)
    expect(api.usageShare(0, 100)).toBe(0)
    expect(api.usageShare(10, 0)).toBe(0)
    expect(api.usageBarPct(0)).toBe(0)
    api.llmUsage.value = usageVO as never
    expect(api.usageBarPct(100)).toBe(100) // 最大桶=100%s
    api.llmUsage.value = null as never
    expect(api.usageBarPct(100)).toBe(10000)
    expect(api.usageBucketLabel(0)).toBe('')
    api.llmUsage.value = { ...usageVO, from: '2026-12-20 00:00:00', to: 'not-a-date' } as never
    expect(api.llmUsageRangeLabel.value).toBe('')
    api.llmUsage.value = usageVO as never
    expect(api.llmUsageRangeLabel.value).toBe('12月20日 - 12月22日')
    expect(api.usageBucketLabel(0)).toBe('12月20日')
    expect(api.usageBucketLabel(1)).toBe('12月21日')
    expect(api.usageBucketLabel(2)).toBe('12月22日')
    api.llmUsage.value = null as never
    expect(api.llmUsageRangeLabel.value).toBe('')
    expect(api.usageBucketLabel(0)).toBe('')
    expect(api.llmUsageModels.value).toEqual([])
  })
})

function setupRolePicker() {
    const providers = ref([
      {
        id: 1, name: 'DeepSeek', preset: 'deepseek',
        models: [
          { id: 11, kind: 'llm', model: 'deepseek-chat' },
          { id: 12, kind: 'asr', model: 'deepseek-asr' },
          { id: 13, kind: 'llm', model: null },
        ],
      },
      { id: 2, name: 'Local', preset: 'local', models: [{ id: 21, kind: 'asr', model: null }] },
      { id: 3, name: 'Empty', preset: 'generic', models: [] },
    ])
    const roles = ref({ llm: 11, chat: null, asr: 21 } as { llm: number | null; chat: number | null; asr: number | null })
    const modelById = computed(() => new Map<number, { model: unknown; provider: unknown }>([
      [11, { model: providers.value[0].models[0], provider: providers.value[0] }],
      [21, { model: providers.value[1].models[0], provider: providers.value[1] }],
    ]))
    const loadProviders = vi.fn().mockResolvedValue(undefined)
    const clearModelSelection = vi.fn()
    const api = useRolePicker({
      providers: providers as never,
      roles: roles as never,
      modelById: modelById as never,
      loadProviders,
      clearModelSelection,
    } as never)
    return { api, providers, roles, loadProviders, clearModelSelection }
  }

  it('分组/搜索/选中当前供应商/打开与选择弹层', () => {
    const { api, providers, roles } = setupRolePicker()
    api.roleDialog.role = 'llm'
    expect(api.roleDialogTitle.value).toBe('文本生成')
    expect(api.roleGroups.value.map((g: { provider: { id: number } }) => g.provider.id)).toEqual([1])
    api.roleDialog.query = 'deepseek'
    expect(api.roleGroups.value[0].models).toHaveLength(2)
    api.roleDialog.query = '默认'
    expect(api.roleGroups.value[0].models).toHaveLength(1)
    expect(api.roleGroups.value[0].models[0].id).toBe(13)
    expect(api.roleSelectedGroup.value?.provider.id).toBe(1)
    expect(api.roleCurrentProviderId.value).toBe(1)
    api.roleDialog.role = 'asr'
    expect(api.roleDialogTitle.value).toBe('语音识别')
    expect(api.roleCurrentProviderId.value).toBe(2)
    expect(api.roleProviderLogo(providers.value[0] as never)).toBe('logo-deepseek')

    api.openRolePicker('llm')
    expect(api.roleDialog).toMatchObject({ visible: true, role: 'llm', query: '', stage: 'providers', providerId: 1 })
    api.selectRoleProvider(providers.value[1] as never)
    expect(api.roleDialog.providerId).toBe(2)
    expect(api.roleDialog.stage).toBe('models')
    api.backToRoleProviders()
    expect(api.roleDialog.stage).toBe('providers')
    roles.value = { llm: null, chat: null, asr: null }
    api.openRolePicker('llm')
    expect(api.roleDialog.providerId).toBe(1)
    providers.value = []
    expect(api.roleGroups.value).toEqual([])
    expect(api.roleSelectedGroup.value).toBeNull()
  })

  it('chooseRoleModel / setModelAs 成功与失败', async () => {
    const { api, providers, loadProviders, clearModelSelection } = setupRolePicker()
    vi.mocked(setProviderRole).mockResolvedValueOnce(undefined as never)
    await api.chooseRoleModel(11)
    expect(setProviderRole).toHaveBeenCalledWith('llm', 11)
    expect(api.roleDialog.visible).toBe(false)
    expect(loadProviders).toHaveBeenCalled()
    expect(clearModelSelection).toHaveBeenCalled()
    expect(msg.success).toHaveBeenCalledWith('已更新用途')

    vi.mocked(setProviderRole).mockRejectedValueOnce(new Error('role fail'))
    await api.chooseRoleModel(null)
    expect(msg.error).toHaveBeenCalledWith('role fail')

    vi.mocked(setProviderRole).mockResolvedValueOnce(undefined as never)
    await api.setModelAs(providers.value[0].models[0] as never, 'chat')
    expect(msg.success).toHaveBeenCalledWith(expect.stringContaining('助手对话'))
    vi.mocked(setProviderRole).mockRejectedValueOnce(new Error('set fail'))
    await api.setModelAs(providers.value[0].models[0] as never, 'asr')
    expect(msg.error).toHaveBeenCalledWith('set fail')
  })

const reloadAll = vi.fn().mockResolvedValue(undefined)
  const dicts = (status = 'ready') => [{ id: 1, kind: 'builtin', name: 'ECDICT', status, enabled: true }, { id: 2, kind: 'llm', name: 'LLM 词典', status: 'ready', enabled: false }] as never[]

  it('applyLoadedLearn 映射与 saveLearn 保存/失败', async () => {
    const api = useLearnSettings({ reloadAll })
    api.applyLoadedLearn({
      learnNativeLang: 'en', learnSecondLang: 'ja', summaryVideoLanguageDefault: true, translationAutoSync: true,
      learnRepeatCount: 3, learnRepeatPauseSec: 2, learnPauseHidden: true,
      learnPronVoice: 'uk', learnChunkHints: false, learnSentIpa: true, learnVocabAutoPron: true,
      dictProvider: 'youdao', hasYoudao: true, hasBaidu: false,
    })
    expect(api.learn).toMatchObject({
      nativeLang: 'en', secondLang: 'ja', summaryVideoLanguageDefault: true, translationAutoSync: true,
      repeatCount: 3, repeatPauseSec: 2, pauseHidden: true, pronVoice: 'uk',
      chunkHints: false, sentIpa: true, vocabAutoPron: true,
    })
    expect(api.dict).toMatchObject({ provider: 'youdao', hasYoudao: true, hasBaidu: false })
    // 存量异常（第二语言缺失/与第一语言相同）回退为与第一语言不同的默认值
    api.applyLoadedLearn({ learnNativeLang: 'zh', learnSecondLang: 'zh' })
    expect(api.learn.secondLang).toBe('en')
    api.applyLoadedLearn({ learnNativeLang: 'en', learnSecondLang: null, translationAutoSync: true })
    expect(api.learn.secondLang).toBe('zh')
    expect(applyLearnPrefs).toHaveBeenCalled()

    vi.mocked(settingsApi.saveSettings).mockResolvedValueOnce(undefined as never)
    await api.saveLearn()
    expect(settingsApi.saveSettings).toHaveBeenCalledWith(
      expect.objectContaining({ learnNativeLang: 'en', learnSecondLang: 'zh', summaryVideoLanguageDefault: false, translationAutoSync: true }),
    )
    expect(msg.success).toHaveBeenCalledWith('学习模式设置已保存')
    vi.mocked(settingsApi.saveSettings).mockRejectedValueOnce(new Error('save fail'))
    await api.saveLearn()
    expect(msg.error).toHaveBeenCalledWith('save fail')
  })

  it('词典库加载、轮询进度、各操作成功与失败分支', async () => {
    vi.useFakeTimers()
    const api = useLearnSettings({ reloadAll })
    vi.mocked(learnApi.listDicts).mockResolvedValueOnce(dicts('building'))
    await api.loadDicts()
    expect(api.dictsLoading.value).toBe(false)
    expect(api.builtinDict.value?.name).toBe('ECDICT')
    expect(api.llmDict.value?.name).toBe('LLM 词典')
    vi.advanceTimersByTime(3000)
    await flushMicrotasks()
    expect(learnApi.listDicts).toHaveBeenCalledTimes(2)
    vi.mocked(learnApi.listDicts).mockResolvedValueOnce(dicts('ready'))
    vi.advanceTimersByTime(3000)
    await flushMicrotasks()
    expect(learnApi.listDicts).toHaveBeenCalledTimes(3)
    vueHooks.unmounted.forEach((fn) => fn())

    vi.mocked(learnApi.listDicts).mockRejectedValueOnce(new Error('dict fail'))
    await api.loadDicts()
    expect(msg.error).toHaveBeenCalledWith('dict fail')

    vi.mocked(learnApi.downloadBuiltinDict).mockResolvedValueOnce(undefined as never)
    vi.mocked(learnApi.listDicts).mockResolvedValue(dicts('ready'))
    await api.onDownloadBuiltin()
    expect(msg.success).toHaveBeenCalledWith(expect.stringContaining('内置词典开始下载'))

    vi.mocked(learnApi.generateLlmDict).mockResolvedValueOnce(undefined as never)
    await api.onGenerateLlmDict()
    expect(msg.success).toHaveBeenCalledWith(expect.stringContaining('LLM 英汉词典开始生成'))

    vi.mocked(learnApi.uploadDict).mockResolvedValueOnce({ name: '自定义', wordCount: 10 } as never)
    await api.onUploadDict({ file: { name: 'd.zip' } as File })
    expect(msg.success).toHaveBeenCalledWith('词典「自定义」导入完成（10 词）')
    api.dictUploading.value = true
    await api.onUploadDict({ file: { name: 'd.zip' } as File })
    expect(learnApi.uploadDict).toHaveBeenCalledTimes(1)
    api.dictUploading.value = false
    vi.mocked(learnApi.uploadDict).mockRejectedValueOnce(new Error('up fail'))
    await api.onUploadDict({ file: { name: 'd.zip' } as File })
    expect(msg.error).toHaveBeenCalledWith('up fail')

    const d = { id: 1, kind: 'builtin', name: 'ECDICT', status: 'ready', enabled: true } as never
    vi.mocked(learnApi.setDictEnabled).mockResolvedValueOnce(undefined as never)
    await api.onDictEnabled(d, false)
    expect((d as { enabled: boolean }).enabled).toBe(false)
    vi.mocked(learnApi.setDictEnabled).mockRejectedValueOnce(new Error('toggle fail'))
    await api.onDictEnabled(d, true)
    expect(msg.error).toHaveBeenCalledWith('toggle fail')

    vi.mocked(learnApi.setDictDefault).mockResolvedValueOnce(undefined as never)
    await api.onDictDefault(d)
    expect(msg.success).toHaveBeenCalledWith('已将「ECDICT」设为默认词典')
    vi.mocked(learnApi.setDictDefault).mockRejectedValueOnce(new Error('def fail'))
    await api.onDictDefault(d)
    expect(msg.error).toHaveBeenCalledWith('def fail')

    box.confirm.mockResolvedValueOnce('confirm')
    vi.mocked(learnApi.deleteDict).mockResolvedValueOnce(undefined as never)
    await api.onDictDelete(d)
    expect(learnApi.deleteDict).toHaveBeenCalledWith(1)
    box.confirm.mockRejectedValueOnce(new Error('cancel'))
    await api.onDictDelete(d)
    expect(learnApi.deleteDict).toHaveBeenCalledTimes(1)
    box.confirm.mockResolvedValueOnce('confirm')
    vi.mocked(learnApi.deleteDict).mockRejectedValueOnce(new Error('del fail'))
    await api.onDictDelete(d)
    expect(msg.error).toHaveBeenCalledWith('del fail')
  })

  it('查词来源与密钥保存/清除/测试查词', async () => {
    const api = useLearnSettings({ reloadAll })
    vi.mocked(settingsApi.saveSettings).mockResolvedValue(undefined as never)
    api.dict.provider = 'baidu'
    await api.saveDictProvider()
    expect(msg.success).toHaveBeenCalledWith('查词来源已保存')
    api.dict.youdaoKey = ' key '
    api.dict.youdaoSecret = 'sec'
    await api.saveYoudaoDict()
    expect(api.dict.youdaoSecret).toBe('')
    expect(reloadAll).toHaveBeenCalled()
    await api.clearYoudaoDict()
    api.dict.baiduAppId = ' id '
    api.dict.baiduSecret = 'sec'
    await api.saveBaiduDict()
    expect(api.dict.baiduSecret).toBe('')
    await api.clearBaiduDict()
    expect(settingsApi.saveSettings).toHaveBeenCalledWith({ clearBaidu: true })
    vi.mocked(settingsApi.saveSettings).mockRejectedValueOnce(new Error('key fail'))
    await api.saveYoudaoDict()
    expect(msg.error).toHaveBeenCalledWith('key fail')

    vi.mocked(learnApi.lookupWord).mockResolvedValueOnce({ word: 'meaning', senses: [{ pos: 'n.', def: '意思' }] } as never)
    await api.testDict()
    expect(api.dictTestResult.value).toEqual({ ok: true, msg: '「meaning」：n. 意思' })
    vi.mocked(learnApi.lookupWord).mockResolvedValueOnce({ word: 'x', senses: [] } as never)
    await api.testDict()
    expect(api.dictTestResult.value).toEqual({ ok: true, msg: '「x」：（无释义）' })
    vi.mocked(learnApi.lookupWord).mockRejectedValueOnce(new Error('lookup fail'))
    await api.testDict()
    expect(api.dictTestResult.value).toEqual({ ok: false, msg: 'lookup fail' })
    expect(api.dictTesting.value).toBe(false)
  })

const card = (over: Record<string, unknown> = {}) => ({
    platform: 'bilibili', name: 'B站', has: true, expiresAt: null, checkedAt: null, checkOk: null, expireNote: '', ...over,
  }) as never

  it('状态/日期格式化/卡片加载/导入/元数据/自检/删除', async () => {
    const api = useCookieSettings()
    expect(api.ckState(card({ has: false }))).toBe('unsaved')
    expect(api.ckStateLabel(card({ has: false }))).toBe('未保存')
    expect(api.ckState(card({ expiresAt: '2000-01-01T00:00:00' }))).toBe('expired')
    expect(api.ckState(card({ checkedAt: '2026-12-01T00:00:00', checkOk: false }))).toBe('invalid')
    expect(api.ckState(card())).toBe('ok')
    expect(api.ckStateLabel(card())).toBe('正常')
    expect(api.fmtDateTime(null)).toBe('')
    expect(api.fmtDateTime('bad')).toBe('')
    expect(api.fmtDateTime('2026-12-28T09:05:00')).toBe('2026-12-28 09:05')
    expect(api.fmtDay(null)).toBe('')
    expect(api.fmtDay('bad')).toBe('')
    expect(api.fmtDay('2026-12-28T09:05:00')).toBe('2026-12-28')

    vi.mocked(settingsApi.getCookieCards).mockResolvedValueOnce([card()] as never)
    await api.loadCookieCards()
    expect(api.cookieCards.value).toHaveLength(1)
    vi.mocked(settingsApi.getCookieCards).mockRejectedValueOnce(new Error('x'))
    await api.loadCookieCards()
    expect(api.cookieCards.value).toEqual([])

    api.openImport(card({ expiresAt: '2026-12-30T00:00:00', expireNote: '备注' }))
    expect(api.importVisible.value).toBe(true)
    expect(api.importExpires.value).toBe('2026-12-30')
    await api.confirmImport()
    expect(settingsApi.saveSettings).not.toHaveBeenCalled()
    api.importText.value = ' SESSDATA=1 '
    vi.mocked(settingsApi.saveSettings).mockResolvedValueOnce(undefined as never)
    vi.mocked(settingsApi.saveCookieMeta).mockResolvedValueOnce(undefined as never)
    await api.confirmImport()
    expect(settingsApi.saveSettings).toHaveBeenCalledWith({ bilibiliCookie: 'SESSDATA=1' })
    expect(settingsApi.saveCookieMeta).toHaveBeenCalledWith('bilibili', { expiresAt: '2026-12-30', expireNote: '备注' })
    expect(api.importVisible.value).toBe(false)
    api.openImport(card())
    api.importText.value = 'x'
    vi.mocked(settingsApi.saveSettings).mockRejectedValueOnce(new Error('imp fail'))
    await api.confirmImport()
    expect(msg.error).toHaveBeenCalledWith('imp fail')

    api.openMeta(card({ expiresAt: '2026-12-30T00:00:00', expireNote: 'n' }))
    expect(api.metaVisible.value).toBe(true)
    vi.mocked(settingsApi.saveCookieMeta).mockResolvedValueOnce(undefined as never)
    await api.confirmMeta()
    expect(api.metaVisible.value).toBe(false)
    expect(msg.success).toHaveBeenCalledWith('已保存')

    vi.mocked(settingsApi.checkCookie).mockResolvedValueOnce({ ok: true, msg: '有效' } as never)
    await api.doCheck(card())
    expect(msg.success).toHaveBeenCalledWith('有效')
    vi.mocked(settingsApi.checkCookie).mockResolvedValueOnce({ ok: false, msg: '失效' } as never)
    await api.doCheck(card())
    expect(msg.warning).toHaveBeenCalledWith('失效')
    api.checkingId.value = 'busy'
    await api.doCheck(card())
    expect(settingsApi.checkCookie).toHaveBeenCalledTimes(2)
    api.checkingId.value = ''
    vi.mocked(settingsApi.checkCookie).mockRejectedValueOnce(new Error('chk fail'))
    await api.doCheck(card())
    expect(msg.error).toHaveBeenCalledWith('chk fail')

    box.confirm.mockResolvedValueOnce('confirm')
    vi.mocked(settingsApi.saveSettings).mockResolvedValueOnce(undefined as never)
    await api.removeCookie(card())
    expect(settingsApi.saveSettings).toHaveBeenCalledWith({ clearBilibiliCookie: true })
    box.confirm.mockRejectedValueOnce(new Error('cancel'))
    await api.removeCookie(card())
    box.confirm.mockResolvedValueOnce('confirm')
    vi.mocked(settingsApi.saveSettings).mockRejectedValueOnce(new Error('rm fail'))
    await api.removeCookie(card())
    expect(msg.error).toHaveBeenCalledWith('rm fail')
  })

  it('扫码登录打开/轮询确认/关闭清理定时器', async () => {
    vi.useFakeTimers()
    const api = useCookieSettings()
    vi.mocked(settingsApi.startCookieQr).mockResolvedValueOnce({ ticket: 'tk', qrContent: 'https://qr' } as never)
    vi.mocked(settingsApi.pollCookieQr).mockResolvedValueOnce({ state: 'waiting', msg: '等待' } as never)
    await api.openQr(card())
    expect(api.qrVisible.value).toBe(true)
    expect(api.qrImg.value).toBe('data:image/png;base64,qq')
    expect(api.qrStateText.value).toBe('等待扫码…')
    await vi.advanceTimersByTimeAsync(1500)
    expect(api.qrStateText.value).toBe('等待')
    vi.mocked(settingsApi.pollCookieQr).mockResolvedValueOnce({ state: 'confirmed', msg: '成功' } as never)
    await vi.advanceTimersByTimeAsync(1500)
    expect(msg.success).toHaveBeenCalledWith('成功')
    await vi.advanceTimersByTimeAsync(900)
    expect(api.qrVisible.value).toBe(false)
    vi.mocked(settingsApi.startCookieQr).mockRejectedValueOnce(new Error('qr fail'))
    await api.openQr(card())
    expect(api.qrStateText.value).toBe('qr fail')
  })

describe('useShortcutSettings', () => {
  it('分组/录制按键/清除/让位提示/恢复默认/自定义判断', async () => {
    const api = useShortcutSettings()
    expect(api.shortcutGroups.value.map((g: { name: string }) => g.name)).toContain('播放控制')
    expect(api.shortcutGroups.value.reduce((n: number, g: { items: unknown[] }) => n + g.items.length, 0)).toBeGreaterThan(5)
    expect(api.isCustomBinding('playPause')).toBe(false)

    api.startKeyRecord('playPause')
    await nextTick()
    expect(api.recordingKeyId.value).toBe('playPause')
    const handler = () => [...(winEnv.listeners.get('keydown') ?? [])]
    let kbHandler = handler()[0] as unknown as (e: KeyboardEvent) => void
    expect(typeof kbHandler).toBe('function')
    const ev = (over: Record<string, unknown>) => ({
      key: 'a', code: 'KeyA', ctrlKey: false, altKey: false, shiftKey: false, metaKey: false,
      preventDefault: vi.fn(), stopPropagation: vi.fn(), ...over,
    }) as unknown as KeyboardEvent
    kbHandler(ev({ key: 'Escape' }))
    expect(api.recordingKeyId.value).toBeNull()

    api.startKeyRecord('playPause')
    await nextTick()
    kbHandler = handler()[0] as unknown as (e: KeyboardEvent) => void
    kbHandler(ev({ key: 'Control', code: 'ControlLeft', ctrlKey: true }))
    expect(api.recordingKeyId.value).toBe('playPause')
    kbHandler(ev({ key: 'k', code: 'KeyK', ctrlKey: true }))
    expect(api.recordingKeyId.value).toBeNull()
    expect(api.isCustomBinding('playPause')).toBe(true)
    expect(msg.success).toHaveBeenCalledWith('已设置 Ctrl + K')

    api.startKeyRecord('repeatOne')
    await nextTick()
    kbHandler = handler()[0] as unknown as (e: KeyboardEvent) => void
    kbHandler(ev({ key: 'k', code: 'KeyK', ctrlKey: true }))
    expect(msg.success).toHaveBeenCalledWith(expect.stringContaining('原按键已让位'))

    api.startKeyRecord('playPause')
    await nextTick()
    kbHandler = handler()[0] as unknown as (e: KeyboardEvent) => void
    kbHandler(ev({ key: 'Delete', code: 'Delete' }))
    expect(api.recordingKeyId.value).toBeNull()
    expect(msg.success).toHaveBeenCalledWith(expect.stringContaining('已清除该快捷键'))
    api.onResetAllKeys()
    expect(api.isCustomBinding('playPause')).toBe(false)
    vueHooks.unmounted.forEach((fn) => fn())
  })
})

const mem = (id: number, content = 'c') => ({ id, scope: 'global', content, title: 't', tags: null }) as never

  it('资料草稿加载/人设/名称/推荐问题保存与重置/边界', async () => {
    vi.useFakeTimers()
    const api = useAiProfileSettings()
    api.applyLoadedProfile({ aiPersona: 'p', aiName: 'Bot', aiSuggestions: ['a', 'b'] })
    expect(api.personaDraft.value).toBe('p')
    expect(api.aiNameDraft.value).toBe('Bot')
    expect(api.aiSuggestionsDraft.value).toEqual(['a', 'b'])
    api.applyLoadedProfile({})
    expect(api.aiNameDraft.value).toBe('Vino')
    expect(api.aiSuggestionsDraft.value).toHaveLength(1)

    vi.mocked(settingsApi.saveSettings).mockResolvedValue(undefined as never)
    api.personaDraft.value = '  new persona '
    await api.savePersona()
    expect(settingsApi.saveSettings).toHaveBeenCalledWith({ aiPersona: 'new persona' })
    expect(api.aiPersona.value).toBe('new persona')
    expect(api.personaSavedHint.value).toBe('已保存（新对话立即生效）')
    vi.advanceTimersByTime(3000)
    expect(api.personaSavedHint.value).toBe('')

    await api.resetPersona()
    expect(api.personaDraft.value).toBe('')
    vi.mocked(settingsApi.saveSettings).mockRejectedValueOnce(new Error('p fail'))
    await api.savePersona()
    expect(msg.error).toHaveBeenCalledWith('p fail')

    api.aiNameDraft.value = '   '
    await api.saveAiName()
    expect(settingsApi.saveSettings).toHaveBeenCalledWith({ aiName: 'Vino' })
    await api.resetAiName()
    api.aiSuggestionsDraft.value = [' x ', '', 'y']
    await api.saveAiSuggestions()
    expect(settingsApi.saveSettings).toHaveBeenCalledWith({ aiSuggestions: ['x', 'y'] })
    await api.resetAiSuggestions()
    expect(api.aiSuggestionsDraft.value).toHaveLength(1)

    api.aiSuggestionsDraft.value = Array.from({ length: 20 }, (_, i) => `q${i}`)
    api.addAiSuggestion()
    expect(msg.warning).toHaveBeenCalledWith('最多 20 条推荐问题')
    api.removeAiSuggestion(0)
    expect(api.aiSuggestionsDraft.value).toHaveLength(19)
    vi.mocked(settingsApi.saveSettings).mockRejectedValueOnce(new Error('s fail'))
    await api.saveAiSuggestions()
    expect(msg.error).toHaveBeenCalledWith('s fail')
  })

  it('记忆列表加载/删除/清空/编辑/作用域标签', async () => {
    const api = useAiProfileSettings()
    expect(api.memScopeLabel('global')).toBe('全局')
    expect(api.memScopeLabel('task:7')).toBe('视频 7')
    expect(api.memScopeLabel('page:/x')).toBe('页面 /x')
    expect(api.memScopeLabel('topic:t')).toBe('主题 t')
    expect(api.memScopeLabel('raw')).toBe('raw')

    vi.mocked(memoryApi.listMemories).mockResolvedValueOnce([mem(1), mem(2)] as never)
    await api.loadMemories()
    expect(api.memories.value).toHaveLength(2)
    vi.mocked(memoryApi.listMemories).mockRejectedValueOnce(new Error('mem fail'))
    await api.loadMemories()
    expect(msg.error).toHaveBeenCalledWith('mem fail')

    vi.mocked(memoryApi.deleteMemory).mockResolvedValueOnce(undefined as never)
    await api.removeMemory(api.memories.value[0])
    expect(api.memories.value.map((m: { id: number }) => m.id)).toEqual([2])
    vi.mocked(memoryApi.deleteMemory).mockRejectedValueOnce(new Error('del fail'))
    await api.removeMemory(api.memories.value[0])
    expect(msg.error).toHaveBeenCalledWith('del fail')

    box.confirm.mockResolvedValueOnce('ok')
    vi.mocked(memoryApi.clearMemories).mockResolvedValueOnce(0 as never)
    await api.clearAllMemories()
    expect(api.memories.value).toEqual([])
    expect(msg.success).toHaveBeenCalledWith('已清空全部记忆')
    box.confirm.mockRejectedValueOnce(new Error('cancel'))
    await api.clearAllMemories()

    box.prompt.mockResolvedValueOnce({ value: ' new ' })
    vi.mocked(memoryApi.updateMemory).mockResolvedValueOnce(mem(2, 'new') as never)
    api.memories.value = [mem(2, 'old')]
    await api.editMemory(api.memories.value[0])
    expect(memoryApi.updateMemory).toHaveBeenCalledWith(2, { content: 'new' })
    expect(api.memories.value[0].content).toBe('new')
    box.prompt.mockRejectedValueOnce(new Error('cancel'))
    await api.editMemory(api.memories.value[0])
    vi.mocked(box.prompt).mockResolvedValueOnce({ value: 'x' })
    vi.mocked(memoryApi.updateMemory).mockResolvedValueOnce(mem(99, 'x') as never)
    await api.editMemory({ id: 99 } as never)
  })