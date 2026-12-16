/**
 * 期号自然排序（2026-11-16 笔记页买家侧「按期号排序」）：
 * 期号格式 `P1-002`（前缀段 + 杠后序号）——三段比较：前缀字母、前缀序号（数值）、杠后序号（数值），
 * P2 < P10、P1-2 < P1-10（禁字符串序）。任意一段缺失/非法的行殿后，殿后行之间与两边都无期号时按 createdAt 兜底。
 */

/** 解析期号为可比键：[前缀字母, 前缀序号, 杠后序号]（全 null=无期号/不合法） */
function parseIssue(issueNo: string | null | undefined): [string, number, number] | null {
  if (!issueNo) return null
  const m = /^([A-Za-z]+)\s*(\d+)(?:\s*-\s*(\d+))?$/.exec(issueNo.trim())
  if (!m) return null
  return [m[1].toUpperCase(), Number(m[2]), m[3] ? Number(m[3]) : -1]
}

/**
 * 期号自然升序比较器（纯函数，sort 直接可用）。
 * tieBreak 期号缺失时的兜底键（如 createdAt 字符串，倒序语义由调用方传前缀负值处理——
 * 这里只做「同排序档内按 tieBreak 字符串升序」；笔记页传入 `${排序键}` 保证确定性）。
 */
export function compareIssueNo(
  a: { issueNo?: string | null; createdAt?: string | null },
  b: { issueNo?: string | null; createdAt?: string | null },
): number {
  const pa = parseIssue(a.issueNo)
  const pb = parseIssue(b.issueNo)
  // 有期号在前，无期号殿后
  if (!pa || !pb) {
    if (pa) return -1
    if (pb) return 1
    return fallback(a, b)
  }
  // 前缀字母（A < B）
  if (pa[0] !== pb[0]) return pa[0] < pb[0] ? -1 : 1
  // 前缀序号数值比较（P2 < P10）
  if (pa[1] !== pb[1]) return pa[1] - pb[1]
  // 无杠后序号的排有杠后的前面（P1 < P1-2）
  if (pa[2] === -1 || pb[2] === -1) {
    if (pa[2] !== pb[2]) return pa[2] === -1 ? -1 : 1
  } else if (pa[2] !== pb[2]) {
    // 杠后序号数值比较（P1-2 < P1-10）
    return pa[2] - pb[2]
  }
  return fallback(a, b)
}

function fallback(
  a: { issueNo?: string | null; createdAt?: string | null },
  b: { issueNo?: string | null; createdAt?: string | null },
): number {
  const ca = a.createdAt ?? ''
  const cb = b.createdAt ?? ''
  if (ca !== cb) return ca < cb ? -1 : 1
  return 0
}
