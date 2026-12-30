import { afterEach, describe, expect, it, vi } from 'vitest'
import type { GroupVO, TaskVO } from '@/api/types'
import {
  loadChannelSnapshot,
  loadCollectionSnapshot,
  loadWbSnapshot,
  loadWbTasksCache,
  saveChannelSnapshot,
  saveCollectionSnapshot,
  saveWbSnapshot,
  saveWbTasksCache,
  wbTaskQuerySig,
  wbTasksFingerprint,
} from '../wbSession'

const task = (id: number, p: Partial<TaskVO> = {}): TaskVO => ({
  id,
  taskType: 1,
  platform: 'bilibili',
  sourceUrl: null,
  title: `任务 ${id}`,
  status: 'DONE',
  progress: 100,
  boardOrder: id,
  groupId: null,
  createdAt: '2026-12-28T00:00:00',
  updatedAt: '2026-12-28T00:00:00',
  ...p,
} as TaskVO)

const group = (id: number, p: Partial<GroupVO> = {}): GroupVO => ({
  id,
  name: `分组 ${id}`,
  boardOrder: id,
  parentId: null,
  ...p,
} as GroupVO)

function stubSessionStorage() {
  const map = new Map<string, string>()
  vi.stubGlobal('sessionStorage', {
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => { map.set(k, String(v)) },
    removeItem: (k: string) => { map.delete(k) },
    clear: () => map.clear(),
  })
  return map
}

const sigOf = (p: Partial<Parameters<typeof wbTaskQuerySig>[0]> = {}) =>
  wbTaskQuerySig({ archived: false, catFilter: 'all', channelMode: false, channelUid: '', ...p })

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('wbTaskQuerySig', () => {
  it('归档/分类/频道/创作者不同口径生成不同签名', () => {
    const base = sigOf()
    expect(sigOf({ archived: true })).not.toBe(base)
    expect(sigOf({ catFilter: 'none' })).not.toBe(base)
    expect(sigOf({ catFilter: 3 })).not.toBe(base)
    expect(sigOf({ channelMode: true })).not.toBe(base)
    expect(sigOf({ channelMode: true, channelUid: 'u1' })).not.toBe(sigOf({ channelMode: true, channelUid: 'u2' }))
    expect(sigOf({ catFilter: 'none' })).toBe(sigOf({ catFilter: -1 }))
    expect(sigOf()).toBe(sigOf())
  })
})

describe('wbTasksFingerprint', () => {
  it('任务状态/顺序/标题或分组变化时指纹变化，未变化时稳定', () => {
    const a = [task(1), task(2)]
    const g = [group(1)]
    expect(wbTasksFingerprint(a, g)).toBe(wbTasksFingerprint([task(1), task(2)], [group(1)]))
    expect(wbTasksFingerprint(a, g)).not.toBe(wbTasksFingerprint([task(1, { status: 'FAILED' }), task(2)], g))
    expect(wbTasksFingerprint(a, g)).not.toBe(wbTasksFingerprint([task(2), task(1)], g))
    expect(wbTasksFingerprint(a, g)).not.toBe(wbTasksFingerprint([task(1, { title: '改名' }), task(2)], g))
    expect(wbTasksFingerprint(a, g)).not.toBe(wbTasksFingerprint(a, [group(1, { name: '新名字' })]))
  })
})

