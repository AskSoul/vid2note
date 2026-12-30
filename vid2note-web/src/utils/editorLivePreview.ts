import { StateField, type EditorState, type Range } from '@codemirror/state'
import {
  Decoration,
  type DecorationSet,
  EditorView,
  ViewPlugin,
  type ViewUpdate,
  WidgetType,
} from '@codemirror/view'
import { markdownLanguage } from '@codemirror/lang-markdown'
import { renderReaderMd } from './markdown'
import { foldEffect, foldService, foldedRanges, syntaxTree, unfoldEffect } from '@codemirror/language'
import { parseOutline, type OutlineHeading } from './markdownOutline'
import { t as i18nT } from '@/i18n'

/**
 * 编辑器实时预览（Obsidian Live Preview 口径，2026-12-27 升级）：
 * - 只做视图层装饰，不改 Markdown 源码；
 * - 非当前行按阅读模式渲染（标题/列表/任务框/引用/加粗/斜体/删除线/行内代码/链接/图片/分隔线），
 *   当前光标行保留原始 Markdown 标记便于编辑；
 * - 标题折叠按钮悬停显示（触屏点击标题行显示），块级内容用文字装饰与阅读模式对齐。
 */
interface BuildCtx {
  state: EditorState
  out: Range<Decoration>[]
  seenLines: Set<string>
  skip: { from: number; to: number }[]
  headings: OutlineHeading[]
}

const FALLBACK_STRONG = /\*\*(?=\S)((?:(?!\*\*)[\s\S])*?\S)\*\*(?!\*)/g

function lineActive(state: EditorState, lineNo: number): boolean {
  return state.selection.ranges.some((r) => {
    const a = state.doc.lineAt(r.from).number
    const b = state.doc.lineAt(r.to).number
    return lineNo >= a && lineNo <= b
  })
}

function rangeActive(state: EditorState, firstLine: number, lastLine: number): boolean {
  return state.selection.ranges.some((r) => {
    const a = state.doc.lineAt(r.from).number
    const b = state.doc.lineAt(r.to).number
    return a <= lastLine && b >= firstLine
  })
}

function addLineClass(ctx: BuildCtx, pos: number, cls: string): void {
  const key = `${pos}:${cls}`
  if (ctx.seenLines.has(key)) return
  ctx.seenLines.add(key)
  ctx.out.push(Decoration.line({ class: cls }).range(pos))
}

function addReplace(ctx: BuildCtx, from: number, to: number, widget?: WidgetType): void {
  if (to <= from) return
  ctx.out.push(Decoration.replace(widget ? { widget } : {}).range(from, to))
}

function hideMarkAndSpace(ctx: BuildCtx, from: number, to: number): void {
  const line = ctx.state.doc.lineAt(from)
  const space = to < line.to && ctx.state.doc.sliceString(to, to + 1) === ' ' ? 1 : 0
  addReplace(ctx, from, Math.min(line.to, to + space))
}

function foldRangeOf(state: EditorState, heading: OutlineHeading | undefined): { from: number; to: number } | null {
  if (!heading?.foldable) return null
  const line = state.doc.line(heading.line + 1)
  const lastLine = state.doc.line(Math.min(Math.max(heading.endLine, 1), state.doc.lines))
  return lastLine.to > line.to ? { from: line.to, to: lastLine.to } : null
}

function isFolded(state: EditorState, range: { from: number; to: number }): boolean {
  let found = false
  foldedRanges(state).between(range.from, range.to, () => {
    found = true
  })
  return found
}

