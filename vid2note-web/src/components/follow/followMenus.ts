import { Box, Delete, Link, RefreshRight, VideoPlay, View } from '@element-plus/icons-vue'
import type { FollowVideo } from '@/api/follow'
import type { ContextMenuItem } from '@/components/contextMenuTypes'
import { menuToggleState } from '@/utils/followViewed'
import { t as tr } from '@/i18n'

/** 订阅页动态行/空白右键菜单构建（2026-12-27，抽离避免 Following.vue 继续变大）。 */

export interface FollowVideoMenuActions {
  openExternal: (url: string) => void
  generate: () => void
  ignore: () => void
  markViewed: () => void
  markNew: () => void
}

/** 动态条目行右键菜单：打开原视频 | sep | 生成 | 忽略 | 设为已查看/设为新视频；skipped 行不开放。 */
export function buildFollowVideoMenuItems(v: FollowVideo, a: FollowVideoMenuActions): ContextMenuItem[] {
  if (v.state !== 'new') return []
  const items: ContextMenuItem[] = []
  if (v.videoUrl) {
    items.push({ key: 'open', label: tr('follow.a38fd6da'), icon: Link, action: () => a.openExternal(v.videoUrl) })
  }
  if (items.length) items.push({ key: 'sep1', label: '', divider: true })
  items.push({ key: 'generate', label: tr('follow.a328d9a7'), icon: VideoPlay, primary: true, action: a.generate })
  items.push({ key: 'ignore', label: tr('follow.bf836e0e'), icon: Box, action: a.ignore })
  const toggle = menuToggleState(v)
  if (toggle === 'viewed') {
    items.push({ key: 'mark-viewed', label: tr('follow.573b479e'), icon: View, action: a.markViewed })
  } else if (toggle === 'new') {
    items.push({ key: 'mark-new', label: tr('follow.3f1cc170'), icon: RefreshRight, action: a.markNew })
  }
  return items
}

export type FollowTab = 'dynamics' | 'channels' | 'collections'

export interface FollowBlankMenuCtx {
  tab: FollowTab
  summaryOn: boolean
  summaryLoading: boolean
  totalNew: number
  collectionNew: number
  toggleSummary: () => void
  clearDynamics: () => void
  clearCollections: () => void
}

/** 订阅页空白右键菜单：保留「总结开启/关闭」；动态/合集按 tab 追加「清理全部红点」。 */
export function buildFollowBlankMenuItems(ctx: FollowBlankMenuCtx): ContextMenuItem[] {
  const items: ContextMenuItem[] = [
    {
      key: 'summary',
      label: ctx.summaryOn ? tr('follow.67f98113') : tr('follow.9e5ab465'),
      checked: ctx.summaryOn,
      disabled: ctx.summaryLoading,
      action: () => ctx.toggleSummary(),
    },
  ]
  if (ctx.tab === 'dynamics' && ctx.totalNew > 0) {
    items.push({ key: 'clear-dynamics', label: tr('follow.5139bc4c'), icon: Delete, action: () => ctx.clearDynamics() })
  }
  if (ctx.tab === 'collections' && ctx.collectionNew > 0) {
    items.push({ key: 'clear-collections', label: tr('follow.5139bc4c'), icon: Delete, action: () => ctx.clearCollections() })
  }
  return items
}
