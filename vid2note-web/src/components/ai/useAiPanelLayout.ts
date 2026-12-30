import { computed, nextTick, onBeforeUnmount, ref, watch, type ComputedRef, type Ref } from 'vue'
import { BALL_MARGIN, type AiBallShared } from './useAiBallLayout'
import { mobileSheetMinHeight, mobileSheetMaxHeight, readMobileSheetPref, writeMobileSheetPref } from './aiMobileSheetStorage'

export interface AiPanelLayoutCtx {
  open: Ref<boolean>
  isNarrow: Ref<boolean>
  followBottom: Ref<boolean>
  scrollBottom: (force?: boolean) => void
  sheetKind: Ref<'usage' | 'plus' | 'model' | null>
  updateModelPopPosition: () => void
  curQueue: ComputedRef<unknown[]>
  qEditId: Ref<string | null>
  pendingAttaches: Ref<unknown[]>
  /** 同步外壳的悬浮球状态与布局函数（useAiBallLayout 提供） */
  ball: AiBallShared
}

/** 面板锚定/缩放、手机抽屉、软键盘避让等布局交互（悬浮球壳状态共享自 useAiBallLayout） */
export function useAiPanelLayout(ctx: AiPanelLayoutCtx) {
  const { open, isNarrow, followBottom, scrollBottom, sheetKind, updateModelPopPosition, curQueue, qEditId, pendingAttaches, ball } = ctx
  const { ballEl, ballPosed, ballOnLeft, ballSize } = ball

/* ---------- 面板锚定悬浮球（2026-11-21 用户反馈「聊天窗口位置怎么没有跟着悬浮球改变」）----------
 * 打开面板/拖动球松手时，把面板放到球旁边：球贴左缘→面板开在球右侧，贴右缘→开在球左侧（水平钳制不出屏），
 * 垂直=面板中心对齐球中心（上下钳制）。手机抽屉态与沉浸态（body 隐藏球类）保持原 CSS 口径不注入内联定位。
 * 2026-11-24 用户反馈「放大网页再缩小、缩小再放大，聊天窗口位置变了」：resize/浏览器缩放不再走「面板中心
 * 对齐球中心」重算（面板高固定 562px 而视口高随缩放变化 → 中心对齐使面板相对视口位置漂移），改为按
 * panelFy（面板在可移动行程中的纵向比例）重推——缩放往返闭合、视觉位置稳定；仅打开面板/拖球时重新锚定球。 */
const panelEl = ref<HTMLElement | null>(null)
const panelStyle = ref<Record<string, string> | undefined>(undefined)
/** 2026-12-18 底部悬浮覆盖层（输入区/队列/提示）高度：随输入框聚焦多行、队列条出现动态变化，
 *  写入 --ai-bottom-h 供消息列表底部留白与回底钮定位；高度变化且处于跟随底部时自动补滚保持在底部 */
const bottomEl = ref<HTMLElement | null>(null)
const aiBottomH = ref(68)
let bottomRO: ResizeObserver | undefined
function measureBottom() {
  const el = bottomEl.value
  if (!el) return
  const h = el.offsetHeight || 0
  if (h <= 0) return
  if (Math.abs(h - aiBottomH.value) > 0.5) {
    const wasFollow = followBottom.value
    aiBottomH.value = h
    if (open.value && wasFollow) void nextTick(() => { if (followBottom.value) scrollBottom(true) })
    if (sheetKind.value === 'model') void nextTick(updateModelPopPosition)
  }
}
watch(bottomEl, (el) => {
  bottomRO?.disconnect()
  bottomRO = undefined
  if (!el || typeof ResizeObserver === 'undefined') return
  bottomRO = new ResizeObserver(() => measureBottom())
  bottomRO.observe(el)
  measureBottom()
}, { flush: 'post' })
onBeforeUnmount(() => bottomRO?.disconnect())
const PANEL_PAD = 8
/** 2026-12-18 用户需求：窗口可拖右上/四边改大小，最小=当前默认尺寸 380×560（不能拖更小）；可按住顶栏拖动窗口 */
const PANEL_MIN_W = 380
const PANEL_MIN_H = 560
const panelW = ref(380)
const panelH = ref(560)
/** 面板纵向/横向锚定比例（0~1）；null=尚未定位/跟随球侧 */
const panelFy = ref<number | null>(null)
const panelFx = ref<number | null>(null)
const panelDragging = ref(false)
const panelResizing = ref<string | null>(null)
/* 2026-12-22 用户需求：手机端抽屉从底部弹出，可拖动顶部调整高度；初始 72dvh 为最小高度，拖到屏幕顶部占满网页。
 * 2026-12-30 用户需求：移除「手机端 AI 窗口占满网页」设置项，打开时恢复上次拖动高度（aiMobileSheetStorage 本地按视口比例持久化）：
 * 无记录默认 72dvh 最小抽屉；拖到顶吸附全屏并记住；不随账号同步。mobileSheetH=null 走 CSS 默认 72dvh；
 * 拖动过程写 px；拖到顶/上次全屏时 mobileSheetFull=true 走 .mobile-full。 */
const mobileSheetH = ref<number | null>(null)
const mobileSheetFull = ref(false)
const mobileSheetDragging = ref(false)
function resetMobileSheet() {
  const pref = readMobileSheetPref()
  mobileSheetFull.value = pref.full
  mobileSheetH.value = pref.height
  mobileSheetDragging.value = false
}
function clampMobileSheet() {
  if (!drawerMode.value || mobileSheetFull.value || mobileSheetH.value == null) return
  const minH = mobileSheetMinHeight()
  const maxH = mobileSheetMaxHeight()
  if (mobileSheetH.value >= maxH - 1) {
    mobileSheetFull.value = true
    mobileSheetH.value = null
    return
  }
  mobileSheetH.value = Math.max(minH, Math.min(Math.round(mobileSheetH.value), maxH))
}
const mobileSheetCss = computed<Record<string, string>>(() => {
  if (!drawerMode.value || mobileSheetFull.value || mobileSheetH.value == null) return {} as Record<string, string>
  return {
    top: 'auto',
    bottom: '0px',
    height: `${Math.round(mobileSheetH.value)}px`,
    maxHeight: 'none',
  }
})
/** 开合动效的缩放原点（相对面板左上角，取悬浮球中心） */
const morphOrigin = ref('100% 100%')
function panelMinW() {
  return Math.min(PANEL_MIN_W, Math.max(200, window.innerWidth - PANEL_PAD * 2))
}
function panelMinH() {
  return Math.min(PANEL_MIN_H, Math.max(260, window.innerHeight - PANEL_PAD * 2))
}
function updateMorphOrigin() {
  const br = ballEl.value?.getBoundingClientRect()
  const pr = panelEl.value?.getBoundingClientRect()
  if (!br || !pr || pr.width <= 0 || pr.height <= 0) return
  const x = Math.max(0, Math.min(pr.width, br.left + br.width / 2 - pr.left))
  const y = Math.max(0, Math.min(pr.height, br.top + br.height / 2 - pr.top))
  morphOrigin.value = `${Math.round(x)}px ${Math.round(y)}px`
}
/* 矮视口（横屏手机等，高≤560）：与样式表 @media (max-height:560px) 同口径——该形态靠 CSS 的
 * top:48 + bottom:64 + height:auto 上下双锚定保证底部（输入框）完整可见；此时**禁止注入内联定位**，
 * 否则内联 bottom:auto 会覆盖 CSS 的 bottom 锚定 → 面板高度变 auto 按内容撑开、底部出屏被裁
 * （2026-11-24 用户真机横屏截图反馈「聊天窗口底部展示不全」，根因即此） */
const lowHeightMQ = window.matchMedia('(max-height: 560px)')
const lowViewport = ref(lowHeightMQ.matches)
function onLowHeightChange(e: MediaQueryListEvent) {
  lowViewport.value = e.matches
  if (!open.value) return
  if (e.matches) panelStyle.value = undefined // 进矮视口：立即回 CSS 上下双锚定
  else void nextTick(() => placePanel()) // 回正常视口：重新锚定悬浮球
}
lowHeightMQ.addEventListener('change', onLowHeightChange)
/** 面板可注入内联定位（桌面/平板视口）：抽屉态、矮视口、沉浸态均保持 CSS 口径 */
function panelInlineAllowed(): boolean {
  return open.value && !drawerMode.value && !lowViewport.value && !document.body.classList.contains('v2n-ai-ball-hide')
}
function panelLeftOf(br: DOMRect, width: number): number {
  const margin = 10
  const raw = ballOnLeft.value ? br.right + margin : br.left - width - margin
  return Math.max(PANEL_PAD, Math.min(raw, window.innerWidth - width - PANEL_PAD))
}
function applyPanelStyle(left: number, top: number) {
  panelStyle.value = {
    left: `${Math.round(left)}px`,
    top: `${Math.round(top)}px`,
    width: `${Math.round(panelW.value)}px`,
    height: `${Math.round(panelH.value)}px`,
    maxWidth: `calc(100vw - ${PANEL_PAD * 2}px)`,
    maxHeight: `calc(100vh - ${PANEL_PAD * 2}px)`,
    right: 'auto',
    bottom: 'auto',
  }
}
/** 面板横向期望位（纯模型计算，不读球 rect）：resize 时球自身要等一帧才更新像素，
 *  同帧读 rect 会拿到旧视口位置（实测连续缩放横向漂 384px）——直接按「贴边规则」算等价结果 */
function panelLeftModel(prWidth: number): number {
  const margin = 10
  const bw = ballSize()
  const vw = window.innerWidth
  let raw: number
  if (ballPosed.value) {
    // 拖过的球：resize 后按比例模型重贴同侧边（12px 边距）
    raw = ballOnLeft.value ? BALL_MARGIN + bw + margin : vw - BALL_MARGIN - bw - margin - prWidth
  } else {
    // 未拖过：CSS 默认右下角（.ai-ball:not(.posed) 桌面 right:20 / ≤768 right:12）
    const right = isNarrow.value ? 12 : 20
    raw = vw - right - bw - margin - prWidth
  }
  return Math.max(PANEL_PAD, Math.min(raw, vw - prWidth - PANEL_PAD))
}
function placePanel() {
  if (!panelInlineAllowed()) {
    panelStyle.value = undefined
    return
  }
  const maxW = Math.max(120, window.innerWidth - PANEL_PAD * 2)
  const maxH = Math.max(120, window.innerHeight - PANEL_PAD * 2)
  panelW.value = Math.max(panelMinW(), Math.min(panelW.value, maxW))
  panelH.value = Math.max(panelMinH(), Math.min(panelH.value, maxH))
  const br = ballEl.value?.getBoundingClientRect()
  if (!br) return
  const span = Math.max(1, window.innerHeight - panelH.value - PANEL_PAD * 2)
  const top = Math.max(PANEL_PAD, Math.min(br.top + br.height / 2 - panelH.value / 2, window.innerHeight - panelH.value - PANEL_PAD))
  panelFy.value = (top - PANEL_PAD) / span
  panelFx.value = null
  applyPanelStyle(panelLeftOf(br, panelW.value), top)
}
/** resize/浏览器缩放：纵向按 panelFy 比例重推、横向按 panelFx（手动拖过的窗口）或贴边模型重算 */
function reflowPanel() {
  if (!panelInlineAllowed()) {
    panelStyle.value = undefined
    return
  }
  const maxW = Math.max(120, window.innerWidth - PANEL_PAD * 2)
  const maxH = Math.max(120, window.innerHeight - PANEL_PAD * 2)
  panelW.value = Math.max(panelMinW(), Math.min(panelW.value, maxW))
  panelH.value = Math.max(panelMinH(), Math.min(panelH.value, maxH))
  const span = Math.max(1, window.innerHeight - panelH.value - PANEL_PAD * 2)
  const fy = panelFy.value ?? 0.5
  const top = Math.max(PANEL_PAD, Math.min(PANEL_PAD + fy * span, window.innerHeight - panelH.value - PANEL_PAD))
  let left: number
  if (panelFx.value != null) {
    const sx = Math.max(1, window.innerWidth - panelW.value - PANEL_PAD * 2)
    left = PANEL_PAD + panelFx.value * sx
  } else {
    left = panelLeftModel(panelW.value)
  }
  left = Math.max(PANEL_PAD, Math.min(left, window.innerWidth - panelW.value - PANEL_PAD))
  applyPanelStyle(left, top)
  updateMorphOrigin()
}
/* ---------- 2026-12-18 窗口拖动（按住顶栏，图四红框区域）与四边/四角改大小 ----------
 * 仅桌面悬浮窗口（panelInlineAllowed）生效；按下→移动超 4px 才算拖动，纯点击仍走原按钮 click
 * （拖动松手后 capture 拦截紧随 click，防止误触历史/新建/刷新/收起/用量胶囊）。
 * 尺寸最小 = 当前默认窗口状态 380×560（视口不够时按视口钳制），不能拖得更小；最大 = 视口 - 8px 边距。 */
const AI_RESIZE_ZONES = ['n', 's', 'e', 'w', 'ne', 'nw', 'se', 'sw'] as const
type HeadDragState = { startX: number; startY: number; left: number; top: number; w: number; h: number; moved: boolean }
let headDragState: HeadDragState | null = null
let suppressHeadClick = false
let suppressHeadClickTimer: number | undefined
/** 拖动/改大小后紧随的一次外部 click 保护（避免在边缘松手被 onDocClick 误判「点外部」关掉窗口） */
let gestureClickGuard = false
let gestureClickGuardTimer: number | undefined
function markGestureClickGuard() {
  gestureClickGuard = true
  window.clearTimeout(gestureClickGuardTimer)
  gestureClickGuardTimer = window.setTimeout(() => {
    gestureClickGuard = false
    gestureClickGuardTimer = undefined
  }, 120)
}
function onHeadPointerDown(e: PointerEvent) {
  if (e.pointerType === 'mouse' && e.button !== 0) return
  // 2026-12-22：手机端抽屉按住顶部拖动改高度（最小=初始 72dvh，拖到顶=占满网页）；矮视口（横屏）保持 CSS 双锚定不动
  if (drawerMode.value) {
    if (lowViewport.value) return
    onMobileSheetDragStart(e)
    return
  }
  if (!panelInlineAllowed() || headDragState) return
  const pr = panelEl.value?.getBoundingClientRect()
  if (!pr || !pr.width || !pr.height) return
  panelW.value = Math.round(pr.width)
  panelH.value = Math.round(pr.height)
  headDragState = { startX: e.clientX, startY: e.clientY, left: pr.left, top: pr.top, w: pr.width, h: pr.height, moved: false }
  window.addEventListener('pointermove', onHeadPointerMove)
  window.addEventListener('pointerup', onHeadPointerUp)
  window.addEventListener('pointercancel', onHeadPointerUp)
}
function onHeadPointerMove(e: PointerEvent) {
  if (!headDragState) return
  const dx = e.clientX - headDragState.startX
  const dy = e.clientY - headDragState.startY
  if (!headDragState.moved && Math.hypot(dx, dy) < 4) return
  if (!headDragState.moved) {
    headDragState.moved = true
    panelDragging.value = true
  }
  e.preventDefault()
  const left = Math.max(PANEL_PAD, Math.min(headDragState.left + dx, window.innerWidth - headDragState.w - PANEL_PAD))
  const top = Math.max(PANEL_PAD, Math.min(headDragState.top + dy, window.innerHeight - headDragState.h - PANEL_PAD))
  applyPanelStyle(left, top)
}
function onHeadPointerUp() {
  if (!headDragState) return
  finishMobileSheetDrag()
  window.removeEventListener('pointermove', onHeadPointerMove)
  window.removeEventListener('pointerup', onHeadPointerUp)
  window.removeEventListener('pointercancel', onHeadPointerUp)
  const moved = headDragState.moved
  headDragState = null
  panelDragging.value = false
  if (!moved) return
  suppressHeadClick = true
  window.clearTimeout(suppressHeadClickTimer)
  suppressHeadClickTimer = window.setTimeout(() => {
    suppressHeadClick = false
    suppressHeadClickTimer = undefined
  }, 120)
  markGestureClickGuard()
  const pr = panelEl.value?.getBoundingClientRect()
  if (pr) {
    const spanX = Math.max(1, window.innerWidth - pr.width - PANEL_PAD * 2)
    const spanY = Math.max(1, window.innerHeight - pr.height - PANEL_PAD * 2)
    panelFx.value = (pr.left - PANEL_PAD) / spanX
    panelFy.value = (pr.top - PANEL_PAD) / spanY
  }
  updateMorphOrigin()
}
function onHeadClickCapture(e: MouseEvent) {
  if (!suppressHeadClick) return
  suppressHeadClick = false
  window.clearTimeout(suppressHeadClickTimer)
  suppressHeadClickTimer = undefined
  e.stopPropagation()
  e.preventDefault()
}
/* ---------- 2026-12-22 手机端抽屉拖动顶部改高度 ----------
 * 面板底部固定贴屏底，向下拖 = 变矮（最小钳回初始 72dvh），向上拖 = 变高，拖到屏幕顶部（高度=视口高）切 .mobile-full 占满网页。
 * 拖动超 4px 才算拖动，松手拦截紧随 click，避免误触顶栏按钮；与桌面顶栏拖动同一套 gestureClickGuard 防误关。 */
type MobileSheetDragState = { startY: number; startH: number; moved: boolean }
let mobileSheetDragState: MobileSheetDragState | null = null
function onMobileSheetDragStart(e: PointerEvent) {
  if (mobileSheetDragState) return
  const pr = panelEl.value?.getBoundingClientRect()
  if (!pr || pr.height <= 0) return
  const maxH = mobileSheetMaxHeight()
  mobileSheetDragState = {
    startY: e.clientY,
    startH: mobileSheetFull.value ? maxH : pr.height,
    moved: false,
  }
  window.addEventListener('pointermove', onMobileSheetDragMove)
  window.addEventListener('pointerup', onMobileSheetDragUp)
  window.addEventListener('pointercancel', onMobileSheetDragUp)
}
function finishMobileSheetDrag() {
  window.removeEventListener('pointermove', onMobileSheetDragMove)
  window.removeEventListener('pointerup', onMobileSheetDragUp)
  window.removeEventListener('pointercancel', onMobileSheetDragUp)
}
function onMobileSheetDragMove(e: PointerEvent) {
  const st = mobileSheetDragState
  if (!st) return
  const dy = e.clientY - st.startY
  if (!st.moved && Math.abs(dy) < 4) return
  if (!st.moved) {
    st.moved = true
    mobileSheetDragging.value = true
  }
  e.preventDefault()
  const minH = mobileSheetMinHeight()
  const maxH = mobileSheetMaxHeight()
  const raw = st.startH - dy
  if (raw >= maxH - 2) {
    mobileSheetFull.value = true
    mobileSheetH.value = null
  } else {
    mobileSheetFull.value = false
    mobileSheetH.value = Math.max(minH, Math.min(Math.round(raw), maxH))
  }
}
function onMobileSheetDragUp() {
  if (!mobileSheetDragState) return
  const moved = mobileSheetDragState.moved
  mobileSheetDragState = null
  finishMobileSheetDrag()
  mobileSheetDragging.value = false
  if (!moved) return
  suppressHeadClick = true
  window.clearTimeout(suppressHeadClickTimer)
  suppressHeadClickTimer = window.setTimeout(() => {
    suppressHeadClick = false
    suppressHeadClickTimer = undefined
  }, 120)
  markGestureClickGuard()
  const maxH = mobileSheetMaxHeight()
  // 松手时距顶部 16px 内也吸附为占满网页（拖到顶部的自然误差）
  if (!mobileSheetFull.value && mobileSheetH.value != null && mobileSheetH.value >= maxH - 16) {
    mobileSheetFull.value = true
    mobileSheetH.value = null
  } else if (!mobileSheetFull.value && mobileSheetH.value != null) {
    const minH = mobileSheetMinHeight()
    mobileSheetH.value = Math.max(minH, Math.min(mobileSheetH.value, maxH))
  }
  writeMobileSheetPref(mobileSheetFull.value, mobileSheetH.value)
  updateMorphOrigin()
}
type PanelResizeState = { startX: number; startY: number; left: number; top: number; w: number; h: number; zone: string; moved: boolean }
let panelResizeState: PanelResizeState | null = null
function onPanelResizeDown(e: PointerEvent, zone: string) {
  if (e.pointerType === 'mouse' && e.button !== 0) return
  if (!panelInlineAllowed() || panelResizeState) return
  const pr = panelEl.value?.getBoundingClientRect()
  if (!pr || !pr.width || !pr.height) return
  e.preventDefault()
  panelResizeState = { startX: e.clientX, startY: e.clientY, left: pr.left, top: pr.top, w: pr.width, h: pr.height, zone, moved: false }
  panelResizing.value = zone
  window.addEventListener('pointermove', onPanelResizeMove)
  window.addEventListener('pointerup', onPanelResizeUp)
  window.addEventListener('pointercancel', onPanelResizeUp)
}
function onPanelResizeMove(e: PointerEvent) {
  if (!panelResizeState) return
  e.preventDefault()
  const st = panelResizeState
  const dx = e.clientX - st.startX
  const dy = e.clientY - st.startY
  const minW = panelMinW()
  const minH = panelMinH()
  let w = st.w
  let h = st.h
  if (st.zone.includes('e')) w = st.w + dx
  if (st.zone.includes('w')) w = st.w - dx
  if (st.zone.includes('s')) h = st.h + dy
  if (st.zone.includes('n')) h = st.h - dy
  // 对边锚定：e/s 固定 left/top，w/n 固定 right/bottom；最大不超过视口边距（不挤动对边）
  const rightEdge = st.left + st.w
  const bottomEdge = st.top + st.h
  if (st.zone.includes('e')) w = Math.min(w, window.innerWidth - PANEL_PAD - st.left)
  if (st.zone.includes('w')) w = Math.min(w, rightEdge - PANEL_PAD)
  if (st.zone.includes('s')) h = Math.min(h, window.innerHeight - PANEL_PAD - st.top)
  if (st.zone.includes('n')) h = Math.min(h, bottomEdge - PANEL_PAD)
  w = Math.max(minW, w)
  h = Math.max(minH, h)
  const left = st.zone.includes('w') ? rightEdge - w : st.left
  const top = st.zone.includes('n') ? bottomEdge - h : st.top
  if (Math.abs(dx) > 1 || Math.abs(dy) > 1) st.moved = true
  panelW.value = Math.round(w)
  panelH.value = Math.round(h)
  applyPanelStyle(left, top)
}
function onPanelResizeUp() {
  if (!panelResizeState) return
  const moved = panelResizeState.moved
  window.removeEventListener('pointermove', onPanelResizeMove)
  window.removeEventListener('pointerup', onPanelResizeUp)
  window.removeEventListener('pointercancel', onPanelResizeUp)
  panelResizeState = null
  panelResizing.value = null
  if (moved) markGestureClickGuard()
  const pr = panelEl.value?.getBoundingClientRect()
  if (pr) {
    const spanX = Math.max(1, window.innerWidth - pr.width - PANEL_PAD * 2)
    const spanY = Math.max(1, window.innerHeight - pr.height - PANEL_PAD * 2)
    panelFx.value = (pr.left - PANEL_PAD) / spanX
    panelFy.value = (pr.top - PANEL_PAD) / spanY
  }
  updateMorphOrigin()
}

let panelResizeRaf = 0
function onPanelResize() {
  // 延后一帧再重算——resize 事件可能先于视口尺寸生效（球位由 useAiBallLayout 自己处理）
  if (panelResizeRaf) cancelAnimationFrame(panelResizeRaf)
  panelResizeRaf = requestAnimationFrame(() => {
    panelResizeRaf = 0
    if (open.value) {
      reflowPanel() // 面板纵向按比例、横向按贴边模型（纯计算，不读同帧 DOM）
      clampMobileSheet() // 手机端拖动高度在旋转/视口变化后重新钳界
      if (sheetKind.value === 'model') void nextTick(updateModelPopPosition)
    }
  })
}
window.addEventListener('resize', onPanelResize)

/** 手机端：全宽底部抽屉 */
const drawerMode = computed(() => isNarrow.value)

/* ---------- 手机端软键盘避让（2026-12-13 用户真机反馈「键盘弹出后看不到输入框，要打一个字才被顶上来」）----------
 * 根因：抽屉面板按「布局视口」定位（bottom:0 + height:72vh）。键盘弹出时安卓浏览器一般只缩小「可视视口」
 * （window.innerHeight 不变），面板底部的输入区整个落在键盘后面；要等光标位置变化（打字）浏览器才把
 * 可视视口往下挪（visualViewport.offsetTop 变大）露出输入框。
 * 做法：监听 visualViewport 的 resize/scroll，键盘弹出（可视视口明显变矮）时按「可视视口的底边」给面板写
 * 内联 bottom / height，让面板整体落在键盘上方的可见区里——键盘一出现输入框就在；键盘收起即撤掉内联样式
 * 回到 72vh。双指缩放（scale>1）同样会让可视视口变小，那不是键盘，不处理。 */
const KB_MIN_COVERED = 120 // 可视视口被占高度阈值（px）：软键盘 ≥ 180；地址栏收放时 innerHeight 同步变化、差值≈0
const KB_MIN_PANEL = 190 // 可见区太矮（横屏弹键盘）时面板的保底高度：标题栏+提示条+输入区约 140px，再给消息列表留一行
const KB_LIST_MIN = 24 // 保底高度里留给消息列表的高度（一行）
const KB_GAP = 8 // 键盘弹出时面板与可见区上下边缘的留白（2026-12-13 口径，2026-12-14 回退后保留）
const kbStyle = ref<Record<string, string> | undefined>(undefined)
/** 面板内联样式 = 桌面锚定定位（panelStyle）+ 键盘避让（kbStyle，仅抽屉态）；两者不同时出现 */
const panelCss = computed(() => ({
  ...(panelStyle.value || {}),
  ...(mobileSheetCss.value || {}),
  ...(kbStyle.value || {}),
  transformOrigin: morphOrigin.value,
  '--ai-bottom-h': `${aiBottomH.value}px`,
}))
let kbRaf = 0
/**
 * 键盘避让（2026-12-13 落地，2026-12-14 加「焦点门」）。
 *
 * 2026-12-14 结论 ①：用户手机上「输入区与键盘之间约一个浏览器地址栏的空隙」页面侧修不掉——
 * 那条空隙是浏览器自己的底部地址栏（悬浮在页面之上），页面内容画不到它所在的区域。
 * 2026-12-14 结论 ②：该浏览器的 `visualViewport` 差值**在没有键盘时也可能 ≥120px**（地址栏/工具条被算成遮挡），
 * 于是「键盘已收起、面板仍被压矮成避让高度」——用户截图「图一太矮了，图二（72dvh）才是原本的高度」。
 * 修法=**焦点门**：只有面板里的输入控件真正获得焦点（键盘必然弹起）时才允许应用避让；
 * 没有焦点（普通浏览状态 / 键盘收起后失焦）= 永远走 CSS 的 72dvh 原高度。
 * 其余口径不变：`bottom = innerHeight − offsetTop − vv.height`、`height = max(vv.height − 16, minH)`。
 * `index.html` 的 `interactive-widget=resizes-content` 保留（旧内核忽略，新内核可能天然无缝）。
 */
/** 面板内输入控件是否有焦点（键盘避让的门） */
const kbFocused = ref(false)
/** 面板打开时（键盘未弹）的布局视口高度：用来判断键盘是否真的把布局视口缩小了 */
let layoutBase = 0
function onPanelFocusIn() {
  if (layoutBase <= 0) layoutBase = window.innerHeight
  kbFocused.value = true
  onVvChange()
}
function onPanelFocusOut() {
  kbFocused.value = false
  // 点发送/删除等按钮会先 blur 再 click：延后一点再重算，避免键盘还开着时把避让样式撤掉
  window.setTimeout(() => {
    if (!kbFocused.value) onVvChange()
  }, 150)
}
function applyKeyboardAvoid() {
  const vv = window.visualViewport
  if (!vv || !open.value || !drawerMode.value || !kbFocused.value) {
    kbStyle.value = undefined
    // 无焦点时基线跟随当前布局视口（含旋转/分屏/窗口缩放）；失焦瞬间键盘还开着也无害：
    // 下一次聚焦若不满足「缩小 80px」就回落 vv 公式，resizes-content 下 CSS bottom:0 仍然贴键盘
    if (!kbFocused.value) layoutBase = window.innerHeight
    return
  }
  const I = window.innerHeight
  /*
   * ★2026-12-14 用户真机测试页数据（关键）：该浏览器 `interactive-widget=resizes-content` **已生效**——
   * 键盘弹起时布局视口从 844 缩到 399（测试页 diag: innerHeight=399 / vv.height=400）。
   * 旧逻辑仍用 `innerHeight − vv.height` 往上顶，但视觉视口/布局视口两个 resize 事件有时序差，
   * 会读到 innerHeight=844 + vv.height=400 → bottom=444px，比真实键盘上沿多顶出一条缝（页面内容露出）。
   * 修法=**布局视口已经被键盘缩小**（innerHeight 比打开面板时的基线少 80px 以上）时：
   *   · 不再做任何 vv 计算，CSS `bottom:0` 本身就在键盘上沿；
   *   · 面板高度 = 当前布局视口高（铺满键盘上方可见区，输入框贴底）。
   * 只有布局视口没缩（resizes-visual 浏览器）才回落旧的 vv 避让公式。
   */
  const layoutShrunk = layoutBase > 0 && I < layoutBase - 80
  if (layoutShrunk) {
    kbStyle.value = {
      top: 'auto',
      bottom: '0',
      height: `${Math.round(I)}px`,
      maxHeight: 'none',
    }
    return
  }
  if (vv.scale > 1 || I - vv.height < KB_MIN_COVERED) {
    kbStyle.value = undefined
    return
  }
  // 保底高度按面板实际内容算：除了消息列表以外的固定部分（标题栏/提示条/队列条/编辑条/附件条/输入区）+ 列表留一行。
  // 可见区不够高时宁可顶部标题被裁（面板底边锚在键盘上沿），也保证底部输入框完整、不被面板裁掉。
  const el = panelEl.value
  const list = el?.querySelector<HTMLElement>('.ai-list')
  const minH = Math.max(KB_MIN_PANEL, el && list ? el.scrollHeight - list.clientHeight + KB_LIST_MIN : 0)
  kbStyle.value = {
    top: 'auto',
    // 可视视口可能已被浏览器向下挪过（offsetTop>0）：面板底边始终对齐可视视口底边=贴住键盘上沿
    bottom: `${Math.round(I - vv.offsetTop - vv.height)}px`,
    height: `max(${Math.round(vv.height - KB_GAP * 2)}px, ${Math.round(minH)}px)`,
    maxHeight: 'none',
  }
}
function onVvChange() {
  if (kbRaf) return
  kbRaf = requestAnimationFrame(() => {
    kbRaf = 0
    applyKeyboardAvoid()
    // 面板高度变了（键盘弹出/收起压矮或撑高消息列表）：本来就贴底看最新回复的，跟着重新贴底
    if (open.value && followBottom.value) scrollBottom()
    if (sheetKind.value === 'model') void nextTick(updateModelPopPosition)
  })
}
window.visualViewport?.addEventListener('resize', onVvChange)
window.visualViewport?.addEventListener('scroll', onVvChange)
// window.resize 也要听：resizes-content 下布局视口的缩小事件可能晚于视觉视口事件，
// 只听 vv 会留下上一帧用旧 innerHeight 算出的 bottom（用户真机缝隙的时序根因）
window.addEventListener('resize', onVvChange)
watch([open, drawerMode], () => {
  if (open.value && !kbFocused.value) layoutBase = window.innerHeight
  onVvChange()
})
// 键盘开着时队列条/编辑条/附件条的高度变了：保底高度要跟着重算（可见区很矮时它们会把输入框挤出面板）。
// 放在 nextTick 之后量，DOM 已更新
watch([() => curQueue.value.length, qEditId, () => pendingAttaches.value.length], () => {
  if (kbStyle.value) void nextTick(onVvChange)
})

  function isGestureClickGuarded() {
    return gestureClickGuard
  }

  onBeforeUnmount(() => {
    window.clearTimeout(suppressHeadClickTimer)
    window.clearTimeout(gestureClickGuardTimer)
    cancelAnimationFrame(panelResizeRaf)
    cancelAnimationFrame(kbRaf)
    window.removeEventListener('resize', onPanelResize)
    window.removeEventListener('pointermove', onHeadPointerMove)
    window.removeEventListener('pointerup', onHeadPointerUp)
    window.removeEventListener('pointercancel', onHeadPointerUp)
    window.removeEventListener('pointermove', onPanelResizeMove)
    window.removeEventListener('pointerup', onPanelResizeUp)
    window.removeEventListener('pointercancel', onPanelResizeUp)
    lowHeightMQ.removeEventListener('change', onLowHeightChange)
    window.visualViewport?.removeEventListener('resize', onVvChange)
    window.visualViewport?.removeEventListener('scroll', onVvChange)
    window.removeEventListener('resize', onVvChange)
  })

  return {
    panelEl, panelStyle, bottomEl, aiBottomH, measureBottom, panelDragging, panelResizing,
    mobileSheetH, mobileSheetFull, mobileSheetDragging, mobileSheetCss, morphOrigin,
    lowViewport, updateMorphOrigin, placePanel, reflowPanel, AI_RESIZE_ZONES,
    onHeadPointerDown, onHeadClickCapture, onPanelResizeDown,
    resetMobileSheet, clampMobileSheet, panelCss, drawerMode,
    onPanelFocusIn, onPanelFocusOut, isGestureClickGuarded,
  }
}
