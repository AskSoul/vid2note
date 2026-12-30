/**
 * 订阅新视频已查看纯逻辑（2026-12-27）：
 * 未读口径统一为 state='new' AND viewedAt IS NULL；已查看仍是 state='new'，原地留在列表里只去红点。
 */
export interface ViewedEntry {
  id: number
  state: string
  viewedAt?: string | null
  subscriptionId?: number | null
}

export interface SubCount {
  id: number
  newCount?: number | null
}

/** 未读新视频：state=new 且未查看（tab 角标/卡片 newCount/红点/「新发现」统一口径）。 */
export function isUnreadNew(e: Pick<ViewedEntry, 'state' | 'viewedAt'>): boolean {
  return e.state === 'new' && !e.viewedAt
}

/**
 * 右键菜单「设为已查看 / 设为新视频」目标状态：
 * - new 未看 → viewed；new 已看 → new；backlog → new；
 * - skipped/queued/baseline → null（不开放切换）。
 */
export function menuToggleState(e: Pick<ViewedEntry, 'state' | 'viewedAt'>): 'viewed' | 'new' | null {
  if (e.state === 'new') return e.viewedAt ? 'new' : 'viewed'
  if (e.state === 'backlog') return 'new'
  return null
}

/** 当前列表里未读 new 的 id 列表。 */
export function unreadNewIds(list: Pick<ViewedEntry, 'id' | 'state' | 'viewedAt'>[]): number[] {
  return list.filter(isUnreadNew).map((e) => e.id)
}

/** 本地把指定条目标为已查看（自动上报成功后即时去红点，不等下一次刷新）。 */
export function markViewedLocally<T extends { id: number; viewedAt?: string | null }>(
  items: T[],
  ids: number[],
  at = new Date().toISOString(),
): T[] {
  const set = new Set(ids)
  return items.map((it) => (set.has(it.id) ? { ...it, viewedAt: it.viewedAt ?? at } : it))
}

/** 按订阅汇总本次已查看条数，扣减 subs[].newCount（不低于 0），让 tab 数字角标即时更新。 */
export function decrementSubNewCounts<S extends SubCount, E extends { id: number; subscriptionId?: number | null }>(
  subs: S[],
  entries: E[],
  markedIds: number[],
): S[] {
  const marked = new Set(markedIds)
  const bySub = new Map<number, number>()
  for (const e of entries) {
    if (!marked.has(e.id) || e.subscriptionId == null) continue
    bySub.set(e.subscriptionId, (bySub.get(e.subscriptionId) || 0) + 1)
  }
  if (!bySub.size) return subs
  return subs.map((s) => {
    const n = bySub.get(s.id)
    if (!n) return s
    return { ...s, newCount: Math.max(0, (s.newCount || 0) - n) }
  })
}
