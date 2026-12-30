import type { GroupVO, TaskVO } from '@/api/types'

/**
 * 工作台会话快照（2026-11-18 #1/#2）：筛选控件状态 + 滚动位置按「标签页」持久（sessionStorage）。
 * URL query 仍是首选恢复源（打开笔记返回/刷新场景原样带回来）；快照只兜「设置等页面
 * push 回 /workbench 不带 query」的空档，语义=刷新后控件不变。新开标签页 sessionStorage
 * 为空 → 全默认，搜索词等状态不跨标签页泄漏。
 */
export type WbSnapshot = {
  status?: string
  sort?: string
  cat?: string
  level?: string
  /** 语言筛选（2026-12-06）：zh/en/ja/ko/none */
  lang?: string
  /** 可商用筛选（2026-12-14 工作台已下线）：字段只保留兼容旧快照，不再读写 */
  cc?: string
  q?: string
  platforms?: string
  group?: string
  tpl?: number
  scrollY?: number
}

const KEY = 'v2n_wb_session_v1'

export function loadWbSnapshot(): WbSnapshot {
  try {
    return JSON.parse(sessionStorage.getItem(KEY) || '{}') || {}
  } catch {
    return {}
  }
}

export function saveWbSnapshot(s: WbSnapshot): void {
  try {
    sessionStorage.setItem(KEY, JSON.stringify(s))
  } catch {
    /* ignore */
  }
}

/* ---------- 频道页筛选快照（2026-12-08 用户需求「每个创作者的订阅视频页独立一份筛选」） ----------
 * 频道页与工作台是同一个 Workbench.vue（频道模式），若共用上面的通用快照：
 *  · 工作台选的分类/状态会被带进频道页；
 *  · 频道页选的又会带出去，下一个创作者页也继承上一个的筛选。
 * 用户口径：**筛选按频道独立**（分类体系仍账号级共用，不做频道私有分类）。
 * 故这里按 subId 分桶，各频道各记各的；工作台通用的那份完全不受影响。 */
export type WbChannelSnapshot = Omit<WbSnapshot, 'sort' | 'group' | 'tpl'>

const CH_KEY = 'v2n_wb_channel_state_v1'
/** 合集详情页筛选快照（2026-12-26）：按合集 id 分桶，与频道桶隔离；进入播放器返回/刷新保持筛选 */
const COLL_KEY = 'v2n_wb_collection_state_v1'

type ChannelBuckets = Record<string, WbChannelSnapshot>

function loadBuckets(key: string): ChannelBuckets {
  try {
    const raw = JSON.parse(sessionStorage.getItem(key) || '{}')
    return raw && typeof raw === 'object' ? (raw as ChannelBuckets) : {}
  } catch {
    return {}
  }
}

function saveBuckets(key: string, id: number, s: WbChannelSnapshot): void {
  if (!id) return
  try {
    const all = loadBuckets(key)
    all[String(id)] = s
    // 上限保护：桶数量增长时只保留最近 50 个桶（对象键顺序即写入顺序，最旧的先删）
    const keys = Object.keys(all)
    if (keys.length > 50) for (const k of keys.slice(0, keys.length - 50)) delete all[k]
    sessionStorage.setItem(key, JSON.stringify(all))
  } catch {
    /* ignore */
  }
}

/** 读某个频道（订阅 id）上次的筛选状态；没有=空对象 */
export function loadChannelSnapshot(subId: number): WbChannelSnapshot {
  if (!subId) return {}
  return loadBuckets(CH_KEY)[String(subId)] || {}
}

/** 写某个频道（订阅 id）的筛选状态 */
export function saveChannelSnapshot(subId: number, s: WbChannelSnapshot): void {
  saveBuckets(CH_KEY, subId, s)
}

/** 读某个合集（订阅 id）上次的筛选状态；没有=空对象 */
export function loadCollectionSnapshot(collectionId: number): WbChannelSnapshot {
  if (!collectionId) return {}
  return loadBuckets(COLL_KEY)[String(collectionId)] || {}
}

/** 写某个合集（订阅 id）的筛选状态 */
export function saveCollectionSnapshot(collectionId: number, s: WbChannelSnapshot): void {
  saveBuckets(COLL_KEY, collectionId, s)
}

