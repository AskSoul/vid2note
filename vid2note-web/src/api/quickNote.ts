import { http } from './http'

/** 随手笔记（2026-12-15）：播放器总结区「随记」与字幕页「随手笔记」共用同一份 Markdown。 */
export const getQuickNote = (taskId: number) => http.get<string>(`/tasks/${taskId}/quick-note`)

export const saveQuickNote = (taskId: number, content: string) =>
  http.put<string>(`/tasks/${taskId}/quick-note`, { content })
