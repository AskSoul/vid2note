import axios, { AxiosError, AxiosHeaders, type AxiosRequestConfig } from 'axios'
import { DEVICE_TOKEN_HEADER, loadDeviceToken } from '@/utils/devicePairing'
import { t as tr } from '@/i18n'

export class ApiError extends Error {
  constructor(
    public code: number,
    msg: string,
  ) {
    super(msg)
  }
}

/**
 * 2026-12-15 开源单用户化：账号体系已移除，不再有 Bearer / Refresh / 40101 续期链路。
 * 后端所有接口固定以本地用户执行；前端只保留统一错误封装。
 */
const raw = axios.create({
  baseURL: '/api',
  timeout: 120_000,
})

// #98 非本机设备配对凭证：已配对设备把长期 token 放进请求头（同时后端配对时下发 HttpOnly Cookie 供图片/SSE/下载自动携带）
raw.interceptors.request.use((config) => {
  const token = loadDeviceToken()
  if (token) {
    const headers = AxiosHeaders.from(config.headers)
    headers.set(DEVICE_TOKEN_HEADER, token)
    config.headers = headers
  }
  return config
})

raw.interceptors.response.use(
  (resp) => {
    const body = resp.data
    if (!(body && typeof body === 'object' && typeof body.code === 'number')) return body
    if (body.code === 0) return body.data
    throw new ApiError(body.code, body.msg || tr('ui.e6229733'))
  },
  (error: AxiosError) => {
    const resp = error.response
    const body = resp?.data as { code?: number; msg?: string } | undefined
    if (body && typeof body.code === 'number') {
      if (body.code === 40101 && typeof window !== 'undefined') {
        window.dispatchEvent(new CustomEvent('v2n-device-unauthorized'))
      }
      throw new ApiError(body.code, body.msg || tr('ui.e6229733'))
    }
    throw new ApiError(-1, error.message || tr('ui.0076075a'))
  },
)

export const http = {
  get<T>(url: string, cfg?: AxiosRequestConfig): Promise<T> {
    return raw.get(url, cfg) as Promise<T>
  },
  post<T>(url: string, body?: unknown, cfg?: AxiosRequestConfig): Promise<T> {
    return raw.post(url, body ?? null, cfg) as Promise<T>
  },
  put<T>(url: string, body?: unknown, cfg?: AxiosRequestConfig): Promise<T> {
    return raw.put(url, body ?? null, cfg) as Promise<T>
  },
  delete<T>(url: string, cfg?: AxiosRequestConfig): Promise<T> {
    return raw.delete(url, cfg) as Promise<T>
  },
}

/**
 * 流式/原始 Response 请求封装（SSE 等 axios 不擅长的场景）：
 * 与 http 同口径携带设备配对令牌；响应非 2xx 且 JSON body code=40101 时派发失效事件。
 * 调用方自行检查 content-type/HTTP 状态并读取流或错误 JSON。
 */
export async function apiFetch(url: string, init: RequestInit = {}): Promise<Response> {
  const headers = new Headers(init.headers)
  const token = loadDeviceToken()
  if (token) headers.set(DEVICE_TOKEN_HEADER, token)
  const res = await fetch(url, { ...init, headers })
  if (!res.ok && typeof window !== 'undefined') {
    try {
      const body = (await res.clone().json()) as { code?: number } | null
      if (body?.code === 40101) {
        window.dispatchEvent(new CustomEvent('v2n-device-unauthorized'))
      }
    } catch {
      /* 非 JSON 错误响应：不吞原始响应，由调用方按 HTTP 状态处理 */
    }
  }
  return res
}
