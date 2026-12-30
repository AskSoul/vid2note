import { describe, expect, it } from 'vitest'
import {
  DEVICE_TOKEN_KEY,
  buildPairUrl,
  clearDeviceToken,
  deviceAuthHeaders,
  isValidPairCode,
  loadDeviceToken,
  normalizePairCode,
  parsePairCodeFromSearch,
  saveDeviceToken,
  shouldShowPairGate,
  stripPairParam,
  type TokenStorage,
} from '../devicePairing'

function memoryStorage(): TokenStorage {
  const map = new Map<string, string>()
  return {
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => {
      map.set(k, v)
    },
    removeItem: (k: string) => {
      map.delete(k)
    },
  }
}

describe('#98 设备配对纯逻辑', () => {
  it('配对码归一与校验', () => {
    expect(normalizePairCode(' abcd-2345 ')).toBe('ABCD2345')
    expect(normalizePairCode('a b c d')).toBe('ABCD')
    expect(isValidPairCode('abcd2345')).toBe(true)
    expect(isValidPairCode('abc')).toBe(false)
    expect(isValidPairCode('AB!@#$%^')).toBe(false)
  })

  it('配对地址拼接保留原 query/hash', () => {
    expect(buildPairUrl('https://10.0.0.77:8443/', 'abcd2345')).toBe('https://10.0.0.77:8443/?pair=ABCD2345')
    expect(buildPairUrl('https://x.ts.net/app?tab=1#h', 'CODE1234')).toBe(
      'https://x.ts.net/app?tab=1&pair=CODE1234#h',
    )
    expect(buildPairUrl('https://10.0.0.77:8443/?pair=OLD', '')).toBe('https://10.0.0.77:8443/')
    expect(buildPairUrl('', 'ABCD2345')).toBe('')
  })

  it('从 search 解析 ?pair= 并忽略非法值', () => {
    expect(parsePairCodeFromSearch('?pair=abcd-2345&x=1')).toBe('ABCD2345')
    expect(parsePairCodeFromSearch('?foo=1')).toBe('')
    expect(parsePairCodeFromSearch('?pair=!!')).toBe('')
    expect(parsePairCodeFromSearch('')).toBe('')
  })

  it('本地凭证存取与清除', () => {
    const s = memoryStorage()
    expect(loadDeviceToken(s)).toBe('')
    saveDeviceToken('v2n_dt_xxx', s)
    expect(s.getItem(DEVICE_TOKEN_KEY)).toBe('v2n_dt_xxx')
    expect(loadDeviceToken(s)).toBe('v2n_dt_xxx')
    clearDeviceToken(s)
    expect(loadDeviceToken(s)).toBe('')
  })

  it('门禁判定与请求头', () => {
    expect(shouldShowPairGate(null)).toBe(false)
    expect(shouldShowPairGate({ loopback: true, paired: false })).toBe(false)
    expect(shouldShowPairGate({ loopback: false, paired: true })).toBe(false)
    expect(shouldShowPairGate({ loopback: false, paired: false })).toBe(true)
    expect(deviceAuthHeaders('tok')).toEqual({ 'X-V2N-Device-Token': 'tok' })
    expect(deviceAuthHeaders('')).toEqual({})
  })

  it('配对后移除 URL pair 参数保留其它参数与 hash', () => {
    expect(stripPairParam('https://10.0.0.77:8443/settings?tab=general&pair=ABCD2345#top')).toBe(
      '/settings?tab=general#top',
    )
    expect(stripPairParam('https://10.0.0.77:8443/?pair=ABCD2345')).toBe('/')
  })
})
