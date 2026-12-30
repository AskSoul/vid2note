import type { ChatMsg, HistoryEntry, HistoryGroup, Session } from './types'
import { parseServerTime } from './time'
import { t as tr } from '@/i18n'

/** 服务端会话接口返回的消息原始结构（/sessions/messages 与历史只读查看共用） */
export interface RawServerMsg {
  id?: number
  role?: string
  content?: string | null
  reasoning?: string | null
  imageUrls?: string[]
  attachNames?: string[]
  clientMsgId?: string | null
  createdAt?: string | null
}

export interface ServerSnapshot {
  messages: ChatMsg[]
  /** 清空墓碑：最近一次清空前的最大服务端消息 id；null=从未清空 */
  clearedSeq: number | null
}

export interface PersistedSession {
  key: string
  updatedAt: number
  msgs: {
    role: 'user' | 'assistant'
    content: string
    reasoning?: string
    sid?: number
    cmid?: string
    doneAt?: number
  }[]
}

/** 线程键 → 任务键（去掉 #t-xxx 线程后缀） */
export function baseKeyOf(key: string): string {
  const i = key.indexOf('#')
  return i >= 0 ? key.slice(0, i) : key
}

/** 路由/历史键归一：/home 与 /workbench 是同一个工作台（含 /home#t-x 线程键） */
export function normalizeSessionKey(key: string): string {
  if (key === '/home') return '/workbench'
  if (key.startsWith('/home#')) return '/workbench' + key.slice(5)
  return key
}

/** 服务端消息 → 前端 ChatMsg（拉取存档 / 只读查看 / 刷新查看共用口径） */
export function mapServerMessages(raw: RawServerMsg[] | null | undefined): ChatMsg[] {
  return (raw || [])
    .filter((m) => m && (m.role === 'user' || m.role === 'assistant'))
    .map((m) => ({
      role: m.role === 'assistant' ? 'assistant' : 'user',
      content: m.content || '',
      reasoning: m.reasoning || undefined,
      images: m.imageUrls?.length ? m.imageUrls : undefined,
      attachments: m.attachNames?.length ? m.attachNames.map((n) => ({ name: n, chars: 0 })) : undefined,
      sid: typeof m.id === 'number' ? m.id : undefined,
      cmid: typeof m.clientMsgId === 'string' && m.clientMsgId ? m.clientMsgId : undefined,
      // 服务端归档时间（后台 run/正常结束落库时间）≈ 回复完成时间，跨设备/刷新后用于消息底部时间
      doneAt: parseServerTime(m.createdAt),
    }))
}

/** 服务端消息匹配：优先 clientMsgId（跨设备稳定），其次服务端 id，最后 role+content 相邻顺序兜底 */
export function matchServerIndex(m: ChatMsg, server: ChatMsg[], used: Set<number>): number {
  if (m.cmid) {
    const i = server.findIndex((x, idx) => !used.has(idx) && x.cmid === m.cmid)
    if (i >= 0) return i
  }
  if (m.sid != null) {
    const i = server.findIndex((x, idx) => !used.has(idx) && x.sid === m.sid)
    if (i >= 0) return i
  }
  return server.findIndex((x, idx) => !used.has(idx) && x.role === m.role && x.content === m.content)
}

/**
 * 对齐本地与服务端：找出「服务端没有」的本地消息（待补传），以及尚未真正发送的待引导消息（原样保留）。
 *  · 已在服务端的本地消息不重复补传；
 *  · 空壳/报错气泡不参与；
 *  · 清空墓碑（clearedSeq）：清空前的本地消息（旧 sid/无 sid）不再补传，防止一端清空后另一端刷新复活。
 */
