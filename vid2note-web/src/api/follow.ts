import { http } from './http'
import { httpsSafeUrl } from '@/utils/mediaUrl'

/** 关注/追更（#47 2026-12-05）——只探测不建任务，所有条目由用户逐条确认后才生成 */

export interface FollowSub {
  id: number
  platform: string
  creatorUid: string
  creatorName: string | null
  avatar: string | null
  sourceUrl: string | null
  enabled: number
  lastCheckedAt: string | null
  lastResult: string | null
  backoffUntil: string | null
  baselineDone: number
  newCount: number
  /** 1=置顶（2026-12-05-7）：置顶项整体排前，置顶内仍可按拖动顺序排列 */
  pinned: number
  sortOrder: number | null
  /** 取消订阅可处理任务数（2026-12-26）：仅未删除、非 manual 复用、未被其它订阅/合集共用的任务 */
  generatedTaskCount?: number | null
}

/** 取消订阅时已生成任务的处理方式（2026-12-26）：none=保持旧行为不处理；move=移入工作台分组；delete=同时删除 */
export type UnsubscribeTaskAction = 'none' | 'move' | 'delete'
export type UnsubscribeGroupMode = 'merge' | 'new'
export interface UnsubscribeOptions {
  generatedTaskAction?: UnsubscribeTaskAction
  groupMode?: UnsubscribeGroupMode
}

function unsubscribeParams(opts?: UnsubscribeOptions): Record<string, string> | undefined {
  if (!opts) return undefined
  const params: Record<string, string> = { generatedTaskAction: opts.generatedTaskAction || 'none' }
  if (opts.groupMode) params.groupMode = opts.groupMode
  return params
}

export interface FollowVideo {
  id: number
  subscriptionId: number
  creatorName: string | null
  creatorUid: string | null
  platform: string | null
  videoId: string
  videoUrl: string
  title: string | null
  duration: number | null
  cover: string | null
  publishedAt: string | null
  /** backlog=回填历史（频道页展示）/ baseline=订阅基线（仅去重，不展示） */
  state: 'new' | 'queued' | 'skipped' | 'backlog' | 'baseline'
  /** #86（2026-12-13）：true=这条的标题还是频道列表给的（YouTube 上可能是 UP 主另配的英文版、或被截断），
   *  服务端后台正在换成视频页原始标题——前端看到就隔几秒静默刷新（usePendingTitleRefresh）。B站 条目恒为 false */
  titlePending?: boolean
  taskId: number | null
  /** 已查看时间（仅 state='new' 有意义；null=未读） */
  viewedAt: string | null
  createdAt: string | null
}

export interface FollowCheckResult {
  subscriptionId: number
  added: number
  scanned: number
  message: string
  /** 本次清理掉的「已失效」记录数（2026-12-11 平台侧探测已节流，多数检查为 0） */
  removed?: number
}

/** 批量检查单个订阅的结果（error 非空=该订阅失败，其它订阅不受影响） */
export interface FollowSubCheck {
  subscriptionId: number
  creatorName: string | null
  platform: string
  added: number
  removed: number
  message: string | null
  error: string | null
}

/** 批量检查汇总（2026-12-11 提速）：订阅页进页检查 / 工作台后台检查共用 */
export interface FollowCheckDueResult {
  checked: number
  added: number
  removed: number
  failed: number
  results: FollowSubCheck[]
}

export const listFollowSubs = (includeCollectionVideos?: boolean) =>
  http.get<FollowSub[]>('/follow/subs', {
    params: includeCollectionVideos == null ? undefined : { includeCollectionVideos },
  })

/** backfill>0 时同时回填最近 N 条（默认 10，可在设置里调） */
export const addFollowSub = (body: {
  platform: string
  creatorUid: string
  creatorName?: string | null
  avatar?: string | null
  sourceUrl?: string | null
  backfill?: number
}) => http.post<FollowSub>('/follow/subs', body)

export const removeFollowSub = (id: number, opts?: UnsubscribeOptions) =>
  http.delete<void>(`/follow/subs/${id}`, unsubscribeParams(opts) ? { params: unsubscribeParams(opts) } : undefined)

export const setFollowSubEnabled = (id: number, enabled: boolean) =>
  http.post<FollowSub>(`/follow/subs/${id}/enabled`, null, { params: { enabled } })

/** 检查单个订阅（手动「检查/重试」用；后端 10 分钟冷却）。
 *  force=true：用户主动点「重试」时跳过退避与冷却（失败后 30 分钟退避期内的唯一手动出口）。 */
export const checkFollowSub = (id: number, force = false) =>
  http.post<FollowCheckResult>(`/follow/subs/${id}/check`, null, { params: force ? { force } : undefined })

/** 批量检查启用订阅：自动检查走冷却/退避/每页上限；force=true（手动「检查更新」）选择全部启用项并绕过限制。 */
export const checkFollowDue = (force = false) =>
  http.post<FollowCheckDueResult>('/follow/subs/check-due', null, { params: force ? { force } : undefined })

export const backfillFollowSub = (id: number, n: number) =>
  http.post<FollowCheckResult>(`/follow/subs/${id}/backfill`, null, { params: { n } })

/**
 * 动态收件箱（2026-12-06 改版）：
 *  · items        = 应展示的条目：new 全量 + 最近 skipDays 天的 skipped。
 *                   **queued（已生成任务）不再返回**——任务在工作台/频道页可见，留在订阅页只是噪音。
 *  · olderSkipped = 窗口外已收起的已忽略条数（记录仍在库里用于去重，仅不展示）
 *  · skipDays     = 本次窗口天数（后端口径回显）
 */
