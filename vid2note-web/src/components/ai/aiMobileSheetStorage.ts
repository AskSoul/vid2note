/**
 * 手机端 AI 抽屉高度本地持久化（2026-12-30）：
 * - 删除「手机端 AI 窗口占满网页」设置项后，打开面板恢复上次拖动高度；
 * - 按视口高度比例存 localStorage（0.72~1，'1'=全屏），不随账号 uiPrefs 同步；
 * - 兼容旧本地键 v2n_ai_mobile_fullscreen=1（仅首次按全屏打开，拖动落盘后清理旧键）。
 */
export const MOBILE_SHEET_MIN_RATIO = 0.72
const MOBILE_SHEET_RATIO_KEY = 'v2n_ai_mobile_sheet_ratio'
const LEGACY_MOBILE_FULLSCREEN_KEY = 'v2n_ai_mobile_fullscreen'

export function mobileSheetMinHeight(): number {
  return Math.round(window.innerHeight * MOBILE_SHEET_MIN_RATIO)
}

export function mobileSheetMaxHeight(): number {
  return Math.max(120, window.innerHeight)
}

/** 读取上次拖动高度：优先新比例键；无新键时兼容旧本地全屏键；无记录返回默认 72dvh */
export function readMobileSheetPref(): { full: boolean; height: number | null } {
  try {
    const raw = localStorage.getItem(MOBILE_SHEET_RATIO_KEY)
    if (raw != null && raw.trim() !== '') {
      const ratio = Number(raw)
      if (Number.isFinite(ratio) && ratio > 0) {
        if (ratio >= 0.999) return { full: true, height: null }
        const maxH = mobileSheetMaxHeight()
        const clamped = Math.max(MOBILE_SHEET_MIN_RATIO, Math.min(1, ratio))
        const h = Math.round(maxH * clamped)
        return h >= maxH - 1 ? { full: true, height: null } : { full: false, height: h }
      }
    }
    if (localStorage.getItem(LEGACY_MOBILE_FULLSCREEN_KEY) === '1') return { full: true, height: null }
  } catch { /* localStorage 不可用时走默认 72dvh */ }
  return { full: false, height: null }
}

/** 拖动结束落盘：全屏存 '1'，其余存高度/当前视口高比例（0.72~1），并清理旧键 */
export function writeMobileSheetPref(full: boolean, height: number | null): void {
  try {
    let ratio = 1
    if (!full) {
      const maxH = mobileSheetMaxHeight()
      const h = height != null ? height : mobileSheetMinHeight()
      ratio = Math.max(MOBILE_SHEET_MIN_RATIO, Math.min(1, h / Math.max(1, maxH)))
    }
    localStorage.setItem(MOBILE_SHEET_RATIO_KEY, ratio >= 0.999 ? '1' : ratio.toFixed(4))
    localStorage.removeItem(LEGACY_MOBILE_FULLSCREEN_KEY)
  } catch { /* ignore */ }
}