/**
 * #29（2026-11-20）文稿自动滚动跟随器：自绘 rAF 循环向目标位置指数趋近，替代 behavior:'smooth'。
 *
 * 根治「先滚过头再回正」：旧实现逐句触发 `scrollTo({behavior:'smooth'})`，每次调用打断上次
 * 动画从当前位置重启，activeIdx 目标序列一旦先远后近，就表现为飞越目标再滚回。
 * 跟随器只维护一个端点 target，新目标只更新端点不重启动画（指数趋近 τ≈100ms，1px 内自停），
 * 目标抖动被自然吸收；抖动源（activeIdx 交叠区判定）另在 Player.vue 侧稳定化。
 *
 * ① 阈值分流：|目标−当前| > instantRatio×视口高（默认 3 屏）→ 瞬时直达，不做全程飞越。
 *
 * 用法：
 *   const follower = createScrollFollower(() => container.value ?? null)
 *   follower.followTo(top)          // 平滑跟随（长距离自动转瞬时）
 *   follower.jumpTo(top)            // 立即定位（模式切换/重挂载入画），清掉进行中的动画
 *   follower.cancel()               // 用户手动滚动时取消跟随（wheel/touchstart/pointerdown 捕获阶段调用）
 */
export interface ScrollFollower {
  followTo(top: number): void
  jumpTo(top: number): void
  cancel(): void
}

const TAU = 100 // ms 时间常数：每帧前进剩余距离的 1−e^(−Δt/τ)
const SNAP = 2 // px，收敛阈值内直接贴上目标并停表

export function createScrollFollower(
  getContainer: () => HTMLElement | null,
  opts?: { instantRatio?: number },
): ScrollFollower {
  const instantRatio = opts?.instantRatio ?? 3
  let target = 0
  let rafId = 0
  let last = 0
  let running = false

  const clamp = (c: HTMLElement, top: number) => Math.max(0, Math.min(top, Math.max(0, c.scrollHeight - c.clientHeight)))

  function step(now: number) {
    if (!running) return
    const c = getContainer()
    if (!c) {
      running = false
      return
    }
    const dt = Math.min(64, now - last)
    last = now
    const tgt = clamp(c, target)
    const cur = c.scrollTop
    const diff = tgt - cur
    if (Math.abs(diff) <= SNAP) {
      c.scrollTop = tgt
      running = false
      return
    }
    // 写入会被容器边界自然钳制，下一帧按实际 scrollTop 重新趋近
    c.scrollTop = cur + diff * (1 - Math.exp(-dt / TAU))
    rafId = requestAnimationFrame(step)
  }

  function cancel() {
    if (!running) return
    running = false
    cancelAnimationFrame(rafId)
    rafId = 0
  }

  function followTo(top: number) {
    const c = getContainer()
    if (!c) return
    const tgt = clamp(c, top)
    // ① 阈值分流：长距离（>3 屏高）瞬时直达——全程 smooth 飞越是过冲症状的主源
    if (Math.abs(tgt - c.scrollTop) > c.clientHeight * instantRatio) {
      cancel()
      target = c.scrollTop = tgt
      return
    }
    // ② 新目标只更新端点：动画循环已在跑就不重启
    target = tgt
    if (!running) {
      running = true
      last = performance.now()
      rafId = requestAnimationFrame(step)
    }
  }

  function jumpTo(top: number) {
    cancel()
    const c = getContainer()
    if (!c) {
      target = top
      return
    }
    target = c.scrollTop = clamp(c, top)
  }

  return { followTo, jumpTo, cancel }
}
