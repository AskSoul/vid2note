import { http } from './http'

/** AI 助手长期记忆（#65 P0）：L2 记忆条目 CRUD */
export interface MemoryItem {
  id: number
  scope: string
  title: string
  content: string
  tags: string | null
  source: string
  hitCount: number
  lastUsedAt: string | null
  createdAt: string | null
}

export const listMemories = () => http.get<MemoryItem[]>('/ai-chat/memories')

export const createMemory = (body: { scope?: string; title?: string; content: string; tags?: string }) =>
  http.post<MemoryItem>('/ai-chat/memories', body)

export const updateMemory = (id: number, body: { scope?: string; title?: string; content?: string; tags?: string }) =>
  http.put<MemoryItem>(`/ai-chat/memories/${id}`, body)

export const deleteMemory = (id: number) => http.delete<void>(`/ai-chat/memories/${id}`)

export const clearMemories = () => http.delete<number>('/ai-chat/memories')

/** L1 会话存档 */
export interface SessionItem {
  id: number
  pageKey: string
  title: string | null
  updatedAt: string | null
  /** 2026-12-18：note:<taskId> 对应视频标题（非笔记页/任务已删为 null，前端回退「笔记 #id」） */
  sourceTitle?: string | null
}

export interface ArchivedMessage {
  id: number
  role: string
  content: string | null
  reasoning: string | null
  imageUrls: string[]
  attachNames: string[]
  createdAt: string | null
  /** #83：客户端幂等键（跨设备合并去重） */
  clientMsgId?: string | null
}

/** #83：消息快照 + 清空墓碑（清空前的最大消息 id；null=从未清空） */
export interface SessionMessages {
  messages: ArchivedMessage[]
  clearedSeq: number | null
}

export const listAiSessions = () => http.get<SessionItem[]>('/ai-chat/sessions')

export const getSessionMessages = (pageKey: string, limit = 200) =>
  http.get<SessionMessages>('/ai-chat/sessions/messages', { params: { pageKey, limit } })

/** 追加一轮消息到会话存档（clientMsgId 幂等键由服务端按会话去重） */
export interface ArchiveMessagePayload {
  role: string
  content: string
  reasoning: string | null
  imageUrls: string[]
  attachNames: string[]
  clientMsgId: string | null
}

export const archiveAiSession = (
  pageKey: string,
  messages: ArchiveMessagePayload[],
  clientId?: string,
) => http.post<string>('/ai-chat/sessions/archive', { pageKey, messages, clientId })

export const deleteAiSession = (pageKey: string, resetUsage = false) =>
  http.delete<void>('/ai-chat/sessions', { params: resetUsage ? { pageKey, resetUsage: true } : { pageKey } })