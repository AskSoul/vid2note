import { computed, onBeforeUnmount, ref, type ComputedRef, type Ref } from 'vue'

export const BALL_MARGIN = 12
const BALL_IDLE_MS = 20000
const BALL_POS_KEY = 'v2n-ai-ball-pos-v1'

export interface AiBallLayoutCtx {
  open: Ref<boolean>
  toggle: () => void
  /** 拖动松手且面板开着时通知面板重新锚定 */
  onDragEnd?: () => void
}

export interface AiBallShared {
  ballEl: Ref<HTMLButtonElement | null>
  ballPosed: Ref<boolean>
  ballLeft: Ref<number>
  ballTop: Ref<number>
  ballOnLeft: Ref<boolean>
  ballDragging: Ref<boolean>
  ballIdle: Ref<boolean>
  ballStyle: ComputedRef<Record<string, string> | undefined>
  ballSize: () => number
  applyBallRatio: () => void
  clampBall: () => void
  onBallClick: () => void
  onBallDown: (e: PointerEvent) => void
  onBallEnter: () => void
  resetBallIdle: () => void
}

interface BallRuntime {
  ctx: AiBallLayoutCtx
  ballEl: Ref<HTMLButtonElement | null>
  ballPosed: Ref<boolean>
  ballLeft: Ref<number>
  ballTop: Ref<number>
  ballOnLeft: Ref<boolean>
  ballDragging: Ref<boolean>
  ballIdle: Ref<boolean>
  ballFx: Ref<number>
  ballFy: Ref<number>
  ballStyle: ComputedRef<Record<string, string> | undefined>
  dragStart: { x: number; y: number; left: number; top: number } | null
  dragMoved: boolean
  idleTimer: number | undefined
  ballResizeRaf: number
  onWinMove: (e: PointerEvent) => void
  onWinUp: () => void
  onResize: () => void
}

/* 悬浮球拖动/贴边/闲置半隐状态与纯操作（模块级辅助函数，useAiBallLayout 仅装配与生命周期） */
function createBallRuntime(ctx: AiBallLayoutCtx): BallRuntime {
  const ballEl = ref<HTMLButtonElement | null>(null)
  const ballPosed = ref(false)
  const ballLeft = ref(0)
  const ballTop = ref(0)
  const ballOnLeft = ref(false)
  const ballDragging = ref(false)
  const ballIdle = ref(false)
  const ballFx = ref(0)
  const ballFy = ref(0)
  const ballStyle = computed(() =>
    ballPosed.value ? { left: `${ballLeft.value}px`, top: `${ballTop.value}px`, right: 'auto', bottom: 'auto' } : undefined,
  )
  const rt: BallRuntime = {
    ctx, ballEl, ballPosed, ballLeft, ballTop, ballOnLeft, ballDragging, ballIdle, ballFx, ballFy, ballStyle,
    dragStart: null, dragMoved: false, idleTimer: undefined, ballResizeRaf: 0,
    onWinMove: (e) => onBallWinMove(rt, e),
    onWinUp: () => onBallWinUp(rt),
    onResize: () => onBallResize(rt),
  }
  return rt
}

function ballSizeOf(rt: BallRuntime): number {
  return rt.ballEl.value?.getBoundingClientRect().width || 46
}

function clampBall(rt: BallRuntime) {
  const s = ballSizeOf(rt)
  rt.ballLeft.value = Math.max(BALL_MARGIN, Math.min(rt.ballLeft.value, window.innerWidth - s - BALL_MARGIN))
  rt.ballTop.value = Math.max(BALL_MARGIN, Math.min(rt.ballTop.value, window.innerHeight - s - BALL_MARGIN))
}

function saveBallPos(rt: BallRuntime) {
  try {
    const w = Math.max(1, window.innerWidth - ballSizeOf(rt))
    const h = Math.max(1, window.innerHeight - ballSizeOf(rt))
    rt.ballFx.value = rt.ballLeft.value / w
    rt.ballFy.value = rt.ballTop.value / h
    localStorage.setItem(BALL_POS_KEY, JSON.stringify({ fx: rt.ballFx.value, fy: rt.ballFy.value }))
  } catch {
    /* ignore */
  }
}