class HeadingFoldWidget extends WidgetType {
  constructor(readonly range: { from: number; to: number }, readonly folded: boolean) {
    super()
  }
  eq(other: HeadingFoldWidget): boolean {
    return other.folded === this.folded && other.range.from === this.range.from && other.range.to === this.range.to
  }
  toDOM(view: EditorView): HTMLElement {
    const btn = document.createElement('button')
    btn.type = 'button'
    btn.className = 'cm-live-fold' + (this.folded ? ' is-collapsed' : '')
    const label = this.folded ? i18nT('ui.a8fac98f') : i18nT('ui.d5d59d79')
    btn.title = label
    btn.setAttribute('aria-label', label)
    btn.setAttribute('aria-expanded', this.folded ? 'false' : 'true')
    btn.addEventListener('mousedown', (e) => {
      e.preventDefault()
      e.stopPropagation()
    })
    btn.addEventListener('click', (e) => {
      e.preventDefault()
      e.stopPropagation()
      const effect = this.folded ? unfoldEffect : foldEffect
      view.dispatch({ effects: effect.of(this.range) })
      view.focus()
    })
    return btn
  }
  ignoreEvent(): boolean {
    return true
  }
}

class ListMarkWidget extends WidgetType {
  constructor(readonly text: string) {
    super()
  }
  eq(other: ListMarkWidget): boolean {
    return other.text === this.text
  }
  toDOM(): HTMLElement {
    const span = document.createElement('span')
    span.className = 'cm-live-list-marker'
    span.textContent = this.text
    return span
  }
}

class TaskWidget extends WidgetType {
  constructor(readonly checked: boolean, readonly markerPos: number) {
    super()
  }
  eq(other: TaskWidget): boolean {
    return other.checked === this.checked && other.markerPos === this.markerPos
  }
  toDOM(view: EditorView): HTMLElement {
    const wrap = document.createElement('span')
    wrap.className = 'cm-live-task'
    const input = document.createElement('input')
    input.type = 'checkbox'
    input.className = 'cm-live-task-checkbox'
    input.checked = this.checked
    input.setAttribute('aria-label', this.checked ? i18nT('ui.7f9cb647') : i18nT('ui.566b5d51'))
    input.addEventListener('change', (e) => {
      e.stopPropagation()
      view.dispatch({ changes: { from: this.markerPos, to: this.markerPos + 1, insert: this.checked ? ' ' : 'x' } })
    })
    input.addEventListener('click', (e) => e.stopPropagation())
    wrap.appendChild(input)
    return wrap
  }
  ignoreEvent(): boolean {
    return true
  }
}

function safeImageUrl(url: string): boolean {
  return /^(https?:|data:image\/|blob:|\/|\.\/|\.\.\/)/i.test(url.trim())
}

class ImageWidget extends WidgetType {
  constructor(readonly url: string, readonly alt: string) {
    super()
  }
  eq(other: ImageWidget): boolean {
    return other.url === this.url && other.alt === this.alt
  }
  toDOM(): HTMLElement {
    const img = document.createElement('img')
    img.className = 'cm-live-image'
    img.src = this.url
    img.alt = this.alt
    img.loading = 'lazy'
    img.referrerPolicy = 'no-referrer'
    return img
  }
}

class HrWidget extends WidgetType {
  toDOM(): HTMLElement {
    const span = document.createElement('span')
    span.className = 'cm-live-hr'
    span.setAttribute('aria-hidden', 'true')
    return span
  }
}

function bindBlockEdit(dom: HTMLElement, view: EditorView, pos: number): void {
  dom.addEventListener('mousedown', (e) => {
    e.preventDefault()
    e.stopPropagation()
    view.dispatch({ selection: { anchor: Math.min(pos, view.state.doc.length) } })
    view.focus()
  })
}

class CodeBlockWidget extends WidgetType {
  constructor(readonly code: string, readonly pos: number) {
    super()
  }
  eq(other: CodeBlockWidget): boolean {
    return other.code === this.code && other.pos === this.pos
  }
  toDOM(view: EditorView): HTMLElement {
    const pre = document.createElement('pre')
    pre.className = 'cm-live-pre'
    pre.textContent = this.code
    bindBlockEdit(pre, view, this.pos)
    return pre
  }
  ignoreEvent(): boolean {
    return true
  }
}

