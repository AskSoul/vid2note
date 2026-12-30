/**
 * AI 悬浮球子菜单 / 手机连接弹窗定位纯函数（#99 2026-12-26）：
 * 不读 DOM 之外的全局状态，便于 Vitest 覆盖边界（四角/贴边/小视口）。
 */
export interface RectLike {
  left: number
  top: number
  right: number
  bottom: number
  width: number
  height: number
}

export interface MenuPlacement {
  left: number
  top: number
  width: number
  height: number
  side: 'left' | 'right'
  itemTops: number[]
}

export const SUB_BALL_SIZE = 56
export const SUB_BALL_GAP = 10
export const VIEW_MARGIN = 8
export const SUB_MENU_OFFSET = 10

const clamp = (v: number, lo: number, hi: number) => Math.max(lo, Math.min(v, Math.max(lo, hi)))

/** 子球竖排展开：朝屏幕内侧（球在左半屏→向右展；右半屏→向左展），整体钳制在视口内 */
export function placeSubMenu(ball: RectLike, count: number, vw: number, vh: number): MenuPlacement {
  const n = Math.max(1, count)
  const size = SUB_BALL_SIZE
  const gap = SUB_BALL_GAP
  const width = size
  const height = n * size + (n - 1) * gap
  const side: 'left' | 'right' = ball.left + ball.width / 2 < vw / 2 ? 'right' : 'left'
  const rawLeft = side === 'right' ? ball.right + SUB_MENU_OFFSET : ball.left - SUB_MENU_OFFSET - width
  const left = clamp(rawLeft, VIEW_MARGIN, vw - width - VIEW_MARGIN)
  const centered = ball.top + ball.height / 2 - height / 2
  const top = clamp(centered, VIEW_MARGIN, vh - height - VIEW_MARGIN)
  const itemTops = Array.from({ length: n }, (_, i) => top + i * (size + gap))
  return { left, top, width, height, side, itemTops }
}

/** 由子菜单排版取第 index 个子球矩形（手机连接弹窗锚点） */
export function subBallRect(p: MenuPlacement, index: number): RectLike {
  const top = p.itemTops[index] ?? p.top
  return { left: p.left, top, right: p.left + SUB_BALL_SIZE, bottom: top + SUB_BALL_SIZE, width: SUB_BALL_SIZE, height: SUB_BALL_SIZE }
}

function overlapArea(a: RectLike, b: RectLike): number {
  const w = Math.min(a.right, b.right) - Math.max(a.left, b.left)
  const h = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top)
  return w > 0 && h > 0 ? w * h : 0
}

function boxAt(left: number, top: number, w: number, h: number): RectLike {
  return { left, top, right: left + w, bottom: top + h, width: w, height: h }
}

/**
 * 手机连接弹窗定位：优先贴在锚点子球右侧/左侧，其次下方/上方；
 * 自动左右上下翻转 + 钳制到视口内（留 margin），尽量不遮挡主球/子球。
 */
export function placePopupNearAnchor(
  anchor: RectLike,
  avoid: RectLike[],
  popupW: number,
  popupH: number,
  vw: number,
  vh: number,
): { left: number; top: number } {
  const margin = 10
  const maxLeft = Math.max(margin, vw - popupW - margin)
  const maxTop = Math.max(margin, vh - popupH - margin)
  const fitX = (l: number) => clamp(l, margin, maxLeft)
  const fitY = (t: number) => clamp(t, margin, maxTop)
  const candidates: Array<[number, number]> = [
    [anchor.right + margin, anchor.top + anchor.height / 2 - popupH / 2],
    [anchor.left - margin - popupW, anchor.top + anchor.height / 2 - popupH / 2],
    [anchor.left + anchor.width / 2 - popupW / 2, anchor.bottom + margin],
    [anchor.left + anchor.width / 2 - popupW / 2, anchor.top - margin - popupH],
  ]
  let best: { left: number; top: number; area: number } | null = null
  for (const [rawL, rawT] of candidates) {
    const left = fitX(rawL)
    const top = fitY(rawT)
    const box = boxAt(left, top, popupW, popupH)
    const area = avoid.reduce((sum, a) => sum + overlapArea(box, a), 0)
    if (area === 0) return { left, top }
    if (!best || area < best.area) best = { left, top, area }
  }
  return { left: best?.left ?? margin, top: best?.top ?? margin }
}
