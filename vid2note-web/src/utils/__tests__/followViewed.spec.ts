import { describe, expect, it } from 'vitest'
import {
  decrementSubNewCounts,
  isUnreadNew,
  markViewedLocally,
  menuToggleState,
  unreadNewIds,
} from '../followViewed'

describe('followViewed', () => {
  it('未读口径只认 state=new 且 viewedAt 为空', () => {
    expect(isUnreadNew({ state: 'new', viewedAt: null })).toBe(true)
    expect(isUnreadNew({ state: 'new', viewedAt: undefined })).toBe(true)
    expect(isUnreadNew({ state: 'new', viewedAt: '2026-12-27T10:00:00' })).toBe(false)
    expect(isUnreadNew({ state: 'backlog', viewedAt: null })).toBe(false)
    expect(isUnreadNew({ state: 'skipped', viewedAt: null })).toBe(false)
    expect(isUnreadNew({ state: 'queued', viewedAt: null })).toBe(false)
  })

  it('右键切换目标：未看 new→viewed，已看 new/backlog→new，skipped/queued 不开放', () => {
    expect(menuToggleState({ state: 'new', viewedAt: null })).toBe('viewed')
    expect(menuToggleState({ state: 'new', viewedAt: '2026-12-27T10:00:00' })).toBe('new')
    expect(menuToggleState({ state: 'backlog', viewedAt: null })).toBe('new')
    expect(menuToggleState({ state: 'skipped', viewedAt: null })).toBeNull()
    expect(menuToggleState({ state: 'queued', viewedAt: null })).toBeNull()
    expect(menuToggleState({ state: 'baseline', viewedAt: null })).toBeNull()
  })

  it('unreadNewIds 只取未读 new，已查看 new 仍留在列表但不计入', () => {
    const list = [
      { id: 1, state: 'new', viewedAt: null },
      { id: 2, state: 'new', viewedAt: '2026-12-27T10:00:00' },
      { id: 3, state: 'backlog', viewedAt: null },
      { id: 4, state: 'new', viewedAt: undefined },
    ]
    expect(unreadNewIds(list)).toEqual([1, 4])
  })

  it('markViewedLocally 写入 viewedAt 并保留已有值', () => {
    const at = '2026-12-27T12:00:00.000Z'
    const out = markViewedLocally(
      [
        { id: 1, viewedAt: null },
        { id: 2, viewedAt: 'old' },
        { id: 3, viewedAt: null },
      ],
      [1, 2],
      at,
    )
    expect(out.map((x) => x.viewedAt)).toEqual([at, 'old', null])
  })

  it('decrementSubNewCounts 按订阅扣减并钳制到 0', () => {
    const subs = [
      { id: 10, newCount: 2 },
      { id: 11, newCount: 0 },
      { id: 12, newCount: 5 },
    ]
    const entries = [
      { id: 1, subscriptionId: 10 },
      { id: 2, subscriptionId: 10 },
      { id: 3, subscriptionId: 10 },
      { id: 4, subscriptionId: 11 },
      { id: 5, subscriptionId: 12 },
    ]
    const out = decrementSubNewCounts(subs, entries, [1, 2, 4])
    expect(out.map((s) => s.newCount)).toEqual([0, 0, 5])
  })
})
