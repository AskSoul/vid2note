import { computed, onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { RectLike } from './ballMenuPosition'
import { usePageFullscreen } from '@/composables/usePageFullscreen'
import { t as tr } from '@/i18n'

export interface AiBallMenuCtx {
  ballEl: Ref<HTMLButtonElement | null>
  open: Ref<boolean>
  isNarrow: Ref<boolean>
  onBallClick: () => void
  onBallDown: (e: PointerEvent) => void
  onBallEnter: () => void
}

const LONG_PRESS_MS = 500
const MOVE_TOLERANCE = 5
const CLICK_SUPPRESS_MS = 700
const HINT_KEY = 'v2n_ai_ball_menu_hint_v1'
const MENU_UI_SELECTOR = '.ai-ball, .ai-sub-ball, .ai-ball-menu, .ai-mobile-connect-pop'

interface PressState {
  pointerId: number
  x: number
  y: number
  timer: number | undefined
  moved: boolean
  longPressed: boolean
  onMove: (e: PointerEvent) => void
  onUp: (e: PointerEvent) => void
}

interface MenuCore {
  menuOpen: Ref<boolean>
  ballRect: Ref<RectLike | null>
  connectOpen: Ref<boolean>
  connectAnchor: Ref<RectLike | null>
  suppressClick: boolean
  suppressContextMenuUntil: number
  press: PressState | null
}

function createCore(): MenuCore {
  return {
    menuOpen: ref(false),
    ballRect: ref(null),
    connectOpen: ref(false),
    connectAnchor: ref(null),
    suppressClick: false,
    suppressContextMenuUntil: 0,
    press: null,
  }
}

function toRect(r: DOMRect): RectLike {
  return { left: r.left, top: r.top, right: r.right, bottom: r.bottom, width: r.width, height: r.height }
}

function clearPress(core: MenuCore) {
  const st = core.press
  if (!st) return
  if (st.timer !== undefined) window.clearTimeout(st.timer)
  window.removeEventListener('pointermove', st.onMove, true)
  window.removeEventListener('pointerup', st.onUp)
  window.removeEventListener('pointercancel', st.onUp)
  core.press = null
}

function showMobileHintOnce() {
  try {
    if (localStorage.getItem(HINT_KEY) === '1') return
    localStorage.setItem(HINT_KEY, '1')
  } catch {
    /* ignore */
  }
  ElMessage({ message: tr('ai.7e29a975'), type: 'info', duration: 3200 })
}

function openMenu(core: MenuCore, ctx: AiBallMenuCtx) {
  const r = ctx.ballEl.value?.getBoundingClientRect()
  if (!r) return
  core.ballRect.value = toRect(r)
  core.menuOpen.value = true
}

function closeMenu(core: MenuCore) {
  clearPress(core)
  core.menuOpen.value = false
  core.connectOpen.value = false
  core.connectAnchor.value = null
  core.ballRect.value = null
}

/** 触摸/触控笔长按：500ms 内移动 >5px 立即取消定时器交给原拖动逻辑；触发后吞掉随后 click */
function startTouchPress(core: MenuCore, ctx: AiBallMenuCtx, e: PointerEvent) {
  const st: PressState = {
    pointerId: e.pointerId,
    x: e.clientX,
    y: e.clientY,
    timer: undefined,
    moved: false,
    longPressed: false,
    onMove: () => {},
    onUp: () => {},
  }
  st.onMove = (ev: PointerEvent) => {
    if (ev.pointerId !== st.pointerId) return
    if (core.menuOpen.value) {
      // 菜单已展开：吞掉后续移动，阻止原拖动逻辑在菜单打开时继续带球移动
      ev.stopImmediatePropagation()
      ev.preventDefault()
      return
    }
    if (Math.hypot(ev.clientX - st.x, ev.clientY - st.y) > MOVE_TOLERANCE) {
      st.moved = true
      if (st.timer !== undefined) {
        window.clearTimeout(st.timer)
        st.timer = undefined
      }
    }
  }
  st.onUp = (ev: PointerEvent) => {
    if (ev.pointerId !== st.pointerId) return
    const wasLong = st.longPressed
    clearPress(core)
    if (wasLong) {
      core.suppressClick = true
      window.setTimeout(() => {
        core.suppressClick = false
      }, CLICK_SUPPRESS_MS)
    }
  }
  st.timer = window.setTimeout(() => {
    st.timer = undefined
    if (st.moved || core.press !== st) return
    st.longPressed = true
    core.suppressContextMenuUntil = Date.now() + 600
    openMenu(core, ctx)
    try {
      navigator.vibrate?.(10)
    } catch {
      /* 不支持震动则忽略 */
    }
  }, LONG_PRESS_MS)
  window.addEventListener('pointermove', st.onMove, true)
  window.addEventListener('pointerup', st.onUp)
  window.addEventListener('pointercancel', st.onUp)
  core.press = st
}

function handlePointerDown(core: MenuCore, ctx: AiBallMenuCtx, e: PointerEvent) {
  if (core.menuOpen.value) return // 菜单打开期间球不响应拖动
  if (e.pointerType === 'mouse') {
    if (e.button === 0) ctx.onBallDown(e)
    return
  }
  ctx.onBallDown(e)
  startTouchPress(core, ctx, e)
  if (!localStorage.getItem(HINT_KEY)) showMobileHintOnce()
}

function handleClick(core: MenuCore, ctx: AiBallMenuCtx) {
  if (core.suppressClick) {
    core.suppressClick = false
    return
  }
  if (core.menuOpen.value) {
    closeMenu(core)
    return
  }
  ctx.onBallClick()
}

function handleContextMenu(core: MenuCore, ctx: AiBallMenuCtx, e: MouseEvent) {
  e.preventDefault()
  e.stopPropagation()
  // 与长按定时器互斥：长按触发的同一时间窗口内忽略系统 contextmenu（防重复打开）
  if (core.menuOpen.value || Date.now() < core.suppressContextMenuUntil) return
  openMenu(core, ctx)
}

function handleBallKeyDown(core: MenuCore, ctx: AiBallMenuCtx, e: KeyboardEvent) {
  if (e.key !== 'ContextMenu' && !(e.shiftKey && e.key === 'F10')) return
  e.preventDefault()
  openMenu(core, ctx)
}

function toggleMobileConnect(core: MenuCore, anchor: RectLike) {
  if (core.connectOpen.value) {
    core.connectOpen.value = false
    core.connectAnchor.value = null
    return
  }
  core.connectAnchor.value = anchor
  core.connectOpen.value = true
}

function isInsideMenuUi(target: EventTarget | null): boolean {
  const el = target as Element | null
  return !!el && typeof el.closest === 'function' && !!el.closest(MENU_UI_SELECTOR)
}

function openSubAction(core: MenuCore, ctx: AiBallMenuCtx, action: string, anchor: RectLike | null) {
  if (action === 'fullscreen') return 'fullscreen'
  if (action === 'mobile-connect' && anchor && !ctx.isNarrow.value) {
    toggleMobileConnect(core, anchor)
    return 'mobile-connect'
  }
  return ''
}

/** 关闭时机：点外部 / Esc / 手机返回 / 打开 AI 面板 / 路由切换 / resize / 横竖屏旋转 */
function bindBallMenuLifecycle(core: MenuCore, ctx: AiBallMenuCtx) {
  const route = useRoute()
  const closeAll = () => closeMenu(core)
  const onDocDown = (e: PointerEvent) => {
    if (core.menuOpen.value && !isInsideMenuUi(e.target)) closeAll()
  }
  const onKey = (e: KeyboardEvent) => {
    if (e.key !== 'Escape' || !core.menuOpen.value) return
    e.preventDefault()
    e.stopPropagation()
    closeAll()
  }
  onMounted(() => {
    document.addEventListener('pointerdown', onDocDown, true)
    window.addEventListener('keydown', onKey, true)
    window.addEventListener('resize', closeAll)
    window.addEventListener('orientationchange', closeAll)
    window.addEventListener('popstate', closeAll)
  })
  onBeforeUnmount(() => {
    document.removeEventListener('pointerdown', onDocDown, true)
    window.removeEventListener('keydown', onKey, true)
    window.removeEventListener('resize', closeAll)
    window.removeEventListener('orientationchange', closeAll)
    window.removeEventListener('popstate', closeAll)
    clearPress(core)
  })
  watch(() => ctx.open.value, (v) => {
    if (v) closeAll()
  })
  watch(() => route.fullPath, closeAll)
}

export function useAiBallMenu(ctx: AiBallMenuCtx) {
  const core = createCore()
  const fs = usePageFullscreen()
  bindBallMenuLifecycle(core, ctx)
  const ballTitle = computed(() => (ctx.isNarrow.value ? tr('ai.5ad38790') : tr('ai.0355009c')))
  async function runFullscreen() {
    closeMenu(core)
    await fs.toggle()
  }
  function fireSubAction(action: string, anchor: RectLike | null) {
    const hit = openSubAction(core, ctx, action, anchor)
    if (hit === 'fullscreen') void runFullscreen()
  }
  return {
    menuOpen: core.menuOpen,
    ballRect: core.ballRect,
    connectOpen: core.connectOpen,
    connectAnchor: core.connectAnchor,
    fullscreen: fs.active,
    ballTitle,
    onPointerDown: (e: PointerEvent) => handlePointerDown(core, ctx, e),
    onClick: () => handleClick(core, ctx),
    onContextMenu: (e: MouseEvent) => handleContextMenu(core, ctx, e),
    onKeyDown: (e: KeyboardEvent) => handleBallKeyDown(core, ctx, e),
    onPointerEnter: () => ctx.onBallEnter(),
    closeMenu: () => closeMenu(core),
    fireSubAction,
  }
}
