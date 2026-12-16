import axios, { AxiosError, type AxiosRequestConfig } from 'axios'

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

raw.interceptors.response.use(
  (resp) => {
    const body = resp.data
    if (!(body && typeof body === 'object' && typeof body.code === 'number')) return body
    if (body.code === 0) return body.data
    throw new ApiError(body.code, body.msg || '请求失败')
  },
  (error: AxiosError) => {
    const resp = error.response
    const body = resp?.data as { code?: number; msg?: string } | undefined
    if (body && typeof body.code === 'number') {
      throw new ApiError(body.code, body.msg || '请求失败')
    }
    throw new ApiError(-1, error.message || '网络异常')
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
