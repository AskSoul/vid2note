/**
 * Markdown 源码行扫描（大纲、任务列表共用）：
 * - 保留每行在原文中的起始 offset（供替换任务标记使用）；
 * - 标记围栏代码块（``` / ~~~）内外的行，代码块内的 # 与 - [ ] 不参与结构解析。
 */
export interface MarkdownLine {
  /** 行号（0 起始） */
  line: number
  /** 行在原文中的起始偏移（0 起始，含换行符累计） */
  start: number
  /** 去掉行尾 \r 后的文本 */
  text: string
  /** 是否位于围栏代码块内（含围栏行本身） */
  inFence: boolean
}

const FENCE_OPEN = /^ {0,3}(`{3,}|~{3,})(.*)$/

export function scanMarkdownLines(src: string): MarkdownLine[] {
  const rawLines = src.split('\n')
  const out: MarkdownLine[] = []
  let fence: { char: string; len: number } | null = null
  let offset = 0
  for (let i = 0; i < rawLines.length; i++) {
    const raw = rawLines[i]
    const text = raw.endsWith('\r') ? raw.slice(0, -1) : raw
    let inFence = !!fence
    if (!fence) {
      const m = FENCE_OPEN.exec(text)
      // CommonMark：反引号围栏的 info string 不能含反引号
      if (m && !(m[1][0] === '`' && m[2].includes('`'))) {
        fence = { char: m[1][0], len: m[1].length }
        inFence = true
      }
    } else {
      const close = new RegExp(`^ {0,3}${fence.char === '`' ? '`' : '~'}{${fence.len},}[ \\t]*$`)
      if (close.test(text)) fence = null
      inFence = true
    }
    out.push({ line: i, start: offset, text, inFence })
    offset += raw.length + 1
  }
  return out
}
