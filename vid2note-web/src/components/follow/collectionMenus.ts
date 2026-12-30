import { Box, CollectionTag, FolderAdd, Link, Operation, PriceTag, RefreshRight, VideoPlay, View } from '@element-plus/icons-vue'
import type { CategoryVO, TaskVO } from '@/api/types'
import type { CollectionEntry } from '@/api/followCollections'
import type { ContextMenuItem } from '@/components/contextMenuTypes'
import { cardTimeOf } from '@/components/workbench/cardHelpers'
import { menuToggleState } from '@/utils/followViewed'
import { buildTaskQuickActions, canRegenTask, type QuickAction } from '@/utils/taskQuickActions'
import { t as tr } from '@/i18n'

/** 合集详情右键菜单构建（2026-12-26 复用工作台卡片菜单与频道回填历史菜单，抽离避免页面超 800 行） */

export type CardRegenTarget = 'transcript' | 'summary' | 'mindmap'

export interface EntryMenuActions {
  openExternal: (url: string) => void
  restore: () => void
  generate: () => void
  ignore: () => void
  markViewed: () => void
  markNew: () => void
  batch: () => void
}

/** 合集条目状态标签：只有「new 且未查看」才显示「新发现」；已查看的 new 原地保留但不加灰标。 */
export function entryStateLabel(e: Pick<CollectionEntry, 'state' | 'viewedAt'>): string {
  if (e.state === 'new') return e.viewedAt ? '' : tr('follow.264aa6ea')
  if (e.state === 'backlog') return tr('follow.b15cf729')
  if (e.state === 'skipped') return tr('follow.f92a675d')
  if (e.state === 'queued') return tr('follow.31c5b17e')
  return ''
}

/** 合集条目行右键菜单（对应频道页回填历史菜单） */
export function buildEntryMenuItems(e: CollectionEntry, a: EntryMenuActions): ContextMenuItem[] {
  const items: ContextMenuItem[] = []
  if (e.videoUrl) items.push({ key: 'open', label: tr('follow.a38fd6da'), icon: Link, action: () => a.openExternal(e.videoUrl as string) })
  if (items.length) items.push({ key: 'sep1', label: '', divider: true })
  if (e.state === 'skipped') {
    items.push({ key: 'restore', label: tr('follow.6ff053a4'), icon: RefreshRight, action: a.restore })
  } else {
    items.push({ key: 'generate', label: tr('follow.a328d9a7'), icon: VideoPlay, primary: true, action: a.generate })
    items.push({ key: 'ignore', label: tr('follow.bf836e0e'), icon: Box, action: a.ignore })
    const toggle = menuToggleState(e)
    if (toggle === 'viewed') {
      items.push({ key: 'mark-viewed', label: tr('follow.573b479e'), icon: View, action: a.markViewed })
    } else if (toggle === 'new') {
      items.push({ key: 'mark-new', label: tr('follow.3f1cc170'), icon: RefreshRight, action: a.markNew })
    }
  }
  items.push({ key: 'sep2', label: '', divider: true })
  items.push({ key: 'batch', label: tr('follow.8fbe4a6e'), icon: Operation, action: a.batch })
  return items
}

export interface CardMenuActions {
  open: () => void
  copySummary: () => void
  continue: () => void
  regen: (target: CardRegenTarget) => void
  category: (cmd: string | number) => void
  manageCategories: () => void
  batch: () => void
  archive: () => void
  remove: () => void
}

/** 合集任务卡顶部快捷操作条（与工作台/频道页任务卡菜单共用 buildTaskQuickActions：打开/归档/复制/继续(条件)/删除） */
export function buildCardQuickActions(t: TaskVO, a: CardMenuActions): QuickAction[] {
  return buildTaskQuickActions(t, {
    open: a.open,
    remove: a.remove,
    archive: a.archive,
    copySummary: a.copySummary,
    continue: a.continue,
  })
}

/** 合集任务卡右键菜单整体（主体项 + 顶部快捷操作条） */
export function buildCardMenuBundle(
  t: TaskVO,
  categories: CategoryVO[],
  a: CardMenuActions,
): { items: ContextMenuItem[]; quickActions: QuickAction[] } {
  return { items: buildCardMenuItems(t, categories, a), quickActions: buildCardQuickActions(t, a) }
}

/** 合集任务卡右键菜单主体（打开/归档/复制/继续/删除移到顶部快捷操作条）：重构/笔记分类/分类管理/批量管理 */
export function buildCardMenuItems(t: TaskVO, categories: CategoryVO[], a: CardMenuActions): ContextMenuItem[] {
  const items: ContextMenuItem[] = []
  // DONE 或失败但已有文稿（总结/导图阶段失败可用重构重生成）；导图依赖文稿（#107），有文稿即可重构
  if (canRegenTask(t)) {
    const regenChildren: ContextMenuItem[] = [
      { key: 'regen-transcript', label: tr('follow.43ae68f4'), icon: RefreshRight, action: () => a.regen('transcript') },
      { key: 'regen-summary', label: tr('follow.41ccc700'), icon: RefreshRight, action: () => a.regen('summary') },
    ]
    if (t.hasCues !== false) {
      regenChildren.push({ key: 'regen-mindmap', label: tr('follow.5fa4d1b5'), icon: RefreshRight, action: () => a.regen('mindmap') })
    }
    items.push({ key: 'regen', label: tr('follow.45728b04'), icon: RefreshRight, children: regenChildren })
  }
  const catChildren: ContextMenuItem[] = [
    { key: 'cat-none', label: tr('follow.5add9656'), checked: t.categoryId == null, action: () => a.category(-1) },
    ...categories.map((c) => ({
      key: `cat-${c.id}`, label: c.name, checked: t.categoryId === c.id, action: () => a.category(c.id),
    })),
    { key: 'cat-sep', label: '', divider: true },
    { key: 'cat-new', label: tr('follow.be4d5c28'), icon: FolderAdd, action: () => a.category('__new') },
  ]
  items.push({ key: 'cat', label: tr('follow.89dd5b65'), icon: PriceTag, children: catChildren })
  items.push({ key: 'cat-manage', label: tr('follow.e6137250'), icon: CollectionTag, action: a.manageCategories })
  items.push({ key: 'sep2', label: '', divider: true })
  items.push({ key: 'batch', label: tr('follow.8fbe4a6e'), icon: Operation, action: a.batch })
  return items
}

/** 合集任务卡默认排序：按卡片显示时间（发布时间/创建时间设置）倒序，id 倒序兜底（对齐频道页） */
export function sortTasksByCardTime(tasks: TaskVO[], mode: 'published' | 'created'): TaskVO[] {
  return [...tasks].sort((a, b) => {
    const ta = new Date(cardTimeOf(a, mode)).getTime()
    const tb = new Date(cardTimeOf(b, mode)).getTime()
    return tb - ta || b.id - a.id
  })
}
