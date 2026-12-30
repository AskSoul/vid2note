import { apiFetch, http } from './http'

/**
 * AI 助手对话能力配置（2026-12-15 从管理后台 API 拆出）：
 * 原挂在 api/admin.ts 下，账号/后台删除后只保留 AI 助手真正用到的这两个导出。
 */
export interface AiChatConfig {
  flavor: string
  model: string | null
  /** 思考开关可关（GLM-5.3 恒开=false、generic 无思考参数=false） */
  thinkingSupported: boolean
  /** 思考恒开（GLM-5.3）：模型面板「不思考」禁用并提示 */
  thinkingFixedOn: boolean
  /** 2026-12-21：当前默认是否开启深度思考（全局「关闭深度思考」设置 + 恒开模型）；
   *  模型面板思考深度未显式选择时用它回显默认档（true→高 / false→不思考） */
  thinkingOn?: boolean
  webSearchSupported: boolean
  visionSupported: boolean
  /** 上下文注入字符预算（豁免档 96k / 普通 16k） */
  ctxBudget: number
  /** ★2026-12-08 #6④：当前实际使用的卡 id（null=无可用卡） */
  providerId?: number | null
  /** 当前卡的名称 */
  providerName?: string | null
  /** AI 助手名称（2026-12-18，默认 Vino） */
  aiName?: string
  /** 空会话推荐问题（2026-12-18，按设置顺序，前端最多展示 3 条） */
  aiSuggestions?: string[]
}

export const fetchAiChatConfig = (providerId?: number | null) =>
  http.get<AiChatConfig>('/ai-chat/config', providerId ? { params: { providerId } } : undefined)

/** 2026-12-18：当前 AI 对话会话的真实 Token 用量（服务商返回的 usage，按 pageKey 累计） */
export interface AiChatUsageSummary {
  totalTokens: number
  promptTokens: number
  completionTokens: number
  cacheHitTokens: number
  calls: number
  unreportedCalls: number
}

export interface AiChatUsageLast {
  model: string | null
  providerName: string | null
  promptTokens: number
  completionTokens: number
  cacheHitTokens: number
  totalTokens: number
  reported: boolean
  createdAt: string | null
}

export interface AiChatUsageVO {
  summary: AiChatUsageSummary
  last: AiChatUsageLast | null
}

export const fetchAiChatUsage = (pageKey: string) =>
  http.get<AiChatUsageVO>('/ai-chat/usage', { params: { pageKey } })

/** 当前页后台生成中的 AI 回复（刷新页面恢复） */
export interface AiActiveRunVO {
  active: boolean
  runId: string | null
  userContent: string | null
  userCmid: string | null
  assistantCmid: string | null
}

export const fetchActiveAiRun = (pageKey: string) =>
  http.get<AiActiveRunVO | null>('/ai-chat/stream/active', { params: { pageKey } })

/** 手动停止/引导中断当前页后台 run */
export const cancelAiRun = (pageKey: string) =>
  http.post<{ ok: boolean }>('/ai-chat/cancel', { pageKey })

/** #93 操作确认卡片回传（确认/拒绝） */
export const confirmAiChatAction = (id: string, approved: boolean) =>
  http.post<Record<string, unknown>>('/ai-chat/confirm', { id, approved })

/** 流式对话（POST SSE；非流式业务 JSON 错误由调用方按 content-type 解析） */
export const streamAiChat = (payload: string, signal?: AbortSignal) =>
  apiFetch('/api/ai-chat/stream', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: payload,
    signal,
  })

/** 重连指定 run 的 SSE 事件流（刷新恢复用） */
export const openAiRunStream = (runId: string, signal?: AbortSignal) =>
  apiFetch(`/api/ai-chat/stream/run/${encodeURIComponent(String(runId))}?from=0`, { signal })

/** AI 语音输入转写结果 */
export interface AiVoiceTranscribeVO {
  text: string
  latencyMs?: number
}

export const transcribeAiVoice = (fd: FormData) =>
  http.post<AiVoiceTranscribeVO>('/ai/voice/transcribe', fd)
