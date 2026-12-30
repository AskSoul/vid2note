import { describe, expect, it } from 'vitest'
import {
  buildCaUrl,
  buildLanUrl,
  isLocalHost,
  isValidLanIp,
  normalizeTailscaleUrl,
} from '../mobileConnectHelpers'

describe('mobileConnectHelpers (#99)', () => {
  it('局域网地址与 CA 下载地址口径（8443 / 8801）', () => {
    expect(buildLanUrl('10.0.0.8')).toBe('https://10.0.0.8:8443/')
    expect(buildCaUrl('10.0.0.8')).toBe('http://10.0.0.8:8801/ca.crt')
  })

  it('LAN IP 校验与本地 host 识别', () => {
    expect(isValidLanIp('192.168.1.20')).toBe(true)
    expect(isValidLanIp('999.1.1.1')).toBe(false)
    expect(isValidLanIp('abc')).toBe(false)
    expect(isLocalHost('localhost')).toBe(true)
    expect(isLocalHost('127.0.0.1')).toBe(true)
    expect(isLocalHost('10.0.0.8')).toBe(false)
  })

  it('Tailscale 地址校验：trim、去尾斜杠、必须 https', () => {
    expect(normalizeTailscaleUrl('  https://my-pc.tail1234.ts.net/  ')).toEqual({
      ok: true,
      url: 'https://my-pc.tail1234.ts.net',
    })
    expect(normalizeTailscaleUrl('https://a.ts.net/path///')).toEqual({ ok: true, url: 'https://a.ts.net/path' })
    const http = normalizeTailscaleUrl('http://a.ts.net')
    expect(http.ok).toBe(false)
    expect(!http.ok && http.error).toContain('https://')
    expect(normalizeTailscaleUrl('').ok).toBe(false)
    expect(normalizeTailscaleUrl('not a url').ok).toBe(false)
    expect(normalizeTailscaleUrl('https://user:pass@a.ts.net').ok).toBe(false)
  })
})
