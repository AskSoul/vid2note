import { renderMd } from '@/utils/markdown'
import { CHAT_TS_TOKEN, parseChatTs } from '@/composables/chatContext'
import type { ChatMsg } from './types'
import { t as i18nT } from '@/i18n'

/**
 * 表格列数规范化（2026-11-24 用户三次反馈根因）：LLM 输出的 GFM 表格常出现**表头与数据行列数不一致**
 * （表头 3 列、数据行 4 个单元格），浏览器按最多列数渲染 → 表头第 4 列留空、列语义错位、
 * 内容挤在一起/右侧被裁（用户截图：「空|位置|评价」表头配 4 格数据行）。
 * 修法=以全表最大列数为准，给所有行补齐空单元格（thead 补 th / tbody 补 td）——列严格对齐、
 * 信息不丢失（不裁掉多余内容）。仅在内容含 <table> 时才走 DOMParser（其余消息零开销）。
 */
export function normalizeTableShape(html: string): string {
  if (!html.includes('<table>')) return html
  try {
    const doc = new DOMParser().parseFromString(html, 'text/html')
    for (const table of Array.from(doc.querySelectorAll('table'))) {
      const headRows = Array.from(table.querySelectorAll('thead tr')) as HTMLTableRowElement[]
      const bodyRows = Array.from(table.querySelectorAll('tbody tr')) as HTMLTableRowElement[]
      const rows = [...headRows, ...bodyRows]
      if (!rows.length) continue
      // colspan 按展开后的宽度算列数（简单表格无 colspan；有则按 span 累加更准）
      const widthOf = (tr: HTMLTableRowElement) => Array.from(tr.cells).reduce((n, c) => n + (c.colSpan || 1), 0)
      const max = Math.max(...rows.map(widthOf))
      if (!max) continue
      for (const tr of rows) {
        const isHead = tr.parentElement?.tagName === 'THEAD'
        while (widthOf(tr) < max) {
          const cell = doc.createElement(isHead ? 'th' : 'td')
          tr.appendChild(cell)
        }
      }
    }
    return doc.body.innerHTML
  } catch {
    return html // 解析异常时回落原 HTML（宁可错位也不能白屏）
  }
}

/** #93：站内入口链接白名单（AI 回复里的 Markdown 链接只有命中这些路径才可点击跳转） */
const INTERNAL_ENTRY_PATHS: RegExp[] = [
  /^\/player\/\d+$/,
  /^\/notes\/\d+$/,
  /^\/notes$/,
  /^\/workbench$/,
  /^\/vocab$/,
  /^\/history$/,
  /^\/following$/,
  /^\/drive$/,
  /^\/settings$/,
]
const SETTINGS_TABS = ['general', 'llm', 'asr', 'template', 'keys', 'learn', 'download', 'cookie', 'guide']
export function isInternalEntry(href: string): boolean {
  // eslint-disable-next-line no-control-regex -- 拒绝含控制字符的链接
  if (!href || href.length > 500 || /[\s\u0000-\u001f]/.test(href)) return false
  if (!href.startsWith('/') || href.startsWith('//') || href.includes('..') || href.includes('\\')) return false
  const qi = href.indexOf('?')
  const path = qi >= 0 ? href.slice(0, qi) : href
  const query = qi >= 0 ? href.slice(qi + 1) : ''
  if (!INTERNAL_ENTRY_PATHS.some((re) => re.test(path))) return false
  if (query) {
    try {
      const params = new URLSearchParams(query)
      if (path === '/settings') {
        for (const k of params.keys()) if (k !== 'tab') return false
        const tab = params.get('tab') || ''
        if (tab && !SETTINGS_TABS.includes(tab)) return false
      } else if (path === '/following') {
        for (const k of params.keys()) if (k !== 'tab') return false
        const tab = params.get('tab')
        if (tab && tab !== 'channels' && tab !== 'dynamics') return false
      } else if (path === '/vocab') {
        for (const k of params.keys()) if (k !== 'book') return false
      }
    } catch {
      return false
    }
  }
  return true
}
/** #93：渲染后的 <a> 处理——白名单站内路径变可点入口（SPA 跳转）；http(s) 外链新标签打开；其余协议剥掉链接 */
export function sanitizeBubbleLinks(html: string): string {
  if (!html.includes('<a ')) return html
  try {
    const doc = new DOMParser().parseFromString(html, 'text/html')
    for (const a of Array.from(doc.querySelectorAll('a'))) {
      const href = (a.getAttribute('href') || '').trim()
      if (isInternalEntry(href)) {
        a.setAttribute('data-path', href)
        a.setAttribute('class', ((a.getAttribute('class') || '') + ' chat-entry').trim())
        a.setAttribute('title', i18nT('ai.f996f8ee'))
        a.removeAttribute('target')
      } else if (/^https?:\/\//i.test(href)) {
        a.setAttribute('target', '_blank')
        a.setAttribute('rel', 'noopener noreferrer')
      } else {
        const span = doc.createElement('span')
        span.textContent = a.textContent || ''
        a.replaceWith(span)
      }
    }
    return doc.body.innerHTML
  } catch {
    return html
  }
}
export function mdOf(m: ChatMsg): string {
  // 表格裹横向滚动容器（2026-11-23 用户反馈：窄面板里时间列被压成一列、序号 10 被拆成 1/0）——
  // 窄面板（380px）下表格宽度不足时按内容断行会把「4:47」「10」这类短 token 逐字符拆开；
  // 修=表格不进面板宽度的挤压协商，超出时容器内横向滚动，表格本体保持完整列宽
  const html = normalizeTableShape(renderMd(m.content || ''))
    .replace(/<table>/g, '<div class="ai-table-wrap"><table>')
    .replace(/<\/table>/g, '</table></div>')
  // #41（2026-11-30）：区间【m:ss-m:ss】命中时 t2=终点——胶囊显示完整区间（match 去括号），
  // 点击 data-t=起点秒（跳到该段开头）；单点行为不变（显示 t 本身）
  const withTs = html.replace(CHAT_TS_TOKEN, (match, t: string, t2?: string) => {
    const sec = parseChatTs(t)
    if (!(Number.isFinite(sec) && sec >= 0)) return match
    const label = t2 ? match.slice(1, -1).trim() : t
    return i18nT('ai.409dcc03', [sec, t, label])
  })
  // #93：入口链接白名单处理（站内路由可点、外链安全新开、危险协议剥离）
  return sanitizeBubbleLinks(withTs)
}
