/**
 * #86（2026-12-13）订阅条目标题的静默刷新：YouTube 条目入库时标题先落频道列表给的版本
 * （可能是 UP 主另配的英文版、或被截到 100 字符），服务端后台逐条换成视频页原始标题，
 * 期间条目带 `titlePending=true`。这里在列表还有待校正条目时隔几秒重新拉一次，
 * 直到没有待校正的条目或次数用完——视频页探测走代理单条十几秒，一次刷新未必全部到位。
 *
 * 后台任务不依赖这里的刷新：它只负责让用户当场看到换好的标题，之后进页一样能看到。
 *
 * 用法：
 *   const titleRefresh = usePendingTitleRefresh({ reload, hasPending })
 *   // 正常加载（首屏 / 用户操作后）成功后：titleRefresh.start()
 *   // 列表被清空（如退出频道模式）：titleRefresh.stop()
 */
import { onBeforeUnmount } from 'vue'

export interface PendingTitleRefresh {
  /** 正常加载成功后调用：有待校正条目就开始静默刷新（每次调用重置刷新次数） */
  start: () => void
  /** 停掉并清空次数（列表被清空 / 不该再刷的场景） */
  stop: () => void
}

const DEFAULT_INTERVAL_MS = 5000
const DEFAULT_MAX_TIMES = 12

export function usePendingTitleRefresh(opts: {
  /** 重新拉数据。静默：不要动 loading / 骨架屏，用户不该看到页面闪一下 */
  reload: () => Promise<unknown>
  /** 当前列表里还有没有待校正的条目 */
  hasPending: () => boolean
  intervalMs?: number
  maxTimes?: number
}): PendingTitleRefresh {
  const intervalMs = opts.intervalMs ?? DEFAULT_INTERVAL_MS
  const maxTimes = opts.maxTimes ?? DEFAULT_MAX_TIMES
  let timer: number | undefined
  let left = 0
  let running = false
  let disposed = false

  function schedule() {
    if (disposed || running || timer !== undefined) return
    if (left <= 0 || !opts.hasPending()) return
    timer = window.setTimeout(tick, intervalMs)
  }

  async function tick() {
    timer = undefined
    running = true
    left--
    try {
      await opts.reload()
    } catch {
      /* 静默刷新失败不影响页面：后台任务照跑，下次进页一样能看到结果 */
    }
    running = false
    schedule()
  }

  onBeforeUnmount(() => {
    disposed = true
    if (timer !== undefined) {
      window.clearTimeout(timer)
      timer = undefined
    }
  })

  return {
    start() {
      left = maxTimes
      schedule()
    },
    stop() {
      if (timer !== undefined) {
        window.clearTimeout(timer)
        timer = undefined
      }
      left = 0
    },
  }
}