export function planLocalMissing(
  localMsgs: ChatMsg[],
  snapshot: ServerSnapshot,
): { missing: ChatMsg[]; pendingLocal: ChatMsg[] } {
  const pendingLocal = localMsgs.filter((m) => m.steer)
  const used = new Set<number>()
  const missing: ChatMsg[] = []
  for (const m of localMsgs) {
    if (m.steer) continue
    if (!m.content && !m.images?.length) continue // 空壳/报错气泡不参与
    const idx = matchServerIndex(m, snapshot.messages, used)
    if (idx >= 0) {
      used.add(idx)
      continue
    }
    if (snapshot.clearedSeq != null) {
      // 清空墓碑：清空前的本地消息（旧 sid/无 sid）不再补传，防止一端清空后另一端刷新复活
      if (m.sid != null && m.sid > snapshot.clearedSeq) missing.push(m)
      continue
    }
    missing.push(m)
  }
  return { missing, pendingLocal }
}

/**
 * 服务端只存 role/content/reasoning：同端合并时保留本地更丰富字段
 * （工作过程时间线 work / 检索记录 toolNotes / 记忆胶囊 memos / 精确完成时间 doneAt），
 * 否则自动同步（窗口聚焦/SSE）会把刚生成的时间线刷掉。
 */
export function preserveLocalRichFields(serverMsgs: ChatMsg[], localMsgs: ChatMsg[]): void {
  for (const fm of serverMsgs) {
    if (fm.role !== 'assistant') continue
    const local = localMsgs.find(
      (lm) =>
        lm.role === 'assistant' &&
        ((fm.cmid && lm.cmid === fm.cmid) ||
          (fm.sid != null && lm.sid === fm.sid) ||
          (!fm.cmid && lm.content === fm.content)),
    )
    if (!local) continue
    if (!fm.work?.length && local.work?.length) fm.work = local.work
    if (!fm.toolNotes?.length && local.toolNotes?.length) fm.toolNotes = local.toolNotes
    if (!fm.memos?.length && local.memos?.length) fm.memos = local.memos
    if (local.doneAt) fm.doneAt = local.doneAt
  }
}

/** 会话持久化快照：空会话不落盘，按更新时间取前 maxSessions 个，每会话保留末 perSession 条且过滤待引导消息 */
export function serializeSessions(
  sessions: Record<string, Session>,
  maxSessions = 30,
  perSession = 40,
): PersistedSession[] {
  return Object.values(sessions)
    .filter((s) => s.msgs.length > 0) // 空会话不落盘（路由路过创建的壳不入存储）
    .sort((a, b) => b.updatedAt - a.updatedAt)
    .slice(0, maxSessions)
    .map((s) => ({
      key: s.key,
      updatedAt: s.updatedAt,
      // 每页各存 40 条；图片不存 dataURL（带图消息存「[图片]」占位）；错误永不写入历史（瞬时化）
      // #83：sid/cmid 一并落盘——跨设备合并按 cmid 去重、清空墓碑按 sid 判定
      // 2026-12-11：待引导的消息还没真正发送，不落 localStorage（刷新即丢弃，避免出现无回复的悬空消息）；
      // 排队等待的消息不在 msgs 里，天然不落盘
      msgs: s.msgs
        .filter((m) => !m.steer)
        .slice(-perSession)
        .map((m) => ({
          role: m.role,
          content: ((m.content || '') + (m.images?.length ? (m.content ? '\n' : '') + tr('ai.5bac5e9e') : '')).slice(0, 8000),
          reasoning: (m.reasoning || '').slice(0, 2000) || undefined,
          sid: m.sid,
          cmid: m.cmid,
          doneAt: m.doneAt,
        })),
    }))
}

/** 恢复 localStorage 会话快照：/home 归一、非法消息过滤、同键合并（已存在会话拼在前） */
export function mergeStoredSessions(
  stored: unknown,
  existing: Record<string, Session> = {},
): Record<string, Session> {
  const out: Record<string, Session> = {}
  if (!Array.isArray(stored)) return out
  for (const item of stored as Partial<Session>[]) {
    if (!item || typeof item.key !== 'string' || !item.key || !Array.isArray(item.msgs)) continue
    // #83：历史 /home 会话归一到 /workbench（与工作台合并；顺序=home 在前、workbench 在后）
    // 2026-12-22：线程键 `/home#t-xxx` 同样归一
    const key = normalizeSessionKey(item.key)
    const msgs = item.msgs.filter(
      (m): m is ChatMsg => !!m && (m.role === 'user' || m.role === 'assistant') && typeof m.content === 'string',
    )
    const prev = out[key] ?? existing[key]
    out[key] = {
      key,
      baseKey: baseKeyOf(key),
      updatedAt: Math.max(item.updatedAt || 0, prev?.updatedAt || 0),
      msgs: prev ? [...msgs, ...prev.msgs] : msgs,
    }
  }
  return out
}

