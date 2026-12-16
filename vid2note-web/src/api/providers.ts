import { http } from './http'
import type { ProviderTestResult, ProviderVO } from './types'

export type ProviderKind = 'llm' | 'asr' | 'chat'

export interface SaveProviderBody {
  kind?: ProviderKind
  name?: string
  preset?: string
  baseUrl?: string
  model?: string
  apiKey?: string
  /** 扩展配置（火山 ASR 的 AppID），空串 = 清除 */
  extra?: string
}

export const listProviders = (kind: ProviderKind) => http.get<ProviderVO[]>('/providers', { params: { kind } })

export const createProvider = (body: SaveProviderBody) => http.post<ProviderVO>('/providers', body)

export const updateProvider = (id: number, body: SaveProviderBody) => http.put<ProviderVO>(`/providers/${id}`, body)

export const enableProvider = (id: number) => http.post<void>(`/providers/${id}/enable`)

/** 卡片拖拽排序：ids 为该 kind 的全量显示顺序 */
export const reorderProviders = (kind: ProviderKind, ids: number[]) =>
  http.put<void>('/providers/order', { kind, ids })

export const deleteProvider = (id: number) => http.delete<void>(`/providers/${id}`)

export const testProvider = (id: number) => http.post<ProviderTestResult>(`/providers/${id}/test`)
