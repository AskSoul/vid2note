import { http } from './http'
import type { TaskVO } from './types'

/** 本地媒体库（引用模式建任务，不复制文件） */

export interface MediaEntry {
  name: string
  path: string
  size: number | null
}

export interface MediaListVO {
  roots: string[]
  current: string
  parent: string | null
  dirs: MediaEntry[]
  files: MediaEntry[]
}

export const listMedia = (dir?: string) =>
  http.get<MediaListVO>('/local-media/list', { params: dir ? { dir } : {} })

export const importFromLocal = (paths: string[], templateId?: number, groupId?: number | null) =>
  http.post<TaskVO[]>('/local-media/import', { paths, templateId, groupId })

/** 整文件夹扫描（确认弹窗）：目录下的音视频文件数（含子目录） */
export interface FolderScanVO {
  dirName: string
  total: number
}

export const scanFolder = (dir: string) =>
  http.get<FolderScanVO>('/local-media/scan-folder', { params: { dir } })

/** 引入整个文件夹：目录建为分组、子目录建为子分组，文件引用建任务归入对应分组 */
export const importFolder = (dir: string, templateId?: number, groupId?: number | null) =>
  http.post<TaskVO[]>('/local-media/import-folder', { dir, templateId, groupId })
