import { scanMarkdownLines } from './markdownScan'

/** 任务列表项：offset 指向 `[ ]`/`[x]` 括号内的那个字符，供原地切换。 */
export interface TaskItem {
  /** 文档顺序索引（0 起始） */
  index: number
  /** 所在行（0 起始） */
  line: number
  /** 方括号内字符在原文中的绝对偏移（0 起始） */
  offset: number
  checked: boolean
}

const TASK_LINE = /^((?: {0,3}>[ \t]?)*)([ \t]*(?:[-+*]|\d{1,9}[.)])[ \t]+\[)([ xX])(\])(?=[ \t]|$)/

/**
 * 扫描 GFM 任务列表（`- [ ]` / `- [x]` / `1. [ ]`）：
 * - 跳过围栏代码块；
 * - 支持嵌套缩进与引用块前缀；
 * - 按文档顺序编号，与渲染后的 checkbox 顺序一一对应。
 */
export function scanTasks(src: string): TaskItem[] {
  const out: TaskItem[] = []
  for (const ln of scanMarkdownLines(src || '')) {
    if (ln.inFence) continue
    const m = TASK_LINE.exec(ln.text)
    if (!m) continue
    out.push({
      index: out.length,
      line: ln.line,
      offset: ln.start + m[1].length + m[2].length,
      checked: m[3] !== ' ',
    })
  }
  return out
}

/** 切换第 index 个任务项的勾选状态；越界/不存在时原样返回。 */
export function toggleTaskAt(src: string, index: number): string {
  const task = scanTasks(src).find((t) => t.index === index)
  if (!task) return src
  const ch = task.checked ? ' ' : 'x'
  return src.slice(0, task.offset) + ch + src.slice(task.offset + 1)
}
