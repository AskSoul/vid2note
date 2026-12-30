import type { WorkItem } from './types'
import { t as tr } from '@/i18n'

/** 检索记录展示文案：正在检索文稿 x~y → 已检索文稿 x~y（去掉「正在」与尾部省略号） */
export function toolNoteText(t: string): string {
  return t.replace(/^正在/, '已').replace(/[.…]+$/, '')
}

export function workToolLabel(w: WorkItem): string {
  if (w.tool && w.text) {
    if (w.status === 'running') return tr('ai.d05da0f2', [w.text])
    if (/^(已|未|（|失败)/.test(w.text)) return w.text
    return tr('ai.e5d8b7ce', [w.text])
  }
  return toolNoteText(w.text || '')
}

export function workToolSummary(w: WorkItem): string {
  if (w.status === 'running') return ''
  return w.summary || ''
}

export function hasWorkToolBody(w: WorkItem): boolean {
  return !!(w.detail || w.result || w.status === 'running')
}
