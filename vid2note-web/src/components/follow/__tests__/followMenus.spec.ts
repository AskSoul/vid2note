import { describe, expect, it, vi } from 'vitest'
import type { CollectionEntry } from '@/api/followCollections'
import type { FollowVideo } from '@/api/follow'
import type { TaskVO } from '@/api/types'
import {
  buildCardMenuItems,
  buildEntryMenuItems,
  entryStateLabel,
  type CardMenuActions,
  type EntryMenuActions,
} from '../collectionMenus'
import { buildFollowBlankMenuItems, buildFollowVideoMenuItems } from '../followMenus'

const entry = (over: Partial<CollectionEntry>): CollectionEntry => ({
  id: 1,
  collectionSubscriptionId: 10,
  videoId: 'v1',
  videoUrl: 'https://example.com/v1',
  title: '标题',
  duration: 60,
  cover: null,
  publishedAt: null,
  entryIndex: 0,
  state: 'new',
  taskId: null,
  viewedAt: null,
  createdAt: null,
  ...over,
})

const actions = (): EntryMenuActions => ({
  openExternal: vi.fn(),
  restore: vi.fn(),
  generate: vi.fn(),
  ignore: vi.fn(),
  markViewed: vi.fn(),
  markNew: vi.fn(),
  batch: vi.fn(),
})

describe('collectionMenus 已查看切换', () => {
  it('entryStateLabel：仅 new 且未查看显示「新发现」，已查看 new 不显示灰标', () => {
    expect(entryStateLabel(entry({ state: 'new', viewedAt: null }))).toBe('新发现')
    expect(entryStateLabel(entry({ state: 'new', viewedAt: '2026-12-27T10:00:00' }))).toBe('')
    expect(entryStateLabel(entry({ state: 'backlog' }))).toBe('回填')
    expect(entryStateLabel(entry({ state: 'skipped' }))).toBe('已忽略')
    expect(entryStateLabel(entry({ state: 'queued' }))).toBe('待重新生成')
  })

  it('new 未查看菜单含「设为已查看」，new 已查看与 backlog 含「设为新视频」', () => {
    const a = actions()
    const unread = buildEntryMenuItems(entry({ state: 'new', viewedAt: null }), a).map((x) => x.label).filter(Boolean)
    expect(unread).toEqual(['打开原视频', '生成', '忽略', '设为已查看', '批量管理'])

    const viewed = buildEntryMenuItems(entry({ state: 'new', viewedAt: '2026-12-27T10:00:00' }), a)
      .map((x) => x.label)
      .filter(Boolean)
    expect(viewed).toContain('设为新视频')
    expect(viewed).not.toContain('设为已查看')

    const backlog = buildEntryMenuItems(entry({ state: 'backlog' }), a).map((x) => x.label).filter(Boolean)
    expect(backlog).toContain('设为新视频')
  })

  it('skipped 保持撤回、queued 不开放切换', () => {
    const skipped = buildEntryMenuItems(entry({ state: 'skipped' }), actions()).map((x) => x.label).filter(Boolean)
    expect(skipped).toEqual(['打开原视频', '撤回', '批量管理'])
    const queued = buildEntryMenuItems(entry({ state: 'queued' }), actions()).map((x) => x.label).filter(Boolean)
    expect(queued).not.toContain('设为已查看')
    expect(queued).not.toContain('设为新视频')
  })

  it('操作回调映射 markViewed / markNew', () => {
    const a = actions()
    const unread = buildEntryMenuItems(entry({ state: 'new', viewedAt: null }), a)
    unread.find((x) => x.label === '设为已查看')?.action?.()
    expect(a.markViewed).toHaveBeenCalledTimes(1)
    const viewed = buildEntryMenuItems(entry({ state: 'new', viewedAt: '2026-12-27T10:00:00' }), a)
    viewed.find((x) => x.label === '设为新视频')?.action?.()
    expect(a.markNew).toHaveBeenCalledTimes(1)
  })
})

