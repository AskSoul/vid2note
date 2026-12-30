import { http } from './http'

/** 随手笔记（2026-12-15）：播放器总结区「随记」与字幕页「随手笔记」共用同一份 Markdown。 */
export const getQuickNote = (taskId: number) => http.get<string>(`/tasks/${taskId}/quick-note`)

export const saveQuickNote = (taskId: number, content: string) =>
  http.put<string>(`/tasks/${taskId}/quick-note`, { content })

export interface QuickNoteState {
  content: string
  revision: string
}

/** 自动保存状态：正文 + 版本号（与旧 GET/PUT 分开，保持旧探针/下载兼容） */
export const getQuickNoteState = (taskId: number) =>
  http.get<QuickNoteState>(`/tasks/${taskId}/quick-note/state`)

export const saveQuickNoteState = (
  taskId: number,
  content: string,
  baseRevision: string | null,
  clear = false,
) =>
  http.put<QuickNoteState>(`/tasks/${taskId}/quick-note/state`, {
    content,
    baseRevision,
    clear,
  })