/* #34（2026-11-23 用户真机反馈：横竖屏旋转球位漂移）：比例为一等状态（拖动松手/restore 时同步），
 * resize/旋转按当前视口重推像素；钳界只动像素不动比例本体——旋转往返精确还原，跨视口保持「贴边+纵向相对位置」 */
function applyBallRatio(rt: BallRuntime) {
  const s = ballSizeOf(rt)
  rt.ballLeft.value = rt.ballOnLeft.value ? BALL_MARGIN : window.innerWidth - s - BALL_MARGIN
  rt.ballTop.value = rt.ballFy.value * Math.max(1, window.innerHeight - s)
  clampBall(rt)
}

function restoreBallPos(rt: BallRuntime) {
  try {
    const raw = localStorage.getItem(BALL_POS_KEY)
    if (!raw) return
    const p = JSON.parse(raw) as { fx?: number; fy?: number }
    if (typeof p.fx !== 'number' || typeof p.fy !== 'number') return
    rt.ballFx.value = p.fx
    rt.ballFy.value = p.fy
    rt.ballOnLeft.value = p.fx < 0.5 // 先定边再重推像素（applyBallRatio 按贴边侧重推横向）
    applyBallRatio(rt)
    rt.ballPosed.value = true
  } catch {
    /* ignore */
  }
}

/** 松手贴边（调用方保证已拖过：resetBallIdle 有 posed 守卫、onBallWinUp 仅拖动后触发） */
function snapBallEdge(rt: BallRuntime) {
  rt.ballOnLeft.value = rt.ballLeft.value + ballSizeOf(rt) / 2 < window.innerWidth / 2
  rt.ballLeft.value = rt.ballOnLeft.value ? BALL_MARGIN : window.innerWidth - ballSizeOf(rt) - BALL_MARGIN
  clampBall(rt)
  rt.ballPosed.value = true
  saveBallPos(rt)
}

function onBallDown(rt: BallRuntime, e: PointerEvent) {
  if (e.pointerType === 'mouse' && e.button !== 0) return
  const r = rt.ballEl.value?.getBoundingClientRect()
  if (!r) return
  rt.dragStart = { x: e.clientX, y: e.clientY, left: r.left, top: r.top }
  rt.dragMoved = false
  rt.ballIdle.value = false
  resetBallIdle(rt)
  // move/up 挂 window（指针出球仍跟手）：setPointerCapture 对合成/部分触摸事件不可靠（探针实测拖不动）
  window.addEventListener('pointermove', rt.onWinMove)
  window.addEventListener('pointerup', rt.onWinUp)
  window.addEventListener('pointercancel', rt.onWinUp)
}

function onBallWinMove(rt: BallRuntime, e: PointerEvent) {
  const st = rt.dragStart
  if (!st) return
  const dx = e.clientX - st.x
  const dy = e.clientY - st.y
  if (!rt.dragMoved && Math.hypot(dx, dy) < 5) return
  rt.dragMoved = true
  rt.ballDragging.value = true
  rt.ballPosed.value = true
  const s = ballSizeOf(rt)
  rt.ballLeft.value = Math.max(BALL_MARGIN, Math.min(st.left + dx, window.innerWidth - s - BALL_MARGIN))
  rt.ballTop.value = Math.max(BALL_MARGIN, Math.min(st.top + dy, window.innerHeight - s - BALL_MARGIN))
}

