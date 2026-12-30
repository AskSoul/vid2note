import { trMap } from '@/i18n'
/**
 * 播放器「默认布局」偏好（2026-12-05-9 用户需求）：
 * 设置页可自定义「重置布局」恢复到的那套槽位，Player 读取它作为默认值。
 *
 * 槽位与面板的合法值必须与 Player.vue 的 SlotKey / PanelKey 保持一致
 * （此处不 import 那些类型，避免 Player ↔ Settings 循环依赖；用字符串常量镜像）。
 */
export type PanelKey = 'video' | 'summary' | 'transcript'
export type SlotKey = 'top' | 'bottom' | 'right'

export const PANEL_KEYS: PanelKey[] = ['video', 'summary', 'transcript']
export const SLOT_KEYS: SlotKey[] = ['top', 'bottom', 'right']

export const PANEL_LABELS: Record<PanelKey, string> = trMap({
  video: 'ui.236fd905',
  summary: 'ui.affb600a',
  transcript: 'ui.a2566b22',
})

export const SLOT_LABELS: Record<SlotKey, string> = trMap({
  top: 'ui.4d03d86c',
  bottom: 'ui.bc089d16',
  right: 'ui.f0c6df86',
})

/** 出厂默认（三槽标准布局：左上视频 / 左下总结导图 / 右列文稿） */
export const FACTORY_SLOTS: Record<SlotKey, PanelKey> = {
  top: 'video',
  bottom: 'summary',
  right: 'transcript',
}

const KEY = 'v2n-player-default-layout'

function isValid(v: unknown): v is PanelKey {
  return v === 'video' || v === 'summary' || v === 'transcript'
}

/** 保存的默认布局：槽位 + 可选手动尺寸（2026-12-05-17 用户口径
 *  「修改页面布局 = 修改默认布局，就是重置布局后的样子」→ 编辑时拖出的列宽/行高也要存） */
export interface DefaultLayout {
  slots: Record<SlotKey, PanelKey>
  /** 右列宽 px；null = 不指定（重置时按视频比例自动计算） */
  colRight: number | null
  /** 上排高 px；null = 不指定 */
  rowTop: number | null
}

/** 读取用户自定义的默认布局；非法/缺失时回退出厂默认。
 *  必须校验「三槽各占一个面板、不重复」——否则重置后会出现同面板渲染两份或某面板丢失。 */
export function loadDefaultLayout(): DefaultLayout {
  const factory: DefaultLayout = { slots: { ...FACTORY_SLOTS }, colRight: null, rowTop: null }
  try {
    const raw = localStorage.getItem(KEY)
    if (!raw) return factory
    const o = JSON.parse(raw) as Record<string, unknown>
    const slots = { top: o.top, bottom: o.bottom, right: o.right }
    if (!isValid(slots.top) || !isValid(slots.bottom) || !isValid(slots.right)) {
      return factory
    }
    const set = new Set([slots.top, slots.bottom, slots.right])
    if (set.size !== 3) return factory // 有重复 → 非法，回退
    return {
      slots: slots as Record<SlotKey, PanelKey>,
      colRight: typeof o.colRight === 'number' && o.colRight > 0 ? o.colRight : null,
      rowTop: typeof o.rowTop === 'number' && o.rowTop > 0 ? o.rowTop : null,
    }
  } catch {
    return factory
  }
}

/** 只取槽位（调用方不关心尺寸时用） */
export function loadDefaultSlots(): Record<SlotKey, PanelKey> {
  return loadDefaultLayout().slots
}

/** 保存自定义默认布局（调用方须保证是合法排列）；尺寸可选，null = 不指定 */
export function saveDefaultLayout(d: DefaultLayout) {
  try {
    localStorage.setItem(
      KEY,
      JSON.stringify({ ...d.slots, colRight: d.colRight ?? null, rowTop: d.rowTop ?? null }),
    )
  } catch {
    /* ignore */
  }
}

/** 保存自定义默认布局（仅槽位，尺寸不指定） */
export function saveDefaultSlots(slots: Record<SlotKey, PanelKey>) {
  saveDefaultLayout({ slots, colRight: null, rowTop: null })
}

/** 恢复出厂默认（清掉自定义） */
export function clearDefaultSlots() {
  try {
    localStorage.removeItem(KEY)
  } catch {
    /* ignore */
  }
}

/** 当前是否为出厂默认（设置页用于显示「已自定义」提示） */
export function isFactoryDefault(): boolean {
  const d = loadDefaultLayout()
  const sameSlots =
    d.slots.top === FACTORY_SLOTS.top && d.slots.bottom === FACTORY_SLOTS.bottom && d.slots.right === FACTORY_SLOTS.right
  return sameSlots && d.colRight == null && d.rowTop == null
}