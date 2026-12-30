import { t as tr } from '@/i18n'
/**
 * 说话人徽标（说话人分离转写）：按说话人编号取确定性颜色（跨组件一致），
 * 8 色循环——同屏说话人一般 ≤4，超过后颜色复用但编号文本仍可区分。
 * 低透明度背景在明暗两套主题下都可读。
 */
const PALETTE = [
  { bg: 'rgba(64, 158, 255, 0.14)', fg: '#409eff' }, // 蓝
  { bg: 'rgba(103, 194, 58, 0.16)', fg: '#529b2e' }, // 绿
  { bg: 'rgba(230, 162, 60, 0.18)', fg: '#b88230' }, // 橙
  { bg: 'rgba(245, 108, 108, 0.16)', fg: '#e25c5c' }, // 红
  { bg: 'rgba(140, 130, 255, 0.16)', fg: '#8c82ff' }, // 紫
  { bg: 'rgba(0, 190, 180, 0.16)', fg: '#0a9e96' }, // 青
  { bg: 'rgba(255, 120, 180, 0.15)', fg: '#e0679f' }, // 粉
  { bg: 'rgba(160, 170, 70, 0.2)', fg: '#8a9330' }, // 橄榄
] as const

/** 说话人编号 → 徽标配色（确定性映射） */
export function speakerColor(spk: number): { bg: string; fg: string } {
  return PALETTE[((spk % PALETTE.length) + PALETTE.length) % PALETTE.length]
}

/** 说话人徽标文本：编号 0 起，展示 1 起（与总结文稿「说话人N:」前缀同口径） */
export function speakerLabel(spk: number): string {
  return tr('ui.890a55c7', [spk + 1])
}

/**
 * 是否存在多个说话人（cue 或 Sentence 数组，两者都带可选 spk）。
 * 单说话人任务不显示说话人提示（产品规则：只有一人时徽标无信息量）。
 */
export function hasMultipleSpeakers(items: { spk?: number | null }[]): boolean {
  let first: number | undefined
  for (const it of items) {
    const spk = it.spk ?? undefined
    if (spk === undefined) continue
    if (first === undefined) first = spk
    else if (spk !== first) return true
  }
  return false
}
