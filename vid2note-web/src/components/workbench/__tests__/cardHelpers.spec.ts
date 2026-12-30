import { describe, expect, it } from 'vitest'
import type { TaskVO } from '@/api/types'
import {
  cardTimeFallbackOf, cardTimeOf, cardTimeShortOf, cardTimeTitleOf, coverSrcOf,
  isLiveStatus, liveLabel, liveTitle, statusType,
} from '../cardHelpers'

const base = (p: Partial<TaskVO> = {}): TaskVO => ({
  id: 1, taskType: 1, platform: 'bilibili', sourceUrl: 'https://x', title: '标题',
  status: 'DONE', progress: 100, createdAt: '2026-12-25T10:00:00', updatedAt: '2026-12-25T10:00:00',
  ...p,
} as TaskVO)

describe('cardHelpers', () => {
  it('coverSrcOf 按本地封面 > 代理封面 > 远程封面顺序回退', () => {
    expect(coverSrcOf(base({ coverFileUrl: '/f.jpg', coverProxyUrl: '/p', coverUrl: 'https://c' }))).toBe('/f.jpg')
    expect(coverSrcOf(base({ coverProxyUrl: '/p', coverUrl: 'https://c' }))).toBe('/p')
    expect(coverSrcOf(base({ coverUrl: 'https://c', id: 9 }))).toBe('/api/tasks/9/cover-proxy')
    expect(coverSrcOf(base())).toBeNull()
  })

  it('cardTimeOf/Short/Title/Fallback 处理 published 缺失回退 createdAt', () => {
    const t = base({ createdAt: '2026-12-25T10:00:00', publishedAt: '2026-12-01T08:00:00' })
    expect(cardTimeOf(t, 'published')).toBe('2026-12-01T08:00:00')
    expect(cardTimeOf(t, 'created')).toBe('2026-12-25T10:00:00')
    expect(cardTimeShortOf(t, 'published')).toBe('12-01')
    expect(cardTimeFallbackOf(t, 'published')).toBe(false)
    expect(cardTimeTitleOf(t, 'published')).toBe('视频发布时间')
    expect(cardTimeTitleOf(t, 'created')).toBe('任务创建时间')

    const noPub = base({ createdAt: '2026-12-25T10:00:00' })
    expect(cardTimeOf(noPub, 'published')).toBe('2026-12-25T10:00:00')
    expect(cardTimeFallbackOf(noPub, 'published')).toBe(true)
    expect(cardTimeTitleOf(noPub, 'published')).toBe('任务创建时间（该视频未采集到发布时间）')
  })

  it('liveLabel/liveTitle/statusType/isLiveStatus 映射状态', () => {
    expect(isLiveStatus(base({ status: 'FAILED' }))).toBe(true)
    expect(isLiveStatus(base({ status: 'SUMMARIZING', progress: 42 }))).toBe(true)
    expect(isLiveStatus(base({ status: 'DONE' }))).toBe(false)
    expect(liveLabel(base({ status: 'FAILED' }))).toBe('失败')
    expect(liveLabel(base({ status: 'SUMMARIZING', progress: 42 }))).toContain('42%')
    expect(liveTitle(base({ status: 'FAILED', errorMsg: '炸了' }))).toBe('炸了')
    expect(liveTitle(base({ status: 'SUMMARIZING', stepDetail: '总结中' }))).toBe('总结中')
    expect(statusType('DONE')).toBe('success')
    expect(statusType('FAILED')).toBe('danger')
    expect(statusType('SUMMARIZING')).toBe('primary')
    expect(statusType('WHATEVER')).toBe('info')
  })
})
