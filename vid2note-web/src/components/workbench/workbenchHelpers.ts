/** 工作台链接/时长纯工具（2026-12-25 T6 从 Workbench.vue 拆出；行为不变） */

/** 受支持平台链接（视频号可识别但需先下载，见创建时的引导提示）；精选平台批量提取保留，其它域名走后端 generic 试探 */
const SUPPORTED_URL_RE =
  /bilibili\.com|b23\.tv|douyin\.com|iesdouyin|xiaohongshu\.com|xhslink\.com|xhslink\.cn|rednote\.com|youtube\.com|youtu\.be|weixin\.qq\.com\/sph|channels\.weixin\.qq\.com|weibo\.com|weibo\.cn|t\.cn\/|toutiao\.com|tiktok\.com|vimeo\.com|twitch\.tv|twitter\.com|(^|\/\/|\.)(x\.com\/)|instagram\.com|facebook\.com|fb\.watch/i
/** 单次批量创建上限（与本地媒体库单次引入 IMPORT_MAX=50 对齐） */
const MAX_BATCH_URLS = 50

/** 从任意文本中提取全部受支持链接（分享文本常为"标题 + 链接 + 推广语"混合，多条链接批量创建进同一分组） */
export function extractUrlsFromText(raw: string): string[] {
  const out: string[] = []
  const push = (u: string) => {
    if (u && !out.includes(u) && out.length < MAX_BATCH_URLS) out.push(u)
  }
  const matches = (raw.match(/https?:\/\/[A-Za-z0-9\-._~:/?#[\]@!$&'()*+,;=%]+/g) ?? []).map((u) =>
    u.replace(/[),.;!?'"]+$/, ''),
  )
  // 仅保留受支持平台（分享文本里的广告/无关链接自动过滤）
  for (const u of matches) if (SUPPORTED_URL_RE.test(u)) push(u)
  // 无协议裸短链兜底（b23.tv/xxxx 分享文本中常不带协议）
  // b23.tv=真 .tv 短链；xhslink 实际域名 .com/.cn（旧正则误写 xhslink.tv 永不命中，2026-11-13 修）
  for (const m of raw.matchAll(/(?:^|[^\w./])((?:b23\.tv|xhslink\.(?:com|cn))\/[A-Za-z0-9\-._~%!$&'()*+,;=:@?#]+)/g)) {
    push('https://' + m[1].replace(/[),.;!?'"]+$/, ''))
  }
  if (out.length) return out
  // 全无命中时的旧兜底：整段是不带协议的裸链接（任意域名）→ 单条交给后端报明确的平台错误
  const bare = raw.match(
    /[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.(?:tv|com|cn|net|org|top|xyz)(?:\/[A-Za-z0-9\-._~%!$&'()*+,;=:@?#]*)?/,
  )
  if (bare) push('https://' + bare[0])
  else if (matches.length) push(matches[0])
  return out
}

/** #47（2026-12-05）：识别「创作者主页」链接——这类 URL 不是单个视频，走建任务会让 yt-dlp 逐集下载互相覆盖；
 *  返回 null=不是创作者主页，照常建任务。 */
export function detectCreatorUrl(raw: string): { platform: string; uid: string; name?: string } | null {
  const s = raw.trim()
  // B站个人空间（带或不带 /video /dynamic 后缀）
  const b = s.match(/space\.bilibili\.com\/(\d+)/)
  if (b) return { platform: 'bilibili', uid: b[1] }
  // YouTube 频道页（/@handle 或 /channel/UC...）
  const ytCh = s.match(/youtube\.com\/channel\/(UC[\w-]+)/)
  if (ytCh) return { platform: 'youtube', uid: ytCh[1] }
  const ytAt = s.match(/youtube\.com\/(@[\w.-]+)/)
  if (ytAt) return { platform: 'youtube', uid: ytAt[1] }
  return null
}

/** 回填历史行的时长显示（与订阅页同口径） */
export function blFmtDur(sec: number): string {
  const t = Math.max(0, Math.round(sec))
  const h = Math.floor(t / 3600)
  const m = Math.floor((t % 3600) / 60)
  const s = t % 60
  return h > 0
    ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
    : `${m}:${String(s).padStart(2, '0')}`
}
