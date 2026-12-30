import { t as tr } from '@/i18n'
/**
 * 「从哪进回哪」统一口径（2026-12-08 用户需求）：
 * 从 A 页进入 B 页，B 页的返回按钮必须回到 A 页，且 A 页的筛选/搜索/滚动等状态原样恢复。
 *
 * 实现：进入子页时把来源页的 **完整 fullPath** 挂到 `back` 查询参数上；
 * 子页返回时优先读 `back`，没有（直接打开/老链接）才回落到各页原有默认目标。
 *
 * 为什么用 query 而不是 router.back()：
 *  · 播放器/笔记等页会 router.replace 改写自身 query，历史栈里可能没有可回退项；
 *  · 直接打开子页（新标签页/外部链接）时历史栈为空，router.back() 会落空或退出站外；
 *  · query 是「显式声明来源」，刷新后依然有效（history.state 刷新即丢）。
 *
 * 安全性：只接受站内绝对路径（以单个 `/` 开头，排除 `//` 协议相对），
 * 防止 `?back=https://evil` 之类把用户导去站外。
 */

/** 站内路径白名单校验：`/xxx` 且不以 `//` 开头 */
export function isInternalPath(p: unknown): p is string {
  return typeof p === 'string' && p.startsWith('/') && !p.startsWith('//')
}

/** 给目标路径附加 back=<当前页 fullPath>（已有 back 时保留调用方显式指定的值） */
export function withBack(target: string, currentFullPath: string): string {
  if (!target) return target
  const [path, hash = ''] = target.split('#')
  const sep = path.includes('?') ? '&' : '?'
  // 已有 back：调用方显式指定，不覆盖；否则挂当前完整路径（含 query）
  if (/([?&])back=/.test(path)) return target
  return `${path}${sep}back=${encodeURIComponent(currentFullPath)}${hash ? '#' + hash : ''}`
}

/** 读取并校验 back 参数（入参=route.query）；无/非法返回 '' */
export function readBack(q: Record<string, unknown> | null | undefined): string {
  const raw = q ? q.back : ''
  const v = typeof raw === 'string' ? raw : Array.isArray(raw) && typeof raw[0] === 'string' ? raw[0] : ''
  return isInternalPath(v) ? v : ''
}

/** 返回目标页的展示名（顶部返回按钮文案）：已知路由取短名，未知回「返回」 */
const PATH_LABELS: Array<[RegExp, string]> = [
  [/^\/channel\//, 'ui.60558edc'],
  [/^\/following/, 'ui.9e6aba5b'],
  [/^\/player\/\d+/, 'ui.ab904fb9'],
  [/^\/notes\/\d+/, 'ui.ec4da261'],
  [/^\/notes/, 'ui.ec4da261'],
  [/^\/drive/, 'ui.4381cca4'],
  [/^\/vocab/, 'ui.4303a829'],
  [/^\/settings/, 'ui.3cb0d62f'],
  [/^\/admin/, 'ui.19402cd4'],
  [/^\/history/, 'ui.9715900f'],
  [/^\/library/, 'Vid2Note'],
]

export function backLabelOf(back: string): string {
  if (!back) return ''
  const [path, query = ''] = back.split('?')
  // 频道模式跑在 /workbench?channel=…：文案用创作者名（与频道页顶栏一致），无名才叫「频道」
  if (path === '/workbench') {
    const params = new URLSearchParams(query.split('#')[0])
    if (params.get('channel')) return params.get('name') || tr('ui.60558edc')
    return tr('ui.ceb03c11')
  }
  for (const [re, label] of PATH_LABELS) if (re.test(path)) return tr(label)
  return tr('ui.dbfca2e5')
}