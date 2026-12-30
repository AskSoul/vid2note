import { PLATFORM_LABELS, PROCESSING_STATUSES, STATUS_LABELS } from '@/api/types'
import type { TaskVO } from '@/api/types'
import { shortTime } from '@/utils/format'
import { levelBadge, levelDims, parseLevelMetrics } from '@/utils/level'
import { t as tr } from '@/i18n'

/** 工作台任务卡展示纯函数（2026-12-25 从 Workbench.vue 抽出，供 TaskCard / Workbench 共用） */

/** #13 图文视图封面：本地 cover.jpg 稳定签名直链优先；其次平台封面 cover-proxy；都没有=占位图标 */
export function coverSrcOf(t: TaskVO): string | null {
  if (t.coverFileUrl) return t.coverFileUrl
  if (t.coverProxyUrl) return t.coverProxyUrl
  if (t.coverUrl) return `/api/tasks/${t.id}/cover-proxy`
  return null
}

const fmtCreated = (s: string) => {
  const d = new Date(s)
  return `${d.getMonth() + 1}-${String(d.getDate()).padStart(2, '0')}`
}

/** 卡片时间口径：published（默认，缺失回退 createdAt）/ created */
export function cardTimeOf(t: TaskVO, mode: 'published' | 'created'): string {
  return mode === 'published' && t.publishedAt ? t.publishedAt : t.createdAt
}

export function cardTimeShortOf(t: TaskVO, mode: 'published' | 'created'): string {
  return fmtCreated(cardTimeOf(t, mode))
}

export function cardTimeFullOf(t: TaskVO, mode: 'published' | 'created'): string {
  return new Date(cardTimeOf(t, mode)).toLocaleString()
}

export function cardTimeFallbackOf(t: TaskVO, mode: 'published' | 'created'): boolean {
  return mode === 'published' && !t.publishedAt
}

export function cardTimeTitleOf(t: TaskVO, mode: 'published' | 'created'): string {
  return cardTimeFallbackOf(t, mode)
    ? tr('workbench.0d30affc')
    : mode === 'published'
      ? tr('workbench.a928342b')
      : tr('workbench.b0300636')
}

/** 难度徽标悬停提示：除综合星级外，展开 词汇 / 语速 / 听力 三个子维度 */
export function levelTitle(t: TaskVO): string {
  const base = levelBadge(t.langLevel, 'plain') || (t.langLevel ?? '')
  const m = parseLevelMetrics(t.levelMetrics)
  const dims = levelDims(m)
  if (!dims.length) return base ? tr('workbench.df57274e', [base]) : ''
  const lines = dims.map((d) => `${d.name} ${'★'.repeat(d.dim.star)}${'☆'.repeat(5 - d.dim.star)} ${d.dim.label}${tr('common.punct.lparen')}${d.dim.detail}${tr('common.punct.rparen')}`)
  return tr('workbench.ec05b41a', [base, lines.join('\n')])
}

/** #31 列表/图文视图处理中状态：处理中/失败徽标恒显，不受 statusTag 开关限制 */
export const isLiveStatus = (t: TaskVO) => t.status === 'FAILED' || PROCESSING_STATUSES.includes(t.status)
export const liveLabel = (t: TaskVO) =>
  t.status === 'FAILED' ? STATUS_LABELS.FAILED : `${STATUS_LABELS[t.status] || t.status} ${Math.round(t.progress || 0)}%`
export const liveTitle = (t: TaskVO) => (t.status === 'FAILED' ? t.errorMsg || tr('workbench.187eca9f') : t.stepDetail || liveLabel(t))

export function statusType(status: string): 'success' | 'warning' | 'danger' | 'info' | 'primary' {
  if (status === 'DONE') return 'success'
  if (status === 'FAILED') return 'danger'
  if (PROCESSING_STATUSES.includes(status as TaskVO['status'])) return 'primary'
  return 'info'
}

export { PLATFORM_LABELS, PROCESSING_STATUSES, STATUS_LABELS, shortTime, levelBadge }
