import { t as tr } from '@/i18n'
/**
 * 期号解析与分组（2026-12-05 #10）：后台「已上架清单」与买家素材库共用同一口径。
 * 期号 = 前缀 + '-' + 流水号（如 P1-001），取最后一个 '-' 后全数字为序号；不匹配=null。
 */
export function splitIssue(issueNo: string | null | undefined): { prefix: string; num: number } | null {
  if (!issueNo) return null
  const m = /^(.+)-(\d+)$/.exec(issueNo.trim())
  return m ? { prefix: m[1], num: Number(m[2]) } : null
}

export interface IssueSection<T> {
  /** 分组键：前缀名 / '__none__'（无规范期号） */
  id: string
  /** 展示名：前缀 / 未编号 */
  label: string
  items: T[]
}

/**
 * 按期号前缀分组：组按前缀名升序、未编号组最后；组内按序号升序。
 * 返回空数组表示无条目；调用方可据 length>1 决定是否显示分组目录。
 */
export function groupByIssue<T extends { issueNo: string | null }>(items: T[]): IssueSection<T>[] {
  const groups = new Map<string, T[]>()
  for (const it of items) {
    const key = splitIssue(it.issueNo)?.prefix ?? ''
    const arr = groups.get(key) ?? []
    arr.push(it)
    groups.set(key, arr)
  }
  const keys = [...groups.keys()].sort((a, b) => {
    if (!a) return 1 // 未编号排最后
    if (!b) return -1
    return a.localeCompare(b, undefined, { numeric: true })
  })
  return keys.map((prefix) => ({
    id: prefix || '__none__',
    label: prefix || tr('ui.79d88c96'),
    items: groups.get(prefix)!.slice().sort((a, b) => {
      const na = splitIssue(a.issueNo)?.num ?? Number.MAX_SAFE_INTEGER
      const nb = splitIssue(b.issueNo)?.num ?? Number.MAX_SAFE_INTEGER
      return na - nb
    }),
  }))
}