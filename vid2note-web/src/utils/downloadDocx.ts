/**
 * 文档类 docx 生成（文稿/文章/字幕/笔记，下载设置可选格式）：
 * 复用 utils/downloadContent 的原生 TXT/SRT/Markdown 产出（同一口径），按行/按块转 Word 段落，
 * 保证 docx 与 txt 视觉一致（文稿=逐句一行、文章=段落、字幕=序号/时间轴/文本行）。
 * docx 包体积较大，运行时全部经动态 import（仅 docx 下载路径加载，不进主包）；
 * import type 仅类型标注，编译期擦除不引包。
 */
import type { Paragraph as DxParagraph, TextRun as DxTextRun } from 'docx'

/** 纯文本文档：标题一行（HEADING_1，title 为空不加）+ 每行一段，空行=空段（保留原文换行节奏） */
export async function textLinesToDocxBlob(title: string, content: string): Promise<Blob> {
  const { Document, Packer, Paragraph, TextRun, HeadingLevel } = await import('docx')
  const paras: DxParagraph[] = []
  if (title) paras.push(new Paragraph({ text: title, heading: HeadingLevel.HEADING_1 }))
  for (const line of content.split('\n')) {
    paras.push(new Paragraph({ children: [new TextRun(line)] }))
  }
  return Packer.toBlob(new Document({ sections: [{ children: paras }] }))
}

/** 行内 Markdown → TextRun[]：**粗体** / *斜体* / `代码`，链接取文字、图片剥除 */
function inlineRuns(text: string, Run: typeof DxTextRun, base: { bold?: boolean; italics?: boolean } = {}): DxTextRun[] {
  const clean = text
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
  const runs: DxTextRun[] = []
  const re = /\*\*(.+?)\*\*|`([^`]+)`|\*([^*]+)\*/g
  let last = 0
  let m: RegExpExecArray | null
  while ((m = re.exec(clean))) {
    if (m.index > last) runs.push(new Run({ text: clean.slice(last, m.index), ...base }))
    if (m[1] !== undefined) runs.push(new Run({ text: m[1], bold: true, ...base }))
    else if (m[2] !== undefined) runs.push(new Run({ text: m[2], font: 'Consolas', ...base }))
    else runs.push(new Run({ text: m[3], italics: true, ...base }))
    last = m.index + m[0].length
  }
  if (last < clean.length) runs.push(new Run({ text: clean.slice(last), ...base }))
  return runs.length ? runs : [new Run({ text: clean, ...base })]
}

/**
 * 笔记 Markdown 文档：轻量块级解析——# 标题→Heading、无序/有序列表→缩进段落（保留序号字面，
 * 不建 Word 列表对象）、> 引用→斜体缩进、表格行降级为单元格文本段（制表分隔，暂不建 Word 表格）；
 * 行内 **粗体** 与单星斜体与反引号代码转对应 run。
 */
export async function markdownToDocxBlob(md: string): Promise<Blob> {
  const { Document, Packer, Paragraph, TextRun, HeadingLevel } = await import('docx')
  const HEADINGS = [
    HeadingLevel.HEADING_1,
    HeadingLevel.HEADING_2,
    HeadingLevel.HEADING_3,
    HeadingLevel.HEADING_4,
  ]
  const paras: DxParagraph[] = []
  for (const raw of (md || '').split('\n')) {
    const line = raw.replace(/\s+$/, '')
    if (!line.trim()) {
      paras.push(new Paragraph({ children: [new TextRun('')] }))
      continue
    }
    const h = line.match(/^(#{1,4})\s+(.*)$/)
    if (h) {
      paras.push(new Paragraph({ text: h[2], heading: HEADINGS[h[1].length - 1] }))
      continue
    }
    if (/^\s*(-{3,}|\*{3,}|_{3,})\s*$/.test(line)) {
      paras.push(new Paragraph({ text: '─────────────' }))
      continue
    }
    // 表格行：分隔行跳过，数据行降级为「单元格\t单元格」文本段（v1 不建 Word 表格）
    if (/^\s*\|.*\|\s*$/.test(line)) {
      const cells = line.trim().replace(/^\||\|$/g, '').split('|').map((s) => s.trim())
      const isSep = cells.length > 0 && cells.every((c) => /^:?-{2,}:?$/.test(c))
      if (!isSep) {
        paras.push(new Paragraph({ children: inlineRuns(cells.join('\t'), TextRun) }))
      }
      continue
    }
    const indent = (line.match(/^\s*/)?.[0].length ?? 0) >= 2 ? 2 : 0
    const ul = line.match(/^\s*[-*]\s+(.*)$/)
    if (ul) {
      paras.push(new Paragraph({ children: inlineRuns(ul[1], TextRun), indent: { left: 420 * (indent + 1) } }))
      continue
    }
    const ol = line.match(/^\s*(\d+)[.、)]\s+(.*)$/)
    if (ol) {
      paras.push(new Paragraph({ children: inlineRuns(ol[2], TextRun), indent: { left: 420 * (indent + 1) } }))
      continue
    }
    const quote = line.match(/^\s*>\s?(.*)$/)
    if (quote) {
      paras.push(new Paragraph({ children: inlineRuns(quote[1], TextRun, { italics: true }), indent: { left: 420 } }))
      continue
    }
    paras.push(new Paragraph({ children: inlineRuns(line, TextRun) }))
  }
  return Packer.toBlob(new Document({ sections: [{ children: paras }] }))
}
