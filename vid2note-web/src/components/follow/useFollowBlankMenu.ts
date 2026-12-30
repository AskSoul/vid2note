import { computed, reactive } from 'vue'
import type { ContextMenuItem } from '@/components/contextMenuTypes'
import { buildFollowBlankMenuItems, type FollowTab } from './followMenus'

export interface FollowBlankMenuOptions {
  tab: () => FollowTab
  summaryOn: () => boolean
  summaryLoading: () => boolean
  totalNew: () => number
  collectionNew: () => number
  toggleSummary: () => void
  refreshSummary: () => void
  clearDynamics: () => void
  clearCollections: () => void
}

/** 订阅页空白右键菜单（2026-12-27，从 Following.vue 抽出）：保留总结开关 + 按 tab 清理全部红点。 */
export function useFollowBlankMenu(opts: FollowBlankMenuOptions) {
  const blankMenu = reactive({ visible: false, x: 0, y: 0 })
  const blankMenuItems = computed<ContextMenuItem[]>(() => buildFollowBlankMenuItems({
    tab: opts.tab(),
    summaryOn: opts.summaryOn(),
    summaryLoading: opts.summaryLoading(),
    totalNew: opts.totalNew(),
    collectionNew: opts.collectionNew(),
    toggleSummary: opts.toggleSummary,
    clearDynamics: opts.clearDynamics,
    clearCollections: opts.clearCollections,
  }))

  function onPageContextMenu(e: MouseEvent): void {
    const t = e.target as Element | null
    if (t?.closest('.follow-video, .sub-card, .follow-topbar, .follow-paste-wrap, .seg-tabs, button, a, input, textarea, .el-popper')) {
      return
    }
    e.preventDefault()
    blankMenu.x = e.clientX
    blankMenu.y = e.clientY
    blankMenu.visible = true
    opts.refreshSummary()
  }

  return { blankMenu, blankMenuItems, onPageContextMenu }
}
