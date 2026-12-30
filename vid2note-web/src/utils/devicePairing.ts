/**
 * 设备配对鉴权纯逻辑（#98 2026-12-26）：配对码归一、配对地址拼接、URL 配对码解析、
 * localStorage 凭证读写与门禁判定。与后端 DeviceAuthPolicy / DevicePairingService 口径一致。
 */
export const DEVICE_TOKEN_KEY = 'v2n_device_token'
export const DEVICE_TOKEN_HEADER = 'X-V2N-Device-Token'

export type TokenStorage = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>

export interface DeviceAuthStatusLike {
  loopback: boolean
  paired: boolean
}

function defaultStorage(): TokenStorage | null {
  try {
    return typeof localStorage !== 'undefined' ? localStorage : null
  } catch {
    return null
  }
}

/** 配对码归一：去空白/连字符、转大写，最多 16 位 */
export function normalizePairCode(raw: string | null | undefined): string {
  return (raw || '').trim().toUpperCase().replace(/[\s-]/g, '').slice(0, 16)
}

/** 合法性：6~16 位大写字母/数字（配对码为 8 位无歧义字符，这里放宽便于手输纠错提示） */
export function isValidPairCode(code: string): boolean {
  return /^[A-Z0-9]{6,16}$/.test(normalizePairCode(code))
}

/** 把一次性配对码拼到局域网/Tailscale 地址的 ?pair= 上（保留原有 query 与路径） */
export function buildPairUrl(baseUrl: string, code: string): string {
  const base = (baseUrl || '').trim()
  if (!base) return ''
  const c = normalizePairCode(code)
  try {
    const u = new URL(base)
    if (c) u.searchParams.set('pair', c)
    else u.searchParams.delete('pair')
    return u.toString()
  } catch {
    if (!c) return base
    const sep = base.includes('?') ? '&' : '?'
    return `${base}${sep}pair=${encodeURIComponent(c)}`
  }
}

/** 从 location.search 读取 ?pair=CODE（扫码直达配对）；没有/非法返回空串 */
export function parsePairCodeFromSearch(search: string | null | undefined): string {
  try {
    const params = new URLSearchParams(search || '')
    const code = normalizePairCode(params.get('pair'))
    return isValidPairCode(code) ? code : ''
  } catch {
    return ''
  }
}

export function loadDeviceToken(storage: TokenStorage | null = defaultStorage()): string {
  try {
    return storage?.getItem(DEVICE_TOKEN_KEY) || ''
  } catch {
    return ''
  }
}

export function saveDeviceToken(token: string, storage: TokenStorage | null = defaultStorage()): void {
  try {
    if (token) storage?.setItem(DEVICE_TOKEN_KEY, token)
    else storage?.removeItem(DEVICE_TOKEN_KEY)
  } catch {
    /* 隐私模式等禁用 localStorage 时静默忽略 */
  }
}

export function clearDeviceToken(storage: TokenStorage | null = defaultStorage()): void {
  saveDeviceToken('', storage)
}

/** 启动时是否显示配对门禁：只有非本机且未配对才拦截 */
export function shouldShowPairGate(status: DeviceAuthStatusLike | null | undefined): boolean {
  return !!status && status.loopback !== true && status.paired !== true
}

export function deviceAuthHeaders(token: string): Record<string, string> {
  return token ? { [DEVICE_TOKEN_HEADER]: token } : {}
}

/** 当 URL 带 ?pair=CODE 时的配对后跳转地址（保留其它 query/hash，移除 pair） */
export function stripPairParam(href: string): string {
  try {
    const u = new URL(href)
    u.searchParams.delete('pair')
    const qs = u.searchParams.toString()
    return u.pathname + (qs ? `?${qs}` : '') + u.hash
  } catch {
    return href
  }
}
