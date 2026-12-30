import { computed, reactive, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  markFollowInboxViewed,
  setFollowVideoState,
  type FollowSub,
  type FollowVideo,
} from '@/api/follow'
import { markAllCollectionsViewed } from '@/api/followCollections'
import type { ContextMenuItem } from '@/components/contextMenuTypes'
import { uiPrefs } from '@/stores/uiPrefs'
import { useFollowSeenTracker } from '@/composables/useFollowSeenTracker'
import { decrementSubNewCounts, markViewedLocally } from '@/utils/followViewed'
import { buildFollowVideoMenuItems, type FollowTab } from './followMenus'
import { t as tr } from '@/i18n'

export interface FollowDynamicsOptions {
  tab: Ref<FollowTab>
  videos: Ref<FollowVideo[]>
  subs: Ref<FollowSub[]>
  inboxLoaded: Ref<boolean>
  load: () => Promise<void>
  doGenerate: (v: FollowVideo) => void
  doIgnore: (v: FollowVideo) => void
  reloadCollections: () => void
}

async function markVideoState(
  v: FollowVideo,
  state: 'viewed' | 'new',
  opts: FollowDynamicsOptions,
): Promise<void> {
  try {
    await setFollowVideoState(v.id, state)
    await opts.load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}

async function clearDynamicsRed(
  opts: FollowDynamicsOptions,
  reset: () => void,
): Promise<void> {
  try {
    const n = await markFollowInboxViewed({ all: true })
    ElMessage.success(tr('follow.6130e985', [n]))
    reset()
    await opts.load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}

async function clearCollectionsRed(opts: FollowDynamicsOptions): Promise<void> {
  try {
    const n = await markAllCollectionsViewed()
    ElMessage.success(tr('follow.6130e985', [n]))
    opts.reloadCollections()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}

/**
 * 动态 tab 交互编排（2026-12-27，从 Following.vue 抽出控制文件行数）：
 * 离开自动已读 tracker + 动态行右键菜单 + 动态/合集空白清理全部红点。
 */
export function useFollowDynamics(opts: FollowDynamicsOptions) {
  const tracker = useFollowSeenTracker({
    enabled: () => uiPrefs.followAutoView,
    isActive: () => opts.tab.value === 'dynamics' && opts.inboxLoaded.value,
    getEntries: () => opts.videos.value,
    send: (ids) => markFollowInboxViewed({ ids }),
    onMarked: (ids) => {
      const before = opts.videos.value
      opts.videos.value = markViewedLocally(before, ids)
      opts.subs.value = decrementSubNewCounts(opts.subs.value, before, ids)
    },
  })
  const videoMenu = reactive({ visible: false, x: 0, y: 0, video: null as FollowVideo | null })

  function onVideoContextMenu(ev: MouseEvent, v: FollowVideo): void {
    if (v.state !== 'new') return
    ev.preventDefault()
    ev.stopPropagation()
    videoMenu.video = v
    videoMenu.x = ev.clientX
    videoMenu.y = ev.clientY
    videoMenu.visible = true
  }

  function closeVideoMenu(): void {
    videoMenu.visible = false
    videoMenu.video = null
  }

  const videoMenuItems = computed<ContextMenuItem[]>(() => {
    const v = videoMenu.video
    if (!v) return []
    return buildFollowVideoMenuItems(v, {
      openExternal: (url) => window.open(url, '_blank', 'noopener'),
      generate: () => opts.doGenerate(v),
      ignore: () => opts.doIgnore(v),
      markViewed: () => void markVideoState(v, 'viewed', opts),
      markNew: () => void markVideoState(v, 'new', opts),
    })
  })

  return {
    recordSeen: tracker.record,
    flushSeen: tracker.flush,
    videoMenu,
    videoMenuItems,
    onVideoContextMenu,
    closeVideoMenu,
    clearDynamicsRed: () => clearDynamicsRed(opts, tracker.reset),
    clearCollectionsRed: () => clearCollectionsRed(opts),
  }
}
