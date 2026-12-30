import { describe, expect, it } from 'vitest'
import { playerDownloadMenu } from '../playerDownloadMenu'

describe('playerDownloadMenu (#102)', () => {
  it('下载菜单恰为 8 项且顺序/标签符合方案 A', () => {
    const items = playerDownloadMenu(null)
    expect(items.map((i) => i.cmd)).toEqual(['txt', 'article', 'srt', 'markdown', 'quick', 'audio', 'video', 'map'])
    expect(items.map((i) => i.label)).toEqual(['文稿', '文章', '字幕', '总结', '随记', '音频', '视频', '导图'])
    expect(items.some((i) => i.label.includes('TXT') || i.label.includes('SRT') || i.label.includes('PDF'))).toBe(false)
  })

  it('视频/导图项按 note 数据置灰，其它项始终可用', () => {
    const empty = playerDownloadMenu(null)
    expect(empty.find((i) => i.cmd === 'video')?.disabled).toBe(true)
    expect(empty.find((i) => i.cmd === 'map')?.disabled).toBe(true)
    const full = playerDownloadMenu({ mediaUrl: 'a.mp4', mapTree: { content: 'x' } } as never)
    expect(full.find((i) => i.cmd === 'video')?.disabled).toBe(false)
    expect(full.find((i) => i.cmd === 'map')?.disabled).toBe(false)
    expect(full.filter((i) => i.disabled).length).toBe(0)
  })

  it('字幕项提示包含可在弹窗导出 PDF', () => {
    const srt = playerDownloadMenu(null).find((i) => i.cmd === 'srt')
    expect(srt?.title).toContain('导出字幕 PDF')
  })
})
