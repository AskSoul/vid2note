import { uiPrefs } from '@/stores/uiPrefs'
import { shortTime } from '@/utils/format'
import { chatCtxBudget, type ChatPageContext } from '@/composables/chatContext'
import type { CategoryVO, GroupVO, TaskVO } from '@/api/types'
import type { CardItem } from '@/composables/workbenchTypes'
import type { WorkbenchCtx } from './WorkbenchCtx'
import { t as tr } from '@/i18n'

interface WbCtxStats {
  displayTotal: number
  ungroupedTotal: number
  groupedTotal: number
  groupCards: number
  scope: { archivedView: boolean; manualOnly?: boolean }
}

/** 工作台 AI 聊天上下文（T6 从 Workbench.vue wbCtxProvider 拆出，行为/文案不变） */
function buildNameMaps(ctx: WorkbenchCtx) {
  const catMap = new Map<number, string>(ctx.categories.value.map((c: CategoryVO) => [c.id, c.name] as [number, string]))
  const grpMap = new Map<number, string>(ctx.groups.value.map((g: GroupVO) => [g.id, g.name] as [number, string]))
  return { catMap, grpMap }
}

function collectCounts(shown: TaskVO[]) {
  const byStatus: Record<string, number> = {}
  const byPlatform: Record<string, number> = {}
  for (const t of shown) {
    byStatus[t.status] = (byStatus[t.status] ?? 0) + 1
    byPlatform[t.platform] = (byPlatform[t.platform] ?? 0) + 1
  }
  return { byStatus, byPlatform }
}

function cardLocation(t: TaskVO, catMap: Map<number, string>, grpMap: Map<number, string>): string {
  const cat = t.categoryId ? (catMap.get(t.categoryId) ?? '') : ''
  const grp = t.groupId ? (grpMap.get(t.groupId) ?? '') : ''
  return [grp, cat].filter(Boolean).join('/') || tr('workbench.f32f1e19')
}

function formatCardLine(ctx: WorkbenchCtx, t: TaskVO, loc: string): string {
  return `${ctx.WB_STATUS_LABEL[t.status] ?? t.status}｜${t.platform}｜${(t.title ?? tr('workbench.81fa6000')).slice(0, 40)}｜${loc}`
    + tr('workbench.ed5e5918', [t.langLevel ?? tr('workbench.2c2876c9'), t.duration ? shortTime(t.duration) : '-', (t.updatedAt ?? '').slice(5, 10)])
}

function collectCardLines(ctx: WorkbenchCtx, catMap: Map<number, string>, grpMap: Map<number, string>, limit: number) {
  const lines: string[] = []
  let listedTasks = 0
  let groupCards = 0
  for (const c of ctx.visibleCards.value as CardItem[]) {
    if (lines.length >= limit) break
    if (c.type === 'group') {
      groupCards++
      // 分组卡计数含所有后代子分组（与工作台渲染口径一致；旧实现用后端 noteCount，只算直属任务，易少算）
      lines.push(tr('workbench.9a56ce6c', [c.label, ctx.visibleCountOf(c.id)]))
      continue
    }
    const t = c.task
    if (!t) continue
    listedTasks++
    lines.push(formatCardLine(ctx, t, cardLocation(t, catMap, grpMap)))
  }
  return { lines, listedTasks, groupCards }
}

function buildScope(ctx: WorkbenchCtx) {
  return ctx.channelMode.value
    ? {
        mode: 'channel',
        channelUid: ctx.channelUid.value,
        channelName: ctx.channelName.value,
        archivedView: !!uiPrefs.showArchived,
      }
    : {
        mode: 'workbench',
        archivedView: !!uiPrefs.showArchived,
        showGroups: uiPrefs.showGroups,
        manualOnly: true,
      }
}

function buildFilter(ctx: WorkbenchCtx, catMap: Map<number, string>) {
  return {
    status: ctx.statusFilter.value,
    category: ctx.catFilter.value === 'all' ? null : ctx.catFilter.value === 'none' ? tr('workbench.81d2983b') : (catMap.get(ctx.catFilter.value as number) ?? String(ctx.catFilter.value)),
    platforms: ctx.platformFilter.value,
    level: ctx.levelFilter.value,
    lang: ctx.langFilter.value,
    duration: ctx.durFilter.value,
    search: ctx.searchQuery.value || '',
    group: ctx.activeGroupId.value,
  }
}

function buildScopeNote(ctx: WorkbenchCtx, stats: WbCtxStats): string {
  if (ctx.channelMode.value) {
    return tr('workbench.de088644', [ctx.channelName.value || ctx.channelUid.value, stats.scope.archivedView ? tr('workbench.5837263b') : tr('workbench.a18dfdd0')])
  }
  return tr('workbench.82ce8f27', [stats.displayTotal, stats.displayTotal])
    + tr('workbench.f5636e90', [stats.ungroupedTotal, stats.groupedTotal, stats.groupCards])
    + tr('workbench.412ead75', [stats.scope.archivedView ? tr('workbench.79964d24') : tr('workbench.dce198a1')])
    + tr('workbench.bfbc0628')
}

export function buildWbCtx(ctx: WorkbenchCtx): ChatPageContext | null {
  if (!ctx.visibleCards.value.length) return null
  const { catMap, grpMap } = buildNameMaps(ctx)
  const limit = Math.min(500, Math.max(50, Math.floor(chatCtxBudget.value / 80)))
  const shown = ctx.shownTasks.value as TaskVO[]
  const displayTotal = shown.length
  const groupedTotal = shown.filter((t: TaskVO) => t.groupId != null).length
  const ungroupedTotal = displayTotal - groupedTotal
  const { byStatus, byPlatform } = collectCounts(shown)
  const { lines, listedTasks, groupCards } = collectCardLines(ctx, catMap, grpMap, limit)
  const scope = buildScope(ctx)
  const filter = buildFilter(ctx, catMap)
  // ★2026-12-11 用户反馈「AI 回答的任务数和工作台右上角不一致」：
  // 右上角「共 N 个任务」= shownTasks.length（当前筛选后的全部任务，含分组内）；
  // 而主页只展示「未分组任务卡 + 分组卡」，分组内任务要进组页才看见。
  // 两套数字分开给：displayTotal（右上角口径）与 grouped/ungrouped/groupCards/listedTasks。
  const scopeNote = buildScopeNote(ctx, { displayTotal, ungroupedTotal, groupedTotal, groupCards, scope })
  return {
    page: 'workbench',
    data: {
      // 兼容旧字段：tasks 现在=右上角口径的任务总数（不再只是主页卡片上的条数）
      tasks: displayTotal,
      displayTotal,
      grouped: groupedTotal,
      ungrouped: ungroupedTotal,
      groupCards,
      listedTasks,
      counts: { total: displayTotal, grouped: groupedTotal, ungrouped: ungroupedTotal, byStatus, byPlatform },
      scope,
      filter,
      items: lines,
      note:
        (lines.length < ctx.visibleCards.value.length
          ? tr('workbench.ea7e0dee', [lines.length, ctx.visibleCards.value.length])
            + tr('workbench.2346e351')
          : tr('workbench.90fceeea', [lines.length]))
        + ' '
        + scopeNote,
    },
  }
}
