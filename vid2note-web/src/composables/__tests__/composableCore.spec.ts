import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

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
vi.mock('element-plus', () => ({
  ElMessage: msg,
  ElMessageBox: { confirm: vi.fn().mockResolvedValue('confirm'), prompt: vi.fn() },
}))
vi.mock('@/api/settings', () => ({ getSettings: vi.fn(), saveSettings: vi.fn() }))
vi.mock('@/api/tasks', () => ({ getNote: vi.fn(), retryTask: vi.fn() }))
vi.mock('@/utils/clipboard', () => ({ copyText: vi.fn() }))

import { computed, ref } from 'vue'
import { getSettings, saveSettings } from '@/api/settings'
import { getNote, retryTask } from '@/api/tasks'
import { copyText } from '@/utils/clipboard'
import type { TaskVO } from '@/api/types'
import { ROLE_META, modelText } from '../providerMeta'
import {
  CHAT_TS_TOKEN,
  chatSeek,
  fmtChatTs,
  getChatContext,
  parseChatTs,
  registerChatContext,
  registerChatSeek,
  unregisterChatContext,
  unregisterChatSeek,
} from '../chatContext'
import { useFollowSeenTracker } from '../useFollowSeenTracker'
import { useFollowBubbles } from '../useFollowBubbles'
import { copyTaskSummary, continueTask } from '../useTaskQuickActions'
import { useBatchRetry } from '../useBatchRetry'
import { useSummaryToggle } from '../useSummaryToggle'

const taskOf = (p: Partial<TaskVO>): TaskVO => ({ id: 1, status: 'FAILED', hasCues: false, ...p } as TaskVO)

