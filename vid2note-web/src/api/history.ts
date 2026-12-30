import { http } from './http'

/** 观看历史（2026-11-13，使用+用户两场景）：播放器节流上报，/history 页查看 */

export interface HistoryItemVO {
  taskId: number
  /** display_title 优先（已下架/删除任务为 null） */
  title: string | null
  /** 远程平台封面原值（走 /cover-proxy；null=占位） */
  coverUrl: string | null
  duration: number | null
  position: number | null
  watchedAt: string
  device: string | null
  /** 任务作者名 / 来源平台（2026-12-17 历史页参考图二改版；旧后端无字段时为 null） */
  authorName?: string | null
  platform?: string | null
}

export interface HistoryPageVO {
  records: HistoryItemVO[]
  current: number
  pages: number
  total: number
}

/** 上报观看进度（upsert；Player 节流 ≥15s 一次，pauseAll/ended 立即）。
 *  2026-11-16 观看计数埋点：deltaSeconds=距上次上报净播放秒数（仅真实播放态累计，后端单次封顶 30s）；
 *  fresh=本次会话（进播放器页）首次起播，后端 play_count+1。老客户端不带字段行为兼容。 */
export const reportHistory = (body: {
  taskId: number
  position: number
  duration?: number
  device?: string
  deltaSeconds?: number
  fresh?: boolean
}) => http.post<void>('/history', body)

/** 我的历史（50/页，最近观看倒序） */
export const listHistory = (page = 1) => http.get<HistoryPageVO>('/history', { params: { page } })

/** 删除单条 */
export const removeHistory = (taskId: number) => http.delete<void>(`/history/${taskId}`)

/** 清空全部 */
export const clearHistory = () => http.delete<void>('/history')
