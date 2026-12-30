import { t as tr } from '@/i18n'
/**
 * 手机连接弹窗纯逻辑（#99 2026-12-26）：局域网地址/CA 链接拼接、Tailscale 地址校验、IP 数据源读取。
 * 静态文件 `/lan-ip.txt` 由 nginx 直接 alias 到 /etc/nginx/certs/server-ip.txt（与 mobile-url.bat 同口径）。
 */
const IPV4 = /^(25[0-5]|2[0-4]\d|1?\d?\d)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}$/
const IPV6ISH = /^[0-9a-fA-F:]+$/

export function isValidLanIp(v: string): boolean {
  const s = (v || '').trim()
  if (!s || s.length > 45) return false
  if (IPV4.test(s)) return true
  return s.includes(':') && IPV6ISH.test(s)
}

export function isLocalHost(host: string): boolean {
  const h = (host || '').toLowerCase()
  return h === 'localhost' || h === '127.0.0.1' || h === '::1' || h === '[::1]'
}

export function buildLanUrl(ip: string): string {
  return `https://${ip.trim()}:8443/`
}

export function buildCaUrl(ip: string): string {
  return `http://${ip.trim()}:8801/ca.crt`
}

export type TailscaleUrlResult = { ok: true; url: string } | { ok: false; error: string }

/** 手动 Tailscale 地址校验：trim、去尾斜杠、必须 https://，返回可读中文错误 */
export function normalizeTailscaleUrl(raw: string): TailscaleUrlResult {
  const s = (raw || '').trim()
  if (!s) return { ok: false, error: tr('ai.4ce92344') }
  let u: URL
  try {
    u = new URL(s)
  } catch {
    return { ok: false, error: tr('ai.a4d658d2') }
  }
  if (u.protocol !== 'https:') return { ok: false, error: tr('ai.8c0da78b') }
  if (!u.hostname) return { ok: false, error: tr('ai.ccfe2f97') }
  if (u.username || u.password) return { ok: false, error: tr('ai.447ede74') }
  const url = u.href.replace(/\/+$/, '')
  if (url.length > 255) return { ok: false, error: tr('ai.f5d3cf95') }
  return { ok: true, url }
}

/** 获取当前局域网 IP：优先 /lan-ip.txt（nginx alias server-ip.txt），失败时回退非本地 hostname */
export async function resolveLanIp(): Promise<string> {
  try {
    const r = await fetch('/lan-ip.txt', { cache: 'no-store' })
    if (r.ok) {
      const text = (await r.text()).trim()
      const first = text.split(/\s+/)[0] || ''
      if (isValidLanIp(first)) return first
    }
  } catch {
    /* fallthrough */
  }
  try {
    const host = typeof location !== 'undefined' ? location.hostname : ''
    if (host && !isLocalHost(host) && isValidLanIp(host)) return host
  } catch {
    /* ignore */
  }
  return ''
}

/** 复制文本：优先 Clipboard API，失败回退隐藏 textarea + execCommand */
export async function copyText(text: string): Promise<boolean> {
  if (!text) return false
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    /* fallthrough */
  }
  try {
    const ta = document.createElement('textarea')
    ta.value = text
    ta.style.position = 'fixed'
    ta.style.left = '-9999px'
    document.body.appendChild(ta)
    ta.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(ta)
    return ok
  } catch {
    return false
  }
}
