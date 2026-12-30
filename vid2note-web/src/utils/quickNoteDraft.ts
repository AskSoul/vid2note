/** 随记本地草稿兜底：保存失败/页面意外关闭时保留内容，成功保存或明确丢弃后清理。 */
const PREFIX = 'v2n_quick_note_draft_'

interface DraftPayload {
  content: string
  ts: number
}

function keyOf(taskId: number): string {
  return `${PREFIX}${taskId}`
}

export function readQuickNoteDraft(taskId: number): DraftPayload | null {
  try {
    const raw = localStorage.getItem(keyOf(taskId))
    if (!raw) return null
    const parsed = JSON.parse(raw) as Partial<DraftPayload>
    if (typeof parsed.content !== 'string') return null
    return { content: parsed.content, ts: typeof parsed.ts === 'number' ? parsed.ts : 0 }
  } catch {
    return null
  }
}

export function writeQuickNoteDraft(taskId: number, content: string): void {
  try {
    localStorage.setItem(keyOf(taskId), JSON.stringify({ content, ts: Date.now() }))
  } catch {
    // localStorage 不可用/超限时忽略，不阻塞编辑
  }
}

export function clearQuickNoteDraft(taskId: number): void {
  try {
    localStorage.removeItem(keyOf(taskId))
  } catch {
    // ignore
  }
}
