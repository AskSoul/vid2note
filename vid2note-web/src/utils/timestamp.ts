/**
 * 时间戳统一工具（#56，2026-12-04）。
 *
 * 背景：总结链路原本只认 `[]`、AI 助手只认 `【】`（后又双兼容），两个功能在不同时期各自写死了一套正则，
 * 属约定漂移。这里收敛为**唯一真源**：所有消费端（总结渲染/点击/计数、导出剥除、AI 胶囊解析、
 * 复制去定位）都从这里取，禁止再各写一份。
 *
 * 口径（2026-12-04 拍板）：新生成内容统一用【】（全角）——不与 Markdown 链接语法 `[x](url)` 冲突；
 * 但**存量总结是方括号**，故解析**双括号都认**，无需重新生成存量内容。
 */

/** 单个时间戳：m:ss 或 h:mm:ss */
export const TS_ONE = String.raw`\d{1,2}:[0-5]\d(?::[0-5]\d)?`

/** 区间分隔符：连字符 / 波浪号 / 破折号（全半角） */
export const TS_RANGE_SEP = String.raw`[-~～–—]`

/** 时间戳 token 源（不含 /g，调用方自行 new RegExp 加 g，避免共享 lastIndex 状态） */
export const TS_TOKEN_SRC = String.raw`[【\[]\s*(${TS_ONE})\s*(?:${TS_RANGE_SEP}\s*(${TS_ONE}))?\s*[】\]]`

/** 构建带 g 的时间戳正则（每次新建实例，避免 lastIndex 残留；#55 与 #56 必须共用此源） */
export function tsTokenRe(): RegExp {
  return new RegExp(TS_TOKEN_SRC, 'g')
}

/** 仅匹配（用于计数/剥除；不带捕获组以减少开销） */
export function tsFindRe(): RegExp {
  return new RegExp(String.raw`[【\[]\s*${TS_ONE}\s*(?:${TS_RANGE_SEP}\s*${TS_ONE})?\s*[】\]]`, 'g')
}

/** "m:ss" / "h:mm:ss" → 秒 */
export function parseTs(s: string): number {
  const parts = String(s).trim().split(':').map(Number)
  if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2]
  if (parts.length === 2) return parts[0] * 60 + parts[1]
  return 0
}

/** 秒 → m:ss / h:mm:ss */
export function fmtTs(sec: number): string {
  const s = Math.max(0, Math.round(sec))
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const r = s % 60
  const mm = h > 0 ? String(m).padStart(2, '0') : String(m)
  return (h > 0 ? `${h}:` : '') + `${mm}:${String(r).padStart(2, '0')}`
}

/**
 * 剥除文本中的定位时间戳（#55 复制回复去定位 / 导出笔记 keepTs=false）。
 * - 保护代码围栏（```...```）内的内容不被改坏
 * - 清理剥除后产生的行尾空白、悬空空格与「空格+标点」
 * - 跳过 Markdown 链接标签（`[3:08](url)` 形态，避免留下死链文本）
 */
export function stripTsTokens(text: string): string {
  if (!text || !/[【[][^】\]]*\d{1,2}:[0-5]\d/.test(text)) return text
  // 按代码围栏分段：奇数下标=代码块，原样保留
  const segments = text.split(/(```[\s\S]*?```)/)
  const re = tsFindRe()
  for (let i = 0; i < segments.length; i++) {
    if (i % 2 === 1) continue // 代码块
    let seg = segments[i]
    // 保护 Markdown 链接：先临时占位 [ts](url) 形态
    const links: string[] = []
    seg = seg.replace(/\[[^\]]*?\d{1,2}:[0-5]\d[^\]]*?\]\([^)]*\)/g, (m) => {
      links.push(m)
      return `\u0000LINK${links.length - 1}\u0000`
    })
    seg = seg.replace(re, '')
    // eslint-disable-next-line no-control-regex -- 临时占位符含控制字符
    seg = seg.replace(/\u0000LINK(\d+)\u0000/g, (_, n: string) => links[Number(n)])
    // 清理残留格式（不动代码块）
    seg = seg
      .replace(/[ \t]+$/gm, '') // 行尾空白
      .replace(/[ \t]+([，。；：、！？）】,.;:!?)])/g, '$1') // 空格+标点
      .replace(/([ \t]{2,})/g, ' ') // 连续空格压一个
      .replace(/\n{3,}/g, '\n\n') // 多余空行
    segments[i] = seg
  }
  return segments.join('')
}
