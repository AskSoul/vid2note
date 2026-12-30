import { EditorSelection } from '@codemirror/state'
import type { EditorView } from '@codemirror/view'
import { t } from '@/i18n'

export type EditorCommand =
  | 'h2'
  | 'h3'
  | 'bold'
  | 'italic'
  | 'strike'
  | 'inlineCode'
  | 'codeBlock'
  | 'bulletList'
  | 'orderedList'
  | 'taskList'
  | 'quote'
  | 'link'
  | 'hr'

function replaceRange(view: EditorView, from: number, to: number, insert: string, selFrom: number, selTo: number): void {
  view.dispatch({
    changes: { from, to, insert },
    selection: EditorSelection.range(selFrom, selTo),
  })
  view.focus()
}

function wrapInline(view: EditorView, before: string, after: string, placeholder: string): void {
  const { from, to } = view.state.selection.main
  const text = view.state.sliceDoc(from, to) || placeholder
  const start = from + before.length
  replaceRange(view, from, to, `${before}${text}${after}`, start, start + text.length)
}

function linePrefixOf(cmd: EditorCommand, level = 0): { add: string; strip: RegExp } | null {
  switch (cmd) {
    case 'h2':
    case 'h3':
      return { add: `${'#'.repeat(level)} `, strip: /^[ \t]*#{1,6}[ \t]+/ }
    case 'bulletList':
      return { add: '- ', strip: /^[ \t]*[-*+][ \t]+/ }
    case 'orderedList':
      return { add: '1. ', strip: /^[ \t]*\d{1,9}[.)][ \t]+/ }
    case 'taskList':
      return { add: '- [ ] ', strip: /^[ \t]*[-*+][ \t]+\[[ xX]\][ \t]+/ }
    case 'quote':
      return { add: '> ', strip: /^[ \t]*>[ \t]?/ }
    default:
      return null
  }
}

function toggleLinePrefix(view: EditorView, cmd: EditorCommand, level = 0): void {
  const spec = linePrefixOf(cmd, level)
  if (!spec) return
  const { from, to } = view.state.selection.main
  const first = view.state.doc.lineAt(from).number
  const last = view.state.doc.lineAt(to).number
  const changes: { from: number; to: number; insert: string }[] = []
  let allHave = true
  for (let n = first; n <= last; n++) {
    const line = view.state.doc.line(n)
    if (!spec.strip.test(line.text)) {
      allHave = false
      break
    }
  }
  for (let n = first; n <= last; n++) {
    const line = view.state.doc.line(n)
    const stripped = line.text.replace(spec.strip, '')
    const m = /^([ \t]*)(.*)$/.exec(line.text)
    const indent = m ? m[1] : ''
    const insert = allHave ? stripped : `${indent}${spec.add}${stripped.trimStart()}`
    changes.push({ from: line.from, to: line.to, insert })
  }
  view.dispatch({ changes })
  view.focus()
}

export function runEditorCommand(view: EditorView, cmd: EditorCommand): void {
  switch (cmd) {
    case 'bold':
      wrapInline(view, '**', '**', t('editor.10052520'))
      return
    case 'italic':
      wrapInline(view, '*', '*', t('editor.ecfac222'))
      return
    case 'strike':
      wrapInline(view, '~~', '~~', t('editor.ec4024f3'))
      return
    case 'inlineCode':
      wrapInline(view, '`', '`', t('editor.fc48403d'))
      return
    case 'codeBlock': {
      const { from, to } = view.state.selection.main
      const text = view.state.sliceDoc(from, to) || 'code'
      const insert = `\`\`\`\n${text}\n\`\`\``
      replaceRange(view, from, to, insert, from + 4, from + 4 + text.length)
      return
    }
    case 'link':
      wrapInline(view, '[', '](https://)', t('editor.56ef8803'))
      return
    case 'hr': {
      const { from, to } = view.state.selection.main
      replaceRange(view, from, to, '\n---\n', from + 5, from + 5)
      return
    }
    default:
      toggleLinePrefix(view, cmd, cmd === 'h2' ? 2 : cmd === 'h3' ? 3 : 0)
  }
}