class TableWidget extends WidgetType {
  constructor(readonly html: string, readonly pos: number) {
    super()
  }
  eq(other: TableWidget): boolean {
    return other.html === this.html && other.pos === this.pos
  }
  toDOM(view: EditorView): HTMLElement {
    const wrap = document.createElement('div')
    wrap.className = 'cm-live-table-widget summary-prose md-reader'
    wrap.innerHTML = this.html
    bindBlockEdit(wrap, view, this.pos)
    return wrap
  }
  ignoreEvent(): boolean {
    return true
  }
}

function handleHeading(ctx: BuildCtx, node: { node: any; name: string; from: number }): void {
  const level = Number(node.name.slice(-1))
  const line = ctx.state.doc.lineAt(node.from)
  addLineClass(ctx, line.from, 'cm-live-heading')
  addLineClass(ctx, line.from, `cm-live-h${level}`)
  const heading = ctx.headings.find((h) => h.line === line.number - 1)
  const range = foldRangeOf(ctx.state, heading)
  if (range) {
    const widget = new HeadingFoldWidget(range, isFolded(ctx.state, range))
    ctx.out.push(Decoration.widget({ widget, side: -1 }).range(line.from))
  }
  if (lineActive(ctx.state, line.number)) return
  for (const mark of node.node.getChildren('HeaderMark')) hideMarkAndSpace(ctx, mark.from, mark.to)
}

function handleEmphasis(
  ctx: BuildCtx,
  node: { node: any; from: number },
  cls: string,
  markName: string,
): void {
  const marks = node.node.getChildren(markName)
  if (marks.length < 2) return
  const first = marks[0]
  const last = marks[marks.length - 1]
  if (first.to < last.from) ctx.out.push(Decoration.mark({ class: cls }).range(first.to, last.from))
  if (lineActive(ctx.state, ctx.state.doc.lineAt(node.from).number)) return
  addReplace(ctx, first.from, first.to)
  addReplace(ctx, last.from, last.to)
}

function handleLink(ctx: BuildCtx, node: { node: any; from: number; to: number }): void {
  const marks = node.node.getChildren('LinkMark')
  if (marks.length < 2) return
  const [open, close] = marks
  if (open.to < close.from) ctx.out.push(Decoration.mark({ class: 'cm-live-link' }).range(open.to, close.from))
  if (lineActive(ctx.state, ctx.state.doc.lineAt(node.from).number)) return
  addReplace(ctx, open.from, open.to)
  addReplace(ctx, close.from, node.to)
}

function handleImage(ctx: BuildCtx, node: { node: any; from: number; to: number }): void {
  if (lineActive(ctx.state, ctx.state.doc.lineAt(node.from).number)) return
  const marks = node.node.getChildren('LinkMark')
  const urlNode = node.node.getChild('URL')
  if (marks.length < 2 || !urlNode) return
  const url = ctx.state.doc.sliceString(urlNode.from, urlNode.to)
  if (!safeImageUrl(url)) return
  const alt = ctx.state.doc.sliceString(marks[0].to, marks[1].from)
  addReplace(ctx, node.from, node.to, new ImageWidget(url, alt))
}

function handleTaskItem(ctx: BuildCtx, node: { node: any; from: number }, lineNo: number): boolean {
  const task = node.node.getChild('Task')
  const listMark = node.node.getChild('ListMark')
  const marker = task?.getChild('TaskMarker')
  if (!task || !listMark || !marker) return false
  if (lineActive(ctx.state, lineNo)) return true
  const line = ctx.state.doc.line(lineNo)
  const text = ctx.state.doc.sliceString(marker.from, marker.to)
  const checked = /x/i.test(text)
  const space = marker.to < line.to && ctx.state.doc.sliceString(marker.to, marker.to + 1) === ' ' ? 1 : 0
  addLineClass(ctx, line.from, 'cm-live-task-item')
  addReplace(ctx, listMark.from, marker.to + space, new TaskWidget(checked, marker.from + 1))
  return true
}

