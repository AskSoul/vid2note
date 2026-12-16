import { http } from './http'

/** #87 网盘（2026-12-15，M1）：百度网盘扫码/粘贴登录 + 目录浏览 + 在线播放 */

export interface DriveStatus {
  connected: boolean
  /** null=尚未校验（刚登录未探测）；false=Cookie 已失效 */
  valid: boolean | null
  message: string | null
}

export interface DriveQrStart {
  sessionId: string
  imageDataUrl: string
  expiresIn: number
}

export interface DriveQrPoll {
  status: 'waiting' | 'scanned' | 'confirmed' | 'expired' | 'error'
  message: string
}

export interface DriveFile {
  name: string
  path: string
  isDir: boolean
  isVideo: boolean
  size: number
  mtime: number | null
  thumb: string | null
  /** #90：该文件已生成的笔记任务（无=null）；状态用于按钮 生成/生成中/打开/重试 */
  taskId: number | null
  taskStatus: string | null
  taskProgress: number | null
}

export interface DriveList {
  dir: string
  parent: string | null
  entries: DriveFile[]
  onlyVideo: boolean
}

export const driveStatus = () => http.get<DriveStatus>('/drive/status')

export const driveImportCookie = (cookie: string) => http.post<DriveStatus>('/drive/login/cookie', { cookie })

export const driveStartQr = () => http.post<DriveQrStart>('/drive/login/qr')

export const drivePollQr = (sessionId: string) =>
  http.get<DriveQrPoll>(`/drive/login/qr/${encodeURIComponent(sessionId)}`)

export const driveLogout = () => http.post<void>('/drive/logout')

export const driveList = (dir: string, onlyVideo: boolean) =>
  http.get<DriveList>('/drive/list', { params: { dir, onlyVideo } })

/** #87 M2：网盘视频 → 生成笔记任务（后端先建 PENDING 任务，流水线下载完整视频后转写/总结） */
export const createDriveTask = (path: string, title: string, templateId?: number | null) =>
  http.post<number>('/drive/create-task', { path, title, templateId })

/**
 * 播放地址（2026-12-15 开源单用户化：账号体系已移除，直连代理地址即可）。
 */
export function driveStreamUrl(path: string): string {
  return `/api/drive/stream?path=${encodeURIComponent(path)}`
}

/**
 * 在百度网盘网页版打开（兜底入口，F）。
 * - 视频：直接走百度自己的视频页路由 `/pfile/video?path=…&theme=light&view_from=personal_file&from=home`
 *   （与 Baidu 前端 `videoLink` 同构；2026-12-15 用真实 Cookie 在无头浏览器验证可加载播放页）。
 * - 其它/文件夹：走文件列表路由，`path` 传目录。
 */
export function baiduPanWebUrl(path: string, isVideo = false): string {
  if (isVideo) {
    return 'https://pan.baidu.com/pfile/video?path=' + encodeURIComponent(path) +
      '&theme=light&view_from=personal_file&from=home'
  }
  return 'https://pan.baidu.com/disk/main#/index?category=all&path=' + encodeURIComponent(path)
}
