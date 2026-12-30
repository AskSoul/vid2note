import { describe, expect, it } from 'vitest'
import { placePopupNearAnchor, placeSubMenu, subBallRect, type RectLike } from '../ballMenuPosition'

const rect = (left: number, top: number, w: number, h: number): RectLike => ({
  left, top, right: left + w, bottom: top + h, width: w, height: h,
})

function overlaps(a: RectLike, b: RectLike): boolean {
  return a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
}

describe('placeSubMenu (#99)', () => {
  it('球在左半屏向右展开、在右半屏向左展开，且不离开视口', () => {
    const left = placeSubMenu(rect(20, 400, 46, 46), 2, 390, 844)
    expect(left.side).toBe('right')
    expect(left.left).toBeGreaterThanOrEqual(8)
    const right = placeSubMenu(rect(324, 400, 46, 46), 2, 390, 844)
    expect(right.side).toBe('left')
    expect(right.left + right.width).toBeLessThanOrEqual(390 - 8)
  })

  it('四角边界均钳制在视口内且不裁切', () => {
    const corners = [rect(20, 20, 46, 46), rect(324, 20, 46, 46), rect(20, 778, 46, 46), rect(324, 778, 46, 46)]
    for (const ball of corners) {
      const p = placeSubMenu(ball, 2, 390, 844)
      expect(p.left).toBeGreaterThanOrEqual(8)
      expect(p.top).toBeGreaterThanOrEqual(8)
      expect(p.left + p.width).toBeLessThanOrEqual(390 - 8)
      expect(p.top + p.height).toBeLessThanOrEqual(844 - 8)
      expect(overlaps(subBallRect(p, 0), ball)).toBe(false)
      expect(overlaps(subBallRect(p, 1), ball)).toBe(false)
    }
  })

  it('子球矩形按 itemTops 计算', () => {
    const p = placeSubMenu(rect(20, 400, 46, 46), 2, 1280, 900)
    const a = subBallRect(p, 0)
    const b = subBallRect(p, 1)
    expect(a.top).toBe(p.itemTops[0])
    expect(b.top).toBe(a.bottom + 10)
    expect(a.width).toBe(56)
    expect(a.height).toBe(56)
  })
})

describe('placePopupNearAnchor (#99)', () => {
  const popupW = 264
  const popupH = 420

  it('锚点靠右边时自动翻转到左侧且完整在视口内', () => {
    const ball = rect(324, 500, 46, 46)
    const anchor = rect(258, 520, 56, 56)
    const pos = placePopupNearAnchor(anchor, [ball], popupW, popupH, 1280, 900)
    const box = rect(pos.left, pos.top, popupW, popupH)
    expect(box.left).toBeGreaterThanOrEqual(10)
    expect(box.right).toBeLessThanOrEqual(1280 - 10)
    expect(box.top).toBeGreaterThanOrEqual(10)
    expect(box.bottom).toBeLessThanOrEqual(900 - 10)
    expect(overlaps(box, ball)).toBe(false)
  })

  it('锚点靠底边时向上翻转且不遮球', () => {
    const ball = rect(20, 780, 46, 46)
    const anchor = rect(76, 787, 56, 56)
    const pos = placePopupNearAnchor(anchor, [ball], popupW, popupH, 1280, 900)
    const box = rect(pos.left, pos.top, popupW, popupH)
    expect(box.bottom).toBeLessThanOrEqual(900 - 10)
    expect(box.top).toBeGreaterThanOrEqual(10)
    expect(overlaps(box, ball)).toBe(false)
  })

  it('小视口/无空间时钳制在边距内不裁切', () => {
    const ball = rect(300, 780, 46, 46)
    const anchor = rect(250, 800, 56, 56)
    const pos = placePopupNearAnchor(anchor, [ball], 264, 420, 390, 844)
    expect(pos.left).toBeGreaterThanOrEqual(10)
    expect(pos.left + 264).toBeLessThanOrEqual(390 - 10)
    expect(pos.top).toBeGreaterThanOrEqual(10)
    expect(pos.top + 420).toBeLessThanOrEqual(844 - 10)
  })
})
