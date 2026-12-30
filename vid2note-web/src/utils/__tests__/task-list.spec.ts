import { describe, expect, it } from 'vitest'
import { scanTasks, toggleTaskAt } from '../taskList'

describe('scanTasks', () => {
  it('scans unordered, ordered, nested and quoted tasks in document order', () => {
    const md = [
      '- [ ] 一',
      '  - [x] 嵌套',
      '1. [ ] 有序',
      '> - [X] 引用',
      '- 普通列表',
    ].join('\n')
    const tasks = scanTasks(md)
    expect(tasks.map((t) => [t.index, t.line, t.checked])).toEqual([
      [0, 0, false],
      [1, 1, true],
      [2, 2, false],
      [3, 3, true],
    ])
  })

  it('ignores task-like text inside code fences and non-task lines', () => {
    const md = [
      '```md',
      '- [ ] in fence',
      '```',
      '~~~',
      '- [x] in tilde fence',
      '~~~',
      '普通文本 [ ] 不是任务',
      '`- [ ] inline code`',
      '- [x]没有空格',
      '- [ ] 真任务',
    ].join('\n')
    const tasks = scanTasks(md)
    expect(tasks).toHaveLength(1)
    expect(tasks[0].line).toBe(9)
  })

  it('stores offsets that work with CRLF input', () => {
    const md = '- [ ] a\r\n- [x] b\r\n'
    const tasks = scanTasks(md)
    expect(tasks).toHaveLength(2)
    expect(md[tasks[0].offset]).toBe(' ')
    expect(md[tasks[1].offset]).toBe('x')
    expect(toggleTaskAt(md, 0)).toBe('- [x] a\r\n- [x] b\r\n')
  })
})

describe('toggleTaskAt', () => {
  it('toggles both directions and keeps everything else intact', () => {
    const md = '## 标题\n\n- [ ] 一\n- [x] 二\n\n> - [ ] 引用'
    const first = toggleTaskAt(md, 0)
    expect(first).toContain('- [x] 一')
    expect(first).toContain('- [x] 二')
    expect(toggleTaskAt(first, 1)).toContain('- [ ] 二')
    expect(toggleTaskAt(first, 2)).toContain('> - [x] 引用')
  })

  it('normalizes uppercase X when checking and returns unchanged for invalid index', () => {
    const md = '- [X] 完成\n- [ ] 未完成'
    expect(toggleTaskAt(md, 0)).toBe('- [ ] 完成\n- [ ] 未完成')
    expect(toggleTaskAt(md, 99)).toBe(md)
  })
})
