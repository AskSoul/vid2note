import { http } from './http'
import type { AsrTestResult, LlmTestResult, SettingsVO } from './types'
import type { CookieCardVO } from './types'

/* ---------- Cookie管理（2026-11-20 卡片化）：卡片元数据/自检/扫码登录；Cookie 本体保存清除仍走 saveSettings ---------- */

export const getCookieCards = () => http.get<CookieCardVO[]>('/settings/cookies')

/** 编辑卡片元数据：expiresAt=yyyy-MM-dd（null=清除有效期） */
export const saveCookieMeta = (platform: string, body: { expiresAt?: string | null; expireNote?: string | null }) =>
  http.put<void>(`/settings/cookies/${platform}/meta`, body)

/** Cookie 自检（当前仅 B站）：验证已存 Cookie 是否仍有效 */
export const checkCookie = (platform: string) =>
  http.post<{ ok: boolean; msg: string; checkedAt: string }>(`/settings/cookies/${platform}/check`)

/** 扫码登录会话创建（当前仅 B站）：qrContent 由前端渲染成二维码 */
export const startCookieQr = (platform: string) =>
  http.post<{ ticket: string; qrContent: string; ttlSeconds: number }>(`/settings/cookies/${platform}/qr/start`)

/** 扫码登录轮询：waiting/scanned/confirmed/expired/error */
export const pollCookieQr = (ticket: string) =>
  http.get<{ state: 'waiting' | 'scanned' | 'confirmed' | 'expired' | 'error'; msg?: string }>(
    '/settings/cookies/qr/status',
    { params: { ticket } },
  )


export const getSettings = () => http.get<SettingsVO>('/settings')

/** Tailscale 远程入口自动检测（#99 2026-12-26）：只读；未检测到返回 {detected:false,url:null} */
export const getTailscaleStatus = () =>
  http.get<{ detected: boolean; url: string | null }>('/settings/tailscale-status')

/** 局域网二维码地址状态探测：后端探测 8443 可达性与证书 SAN 是否覆盖该 IP */
export const getLanStatus = (ip: string) =>
  http.get<{ ip: string; reachable: boolean; certMatchesIp: boolean; message: string }>('/settings/lan-status', { params: { ip } })

/** 基础设置（Cookie/行为开关/查词来源）；LLM/ASR 供应商配置走 api/providers */
export const saveSettings = (body: {
  bilibiliCookie?: string
  clearBilibiliCookie?: boolean
  douyinCookie?: string
  clearDouyinCookie?: boolean
  youtubeCookie?: string
  clearYoutubeCookie?: boolean
  /** 精选平台 Cookie（2026-11-09）：Twitter/X、Instagram、Facebook 取流需登录态 */
  twitterCookie?: string
  clearTwitterCookie?: boolean
  instagramCookie?: string
  clearInstagramCookie?: boolean
  facebookCookie?: string
  clearFacebookCookie?: boolean
  noThinking?: boolean
  noSummary?: boolean
  regenOldHintOff?: boolean
  bilingualSubAuto?: boolean
  /** 总结定位时间戳格式：point=单点（默认）/ range=时间段 */
  summaryTsMode?: 'point' | 'range'
  /** 总结方式（2026-12-28）：full=全文单次（默认）/ chunked=分段摘要 */
  summaryMode?: 'full' | 'chunked'
  /** 总结/导图默认语言（2026-12-28 #105）：true=视频语言，false=第一语言 */
  summaryVideoLanguageDefault?: boolean
  /** 翻译同步（#105）：原文与译文同时修改时自动按最后修改侧同步（默认关） */
  translationAutoSync?: boolean
  regenClearLearn?: boolean
  regenClearPrompt?: boolean
  /** 本地媒体库根目录（换行分隔 Windows 路径；不传=保持原值，空串=恢复默认） */
  localMediaRoots?: string
  // 语言学习模式查词来源与平台密钥（密钥留空=保持不变）
  dictProvider?: 'llm' | 'youdao' | 'baidu'
  youdaoKey?: string
  youdaoSecret?: string
  clearYoudao?: boolean
  baiduAppId?: string
  baiduSecret?: string
  clearBaidu?: boolean
  // 学习模式设置（不传=保持不变）
  learnNativeLang?: 'zh' | 'en' | 'ja' | 'ko'
  /** 第二语言（2026-12-28 #105）：仅总结/导图翻译目标语言；与第一语言不能相同 */
  learnSecondLang?: 'zh' | 'en' | 'ja' | 'ko'
  learnRepeatCount?: number
  learnRepeatPauseSec?: number
  learnPauseHidden?: boolean
  learnPronVoice?: 'us' | 'uk' | 'off'
  learnListDualSub?: boolean
  /** 词块级高亮（P1，默认开）：显示短语 chunk 分色 */
  learnChunkHints?: boolean
  /** 整句 IPA（P1，默认关）：句卡下方显示音标行 */
  learnSentIpa?: boolean
  /** 词汇表展开自动发音（#12，默认关）：展开词条时读一次，口音跟随查词自动发音 */
  learnVocabAutoPron?: boolean
  /** AI 助手人设（#65 L3）：null=不改，空串=恢复默认，≤2000 字 */
  aiPersona?: string
  /** 双语字幕关联（默认开）：true=视频画面字幕与文稿/全屏板块双语开关联动，false=分开控制 */
  subBilingualLink?: boolean
  /** 转写说话人分离：true=豆包转写时区分不同声音（重新生成文稿后生效） */
  speakerDiarization?: boolean
  /** 词块标注生成开关（默认开）：关闭后新任务/重新生成不标注；播放器打开显示开关时按需补标不受影响 */
  chunkAnnotation?: boolean
  /** 文稿标点优先（2026-12-09，默认关）：平台字幕本身无标点（B站 ai-zh）时改走语音识别 */
  punctPreferAsr?: boolean
  /** 关注回填条数（#47，默认 10）：关注创作者时默认回填最近 N 条 */
  followBackfill?: number
  /** AI 助手名称（2026-12-18）：不传=保持原值；默认 Vino，≤20 字 */
  aiName?: string
  /** 空会话推荐问题（2026-12-18）：不传=保持原值；空数组=清空；最多 20 条、单条 ≤120 字 */
  aiSuggestions?: string[]
}) => http.put<void>('/settings', body)

export const testLlm = (body: { baseUrl?: string; model?: string; apiKey?: string }) =>
  http.post<LlmTestResult>('/settings/llm/test', body)

export const testAsr = (body: { baseUrl?: string; apiKey?: string; engine?: string; model?: string }) =>
  http.post<AsrTestResult>('/settings/asr/test', body)

/* ---------- 界面偏好账号级同步（2026-12-06）：手机端与电脑端共用同一份界面设置 ---------- */

/** 拉取该账号的全部界面偏好（键 → 值，键与 localStorage 同名） */
export const getUiPrefs = () => http.get<Record<string, string>>('/settings/ui-prefs')

/** 批量上报界面偏好变更（值为 null 表示删除该键）。由 uiPrefs store 防抖调用。 */
export const saveUiPrefs = (prefs: Record<string, string | null>) =>
  http.put<number>('/settings/ui-prefs', prefs)
