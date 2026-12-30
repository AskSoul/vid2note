import { t as tr } from '@/i18n'
/** 秒 → mm:ss / h:mm:ss */
export function shortTime(seconds: number): string {
  const total = Math.max(0, Math.floor(seconds))
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  const mm = h > 0 ? String(m).padStart(2, '0') : String(m)
  const ss = String(s).padStart(2, '0')
  return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`
}

/** 文件大小 → 可读字符串 */
export function humanSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 ** 2) return `${(bytes / 1024).toFixed(1)} KB`
  if (bytes < 1024 ** 3) return `${(bytes / 1024 ** 2).toFixed(1)} MB`
  return `${(bytes / 1024 ** 3).toFixed(2)} GB`
}

/** 「11月6日 14:30」式时间标签（批量链接/本地视频自动分组命名用） */
export function dateLabel(d = new Date()): string {
  const p = (n: number) => String(n).padStart(2, '0')
  return tr('ui.92e5bff2', [d.getMonth() + 1, d.getDate(), p(d.getHours()), p(d.getMinutes())])
}
