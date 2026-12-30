import { t as tr } from '@/i18n'
/** 播放器双流清晰度纯工具（2026-12-25 T6 从 VideoPane.vue 拆出；行为不变） */
export const Q_ORIGINAL = -1
export type QualityTier = 1080 | 720 | 480 | 360

export const QUALITY_OPTIONS: { h: number; label: string }[] = [
  { h: Q_ORIGINAL, get label() { return tr('player.69dc804a') } },
  { h: 1080, get label() { return tr('player.632f1147') } },
  { h: 720, get label() { return tr('player.fa220ca1') } },
  { h: 480, get label() { return tr('player.8add1488') } },
  { h: 360, get label() { return tr('player.6bcd9616') } },
]

export function labelOfTier(h: number): string {
  return QUALITY_OPTIONS.find((o) => o.h === h)?.label ?? tr('player.f2ad7459')
}

/** 实际播放像素高度 → 最近档位（loadedmetadata 后按真实分辨率展示，平台无该档位时反映回落结果） */
export function tierOfHeight(h: number): QualityTier {
  if (h >= 900) return 1080
  if (h >= 600) return 720
  if (h >= 420) return 480
  return 360
}

/** 网络状况估速选档（Network Information API，Chrome）；拿不到信号保守取 720P */
export function autoHeight(): QualityTier {
  try {
    const c = (navigator as Navigator & { connection?: { saveData?: boolean; downlink?: number; effectiveType?: string } })
      .connection
    if (c?.saveData) return 360
    if (c && typeof c.downlink === 'number' && c.downlink > 0) {
      if (c.downlink >= 8) return 1080
      if (c.downlink >= 3) return 720
      if (c.downlink >= 1) return 480
      return 360
    }
    if (c?.effectiveType === '3g') return 480
    if (c?.effectiveType === '2g' || c?.effectiveType === 'slow-2g') return 360
  } catch {
    /* ignore */
  }
  return 720
}

/** 双流视频实际加载地址（签名流地址 + q 档位参数），换清晰度即换此地址 */
export function buildStreamUrlOf(base: string | null | undefined, h: number): string | null {
  return base ? base + (base.includes('?') ? '&' : '?') + 'q=' + h : null
}
