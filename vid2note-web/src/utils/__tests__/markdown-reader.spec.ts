import { describe, expect, it } from 'vitest'
import { renderMd, renderReaderMd } from '../markdown'

describe('renderReaderMd', () => {
  it('marks markdown headings and task checkboxes with indices', () => {
    const md = '## 标题\n\n- [ ] 一\n- [x] 二\n- 普通\n\n```\n- [ ] 代码块内\n```'
    const res = renderReaderMd(md, { interactiveTasks: true })
    expect(res.taskCount).toBe(2)
    expect(res.html).toContain('<h2 data-md-heading="1">标题</h2>')
    expect(res.html).toContain('class="task-list-item"')
    expect(res.html).toContain('data-task-index="0"')
    expect(res.html).toContain('data-task-index="1"')
    expect(res.html).toContain('checked=""')
    expect(res.html).not.toContain('disabled=""')
    expect(res.html).toContain('- [ ] 代码块内')
  })

  it('keeps non-interactive tasks disabled and preserves renderMd parity', () => {
    const md = '**"中文标点"** 25~35岁 ~~删除~~ `**code**`'
    const res = renderReaderMd(md)
    expect(res.html).toContain('<strong>')
    expect(res.html).toContain('25~35岁')
    expect(res.html).toContain('<del>删除</del>')
    expect(res.html).toContain('<code>**code**</code>')
    expect(renderMd(md)).toBe(res.html.replace(/ data-md-heading="1"/g, ''))
  })

  it('marks task checkboxes disabled when interactiveTasks is off', () => {
    const res = renderReaderMd('- [ ] todo')
    expect(res.html).toContain('disabled=""')
  })
})
