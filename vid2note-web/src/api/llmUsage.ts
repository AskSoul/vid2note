import { http } from './http'

/** LLM Token 用量统计（2026-12-18）：设置→大模型「Token 用量」板块 */
export interface LlmUsageSummary {
  totalTokens: number
  promptTokens: number
  completionTokens: number
  cacheHitTokens: number
  calls: number
  unreportedCalls: number
}

export interface LlmUsageBucket {
  key: string
  label: string
  totalTokens: number
  promptTokens: number
  completionTokens: number
  calls: number
}

export interface LlmUsageGroup {
  provider: string
  model?: string | null
  totalTokens: number
  promptTokens: number
  completionTokens: number
  cacheHitTokens: number
  calls: number
}

export interface LlmUsageVO {
  summary: LlmUsageSummary
  buckets: LlmUsageBucket[]
  providers: LlmUsageGroup[]
  models: LlmUsageGroup[]
  from: string
  to: string
  granularity: 'hour' | 'day'
}

export const getLlmUsage = (params: { range?: string; from?: string; to?: string }) =>
  http.get<LlmUsageVO>('/llm-usage', { params })
