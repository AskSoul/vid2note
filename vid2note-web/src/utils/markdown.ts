import { marked } from 'marked'

/**
 * CJK 宽松加粗（2026-11-04）：CommonMark 的 flanking 规则会拒绝「开启 ** 紧跟标点」的组合——
 * 典型如 `**"以...交易"**`（引号在 ** 内侧，AI 词汇释义高频写法）：开启 ** 后跟 " 判为无法开启，
 * 两个 ** 原样输出。注册一个宽松的 strong 内联扩展接管全部 **：只要求 ** 后非空白、闭合 ** 前非空白，
 * 不做 flanking 标点检查（汉字/引号/标点相邻的加粗全部可用）；匹配不到时回落内建规则。
 * 反引号代码段在扩展之前被内建 codespan 消费，段内 ** 不受影响；***斜粗*** 仍按内建语义渲染。
 */
const cjkStrong = {
  name: 'cjkStrong',
  level: 'inline' as const,
  start(src: string) {
    const i = src.indexOf('**')
    return i === -1 ? undefined : i
  },
  tokenizer(this: { lexer: { inlineTokens: (src: string) => unknown[] } }, src: string) {
    const m = /^\*\*(?=\S)((?:(?!\*\*)[\s\S])*?\S)\*\*(?!\*)/.exec(src)
    if (m) {
      return {
        type: 'cjkStrong',
        raw: m[0],
        tokens: this.lexer.inlineTokens(m[1]) as never,
      }
    }
    return undefined
  },
  renderer(this: { parser: { parseInline: (tokens: unknown[]) => string } }, token: { tokens: unknown[] }) {
    return `<strong>${this.parser.parseInline(token.tokens)}</strong>`
  },
}

marked.use({ extensions: [cjkStrong] })

/**
 * 单波浪 `~` 不再触发删除线（只保留 ~~双波浪~~ 删除线）：
 * LLM 总结与中文文本里 `~` 几乎只用于数字区间（25~35岁、10~12点），同段出现两个就会命中
 * marked（GFM）的单波浪删除线语法 `~x~`，把区间之间整段渲染成 <del>（用户实测：25~35岁…18~25岁）。
 * 处理：代码段（``` / ~~~ 围栏、行内 `x`）原样保留，其余位置的单个 `~` 转义为 `\~`
 * （CommonMark 可转义标点，渲染回字面 `~`）；两个及以上连续波浪不动（~~删除线~~、~~~ 围栏不受影响）。
 */
export function escapeSingleTildes(src: string): string {
  return src
    .split(/(```[\s\S]*?(?:```|$)|~~~[\s\S]*?(?:~~~|$)|`[^`\n]*`)/g)
    .map((seg, i) => (i % 2 === 1 ? seg : seg.replace(/(?<![~\\])~(?!~)/g, '\\~')))
    .join('')
}

/**
 * 句子笔记等用户内容的 Markdown 统一渲染：
 * - breaks：单个换行渲染为 <br>（贴近手写笔记习惯，与总结页一致）；
 * - CJK 加粗修复：CommonMark 的 flanking 规则会把紧贴标点符号的 ** 判定为无法闭合/开启，
 *   中文标点（全角）与 ASCII 标点都会踩中（如「**问：**后文」「**...Medicine.**（中文」）。
 *   在恰好破坏闭合的组合里插入零宽空格（ZWSP 属格式字符，非空白非标点）使其满足条件；
 *   渲染完成后从 code 内移除该零宽空格，避免污染代码内容。
 *
 * 三条插入规则（只在原生规则失效的组合生效，其余情况不动）：
 * 1. 中文标点 + `**` → 修复闭合侧（`问：**请`）；
 * 2. 中文汉字 + `**` + 中文标点 → 修复开启侧（`成瘾**：为什么`）；
 * 3. 非空白非字母数字 + `**` + 中文汉字 → 修复闭合侧（`Medicine.**你`）。
 */
export function renderMd(src: string): string {
  const text = escapeSingleTildes(src.trim())
  if (!text) return ''
  const cp = '\\u3000-\\u303f\\uff00-\\uffef' // 中文标点（CJK 符号 + 全角）
  const han = '\\u4e00-\\u9fff' // 汉字
  const prepared = text
    .replace(new RegExp(`([${cp}])(\\*+)`, 'g'), `$1\u200b$2`)
    .replace(new RegExp(`([${han}])(\\*+)([${cp}])`, 'g'), `$1$2\u200b$3`)
    .replace(new RegExp(`([^*\\s\\w])(\\*+)([${han}])`, 'g'), `$1\u200b$2$3`)
  const html = marked.parse(prepared, { async: false, breaks: true }) as string
  return html.replace(/(<code[\s\S]*?<\/code>)/g, (m) => m.replace(/\u200b/g, ''))
}
