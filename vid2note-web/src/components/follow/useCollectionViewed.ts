import { computed, reactive, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Delete } from '@element-plus/icons-vue'
import {
  markCollectionEntriesViewed,
  setCollectionVideoState,
  type CollectionEntry,
} from '@/api/followCollections'
import type { ContextMenuItem } from '@/components/contextMenuTypes'
import { uiPrefs } from '@/stores/uiPrefs'
import { isUnreadNew } from '@/utils/followViewed'
import { useFollowSeenTracker } from '@/composables/useFollowSeenTracker'
import { t as tr } from '@/i18n'

export interface CollectionViewedOptions {
  collectionId: () => number
  entries: Ref<CollectionEntry[]>
  entriesLoaded: Ref<boolean>
  reload: () => Promise<void>
}

/**
 * 合集详情页已查看交互（2026-12-27，从 CollectionPage 抽出控制 800 行）：
 * - 离开页面自动把本次看到的未读 new 批量标已查看（开关 uiPrefs.followAutoView，失败静默重试）；
 * - 空白右键「清理全部红点」按合集 all=true；
 * - 单条右键切换 viewed/new/skipped 并刷新。
 */
export function useCollectionViewed(opts: CollectionViewedOptions) {
  const blankMenu = reactive({ visible: false, x: 0, y: 0 })
  const unreadEntryCount = computed(() => opts.entries.value.filter(isUnreadNew).length)
  // 离开页面时路由参数会先失效（collectionId() 变 0），记住最后一次有效合集 id 供离场上报使用
  let lastId = opts.collectionId()
  function activeCollectionId(): number {
    const id = opts.collectionId()
    if (id > 0) lastId = id
    return lastId
  }
  const tracker = useFollowSeenTracker({
    enabled: () => uiPrefs.followAutoView,
    isActive: () => opts.entriesLoaded.value && activeCollectionId() > 0,
    getEntries: () => opts.entries.value,
    send: (ids) => markCollectionEntriesViewed(activeCollectionId(), { ids }),
  })

  async function applyEntryState(e: CollectionEntry, state: 'viewed' | 'new' | 'skipped'): Promise<void> {
    try {
      await setCollectionVideoState(e.id, state)
      await opts.reload()
    } catch (err) {
      ElMessage.error(err instanceof Error ? err.message : tr('follow.0ac7e43b'))
    }
  }

  async function clearAllRed(): Promise<void> {
    try {
      const n = await markCollectionEntriesViewed(activeCollectionId(), { all: true })
      ElMessage.success(tr('follow.6130e985', [n]))
      await opts.reload()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
    }
  }

  function onPageContextMenu(ev: MouseEvent): void {
    const t = ev.target as Element | null
    if (t?.closest('.wb-backlog-row, .task-card, button, a, input, textarea, .el-popper, .el-overlay, .ctx-menu')) return
    if (unreadEntryCount.value <= 0) return
    ev.preventDefault()
    blankMenu.x = ev.clientX
    blankMenu.y = ev.clientY
    blankMenu.visible = true
  }

  const blankMenuItems = computed<ContextMenuItem[]>(() => (
    unreadEntryCount.value > 0
      ? [{ key: 'clear-red', label: tr('follow.5139bc4c'), icon: Delete, action: () => void clearAllRed() }]
      : []
  ))

  return {
    blankMenu,
    blankMenuItems,
    onPageContextMenu,
    applyEntryState,
    recordSeen: tracker.record,
    flushSeen: tracker.flush,
  }
}
