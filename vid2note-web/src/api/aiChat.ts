import { http } from './http'

/**
 * AI 助手对话能力配置（2026-12-15 从管理后台 API 拆出）：
 * 原挂在 api/admin.ts 下，账号/后台删除后只保留 AI 助手真正用到的这两个导出。
 */
export interface AiChatConfig {
  flavor: string
  model: string | null
  /** 思考开关可关（GLM-5.3 恒开=false、generic 无思考参数=false） */
  thinkingSupported: boolean
  /** 思考恒开（GLM-5.3）：置灰原因 */
  thinkingFixedOn: boolean
  webSearchSupported: boolean
  visionSupported: boolean
  /** 上下文注入字符预算（豁免档 96k / 普通 16k） */
  ctxBudget: number
  /** ★2026-12-08 #6④：当前实际使用的卡 id（null=无可用卡） */
  providerId?: number | null
  /** 当前卡的名称 */
  providerName?: string | null
}

export const fetchAiChatConfig = (providerId?: number | null) =>
  http.get<AiChatConfig>('/ai-chat/config', providerId ? { params: { providerId } } : undefined)