/* ---------- 任务列表首屏缓存（2026-12-28）：刷新页面先渲染上次列表，后台 refresh 静默替换 ----------
 * 按「查询签名」命中：归档/分类/频道创作者/工作台 manual 口径不同不共用一份缓存，
 * 避免把「全部」列表闪到分类视图里。sessionStorage 与筛选快照同理，刷新保留、跨标签页不泄漏。 */
const TASKS_KEY = 'v2n_wb_tasks_v1'
const TASKS_MAX_BUCKETS = 4
/** 单条桶序列化上限（字符数）：超过不缓存，避免多页大列表挤占 sessionStorage 配额 */
const TASKS_MAX_JSON_CHARS = 1_500_000

export type WbTaskQueryFields = {
  archived: boolean
  catFilter: 'all' | 'none' | number
  channelMode: boolean
  channelUid: string
}

/** 与 fetchTasksPage 请求参数同源的缓存签名（两边必须同步改） */
export function wbTaskQuerySig(q: WbTaskQueryFields): string {
  const cat = q.catFilter === 'all' ? null : q.catFilter === 'none' ? -1 : q.catFilter
  return JSON.stringify({
    archived: q.archived ? 1 : 0,
    cat,
    authorId: q.channelMode ? q.channelUid || '' : '',
    origin: q.channelMode ? '' : 'manual',
  })
}

/** 任务+分组列表指纹：内容没变时（如 8s 兜底轮询）跳过缓存重写，避免反复 JSON 序列化 */
export function wbTasksFingerprint(tasks: TaskVO[], groups: GroupVO[] = []): string {
  const parts: string[] = new Array(tasks.length)
  for (let i = 0; i < tasks.length; i++) {
    const t = tasks[i]
    parts[i] = `${t.id}:${t.status}:${t.boardOrder ?? ''}:${t.updatedAt ?? ''}:${t.groupId ?? ''}:${t.title ?? ''}`
  }
  const gparts: string[] = new Array(groups.length)
  for (let i = 0; i < groups.length; i++) {
    const g = groups[i]
    gparts[i] = `${g.id}:${g.name}:${g.boardOrder ?? ''}:${g.parentId ?? ''}`
  }
  return parts.join('|') + '#' + gparts.join('|')
}

export type WbTasksCacheHit = { tasks: TaskVO[]; groups: GroupVO[] }
type WbTasksBucket = { sig: string; at: number; tasks: TaskVO[]; groups: GroupVO[] }

function loadTaskBuckets(): WbTasksBucket[] {
  try {
    const raw = JSON.parse(sessionStorage.getItem(TASKS_KEY) || '[]')
    if (!Array.isArray(raw)) return []
    return raw.filter(
      (b): b is WbTasksBucket =>
        !!b && typeof b === 'object' && typeof (b as WbTasksBucket).sig === 'string' && Array.isArray((b as WbTasksBucket).tasks),
    )
  } catch {
    return []
  }
}

function writeTaskBuckets(buckets: WbTasksBucket[]): void {
  try {
    if (buckets.length) sessionStorage.setItem(TASKS_KEY, JSON.stringify(buckets))
    else sessionStorage.removeItem(TASKS_KEY)
  } catch {
    /* 配额/隐私模式失败忽略：缓存只是首屏优化 */
  }
}

/** 读匹配签名的任务+分组缓存；没有/签名不匹配返回 null（空列表=上次结果就是 0 条，可命中） */
export function loadWbTasksCache(sig: string): WbTasksCacheHit | null {
  const hit = loadTaskBuckets().find((b) => b.sig === sig)
  if (!hit) return null
  return { tasks: hit.tasks, groups: Array.isArray(hit.groups) ? hit.groups : [] }
}

/** 写任务+分组缓存；超上限或存储异常时清理该签名旧桶并跳过（不阻塞列表渲染） */
export function saveWbTasksCache(sig: string, tasks: TaskVO[], groups: GroupVO[]): void {
  const rest = loadTaskBuckets().filter((b) => b.sig !== sig)
  const bucket: WbTasksBucket = { sig, at: Date.now(), tasks, groups }
  if (JSON.stringify(bucket).length > TASKS_MAX_JSON_CHARS) {
    writeTaskBuckets(rest)
    return
  }
  writeTaskBuckets([...rest, bucket].slice(-TASKS_MAX_BUCKETS))
}
