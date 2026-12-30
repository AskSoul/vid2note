import { http } from './http'
import type { TaskVO } from './types'
import type { UnsubscribeOptions } from './follow'

/** 合集订阅（2026-12-26）：独立于创作者订阅接口；只探测更新，手动点生成才建任务 */

export interface CollectionSubscription {
  id: number
  platform: string
  collectionType: string
  collectionId: string
  collectionName: string | null
  ownerUid: string | null
  ownerName: string | null
  cover: string | null
  sourceUrl: string | null
  enabled: number
  lastCheckedAt: string | null
  lastResult: string | null
  backoffUntil: string | null
  baselineDone: number
  newCount: number
  entryCount: number
  /** 取消订阅可处理任务数（2026-12-26） */
  generatedTaskCount?: number | null
}

export interface CollectionEntry {
  id: number
  collectionSubscriptionId: number
  videoId: string
  videoUrl: string | null
  title: string | null
  duration: number | null
  cover: string | null
  publishedAt: string | null
  entryIndex: number | null
  state: 'new' | 'queued' | 'skipped' | 'backlog' | 'baseline'
  taskId: number | null
  /** 已查看时间（仅 state='new' 有意义；null=未读） */
  viewedAt: string | null
  createdAt: string | null
}

export interface ResolvedCollection {
  platform: string
  collectionType: string
  collectionId: string
  ownerUid: string | null
  ownerName: string | null
  collectionName: string | null
  cover: string | null
  total: number
  sourceUrl: string
}

export interface CollectionCheckResult {
  collectionSubscriptionId: number
  added: number
  scanned: number
  message: string
}

export interface CollectionSubCheck {
  collectionSubscriptionId: number
  collectionName: string | null
  platform: string
  added: number
  message: string | null
  error: string | null
}

export interface CollectionCheckDueResult {
  checked: number
  added: number
  failed: number
  results: CollectionSubCheck[]
}

/** 粘贴合集/播放列表链接 → 解析并校验可访问性（不写库） */
export const resolveCollection = (url: string) =>
  http.post<ResolvedCollection>('/follow/collections/resolve', null, { params: { url } })

export const listCollections = () => http.get<CollectionSubscription[]>('/follow/collections')

export const getCollection = (id: number) => http.get<CollectionSubscription>(`/follow/collections/${id}`)

export const addCollection = (body: {
  sourceUrl: string
  collectionName?: string | null
  ownerName?: string | null
  cover?: string | null
  backfill?: number
}) => http.post<CollectionSubscription>('/follow/collections', body)

export const removeCollection = (id: number, opts?: UnsubscribeOptions) => {
  const params: Record<string, string> = { generatedTaskAction: opts?.generatedTaskAction || 'none' }
  if (opts?.groupMode) params.groupMode = opts.groupMode
  return http.delete<void>(`/follow/collections/${id}`, { params })
}

export const setCollectionEnabled = (id: number, enabled: boolean) =>
  http.post<CollectionSubscription>(`/follow/collections/${id}/enabled`, null, { params: { enabled } })

export const checkCollection = (id: number, force = false) =>
  http.post<CollectionCheckResult>(`/follow/collections/${id}/check`, null, {
    params: force ? { force } : undefined,
  })

export const checkCollectionsDue = (force = false) =>
  http.post<CollectionCheckDueResult>('/follow/collections/check-due', null, {
    params: force ? { force } : undefined,
  })

export const backfillCollection = (id: number, n: number) =>
  http.post<CollectionCheckResult>(`/follow/collections/${id}/backfill`, null, { params: { n } })

export const listCollectionEntries = (id: number, limit = 300) =>
  http.get<CollectionEntry[]>(`/follow/collections/${id}/entries`, { params: { limit } })

/** 合集已生成的任务（合集详情页顶部任务网格，TaskVO 结构同工作台任务卡） */
export const listCollectionTasks = (id: number) =>
  http.get<TaskVO[]>(`/follow/collections/${id}/tasks`)

export const setCollectionVideoState = (id: number, state: 'new' | 'skipped' | 'viewed') =>
  http.post<void>(`/follow/collection-videos/${id}/state`, null, { params: { state } })

/** 批量标记某合集未读 new 为已查看；all=true 全部，否则只标 ids。返回实际标记条数。 */
export const markCollectionEntriesViewed = (id: number, body?: { ids?: number[]; all?: boolean }) =>
  http.post<number>(`/follow/collections/${id}/entries/mark-viewed`, body ?? null)

/** 清理当前用户所有合集未读 new（默认 all=true）。返回实际标记条数。 */
export const markAllCollectionsViewed = (body?: { ids?: number[]; all?: boolean }) =>
  http.post<number>('/follow/collections/mark-viewed', body ?? { all: true })

export const createTaskFromCollectionVideo = (id: number, templateId?: number | null) =>
  http.post<number>(`/follow/collection-videos/${id}/create-task`, null, {
    params: templateId == null || templateId === 0 ? undefined : { templateId },
  })

export const skipAllCollectionNew = (id: number) =>
  http.post<number>(`/follow/collections/${id}/skip-all`)