beforeEach(() => {
  vi.clearAllMocks()
  vueHooks.mounted.length = 0
  vueHooks.unmounted.length = 0
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('providerMeta', () => {
  it('用途元数据覆盖三类用途，模型名按优先级回退预设文案', () => {
    expect(ROLE_META.map((r) => r.role)).toEqual(['llm', 'chat', 'asr'])
    const m = (model: string | null) => ({ id: 1, model } as never)
    const p = (preset: string) => ({ preset } as never)
    expect(modelText(m('gpt-x'), p('local'))).toBe('gpt-x')
    expect(modelText(m(null), p('local'))).toBe('本地转写（FunASR）')
    expect(modelText(m(''), p('volcano'))).toBe('豆包语音识别')
    expect(modelText(m(null), p('generic'))).toBe('默认模型')
  })
})

describe('chatContext', () => {
  it('上下文提供者注册/异常兜底/注销只清当前提供者', () => {
    const a = () => ({ page: 'note' as const, data: { n: 1 } })
    const b = () => ({ page: 'workbench' as const, data: { n: 2 } })
    registerChatContext(a)
    expect(getChatContext()).toEqual({ page: 'note', data: { n: 1 } })
    unregisterChatContext(b)
    expect(getChatContext()).toEqual({ page: 'note', data: { n: 1 } })
    unregisterChatContext(a)
    expect(getChatContext()).toBeNull()
    registerChatContext(() => { throw new Error('provider boom') })
    expect(getChatContext()).toBeNull()
  })

  it('seek 处理器仅当前注册者生效，异常吞掉', () => {
    const seek = vi.fn()
    const other = vi.fn()
    registerChatSeek(seek)
    chatSeek(12)
    expect(seek).toHaveBeenCalledWith(12)
    unregisterChatSeek(other)
    chatSeek(13)
    expect(seek).toHaveBeenCalledTimes(2)
    unregisterChatSeek(seek)
    chatSeek(14)
    expect(seek).toHaveBeenCalledTimes(2)
    registerChatSeek(() => { throw new Error('seek boom') })
    expect(() => chatSeek(15)).not.toThrow()
  })

  it('时间戳格式化与解析：hh:mm:ss / mm:ss、非法输入 NaN、时间戳正则存在', () => {
    expect(fmtChatTs(0)).toBe('0:00')
    expect(fmtChatTs(-5)).toBe('0:00')
    expect(fmtChatTs(75.9)).toBe('1:15')
    expect(fmtChatTs(3661)).toBe('1:01:01')
    expect(parseChatTs('1:02')).toBe(62)
    expect(parseChatTs('1:02:03')).toBe(3723)
    expect(Number.isNaN(parseChatTs('a:b'))).toBe(true)
    expect(CHAT_TS_TOKEN).toBeInstanceOf(RegExp)
  })
})

describe('useFollowSeenTracker', () => {
  const entry = (id: number, state = 'new', viewedAt: string | null = null) => ({ id, state, viewedAt })

  it('只记录活跃页中的未读 new，flush 成功后本地同步并清空', async () => {
    let active = false
    let entries = [entry(1), entry(2, 'viewed', '2026-12-27T00:00:00'), entry(3)]
    const send = vi.fn().mockResolvedValue(undefined)
    const onMarked = vi.fn()
    const t = useFollowSeenTracker({
      enabled: () => true,
      isActive: () => active,
      getEntries: () => entries,
      send,
      onMarked,
    })
    t.record()
    await t.flush()
    expect(send).not.toHaveBeenCalled()
    active = true
    t.record()
    entries = [entry(4)]
    await t.flush()
    expect(send).toHaveBeenCalledWith([1, 3])
    expect(onMarked).toHaveBeenCalledWith([1, 3])
    await t.flush()
    expect(send).toHaveBeenCalledTimes(1)
  })

  it('上报失败把 ids 放回集合等下次重试；开关关闭不发送；reset 清空', async () => {
    let enabled = true
    let entries = [entry(7), entry(8)]
    const send = vi.fn().mockRejectedValueOnce(new Error('net')).mockResolvedValue(undefined)
    const t = useFollowSeenTracker({
      enabled: () => enabled,
      isActive: () => true,
      getEntries: () => entries,
      send,
    })
    t.record()
    await t.flush()
    expect(send).toHaveBeenCalledWith([7, 8])
    await t.flush()
    expect(send).toHaveBeenLastCalledWith([7, 8])
    entries = [entry(9)]
    t.record()
    enabled = false
    await t.flush()
    expect(send).toHaveBeenCalledTimes(2)
    t.reset()
    enabled = true
    await t.flush()
    expect(send).toHaveBeenCalledTimes(2)
  })

  it('并发 flush 被忽略，避免重复上报', async () => {
    const holder = { fn: null as (() => void) | null }
    const send = vi.fn(() => new Promise<void>((resolve) => { holder.fn = resolve }))
    const t = useFollowSeenTracker({
      enabled: () => true,
      isActive: () => true,
      getEntries: () => [entry(1)],
      send,
    })
    t.record()
    const first = t.flush()
    const second = t.flush()
    await second
    expect(send).toHaveBeenCalledTimes(1)
    holder.fn?.()
    await first
  })
})

describe('useFollowBubbles', () => {
  it('气泡创建/更新/自动移除（done 3.5s、error 6s）与卸载清理定时器', () => {
    vi.useFakeTimers()
    vi.stubGlobal('window', {
      setTimeout: (fn: () => void, ms: number) => setTimeout(fn, ms),
      clearTimeout: (t: number) => clearTimeout(t),
    })
    const b = useFollowBubbles()
    const id = b.pushBubble('检查中')
    expect(id).toBe(1)
    expect(b.opBubbles.value).toEqual([{ id: 1, text: '检查中', state: 'running' }])
    b.settleBubble(id, '完成', 'done')
    expect(b.opBubbles.value[0]).toMatchObject({ text: '完成', state: 'done' })
    vi.advanceTimersByTime(3499)
    expect(b.opBubbles.value).toHaveLength(1)
    vi.advanceTimersByTime(1)
    expect(b.opBubbles.value).toHaveLength(0)

    const errId = b.pushBubble('失败')
    b.settleBubble(errId, '失败', 'error')
    vi.advanceTimersByTime(5999)
    expect(b.opBubbles.value).toHaveLength(1)
    vi.advanceTimersByTime(1)
    expect(b.opBubbles.value).toHaveLength(0)

    b.showNewVideosBubble(0)
    expect(b.opBubbles.value).toHaveLength(0)
    b.showNewVideosBubble(3)
    expect(b.opBubbles.value[0]).toMatchObject({ text: '发现 3 个新视频', state: 'done' })
    b.removeBubble(999)
    b.removeBubble(b.opBubbles.value[0].id)
    expect(b.opBubbles.value).toHaveLength(0)
    const id2 = b.pushBubble('等待卸载')
    b.settleBubble(id2, 'x', 'done')
    vueHooks.unmounted.forEach((fn) => fn())
    expect(() => vi.advanceTimersByTime(5000)).not.toThrow()
  })
})

describe('useTaskQuickActions', () => {
  it('copyTaskSummary：无总结提示、复制成功/失败/异常各有反馈', async () => {
    const copy = vi.mocked(copyText)
    const note = vi.mocked(getNote)
    await copyTaskSummary(1)
    expect(msg.warning).toHaveBeenCalledWith('该任务还没有内容总结')
    expect(copy).not.toHaveBeenCalled()

    note.mockResolvedValueOnce({ summaryMd: '  # 总结  ' } as never)
    copy.mockResolvedValueOnce(true)
    await copyTaskSummary(1)
    expect(copy).toHaveBeenCalledWith('  # 总结  ')
    expect(msg.success).toHaveBeenCalledWith('已复制内容总结')

    note.mockResolvedValueOnce({ summaryMd: 'md' } as never)
    copy.mockResolvedValueOnce(false)
    await copyTaskSummary(1)
    expect(msg.error).toHaveBeenCalledWith('复制失败，请检查浏览器剪贴板权限')

    note.mockRejectedValueOnce(new Error('api down'))
    await copyTaskSummary(1)
    expect(msg.error).toHaveBeenCalledWith('api down')
  })

  it('continueTask：仅 FAILED 且无文稿时重试；成功/失败/无需继续分支', async () => {
    const retry = vi.mocked(retryTask)
    retry.mockResolvedValueOnce(undefined as never)
    expect(await continueTask(taskOf({ id: 5, status: 'FAILED', hasCues: false }))).toBe(true)
    expect(retry).toHaveBeenCalledWith(5)
    expect(msg.success).toHaveBeenCalledWith('已重新提交')

    expect(await continueTask(taskOf({ id: 6, status: 'FAILED', hasCues: true }))).toBe(false)
    expect(await continueTask(taskOf({ id: 7, status: 'DONE', hasCues: true }))).toBe(false)
    expect(retry).toHaveBeenCalledTimes(1)

    retry.mockRejectedValueOnce(new Error('retry boom'))
    expect(await continueTask(taskOf({ id: 8, status: 'FAILED', hasCues: false }))).toBe(false)
    expect(msg.error).toHaveBeenCalledWith('retry boom')
  })
})

describe('useBatchRetry', () => {
  const noteOf = (id: string, label: string, status: string) => ({
    id,
    label,
    task: { id: Number(id), status } as TaskVO,
  }) as never

  it('仅重试 FAILED 选中项，全部成功提示成功并刷新/退出批量', async () => {
    const retry = vi.mocked(retryTask)
    retry.mockResolvedValue(undefined as never)
    const batchSelNotes = computed(() => [noteOf('1', 'A', 'FAILED'), noteOf('2', 'B', 'DONE'), noteOf('3', 'C', 'FAILED')])
    const batchBusy = ref(false)
    const refresh = vi.fn().mockResolvedValue(undefined)
    const exitBatch = vi.fn()
    const api = useBatchRetry({ batchSelNotes, batchBusy, refresh, exitBatch })
    expect(api.batchRetryableNotes.value.map((x) => x.id)).toEqual(['1', '3'])
    await api.onBatchRetry()
    expect(retry).toHaveBeenCalledTimes(2)
    expect(refresh).toHaveBeenCalledTimes(1)
    expect(exitBatch).toHaveBeenCalledTimes(1)
    expect(batchBusy.value).toBe(false)
    expect(msg.success).toHaveBeenCalledWith(expect.stringContaining('已继续创建 2 个任务'))
  })

  it('部分失败汇总失败任务名；无选中或忙碌时不动', async () => {
    const retry = vi.mocked(retryTask)
    retry.mockResolvedValueOnce(undefined as never).mockRejectedValueOnce(new Error('x'))
    const list = ref([noteOf('1', 'A', 'FAILED'), noteOf('2', 'B', 'FAILED')])
    const batchSelNotes = computed(() => list.value)
    const batchBusy = ref(false)
    const refresh = vi.fn().mockResolvedValue(undefined)
    const exitBatch = vi.fn()
    const api = useBatchRetry({ batchSelNotes, batchBusy, refresh, exitBatch })
    await api.onBatchRetry()
    expect(msg.warning).toHaveBeenCalledWith('已继续创建 1 个任务，1 个失败：B')

    vi.clearAllMocks()
    batchBusy.value = false
    list.value = []
    await api.onBatchRetry()
    expect(retry).not.toHaveBeenCalled()
    list.value = [noteOf('3', 'C', 'FAILED')]
    batchBusy.value = true
    await api.onBatchRetry()
    expect(retry).not.toHaveBeenCalled()
  })
})

describe('useSummaryToggle', () => {
  it('refresh 读取 noSummary 取反；toggle 保存并更新，失败保留原值并提示', async () => {
    vi.mocked(getSettings).mockResolvedValueOnce({ noSummary: false } as never)
    vi.mocked(saveSettings).mockResolvedValueOnce(undefined as never)
    const api = useSummaryToggle()
    await api.refreshSummary()
    expect(api.summary.on).toBe(true)
    expect(api.summary.loaded).toBe(true)

    await api.toggleSummary()
    expect(saveSettings).toHaveBeenCalledWith({ noSummary: true })
    expect(api.summary.on).toBe(false)
    expect(msg.success).toHaveBeenCalledWith('总结已关闭（只生成文稿）')

    vi.mocked(saveSettings).mockRejectedValueOnce(new Error('disk full'))
    await api.toggleSummary()
    expect(api.summary.on).toBe(false)
    expect(msg.error).toHaveBeenCalledWith('disk full')

    vi.mocked(getSettings).mockRejectedValueOnce(new Error('net'))
    await api.refreshSummary()
    expect(api.summary.on).toBe(false)
  })
})