import { describe, expect, it } from 'vitest'
import { cleanHeadingText, parseOutline } from '../markdownOutline'

describe('cleanHeadingText', () => {
  it('removes inline markdown while keeping readable text', () => {
    expect(cleanHeadingText('**阶段一** 与 `SQL` [文档](https://x.test)')).toBe('阶段一 与 SQL 文档')
    expect(cleanHeadingText('~~旧~~ *新* <span>标签</span>')).toBe('旧 新 标签')
    expect(cleanHeadingText('转义 \\# 字符')).toBe('转义 # 字符')
  })
})

describe('parseOutline', () => {
  it('parses H1-H6, closing hashes and inline markdown', () => {
    const md = '# 一级 #\n\n## **阶段一** `打底`\n\n### 子主题\n\n正文\n\n#### 细目\n\n## 阶段二\n\n内容'
    const hs = parseOutline(md)
    expect(hs.map((h) => [h.level, h.text, h.line])).toEqual([
      [1, '一级', 0],
      [2, '阶段一 打底', 2],
      [3, '子主题', 4],
      [4, '细目', 8],
      [2, '阶段二', 10],
    ])
  })

  it('computes nested fold ranges until the next same-or-higher heading', () => {
    const md = '## A\n\ntext\n\n### A1\n\nmore\n\n## B\n\n### B1\n'
    const hs = parseOutline(md)
    expect(hs[0].endLine).toBe(8)
    expect(hs[0].foldable).toBe(true)
    expect(hs[1].endLine).toBe(8)
    expect(hs[2].endLine).toBe(12)
    expect(hs[3].endLine).toBe(12)
    expect(hs[3].foldable).toBe(false) // 末尾换行后的空行不算内容，B1 后无内容
  })

  it('marks headings without content as not foldable', () => {
    const hs = parseOutline('## A\n\n## B\n内容\n')
    expect(hs[0].foldable).toBe(false)
    expect(hs[1].foldable).toBe(true)
  })

  it('ignores headings inside backtick/tilde fences and blockquotes', () => {
    const md = [
      '# Top',
      '```md',
      '## not heading',
      '```',
      '~~~',
      '### also not',
      '~~~',
      '> ## quoted heading',
      '## Real',
      '## Real 2',
    ].join('\n')
    expect(parseOutline(md).map((h) => h.text)).toEqual(['Top', 'Real', 'Real 2'])
  })

  it('supports CRLF and up to three leading spaces', () => {
    const hs = parseOutline('   ## 标题\r\n正文\r\n')
    expect(hs[0].text).toBe('标题')
    expect(hs[0].line).toBe(0)
    expect(hs[0].foldable).toBe(true)
  })

  it('ignores four-space indented pseudo headings and empty input', () => {
    expect(parseOutline('    # code')).toEqual([])
    expect(parseOutline('')).toEqual([])
  })
})
