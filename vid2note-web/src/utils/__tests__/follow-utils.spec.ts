import { describe, expect, it } from 'vitest'
import {
  analyzeLink,
  clipUnsubGroupName,
  creatorHomeUrl,
  extractSubscribeUrl,
  fmtDur,
  nextUnsubGroupName,
  parseCreatorInput,
} from '../follow'

describe('follow utils（订阅页纯逻辑）', () => {
  it('analyzeLink 区分合集/播放列表与创作者/视频链接', () => {
    expect(analyzeLink('https://space.bilibili.com/123/lists/456?type=season')).toEqual({
      platform: 'bilibili',
      collectionUrl: 'https://space.bilibili.com/123/lists/456?type=season',
    })
    expect(analyzeLink('看看这个 https://www.youtube.com/playlist?list=PLabc123')).toMatchObject({
      platform: 'youtube',
      collectionUrl: '看看这个 https://www.youtube.com/playlist?list=PLabc123',
    })
    expect(analyzeLink('https://space.bilibili.com/123')).toEqual({ platform: 'bilibili', creatorUid: '123' })
    expect(analyzeLink('https://www.youtube.com/@demo')).toEqual({ platform: 'youtube', creatorUid: '@demo' })
    expect(analyzeLink('https://www.bilibili.com/video/BV1xx411c7mD')).toEqual({
      platform: 'bilibili',
      videoUrl: 'https://www.bilibili.com/video/BV1xx411c7mD',
    })
    expect(analyzeLink('随便一段话')).toBeNull()
  })

  it('extractSubscribeUrl 支持从分享文本提取合集/播放列表链接', () => {
    expect(extractSubscribeUrl('【合集】 https://space.bilibili.com/123/lists/456?type=series 分享'))
      .toBe('https://space.bilibili.com/123/lists/456?type=series')
    expect(extractSubscribeUrl('space.bilibili.com/123/lists/456?type=season'))
      .toBe('https://space.bilibili.com/123/lists/456?type=season')
    expect(extractSubscribeUrl('https://www.youtube.com/playlist?list=PLabc123'))
      .toBe('https://www.youtube.com/playlist?list=PLabc123')
    expect(extractSubscribeUrl('  ')).toBeNull()
  })

  it('parseCreatorInput 兼容既有创作者输入', () => {
    expect(parseCreatorInput('bilibili', 'space.bilibili.com/123')).toBe('123')
    expect(parseCreatorInput('bilibili', '456')).toBe('456')
    expect(parseCreatorInput('youtube', 'https://www.youtube.com/@demo')).toBe('@demo')
    expect(parseCreatorInput('youtube', 'UC12345678901234567890')).toBe('UC12345678901234567890')
    expect(parseCreatorInput('bilibili', 'not-a-uid')).toBeNull()
  })

  it('fmtDur 与 creatorHomeUrl 行为不变', () => {
    expect(fmtDur(65)).toBe('1:05')
    expect(fmtDur(3661)).toBe('1:01:01')
    expect(creatorHomeUrl({ sourceUrl: 'https://www.youtube.com/channel/UC1/videos', platform: 'youtube', creatorUid: 'UC1' }))
      .toBe('https://www.youtube.com/channel/UC1')
    expect(creatorHomeUrl({ sourceUrl: null, platform: 'bilibili', creatorUid: '123' }))
      .toBe('https://space.bilibili.com/123')
  })

  it('取消订阅移入分组名：空名兜底、32 字符截断与同名序号', () => {
    expect(clipUnsubGroupName('  测试频道  ')).toBe('测试频道')
    expect(clipUnsubGroupName('')).toBe('订阅任务')
    expect(clipUnsubGroupName('a'.repeat(40)).length).toBe(32)
    expect(nextUnsubGroupName('测试频道')).toBe('测试频道 (2)')
    const long = nextUnsubGroupName('a'.repeat(40), 3)
    expect(long.length).toBe(32)
    expect(long.endsWith(' (3)')).toBe(true)
  })
})