function onBallWinUp(rt: BallRuntime) {
  if (!rt.dragStart) return
  window.removeEventListener('pointermove', rt.onWinMove)
  window.removeEventListener('pointerup', rt.onWinUp)
  window.removeEventListener('pointercancel', rt.onWinUp)
  rt.dragStart = null
  rt.ballDragging.value = false
  if (rt.dragMoved) {
    snapBallEdge(rt)
    if (rt.ctx.open.value) rt.ctx.onDragEnd?.() // 面板开着拖球：面板跟到球新位置一侧
    // 守卫只拦「本次拖动衍生」的 click：click 事件在 pointerup 同一输入序列内先到（宏任务前），
    // 之后下一宏任务清掉——程序化 .click()（无 pointerdown）也不会被残留守卫误吃
    window.setTimeout(() => {
      rt.dragMoved = false
    }, 0)
  }
}

function onBallClick(rt: BallRuntime) {
  if (rt.dragMoved) {
    rt.dragMoved = false // 拖动结束衍生的 click 不开合面板
    return
  }
  rt.ballIdle.value = false
  resetBallIdle(rt)
  rt.ctx.toggle()
}

function onBallEnter(rt: BallRuntime) {
  if (rt.ballIdle.value) rt.ballIdle.value = false
  resetBallIdle(rt)
}

function resetBallIdle(rt: BallRuntime) {
  window.clearTimeout(rt.idleTimer)
  rt.idleTimer = window.setTimeout(() => {
    if (!rt.ctx.open.value && !rt.ballDragging.value) {
      // #34：从未拖过的球不做像素吸附（不转 posed、不落盘）——保持 CSS 默认右下角锚定，
      // 旋转后仍回默认角；被拖过的球照旧贴边归位再半隐
      if (rt.ballPosed.value) snapBallEdge(rt)
      rt.ballIdle.value = true
    }
  }, BALL_IDLE_MS)
}

function onBallResize(rt: BallRuntime) {
  // 2026-11-24：延后一帧再重算——resize 事件可能先于视口尺寸生效（浏览器缩放/CDP 仿真实测
  // innerWidth 仍是旧值），同步读会按旧视口算球位（连续缩放累计漂移）
  if (rt.ballResizeRaf) cancelAnimationFrame(rt.ballResizeRaf)
  rt.ballResizeRaf = requestAnimationFrame(() => {
    rt.ballResizeRaf = 0
    // #34：拖过的球旋转/resize 按比例重推；未拖过的球走 CSS 默认角锚定，旋转自动回默认角
    if (rt.ballPosed.value && !rt.ballDragging.value) applyBallRatio(rt)
    else if (rt.ballPosed.value) clampBall(rt) // 拖动进行中：像素跟手，仅钳进视口
  })
}

function disposeBall(rt: BallRuntime) {
  window.clearTimeout(rt.idleTimer)
  cancelAnimationFrame(rt.ballResizeRaf)
  window.removeEventListener('resize', rt.onResize)
  window.removeEventListener('pointermove', rt.onWinMove)
  window.removeEventListener('pointerup', rt.onWinUp)
  window.removeEventListener('pointercancel', rt.onWinUp)
}

/** 悬浮球拖动/贴边/闲置半隐（同步外壳使用；状态通过 AiBallShared 注入面板布局共享） */
export function useAiBallLayout(ctx: AiBallLayoutCtx): AiBallShared {
  const rt = createBallRuntime(ctx)
  restoreBallPos(rt)
  window.addEventListener('resize', rt.onResize)
  onBeforeUnmount(() => disposeBall(rt))
  return {
    ballEl: rt.ballEl,
    ballPosed: rt.ballPosed,
    ballLeft: rt.ballLeft,
    ballTop: rt.ballTop,
    ballOnLeft: rt.ballOnLeft,
    ballDragging: rt.ballDragging,
    ballIdle: rt.ballIdle,
    ballStyle: rt.ballStyle,
    ballSize: () => ballSizeOf(rt),
    applyBallRatio: () => applyBallRatio(rt),
    clampBall: () => clampBall(rt),
    onBallClick: () => onBallClick(rt),
    onBallDown: (e) => onBallDown(rt, e),
    onBallEnter: () => onBallEnter(rt),
    resetBallIdle: () => resetBallIdle(rt),
  }
}