describe('工作台任务列表缓存', () => {
  it('同签名可命中任务与分组，空列表也作为有效命中返回（区别于未缓存）', () => {
    stubSessionStorage()
    const sig = sigOf()
    expect(loadWbTasksCache(sig)).toBeNull()
    saveWbTasksCache(sig, [task(1), task(2)], [group(1)])
    const hit = loadWbTasksCache(sig)
    expect(hit?.tasks.map((t) => t.id)).toEqual([1, 2])
    expect(hit?.groups.map((g) => g.id)).toEqual([1])
    saveWbTasksCache(sig, [], [])
    expect(loadWbTasksCache(sig)).toEqual({ tasks: [], groups: [] })
  })

  it('签名隔离：不同筛选/频道不串用缓存', () => {
    stubSessionStorage()
    saveWbTasksCache(sigOf({ catFilter: 1 }), [task(1)], [group(1)])
    expect(loadWbTasksCache(sigOf({ catFilter: 2 }))).toBeNull()
    expect(loadWbTasksCache(sigOf({ channelMode: true, channelUid: 'u1' }))).toBeNull()
    expect(loadWbTasksCache(sigOf({ catFilter: 1 }))?.tasks.map((t) => t.id)).toEqual([1])
  })

  it('最多保留最近 4 个签名桶', () => {
    stubSessionStorage()
    for (let i = 1; i <= 6; i++) saveWbTasksCache(sigOf({ catFilter: i }), [task(i)], [])
    expect(loadWbTasksCache(sigOf({ catFilter: 1 }))).toBeNull()
    expect(loadWbTasksCache(sigOf({ catFilter: 2 }))).toBeNull()
    expect(loadWbTasksCache(sigOf({ catFilter: 3 }))?.tasks.map((t) => t.id)).toEqual([3])
    expect(loadWbTasksCache(sigOf({ catFilter: 6 }))?.tasks.map((t) => t.id)).toEqual([6])
  })

  it('超大列表跳过缓存并清掉同签名旧桶；损坏的存储内容不抛异常', () => {
    const map = stubSessionStorage()
    const sig = sigOf()
    saveWbTasksCache(sig, [task(1)], [])
    saveWbTasksCache(sig, [task(2, { title: 'x'.repeat(1_600_000) })], [])
    expect(loadWbTasksCache(sig)).toBeNull()
    map.set('v2n_wb_tasks_v1', '{bad json')
    expect(loadWbTasksCache(sig)).toBeNull()
    expect(() => saveWbTasksCache(sig, [task(3)], [])).not.toThrow()
    expect(loadWbTasksCache(sig)?.tasks.map((t) => t.id)).toEqual([3])
  })

  it('缓存桶缺 groups 时回退空数组；非数组/非法桶被过滤', () => {
    const map = stubSessionStorage()
    map.set('v2n_wb_tasks_v1', JSON.stringify([{ sig: 's1', at: 1, tasks: [task(1)] }, { bad: true }, null]))
    expect(loadWbTasksCache('s1')).toEqual({ tasks: [expect.objectContaining({ id: 1 })], groups: [] })
    map.set('v2n_wb_tasks_v1', '{"not":"array"}')
    expect(loadWbTasksCache('s1')).toBeNull()
    map.delete('v2n_wb_tasks_v1')
    saveWbTasksCache('s1', [task(1)], [])
    saveWbTasksCache('s2', [task(2)], [])
    saveWbTasksCache('s3', [task(3)], [])
    saveWbTasksCache('s4', [task(4)], [])
    saveWbTasksCache('s5', [task(5)], [])
    expect(loadWbTasksCache('s1')).toBeNull()
    expect(loadWbTasksCache('s5')?.tasks.map((t) => t.id)).toEqual([5])
    saveWbTasksCache('s5', [task(6, { title: 'x'.repeat(1_600_000) })], [])
    expect(loadWbTasksCache('s5')).toBeNull()
    map.set('v2n_wb_tasks_v1', JSON.stringify([{ sig: 's5', at: 1, tasks: [task(7)], groups: [group(1)] }]))
    expect(loadWbTasksCache('s5')?.groups.map((g) => g.id)).toEqual([1])
  })
})

describe('工作台/频道/合集筛选快照', () => {
  it('工作台快照读写、默认空对象、损坏数据回退', () => {
    const map = stubSessionStorage()
    expect(loadWbSnapshot()).toEqual({})
    saveWbSnapshot({ status: 'DONE', q: '关键词', scrollY: 120 })
    expect(loadWbSnapshot()).toEqual({ status: 'DONE', q: '关键词', scrollY: 120 })
    map.set('v2n_wb_session_v1', '{bad')
    expect(loadWbSnapshot()).toEqual({})
    map.set('v2n_wb_session_v1', 'null')
    expect(loadWbSnapshot()).toEqual({})
  })

  it('频道/合集快照按 id 分桶隔离、0 id 忽略、损坏与超 50 桶保护', () => {
    const map = stubSessionStorage()
    expect(loadChannelSnapshot(0)).toEqual({})
    expect(loadCollectionSnapshot(0)).toEqual({})
    saveChannelSnapshot(0, { q: 'ignored' })
    saveChannelSnapshot(11, { q: '频道1', status: 'NEW' })
    saveChannelSnapshot(12, { q: '频道2' })
    expect(loadChannelSnapshot(11)).toEqual({ q: '频道1', status: 'NEW' })
    expect(loadChannelSnapshot(12)).toEqual({ q: '频道2' })
    expect(loadChannelSnapshot(13)).toEqual({})
    saveCollectionSnapshot(11, { q: '合集1' })
    expect(loadCollectionSnapshot(11)).toEqual({ q: '合集1' })
    expect(loadChannelSnapshot(11)).toEqual({ q: '频道1', status: 'NEW' })
    map.set('v2n_wb_channel_state_v1', '{bad')
    expect(loadChannelSnapshot(11)).toEqual({})
    map.set('v2n_wb_channel_state_v1', '[]')
    expect(loadChannelSnapshot(11)).toEqual({})
    map.delete('v2n_wb_channel_state_v1')
    for (let i = 1; i <= 52; i++) saveChannelSnapshot(i, { q: `q${i}` })
    expect(loadChannelSnapshot(1)).toEqual({})
    expect(loadChannelSnapshot(2)).toEqual({})
    expect(loadChannelSnapshot(3)).toEqual({ q: 'q3' })
    expect(loadChannelSnapshot(52)).toEqual({ q: 'q52' })
    expect(Object.keys(JSON.parse(map.get('v2n_wb_channel_state_v1') || '{}'))).toHaveLength(50)
  })
})