export interface FollowInbox {
  items: FollowVideo[]
  olderSkipped: number
  skipDays: number
}

export const listFollowInbox = (limit = 200, includeCollectionVideos?: boolean) =>
  http.get<FollowInbox>('/follow/inbox', {
    params: includeCollectionVideos == null ? { limit } : { limit, includeCollectionVideos },
  })

export const followBadge = (includeCollectionVideos?: boolean) =>
  http.get<{ newCount: number; collectionNewCount?: number }>('/follow/badge', {
    params: includeCollectionVideos == null ? undefined : { includeCollectionVideos },
  })

export const setFollowVideoState = (id: number, state: 'new' | 'skipped' | 'viewed') =>
  http.post<void>(`/follow/videos/${id}/state`, null, { params: { state } })

/** 批量标记动态收件箱未读 new 为已查看；all=true 全部，否则只标 ids。返回实际标记条数。 */
export const markFollowInboxViewed = (body?: { ids?: number[]; all?: boolean }) =>
  http.post<number>('/follow/inbox/mark-viewed', body ?? null)

/** 用户点「生成」才建任务（返回任务 id）。
 *  templateId（2026-12-08）：总结模板；null/0=标准总结，-1=灵活总结，>0=自定义（-2 内容总结已下线按标准总结）。
 *  由「生成时选模板」弹窗传入；开关关闭时传工作台左侧当前选中的模板（2026-12-09 用户口径）。 */
export const createTaskFromFollowVideo = (id: number, templateId?: number | null) =>
  http.post<number>(`/follow/videos/${id}/create-task`, null, {
    params: templateId == null || templateId === 0 ? undefined : { templateId },
  })

export const skipAllFollowNew = (subId: number) => http.post<number>(`/follow/subs/${subId}/skip-all`)

/** 从单个视频链接反查创作者（关注页粘贴框用：粘贴视频链接也能关注） */
export interface ResolvedCreator {
  platform: string
  creatorUid: string
  creatorName: string | null
  avatar: string | null
  videoTitle: string | null
}
/** 编辑订阅的展示信息（2026-12-05-8）：只改名称与头像，不改 platform/creatorUid */
export const updateFollowSub = (id: number, body: { creatorName?: string; avatar?: string }) =>
  http.put<FollowSub>(`/follow/subs/${id}`, body)

/** 某订阅的回填历史（2026-12-05-13）：频道页展示，与动态收件箱分开 */
export const listFollowBacklog = (subId: number, limit = 100) =>
  http.get<FollowVideo[]>(`/follow/subs/${subId}/backlog`, { params: { limit } })

/**
 * 封面图地址（#86，2026-12-13）：YouTube 封面域名 `i.ytimg.com` 国内直连常不可达（实测 http=000）。
 * 两层兜底（不依赖任何单一路径）：
 *  ① `coverDirect(v)` = 原 URL 直连——用户浏览器自己走了代理（Clash 系统代理 / 插件）时能直接加载，
 *     这是最快、零服务器成本的一路；
 *  ② 直连失败 → `coverProxySrc(v)` 走后端 `/api/follow/cover`（服务端用 `VID2NOTE_YTDLP_PROXY` 出口拉图，
 *     严格域名白名单）。后端出口也不通时再隐藏图片（保持原来的占位行为）。
 * 只有 platform=youtube 需要这套；B站 等国内可达的封面直接用原 URL。
 */
export function coverDirect(v: Pick<FollowVideo, 'platform' | 'cover'>): string {
  const u = httpsSafeUrl(v.cover)
  if (!u) return ''
  return /^(https?:)?\/\//i.test(u) ? u : ''
}

/** 后端封面代理地址（直连失败时的二级兜底）；非 YouTube 或没有封面时返回空串 */
export function coverProxySrc(v: Pick<FollowVideo, 'platform' | 'cover'>): string {
  const u = (v.cover || '').trim()
  if (!u) return ''
  if (v.platform === 'youtube' && /^https?:\/\//i.test(u)) {
    return `/api/follow/cover?u=${encodeURIComponent(u)}`
  }
  return ''
}

/** <img> 加载失败时调用：第一次失败把 src 换成代理地址（dataset.coverFallback 打标记），再失败才放弃。
 *  @returns true=已切到代理（调用方不用隐藏图）；false=彻底失败（调用方按原逻辑隐藏/显示占位） */
export function onCoverError(ev: Event, v: Pick<FollowVideo, 'platform' | 'cover'>): boolean {
  const img = ev.target as HTMLImageElement | null
  if (!img) return false
  const proxy = coverProxySrc(v)
  if (proxy && img.dataset.coverFallback !== '1') {
    img.dataset.coverFallback = '1'
    img.src = proxy
    return true
  }
  return false
}

/** 频道排序（2026-12-05-7）：传完整 id 序列（置顶在前 + 其余在后） */
export const reorderFollowSubs = (ids: number[]) => http.post<void>('/follow/subs/reorder', ids)

/** 置顶 / 取消置顶 */
export const setFollowSubPinned = (id: number, pinned: boolean) =>
  http.post<void>(`/follow/subs/${id}/pin`, null, { params: { pinned } })

/** 粘贴链接 → 创作者信息（主页链接与视频链接都支持，返回平台/ID/名称/头像） */
export const resolveCreator = (url: string) =>
  http.post<ResolvedCreator>('/follow/resolve-creator', null, { params: { url } })