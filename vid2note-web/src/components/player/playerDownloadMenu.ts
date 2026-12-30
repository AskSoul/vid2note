import type { NoteVO } from '@/api/types'
import { t as tr } from '@/i18n'

/**
 * 播放器下载菜单项（桌面顶栏 PlayerTopbar 与手机顶栏 Player.template.html 共用唯一配置，
 * 2026-12-26 #102 收敛：前三项去格式后缀、思维导图→导图、移除独立「字幕 PDF」项
 * 改由「字幕」下载弹窗内「导出 PDF…」入口进入）。
 * command 值与既有下载逻辑契约保持不变：txt/article/srt/markdown/quick/audio/video/map。
 */
export interface PlayerDownloadMenuItem {
  cmd: 'txt' | 'article' | 'srt' | 'markdown' | 'quick' | 'audio' | 'video' | 'map'
  label: string
  title: string
  divided?: boolean
  disabled?: boolean
}

export function playerDownloadMenu(note: NoteVO | null): PlayerDownloadMenuItem[] {
  return [
    {
      cmd: 'txt',
      label: tr('player.4337700c'),
      title: tr('player.110484cd'),
    },
    {
      cmd: 'article',
      label: tr('player.debf4810'),
      title: tr('player.749f66a9'),
    },
    {
      cmd: 'srt',
      label: tr('player.fc9d61f9'),
      divided: true,
      title: tr('player.39767b2f'),
    },
    {
      cmd: 'markdown',
      label: tr('player.9f9010cf'),
      title: tr('player.f76ab81b'),
    },
    {
      cmd: 'quick',
      label: tr('player.61aa10b5'),
      title: tr('player.7177ac48'),
    },
    {
      cmd: 'audio',
      label: tr('player.eb899c09'),
      title: tr('player.941bfab9'),
    },
    {
      cmd: 'video',
      label: tr('player.52fd025a'),
      title: tr('player.c7323407'),
      disabled: !note?.downloadVideoUrl && !note?.mediaUrl,
    },
    {
      cmd: 'map',
      label: tr('player.8c28124f'),
      divided: true,
      title: tr('player.6e7352d4'),
      disabled: !note?.mapTree,
    },
  ]
}
