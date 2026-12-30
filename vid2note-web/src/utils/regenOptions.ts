import type { RegenTarget, SummaryTemplateVO } from '@/api/types'
import { t as tr } from '@/i18n'

/** 重构目标（弹窗入口只涉及三产物；vocab/chunks 仍可走 API 单独触发） */
export type RegenDialogTarget = 'transcript' | 'summary' | 'mindmap'

export interface RegenAssociations {
  linkSummary: boolean
  linkMindmap: boolean
}

export interface RegenAssociationOption {
  key: keyof RegenAssociations
  label: string
}

/** 全部默认不关联（用户 2026-12-28 拍板） */
export function defaultRegenAssociations(): RegenAssociations {
  return { linkSummary: false, linkMindmap: false }
}

/** 重构面板初始模板 id：任务无模板按标准总结(0)；已下线内置 id 或已删自定义模板回退标准总结(0) */
export function normalizeRegenTemplateId(
  templateId: number | null | undefined,
  templates: Array<Pick<SummaryTemplateVO, 'id'>>,
): number {
  const id = templateId ?? 0
  if (id === 0 || id === -1 || id === -2) return id
  return templates.some((t) => t.id === id) ? id : 0
}

/** 该目标在确认面板上可选的关联项（导图无关联目标） */
export function regenAssociationOptions(target: RegenDialogTarget): RegenAssociationOption[] {
  if (target === 'transcript') {
    return [
      { key: 'linkSummary', label: tr('ui.ff0ab5e8') },
      { key: 'linkMindmap', label: tr('ui.da08101f') },
    ]
  }
  if (target === 'summary') {
    return [{ key: 'linkMindmap', label: tr('ui.da08101f') }]
  }
  return []
}

/**
 * 勾选联动规则（#107 起导图由文稿生成、不再依赖总结）：
 * - 重构字幕：可独立关联总结 / 导图（互不依赖，取消总结不清除导图）。
 * - 重构总结：只有是否关联导图一项。
 */
export function toggleRegenAssociation(
  target: RegenDialogTarget,
  current: RegenAssociations,
  key: keyof RegenAssociations,
  value: boolean,
): RegenAssociations {
  if (target === 'transcript') {
    if (key === 'linkSummary') {
      return { linkSummary: value, linkMindmap: current.linkMindmap }
    }
    return { linkSummary: current.linkSummary, linkMindmap: value }
  }
  if (target === 'summary') {
    return { linkSummary: false, linkMindmap: key === 'linkMindmap' ? value : current.linkMindmap }
  }
  return defaultRegenAssociations()
}

/** 目标 + 关联勾选 → 提交给 POST /tasks/{id}/regen 的 targets 数组（顺序 transcript→summary→mindmap） */
export function buildRegenTargets(target: RegenDialogTarget, opts: RegenAssociations): RegenTarget[] {
  if (target === 'transcript') {
    const out: RegenTarget[] = ['transcript']
    if (opts.linkSummary) out.push('summary')
    if (opts.linkMindmap) out.push('mindmap')
    return out
  }
  if (target === 'summary') {
    const out: RegenTarget[] = ['summary']
    if (opts.linkMindmap) out.push('mindmap')
    return out
  }
  return [target]
}

/** 本次重构是否会生成总结（决定面板是否显示「总结模板」选择） */
export function regenIncludesSummary(target: RegenDialogTarget, opts: RegenAssociations): boolean {
  return buildRegenTargets(target, opts).includes('summary')
}

/** 重构确认面板文案（解耦后：默认不关联下游、明确告知影响范围；三处入口共用） */
export function regenConfirmMessage(target: RegenDialogTarget): string {
  if (target === 'transcript') {
    return tr('ui.0045ec29')
  }
  if (target === 'summary') {
    return tr('ui.65ac5dff')
  }
  return tr('ui.218bd239')
}
