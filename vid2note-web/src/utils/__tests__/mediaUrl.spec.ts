import { afterEach, describe, expect, it, vi } from 'vitest'
import { coverSrcFor, httpsSafeUrl } from '../mediaUrl'

describe('mediaUrl HTTPS 混合内容处理', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('HTTPS 页面把 http:// 图片升级为 https://，http 页面/相对地址原样', () => {
    vi.stubGlobal('location', { protocol: 'https:' })
    expect(httpsSafeUrl('http://i2.hdslb.com/a.jpg')).toBe('https://i2.hdslb.com/a.jpg')
    expect(httpsSafeUrl('https://i2.hdslb.com/a.jpg')).toBe('https://i2.hdslb.com/a.jpg')
    expect(httpsSafeUrl('/api/files/1/a.jpg')).toBe('/api/files/1/a.jpg')
    vi.stubGlobal('location', { protocol: 'http:' })
    expect(httpsSafeUrl('http://i2.hdslb.com/a.jpg')).toBe('http://i2.hdslb.com/a.jpg')
  })

  it('任务远端封面走同源 cover-proxy，本地相对地址原样', () => {
    expect(coverSrcFor('http://i2.hdslb.com/a.jpg', 123)).toBe('/api/tasks/123/cover-proxy')
    expect(coverSrcFor('https://i2.hdslb.com/a.jpg', 123)).toBe('/api/tasks/123/cover-proxy')
    expect(coverSrcFor('/api/files/123/cover.jpg?token=x', 123)).toBe('/api/files/123/cover.jpg?token=x')
    expect(coverSrcFor('', 123)).toBeNull()
  })

  it('缺少 taskId 时远端封面在 HTTPS 页面升级 https', () => {
    vi.stubGlobal('location', { protocol: 'https:' })
    expect(coverSrcFor('http://i2.hdslb.com/a.jpg', null)).toBe('https://i2.hdslb.com/a.jpg')
  })
})
