/** 对话用量与上下文估算工具（供主组件与用量弹层共用） */
export const USAGE_WINDOW_TOKENS = 128000

export function estTokens(str: string | null | undefined): number {
  if (!str) return 0
  let cjk = 0
  let other = 0
  for (const ch of str) {
    if (/[\u2e80-\u9fff\uf900-\ufaff\uff00-\uffef]/.test(ch)) cjk++
    else other++
  }
  return Math.ceil(cjk + other / 4)
}

export function fmtTok(n: number): string {
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)}M`
  if (n >= 1000) return `${(n / 1000).toFixed(1)}K`
  return String(Math.round(n))
}
