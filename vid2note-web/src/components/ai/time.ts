import { t as tr } from '@/i18n'
/** AI 助手时间格式化工具（纯函数，供主组件/历史面板/消息列表共用） */

/** 服务端消息 createdAt（LocalDateTime 字符串）→ 毫秒时间戳；解析失败返回 undefined */
export function parseServerTime(s?: string | null): number | undefined {
  if (!s) return undefined
  const t = Date.parse(s)
  return Number.isFinite(t) ? t : undefined
}

/** 历史会话时间：今天/昨天 + HH:mm，其余 月日 HH:mm */
export function fmtHistoryTime(s: string | null): string {
  if (!s) return ''
  const d = new Date(s)
  if (Number.isNaN(d.getTime())) return s
  const p = (n: number) => String(n).padStart(2, '0')
  const hm = `${p(d.getHours())}:${p(d.getMinutes())}`
  const now = new Date()
  if (d.toDateString() === now.toDateString()) return tr('ai.7434afbf', [hm])
  const y = new Date(now)
  y.setDate(now.getDate() - 1)
  if (d.toDateString() === y.toDateString()) return tr('ai.a74f22cc', [hm])
  return tr('ai.1873fe81', [d.getMonth() + 1, d.getDate(), hm])
}

/** AI 回复底部完成时间（当天只显示 HH:mm，跨天带日期；悬浮消息时显示，移开隐去） */
export function fmtMsgTime(ts?: number | null): string {
  if (!ts || !Number.isFinite(ts)) return ''
  const d = new Date(ts)
  const p = (n: number) => String(n).padStart(2, '0')
  const hm = `${p(d.getHours())}:${p(d.getMinutes())}`
  const now = new Date()
  if (d.toDateString() === now.toDateString()) return hm
  const y = new Date(now)
  y.setDate(now.getDate() - 1)
  if (d.toDateString() === y.toDateString()) return tr('ai.a74f22cc', [hm])
  if (d.getFullYear() === now.getFullYear()) return tr('ai.1873fe81', [d.getMonth() + 1, d.getDate(), hm])
  return tr('ai.4a1f63b3', [d.getFullYear(), d.getMonth() + 1, d.getDate(), hm])
}