const fv = (over: Partial<FollowVideo>): FollowVideo => ({
  id: 1,
  subscriptionId: 10,
  creatorName: 'UP',
  creatorUid: 'u1',
  platform: 'bilibili',
  videoId: 'BV1',
  videoUrl: 'https://example.com/v',
  title: '标题',
  duration: 60,
  cover: null,
  publishedAt: null,
  state: 'new',
  titlePending: false,
  taskId: null,
  viewedAt: null,
  createdAt: null,
  ...over,
})

describe('followMenus 动态行/空白菜单', () => {
  it('动态行菜单：未看 new 设为已查看，已看 new 设为新视频，无批量管理', () => {
    const a = { openExternal: vi.fn(), generate: vi.fn(), ignore: vi.fn(), markViewed: vi.fn(), markNew: vi.fn() }
    const unread = buildFollowVideoMenuItems(fv({ state: 'new', viewedAt: null }), a).map((x) => x.label).filter(Boolean)
    expect(unread).toEqual(['打开原视频', '生成', '忽略', '设为已查看'])
    const viewed = buildFollowVideoMenuItems(fv({ state: 'new', viewedAt: '2026-12-27T10:00:00' }), a)
      .map((x) => x.label)
      .filter(Boolean)
    expect(viewed).toEqual(['打开原视频', '生成', '忽略', '设为新视频'])
    expect(buildFollowVideoMenuItems(fv({ state: 'skipped' }), a)).toEqual([])
  })

  it('空白菜单按 tab 与未读数显示「清理全部红点」，无红点不显示', () => {
    const base = {
      summaryOn: true,
      summaryLoading: false,
      totalNew: 2,
      collectionNew: 3,
      toggleSummary: vi.fn(),
      clearDynamics: vi.fn(),
      clearCollections: vi.fn(),
    }
    const dyn = buildFollowBlankMenuItems({ ...base, tab: 'dynamics' }).map((x) => x.label)
    expect(dyn).toEqual(['总结开启', '清理全部红点'])
    const dyn0 = buildFollowBlankMenuItems({ ...base, tab: 'dynamics', totalNew: 0 }).map((x) => x.label)
    expect(dyn0).toEqual(['总结开启'])
    const col = buildFollowBlankMenuItems({ ...base, tab: 'collections' }).map((x) => x.label)
    expect(col).toEqual(['总结开启', '清理全部红点'])
    const col0 = buildFollowBlankMenuItems({ ...base, tab: 'collections', collectionNew: 0 }).map((x) => x.label)
    expect(col0).toEqual(['总结开启'])
    const chan = buildFollowBlankMenuItems({ ...base, tab: 'channels' }).map((x) => x.label)
    expect(chan).toEqual(['总结开启'])
  })
})

describe('collectionMenus 任务卡重构入口', () => {
  const task = (over: Partial<TaskVO> = {}): TaskVO => ({
    id: 1, title: 't', status: 'DONE', archived: false, categoryId: null,
    hasCues: true, hasSummary: true, hasMap: true, ...over,
  } as TaskVO)
  const cardActions = (): CardMenuActions => ({
    open: vi.fn(), copySummary: vi.fn(), continue: vi.fn(), regen: vi.fn(), category: vi.fn(),
    manageCategories: vi.fn(), batch: vi.fn(), archive: vi.fn(), remove: vi.fn(),
  })

  it('FAILED 且已有文稿显示重构入口，无总结但有文稿仍可重构导图（#107 导图依赖文稿）', () => {
    const items = buildCardMenuItems(
      task({ status: 'FAILED', hasCues: true, hasSummary: false, hasMap: true }), [], cardActions(),
    )
    const regen = items.find((i) => i.key === 'regen')
    expect(regen?.children?.map((c) => c.label)).toEqual(['重构文稿', '重构总结', '重构导图'])
  })

  it('FAILED 且无文稿不显示重构入口（由继续重试）；DONE 有总结显示三目标', () => {
    const early = buildCardMenuItems(
      task({ status: 'FAILED', hasCues: false, hasSummary: false, hasMap: false }), [], cardActions(),
    )
    expect(early.some((i) => i.key === 'regen')).toBe(false)
    const done = buildCardMenuItems(task(), [], cardActions())
    expect(done.find((i) => i.key === 'regen')?.children?.map((c) => c.label))
      .toEqual(['重构文稿', '重构总结', '重构导图'])
  })
})
