/**
 * 模糊匹配打分（工作台/笔记页搜索共用）：3=前缀命中，2=包含命中，1=子序列命中（「机学」能匹配「机器学习」），0=不匹配；
 * 忽略大小写，空格分隔的多个关键字需全部命中。
 */
export function fuzzyScore(text: string, query: string): number {
  const tokens = query.toLowerCase().split(/\s+/).filter(Boolean)
  if (!tokens.length) return 0
  const t = text.toLowerCase()
  let score = 3
  for (const q of tokens) {
    if (t.startsWith(q)) continue
    if (t.includes(q)) {
      score = Math.min(score, 2)
      continue
    }
    let i = 0
    let seq = false
    for (const ch of t) {
      if (ch === q[i] && ++i === q.length) {
        seq = true
        break
      }
    }
    if (!seq) return 0
    score = Math.min(score, 1)
  }
  return score
}
