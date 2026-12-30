import { scanMarkdownLines } from './markdownScan'

/** 标题大纲项：正文/目录/折叠/编辑器定位共用同一份解析结果。 */
export interface OutlineHeading {
  /** 文档中第几个标题（0 起始，按出现顺序） */
  index: number
  /** 标题等级 1-6 */
  level: number
  /** 清理行内 Markdown 标记后的展示文本 */
  text: string
  /** 标题所在行（0 起始） */
  line: number
  /** 折叠范围结束行（独占；下一个同级/更高级标题所在行，或文档末尾） */
  endLine: number
  /** 标题下是否有可折叠内容 */
  foldable: boolean
}

const ATX_HEADING = /^ {0,3}(#{1,6})(?:[ \t]+(.*?))?[ \t]*$/
const SETEXT_UNDERLINE = /^ {0,3}(=+|-+)[ \t]*$/
const BLOCK_START = /^ {0,3}(?:>|[-+*][ \t]|\d{1,9}[.)][ \t]|<)/

/** 标题展示文本：去掉行内 Markdown 语法与 HTML 标签，保留可读文字 */
export function cleanHeadingText(raw: string): string {
  return (raw || '')
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/<[^>]+>/g, '')
    .replace(/`([^`]*)`/g, '$1')
    .replace(/(\*\*|__)(.*?)\1/g, '$2')
    .replace(/~~(.*?)~~/g, '$1')
    .replace(/(\*|_)(.*?)\1/g, '$2')
    .replace(/\\([\\`*_{}[\]()#+\-.!>~|])/g, '$1')
    .trim()
}

/**
 * 解析 H1–H6 ATX 标题（`# ` 语法，最多 3 个前导空格）：
 * - 跳过围栏代码块内的行；
 * - 只取顶层标题（引用块 `> #`、缩进列表内的标题不进入目录）；
 * - 折叠范围到下一个同级或更高级标题前。
 */
export function parseOutline(src: string): OutlineHeading[] {
  const lines = scanMarkdownLines(src || '')
  const found: { level: number; text: string; line: number }[] = []
  for (let i = 0; i < lines.length; i++) {
    const ln = lines[i]
    if (ln.inFence) continue
    const m = ATX_HEADING.exec(ln.text)
    if (m) {
      const content = (m[2] || '').replace(/[ \t]+#+[ \t]*$/, '')
      found.push({ level: m[1].length, text: cleanHeadingText(content), line: ln.line })
      continue
    }
    const next = lines[i + 1]
    if (!next || next.inFence) continue
    const underline = SETEXT_UNDERLINE.exec(next.text)
    if (!underline || !ln.text.trim() || BLOCK_START.test(ln.text)) continue
    found.push({
      level: underline[1][0] === '=' ? 1 : 2,
      text: cleanHeadingText(ln.text),
      line: ln.line,
    })
    i++
  }
  return found.map((h, index) => {
    const next = found.slice(index + 1).find((x) => x.level <= h.level)
    const endLine = next ? next.line : lines.length
    const hasContent = lines
      .slice(h.line + 1, endLine)
      .some((ln) => ln.text.trim().length > 0)
    return { index, level: h.level, text: h.text, line: h.line, endLine, foldable: hasContent }
  })
}
