import { t as tr } from '@/i18n'
/**
 * 阅读模式 DOM 装饰：
 * - 按顶层 Markdown 标题（renderReaderMd 打出的 data-md-heading）生成可折叠 section；
 * - 折叠状态用标题序号集合维护，DOM 重新渲染后可按序号恢复；
 * - 标题节点本身不包 wrapper，保持原有 h1-h6 样式与 margin。
 */
export interface ReaderFoldSection {
  section: HTMLElement
  body: HTMLElement
  button: HTMLButtonElement
  foldable: boolean
}

function headingLevelOf(node: Node): number {
  if (node.nodeType !== 1) return 0
  const el = node as HTMLElement
  const m = /^H([1-6])$/.exec(el.tagName)
  return m && el.hasAttribute('data-md-heading') ? Number(m[1]) : 0
}

function hasMeaningfulContent(body: HTMLElement): boolean {
  return Array.from(body.childNodes).some(
    (n) => n.nodeType === 1 || (n.nodeType === 3 && (n.textContent || '').trim().length > 0),
  )
}

function applyFoldState(entry: ReaderFoldSection, collapsed: boolean): void {
  const isCollapsed = entry.foldable && collapsed
  entry.section.classList.toggle('is-collapsed', isCollapsed)
  entry.button.classList.toggle('is-collapsed', isCollapsed)
  entry.button.setAttribute('aria-expanded', isCollapsed ? 'false' : 'true')
}

function createSection(level: number, index: number, heading: HTMLElement): ReaderFoldSection {
  const section = document.createElement('section')
  section.className = 'md-fold-section'
  section.dataset.headingIndex = String(index)
  section.dataset.headingLevel = String(level)
  const button = document.createElement('button')
  button.type = 'button'
  button.className = 'md-fold-toggle'
  button.setAttribute('aria-label', tr('ui.18be56d3'))
  heading.insertBefore(button, heading.firstChild)
  const body = document.createElement('div')
  body.className = 'md-fold-body'
  section.append(heading, body)
  return { section, body, button, foldable: false }
}

function finalizeSection(entry: ReaderFoldSection, collapsed: Set<number>): void {
  const index = Number(entry.section.dataset.headingIndex)
  entry.foldable = hasMeaningfulContent(entry.body)
  entry.button.hidden = !entry.foldable
  applyFoldState(entry, collapsed.has(index))
}

/** 装饰阅读容器：返回按序号创建的折叠信息（结构变更后重新调用）。 */
export function decorateReader(root: HTMLElement, collapsed: Set<number>): ReaderFoldSection[] {
  const snapshot = Array.from(root.childNodes)
  const stack: { level: number; body: HTMLElement }[] = [{ level: 0, body: root }]
  const entries: ReaderFoldSection[] = []
  let index = 0
  for (const node of snapshot) {
    const level = headingLevelOf(node)
    if (level > 0) {
      while (stack.length > 1 && stack[stack.length - 1].level >= level) stack.pop()
      const entry = createSection(level, index++, node as HTMLElement)
      stack[stack.length - 1].body.appendChild(entry.section)
      stack.push({ level, body: entry.body })
      entries.push(entry)
      continue
    }
    stack[stack.length - 1].body.appendChild(node)
  }
  for (const entry of entries) finalizeSection(entry, collapsed)
  return entries
}

function findButton(section: HTMLElement): HTMLButtonElement | null {
  const heading = Array.from(section.children).find((el) => /^H[1-6]$/.test(el.tagName))
  return (heading?.querySelector('.md-fold-toggle') as HTMLButtonElement | null) ?? null
}

/** 点击折叠按钮时切换状态；返回最新折叠状态。 */
export function toggleFoldSection(section: HTMLElement, collapsed: Set<number>): boolean {
  const raw = section.dataset.headingIndex
  const index = raw === undefined ? NaN : Number(raw)
  const body = Array.from(section.children).find((el) => el.classList.contains('md-fold-body')) as
    | HTMLElement
    | undefined
  const button = findButton(section)
  if (!Number.isFinite(index) || !body || !button) return false
  const next = !collapsed.has(index)
  const foldable = hasMeaningfulContent(body)
  if (!foldable) return false
  if (next) collapsed.add(index)
  else collapsed.delete(index)
  section.classList.toggle('is-collapsed', next)
  button.classList.toggle('is-collapsed', next)
  button.setAttribute('aria-expanded', next ? 'false' : 'true')
  return next
}

function expandSection(section: HTMLElement, collapsed: Set<number>): void {
  const index = Number(section.dataset.headingIndex)
  if (Number.isFinite(index)) collapsed.delete(index)
  section.classList.remove('is-collapsed')
  const button = findButton(section)
  button?.classList.remove('is-collapsed')
  button?.setAttribute('aria-expanded', 'true')
}

/** 展开目标标题的祖先折叠区并滚动到该标题。 */
export function revealReaderHeading(root: HTMLElement, index: number, collapsed: Set<number>): boolean {
  const section = root.querySelector(
    `.md-fold-section[data-heading-index="${index}"]`,
  ) as HTMLElement | null
  if (!section) return false
  let parent = section.parentElement?.closest('.md-fold-section') as HTMLElement | null
  while (parent) {
    expandSection(parent, collapsed)
    parent = parent.parentElement?.closest('.md-fold-section') as HTMLElement | null
  }
  section.scrollIntoView({ behavior: 'smooth', block: 'start' })
  return true
}