function handleListItem(ctx: BuildCtx, node: { node: any; from: number }): void {
  const line = ctx.state.doc.lineAt(node.from)
  addLineClass(ctx, line.from, 'cm-live-li')
  if (handleTaskItem(ctx, node, line.number)) return
  if (lineActive(ctx.state, line.number)) return
  const listMark = node.node.getChild('ListMark')
  if (!listMark) return
  const raw = ctx.state.doc.sliceString(listMark.from, listMark.to)
  const space = listMark.to < line.to && ctx.state.doc.sliceString(listMark.to, listMark.to + 1) === ' ' ? 1 : 0
  addReplace(ctx, listMark.from, listMark.to + space, new ListMarkWidget(/^\d/.test(raw) ? raw : '•'))
}

interface BlockLines {
  first: number
  last: number
  from: number
  to: number
}

function blockLinesOf(state: EditorState, from: number, to: number): BlockLines {
  const firstLine = state.doc.lineAt(from)
  const lastLine = state.doc.lineAt(Math.max(from, to - 1))
  return { first: firstLine.number, last: lastLine.number, from: firstLine.from, to: lastLine.to }
}

function fencedCodeText(state: EditorState, lines: BlockLines): string {
  const out: string[] = []
  for (let n = lines.first + 1; n <= lines.last; n++) {
    const text = state.doc.line(n).text
    if (n === lines.last && /^\s*(```|~~~)/.test(text)) continue
    out.push(text)
  }
  return out.join('\n')
}

function styleBlockLines(state: EditorState, lines: BlockLines, cls: string): Range<Decoration>[] {
  const out: Range<Decoration>[] = []
  for (let n = lines.first; n <= lines.last; n++) {
    out.push(Decoration.line({ class: cls }).range(state.doc.line(n).from))
  }
  return out
}

function blockDecorationsFor(state: EditorState, tree: ReturnType<typeof markdownLanguage.parser.parse>): Range<Decoration>[] {
  const out: Range<Decoration>[] = []
  tree.iterate({
    enter(node) {
      if (node.name !== 'FencedCode' && node.name !== 'Table') return
      const lines = blockLinesOf(state, node.from, node.to)
      if (rangeActive(state, lines.first, lines.last)) {
        out.push(...styleBlockLines(state, lines, node.name === 'Table' ? 'cm-live-table' : 'cm-live-codeblock'))
      } else if (node.name === 'FencedCode') {
        const widget = new CodeBlockWidget(fencedCodeText(state, lines), lines.from)
        out.push(Decoration.replace({ widget, block: true }).range(lines.from, lines.to))
      } else {
        const raw = state.doc.sliceString(lines.from, lines.to)
        const widget = new TableWidget(renderReaderMd(raw, { interactiveTasks: false }).html, lines.from)
        out.push(Decoration.replace({ widget, block: true }).range(lines.from, lines.to))
      }
      return false
    },
  })
  return out
}

function buildBlockDecorations(state: EditorState): DecorationSet {
  const tree = markdownLanguage.parser.parse(state.doc.toString())
  return Decoration.set(blockDecorationsFor(state, tree), true)
}

const blockPreviewField = StateField.define<DecorationSet>({
  create(state) {
    return buildBlockDecorations(state)
  },
  update(deco, tr) {
    const foldChanged = tr.effects.some((e) => e.is(foldEffect) || e.is(unfoldEffect))
    if (tr.docChanged || tr.selection || foldChanged) return buildBlockDecorations(tr.state)
    return deco
  },
  provide: (field) => EditorView.decorations.from(field),
})

function handleInline(ctx: BuildCtx, node: any): boolean | void {
  switch (node.name) {
    case 'StrongEmphasis':
      handleEmphasis(ctx, node, 'cm-live-strong', 'EmphasisMark')
      return false
    case 'Emphasis':
      handleEmphasis(ctx, node, 'cm-live-em', 'EmphasisMark')
      return false
    case 'Strikethrough':
      handleEmphasis(ctx, node, 'cm-live-strike', 'StrikethroughMark')
      return false
    case 'InlineCode':
      handleEmphasis(ctx, node, 'cm-live-code', 'CodeMark')
      return false
    case 'Link':
      handleLink(ctx, node)
      return
    case 'Image':
      handleImage(ctx, node)
      return
    default:
      return
  }
}

function handleNode(ctx: BuildCtx, node: any): boolean | void {
  const name: string = node.name
  if (/^ATXHeading[1-6]$/.test(name)) {
    handleHeading(ctx, node)
    return
  }
  if (name === 'ListItem') {
    handleListItem(ctx, node)
    return
  }
  if (name === 'FencedCode' || name === 'Table') return false
  if (name === 'HorizontalRule') {
    if (!lineActive(ctx.state, ctx.state.doc.lineAt(node.from).number)) {
      addReplace(ctx, node.from, node.to, new HrWidget())
    }
    return false
  }
  if (name === 'QuoteMark') {
    const line = ctx.state.doc.lineAt(node.from)
    addLineClass(ctx, line.from, 'cm-live-quote')
    if (!lineActive(ctx.state, line.number)) hideMarkAndSpace(ctx, node.from, node.to)
    return false
  }
  return handleInline(ctx, node)
}

function overlapsExisting(ctx: BuildCtx, from: number, to: number): boolean {
  if (ctx.skip.some((r) => r.from < to && r.to > from)) return true
  return ctx.out.some((r) => r.from < to && r.to > from)
}

/** Lezer 严格 flanking 会漏掉「**问：**后文」等中文标点紧邻组合；对未被语法树消费的 ** 做宽松兜底。 */
function decorateFallbackStrong(ctx: BuildCtx, view: EditorView): void {
  for (const range of view.visibleRanges) {
    const first = ctx.state.doc.lineAt(range.from).number
    const last = ctx.state.doc.lineAt(range.to).number
    for (let n = first; n <= last; n++) {
      if (lineActive(ctx.state, n)) continue
      const line = ctx.state.doc.line(n)
      FALLBACK_STRONG.lastIndex = 0
      let m: RegExpExecArray | null
      while ((m = FALLBACK_STRONG.exec(line.text))) {
        const from = line.from + m.index
        const to = from + m[0].length
        if (to - from < 5 || overlapsExisting(ctx, from, to)) continue
        ctx.out.push(Decoration.mark({ class: 'cm-live-strong' }).range(from + 2, to - 2))
        addReplace(ctx, from, from + 2)
        addReplace(ctx, to - 2, to)
      }
    }
  }
}

function buildDecorations(view: EditorView): DecorationSet {
  const ctx: BuildCtx = {
    state: view.state,
    out: [],
    seenLines: new Set(),
    skip: [],
    headings: parseOutline(view.state.doc.toString()),
  }
  for (const range of view.visibleRanges) {
    syntaxTree(view.state).iterate({
      from: range.from,
      to: range.to,
      enter(node) {
        return handleNode(ctx, node)
      },
    })
  }
  decorateFallbackStrong(ctx, view)
  return Decoration.set(ctx.out, true)
}

function foldEffectChanged(update: ViewUpdate): boolean {
  return update.transactions.some((tr) => tr.effects.some((e) => e.is(foldEffect) || e.is(unfoldEffect)))
}

const livePreviewPlugin = ViewPlugin.fromClass(
  class {
    decorations: DecorationSet
    constructor(view: EditorView) {
      this.decorations = buildDecorations(view)
    }
    update(update: ViewUpdate): void {
      if (update.docChanged || update.viewportChanged || update.selectionSet || foldEffectChanged(update)) {
        this.decorations = buildDecorations(update.view)
      }
    }
  },
  { decorations: (v) => v.decorations },
)

/** 标题折叠：与阅读模式同一份 parseOutline 结果，折叠范围到下一个同级/更高级标题前。 */
export const headingFoldService = foldService.of((state, lineStart) => {
  const line = state.doc.lineAt(lineStart)
  const heading = parseOutline(state.doc.toString()).find((h) => h.line === line.number - 1)
  return foldRangeOf(state, heading)
})

export const livePreviewExtension = [blockPreviewField, livePreviewPlugin, headingFoldService]
