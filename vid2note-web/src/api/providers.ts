import { http } from './http'
import type { ProviderTestResult, ProviderVO } from './types'

export type ProviderKind = 'llm' | 'asr' | 'chat'
export type ModelKind = 'llm' | 'asr'
export type ProviderRole = 'llm' | 'chat' | 'asr'

export interface ProviderModelInput {
  kind: ModelKind
  model: string
}

export interface SaveProviderBody {
  kind?: ProviderKind
  name?: string
  preset?: string
  baseUrl?: string
  model?: string
  apiKey?: string
  /** 扩展配置（火山 ASR 的 AppID），空串 = 清除 */
  extra?: string
  /** 一个供应商可带多个模型（2026-12-21 参考 Mika） */
  models?: ProviderModelInput[]
}

export interface ProviderModelVO {
  id: number
  providerId: number
  kind: ModelKind
  model: string | null
  /** 语言模型是否支持看图（视觉/多模态）；后端按模型名判断 */
  visionSupported?: boolean
  /** 语言模型是否支持联网搜索；后端按供应商 flavor + 模型名判断 */
  webSearchSupported?: boolean
  /** 2026-12-22 A+C：最近检测是否可用（null/undefined=未检测） */
  healthOk?: boolean | null
  healthMsg?: string | null
  /** 最近检测时间（epoch ms） */
  healthCheckedAt?: number | null
  /** 配额耗尽冷却截止时间（epoch ms，此前保持不可用不重复检测） */
  healthRetryAt?: number | null
}

export interface ModelHealthVO {
  ok: boolean
  message: string
  checkedAt: number
  retryAt?: number | null
  cached: boolean
}

export interface ProviderDetailVO {
  id: number
  kind: ModelKind
  name: string
  preset: string | null
  baseUrl: string | null
  apiKeyMasked: string | null
  extra: string | null
  models: ProviderModelVO[]
}

export interface ProviderRolesVO {
  llm: number | null
  chat: number | null
  asr: number | null
}

export interface ProviderSettingsVO {
  providers: ProviderDetailVO[]
  roles: ProviderRolesVO
}

export interface RemoteModelsVO {
  ok: boolean
  models: string[]
  /** 按模型名区分：大模型 / 语音识别 / 其他（向量、重排、TTS、绘图等） */
  llmModels?: string[]
  asrModels?: string[]
  otherModels?: string[]
  message: string
}

export const getProviderSettings = () => http.get<ProviderSettingsVO>('/providers/settings')

/** 旧接口：按 kind 展开到模型层的列表（保留兼容） */
export const listProviders = (kind: ProviderKind) => http.get<ProviderVO[]>('/providers', { params: { kind } })

export const createProvider = (body: SaveProviderBody) => http.post<ProviderDetailVO>('/providers', body)

export const updateProvider = (id: number, body: SaveProviderBody) => http.put<ProviderDetailVO>(`/providers/${id}`, body)

export const enableProvider = (id: number) => http.post<void>(`/providers/${id}/enable`)

/** 卡片拖拽排序：ids 为供应商显示顺序（kind 兼容旧调用，可空） */
export const reorderProviders = (kind: ProviderKind | null, ids: number[]) =>
  http.put<void>('/providers/order', { kind, ids })

export const deleteProvider = (id: number) => http.delete<void>(`/providers/${id}`)

export const testProvider = (id: number) => http.post<ProviderTestResult>(`/providers/${id}/test`)

/* ---------- 多模型 + 用途分配（2026-12-21） ---------- */
export const addProviderModel = (providerId: number, body: ProviderModelInput) =>
  http.post<ProviderModelVO>(`/providers/${providerId}/models`, body)

export const updateProviderModel = (modelId: number, body: ProviderModelInput) =>
  http.put<ProviderModelVO>(`/providers/models/${modelId}`, body)

export const deleteProviderModel = (modelId: number) => http.delete<void>(`/providers/models/${modelId}`)

export const testProviderModel = (modelId: number) =>
  http.post<ProviderTestResult>(`/providers/models/${modelId}/test`)

/** 自动可用性检测（2026-12-22 A+C：服务端 10 分钟缓存 + 配额耗尽冷却；force=true 强制重检） */
export const checkModelHealth = (modelId: number, force = false) =>
  http.post<ModelHealthVO>(`/providers/models/${modelId}/health`, null, { params: { force } })

export const fetchProviderModels = (providerId: number) =>
  http.post<RemoteModelsVO>(`/providers/${providerId}/fetch-models`)

export const setProviderRole = (role: ProviderRole, modelId: number | null) =>
  http.put<void>('/providers/roles', { role, modelId })
