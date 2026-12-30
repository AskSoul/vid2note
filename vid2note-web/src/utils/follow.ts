import type { FollowSub } from '@/api/follow'
import { t as tr, trMap } from '@/i18n'

/** 订阅页纯逻辑工具（2026-12-26 从 Following.vue 抽出，行为不变 + 补合集链接识别） */

export const PLATFORM_LABEL: Record<string, string> = trMap({ bilibili: 'ui.f31ab320', youtube: 'YouTube' })

export interface LinkAnalysis {
  platform: string
  creatorUid?: string
  videoUrl?: string
  collectionUrl?: string
}

/** 识别订阅页粘贴框输入：创作者主页 / 视频链接 / 合集或播放列表链接 */
export function analyzeLink(raw: string): LinkAnalysis | null {
  const s = raw.trim()
  if (!s) return null
  if (/space\.bilibili\.com\/\d+\/lists\/\d+/.test(s)) {
    return { platform: 'bilibili', collectionUrl: s }
  }
  if (/youtube\.com\/playlist\?[^\s]*list=/.test(s)) {
    return { platform: 'youtube', collectionUrl: s }
  }
  const bSpace = s.match(/space\.bilibili\.com\/(\d+)/)
  if (bSpace) return { platform: 'bilibili', creatorUid: bSpace[1] }
  const ytCh = s.match(/youtube\.com\/channel\/(UC[\w-]+)/)
  if (ytCh) return { platform: 'youtube', creatorUid: ytCh[1] }
  const ytAt = s.match(/youtube\.com\/(@[\w.-]+)/)
  if (ytAt) return { platform: 'youtube', creatorUid: ytAt[1] }
  if (/bilibili\.com\/video\/|b23\.tv\//.test(s)) return { platform: 'bilibili', videoUrl: s }
  if (/youtu\.be\/|youtube\.com\/watch/.test(s)) return { platform: 'youtube', videoUrl: s }
  if (/douyin\.com|iesdouyin\.com/.test(s)) return { platform: 'douyin', videoUrl: s }
  if (/xiaohongshu\.com|xhslink\.com/.test(s)) return { platform: 'xhs', videoUrl: s }
  return null
}

export function parseCreatorInput(platform: string, raw: string): string | null {
  const s = raw.trim()
  if (platform === 'bilibili') {
    const m = s.match(/space\.bilibili\.com\/(\d+)/)
    if (m) return m[1]
    if (/^\d+$/.test(s)) return s
    return null
  }
  const ch = s.match(/youtube\.com\/channel\/(UC[\w-]+)/)
  if (ch) return ch[1]
  const at = s.match(/youtube\.com\/(@[\w.-]+)/) || s.match(/^(@[\w.-]+)$/)
  if (at) return at[1]
  if (/^UC[\w-]{20,}$/.test(s)) return s
  return null
}

/** 从任意文本里提取「订阅可用的链接」（创作者主页 / 视频 / 合集 / 播放列表）。
 *  只做粗筛，具体平台/ID 解析交给后面的 analyzeLink / 后端 resolveCreator / resolveCollection。 */
export function extractSubscribeUrl(raw: string): string | null {
  const text = (raw || '').trim()
  if (!text) return null
  const withProto = text.match(/https?:\/\/[A-Za-z0-9\-._~:/?#[\]@!$&'()*+,;=%]+/g) || []
  const cleaned = withProto.map((u) => u.replace(/[),.;!?'"]+$/, ''))
  const hit = cleaned.find((u) => /space\.bilibili\.com|bilibili\.com\/video|b23\.tv|youtube\.com|youtu\.be|youtu/.test(u))
  if (hit) return hit
  const bare = text.match(
    /(space\.bilibili\.com\/\d+\/lists\/\d+(?:\?type=(?:season|series))?|space\.bilibili\.com\/\d+|bilibili\.com\/video\/BV[\w]+|b23\.tv\/[\w]+|youtube\.com\/playlist\?list=[\w-]+|youtube\.com\/(?:@[\w.-]+|channel\/UC[\w-]+|watch\?v=[\w-]+)|youtu\.be\/[\w-]+)/i,
  )
  if (bare) return 'https://' + bare[1]
  return cleaned[0] || text
}

/** 时长 mm:ss（超过 1 小时 -> h:mm:ss） */
export function fmtDur(sec: number): string {
  const t = Math.max(0, Math.round(sec))
  const h = Math.floor(t / 3600)
  const m = Math.floor((t % 3600) / 60)
  const s = t % 60
  const mm = h > 0 ? String(m).padStart(2, '0') : String(m)
  const ss = String(s).padStart(2, '0')
  return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`
}

export function fmtTime(s: string | null): string {
  if (!s) return tr('ui.68681bc1')
  const d = new Date(s)
  const diff = Date.now() - d.getTime()
  if (diff < 60_000) return tr('ui.1616a35f')
  if (diff < 3_600_000) return tr('ui.f2aa5a65', [Math.floor(diff / 60_000)])
  if (diff < 86_400_000) return tr('ui.0f7d75fc', [Math.floor(diff / 3_600_000)])
  return `${d.getMonth() + 1}-${d.getDate()} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

export function creatorInitial(s: Pick<FollowSub, 'creatorName' | 'creatorUid'>): string {
  return (s.creatorName || s.creatorUid || '?').trim().charAt(0).toUpperCase()
}

/** 创作者平台主页 URL（优先 sourceUrl；去掉 /videos 或 /video 子页后缀落到首页） */
export function creatorHomeUrl(s: Pick<FollowSub, 'sourceUrl' | 'platform' | 'creatorUid'>): string | null {
  let u = (s.sourceUrl || '').trim()
  if (!u) {
    if (s.platform === 'bilibili') u = `https://space.bilibili.com/${s.creatorUid}`
    else if (s.platform === 'youtube') {
      u = s.creatorUid.startsWith('@')
        ? `https://www.youtube.com/${s.creatorUid}`
        : `https://www.youtube.com/channel/${s.creatorUid}`
    } else return null
  }
  return u.replace(/\/(videos?)\/?$/, '')
}

/** 取消订阅移入工作台分组的名称规则（与后端 FollowTaskService 对齐：上限 32 字符，同名追加 " (2)"） */
export const UNSUB_GROUP_NAME_MAX = 32

export function clipUnsubGroupName(raw: string, max = UNSUB_GROUP_NAME_MAX): string {
  const n = (raw || '').trim() || tr('ui.57bda6aa')
  return n.length <= max ? n : n.slice(0, max)
}

export function nextUnsubGroupName(base: string, index = 2, max = UNSUB_GROUP_NAME_MAX): string {
  const suffix = ` (${index})`
  const b = clipUnsubGroupName(base, max)
  const prefix = b.length <= max - suffix.length ? b : b.slice(0, max - suffix.length)
  return prefix + suffix
}

/** 频道拖拽同区移动（置顶内只与置顶交换、普通内只与普通交换），返回「置顶在前 + 普通在后」的新序列；无效返回 null。 */
export function movePinnedWithin<T extends { id: number; pinned?: number | null }>(
  list: T[],
  fromId: number,
  toId: number,
): T[] | null {
  const fi = list.findIndex((s) => s.id === fromId)
  const ti = list.findIndex((s) => s.id === toId)
  if (fi < 0 || ti < 0 || fi === ti) return null
  const arr = [...list]
  const [moved] = arr.splice(fi, 1)
  arr.splice(ti, 0, moved)
  return [...arr.filter((s) => s.pinned === 1), ...arr.filter((s) => s.pinned !== 1)]
}