/** localStorage 的「主动清空过的页」列表解析（坏数据回退空数组） */
export function parseClearedPages(raw: string | null): string[] {
  try {
    const v = JSON.parse(raw ?? '[]')
    return Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string') : []
  } catch {
    return []
  }
}

/** 历史列表候选条目（服务端会话 / 本地缓存会话同一结构） */
export interface HistoryEntryLike {
  pageKey: string
  title: string | null
  updatedAt: string | null
  sourceTitle?: string | null
}

function historyTime(s: string | null | undefined): number {
  return Date.parse(s || '') || 0
}

const historyDesc = (a: HistoryEntryLike, b: HistoryEntryLike): number =>
  historyTime(b.updatedAt) - historyTime(a.updatedAt)

/**
 * 合并历史会话列表（后续分组/组内排序都按「最后聊天时间」倒序）：
 *  · 服务端条目标题非空才展示；标题为空=清空墓碑，本地缓存不得复活；
 *  · 服务端已有的会话以服务端 updatedAt 为准——本地 updatedAt 可能被切页/同步刷新成访问时间，
 *    不能拿来覆盖最后聊天时间（否则最近打开过的旧任务会排到最前）；
 *  · 仅服务端没有的纯本地会话（离线未归档）用本地 updatedAt 参与排序。
 */
export function mergeHistoryEntries(remote: HistoryEntryLike[], local: HistoryEntryLike[]): HistoryEntry[] {
  const map = new Map<string, HistoryEntry>()
  const serverKeys = new Set<string>()
  for (const r of remote) {
    serverKeys.add(r.pageKey)
    if (r.title && r.title.trim()) map.set(r.pageKey, r)
  }
  for (const l of local) {
    if (!serverKeys.has(l.pageKey)) map.set(l.pageKey, l)
  }
  return [...map.values()].sort(historyDesc)
}

/** 本地缓存会话 → 历史条目（只用于服务端没有的纯本地会话；时间取最后一条消息完成时间，
 *  避免切页/同步刷新的 session.updatedAt 把旧会话按访问时间顶到前面） */
export function localHistoryEntries(sessions: Record<string, Session>): HistoryEntry[] {
  return Object.values(sessions)
    .filter((s) => s.msgs.length > 0 && s.key !== '/login')
    .map((s) => {
      const firstUser = s.msgs.find((m) => m.role === 'user' && m.content)?.content || ''
      const lastChatAt = s.msgs.reduce((max, m) => ((m.doneAt || 0) > max ? m.doneAt! : max), 0) || s.updatedAt
      return { pageKey: s.key, title: firstUser.slice(0, 60) || null, updatedAt: new Date(lastChatAt).toISOString(), sourceTitle: null }
    })
}

/** 历史会话按任务键分组：组内会话按最后聊天时间倒序，组间按组内最新会话倒序 */
export function groupHistoryEntries(
  entries: HistoryEntry[],
  baseKeyOfKey: (key: string) => string,
  fallbackLabel: (baseKey: string) => string,
): HistoryGroup[] {
  const map = new Map<string, HistoryGroup>()
  for (const h of entries) {
    const base = baseKeyOfKey(h.pageKey)
    let g = map.get(base)
    if (!g) {
      g = { baseKey: base, label: '', updatedAt: 0, items: [] }
      map.set(base, g)
    }
    if (h.sourceTitle && h.sourceTitle.trim()) g.label = h.sourceTitle.trim()
    g.items.push(h)
    g.updatedAt = Math.max(g.updatedAt, historyTime(h.updatedAt))
  }
  for (const g of map.values()) {
    if (!g.label) g.label = fallbackLabel(g.baseKey)
    g.items.sort(historyDesc)
  }
  return [...map.values()].sort((a, b) => b.updatedAt - a.updatedAt)
}
