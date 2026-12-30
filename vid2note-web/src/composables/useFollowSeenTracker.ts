import { isUnreadNew } from '@/utils/followViewed'

export interface FollowSeenTrackerOptions {
  /** 账号级开关「离开动态 / 合集后自动标记已查看」 */
  enabled: () => boolean
  /** 当前确实停在动态 tab / 合集详情页且列表已加载成功 */
  isActive: () => boolean
  /** 当前列表条目（动态 videos / 合集 entries） */
  getEntries: () => Array<{ id: number; state: string; viewedAt?: string | null }>
  /** 批量上报已查看（只传本次停留期间看到过的未读 new id） */
  send: (ids: number[]) => Promise<unknown>
  /** 上报成功后本地同步状态（动态 tab 用；合集详情无需传） */
  onMarked?: (ids: number[]) => void
}

/**
 * 订阅新视频「看到即已读」追踪器（2026-12-27）：
 * - 只记录真正进入过且列表加载成功的板块/详情页里的未读 new；
 * - 离开时由调用方 flush（页内切 tab / SPA 卸载）；不监听 beforeunload/pagehide，
 *   所以关闭或刷新浏览器不会触发；
 * - 上报失败静默并把 ids 放回集合，等下一次 flush 重试。
 */
export function useFollowSeenTracker(opts: FollowSeenTrackerOptions) {
  const seen = new Set<number>()
  let flushing = false

  function record(): void {
    if (!opts.isActive()) return
    for (const e of opts.getEntries()) {
      if (isUnreadNew(e)) seen.add(e.id)
    }
  }

  async function flush(): Promise<void> {
    if (!opts.enabled() || !seen.size || flushing) return
    const ids = [...seen]
    seen.clear()
    flushing = true
    try {
      await opts.send(ids)
    } catch {
      for (const id of ids) seen.add(id)
      return
    } finally {
      flushing = false
    }
    opts.onMarked?.(ids)
  }

  function reset(): void {
    seen.clear()
  }

  return { record, flush, reset }
}
