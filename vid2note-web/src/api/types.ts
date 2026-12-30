import { trMap } from '@/i18n'
export interface UserVO {
  id: number
  email: string | null
  nickname: string | null
  /** 账号 ID（开源单用户版固定 local；字段保留兼容旧接口） */
  accountId: string | null
  /** 本地用户固定 ADMIN（角色体系已移除，字段保留兼容） */
  role: string
  /** 会员到期（开源版恒 null） */
  expiresAt: string | null
  mustChangePassword?: number
}

export type TaskStatus =
  | 'PENDING'
  | 'DOWNLOADING'
  | 'TRANSCRIBING'
  | 'SUMMARIZING'
  | 'MINDMAPPING'
  | 'DONE'
  | 'FAILED'
  | 'DELETED'

export interface TaskVO {
  id: number
  taskType: number // 1链接 2上传
  platform: string
  sourceUrl: string | null
  title: string | null
  coverUrl: string | null
  duration: number | null
  status: TaskStatus
  progress: number
  stepDetail: string | null
  errorCode: string | null
  errorMsg: string | null
  retryCount: number
  archived: boolean
  categoryId: number | null
  /** 所属笔记分组（null=未分组） */
  groupId: number | null
  /** 工作台卡片顺序（null=按创建时间排最前） */
  boardOrder: number | null
  /** 总结模板：null=标准总结，-1=灵活总结，>0=自定义模板 id */
  templateId: number | null
  /** #93：单任务级「不要总结」（true=跳过 AI 总结与导图，保留文稿/词汇） */
  skipSummary?: boolean
  /** CEFR 难度等级 A1~C2（docs/07 素材难度分级；null=非英文/未评估/样本不足） */
  langLevel: string | null
  /** 素材语言（2026-12-06 工作台语言筛选）：zh/en/ja/ko；null=未检测（无文稿/老任务）。
   *  与 langLevel 的区别：lang 是纯语种（后端 LevelService detectLang 落库），langLevel 只对英文定级。 */
  lang: string | null
  /** 可商用（2026-11-16 建任务采集 yt-dlp license）：true=CC 署名许可，false=有 license 但非 CC，null=未知/未采集 */
  commercialOk: boolean | null
  /** AI 精判综合难度（#16B，上架前人工触发；null=未判；C 端展示仍用离线级） */
  aiLevel: string | null
  /** 本地封面稳定签名直链（#51 2026-12-04）：cover.jpg 存在时后端给出，1h 网格稳定可缓存，优先于 cover-proxy */
  coverFileUrl: string | null
  /** 平台封面代理稳定签名直链（#51 2026-12-04）：无本地 cover.jpg 但登记了远程封面时给出 */
  coverProxyUrl: string | null
  /** 笔记页分组 id（2026-12-06 分组隔离）：与 groupId 独立，笔记页用自己的这套归属 */
  notesGroupId?: number | null
  /** 笔记页层内顺序（2026-12-06）：与 boardOrder 独立 */
  notesBoardOrder?: number | null
  /** 是否有本地封面（#49 2026-12-04）：本地任务抽帧成功后为 true */
  hasCover: boolean
  /** 视频创作者发布时间（2026-12-08）：null=未采集（本地上传/站点不提供/老任务）→ 卡片回退 createdAt */
  publishedAt?: string | null
  /** 难度指标原始 JSON（#16 C 组展示层 2026-12-08）：wpm/avgSent/fillerPct/durationMin/bands/
   *  mattr/clauseDensity 等；前端据此算「词汇/语速/听力」三维星级。null=未定级 */
  levelMetrics?: string | null
  /** 任务来源（2026-12-26）：manual=工作台普通任务 / channel=频道订阅生成 / collection=合集订阅生成 */
  taskOrigin?: string
  createdAt: string
  updatedAt: string
  /** 是否已有文稿/总结/导图产物（2026-12-28：有字幕即可打开笔记；右键「继续」判定） */
  hasCues?: boolean
  hasSummary?: boolean
  hasMap?: boolean
}

export interface CategoryVO {
  id: number
  name: string
  taskCount: number
}

/** 笔记分组（工作台分组卡片，与笔记卡片同尺寸混排） */
export interface GroupVO {
  id: number
  name: string
  noteCount: number
  boardOrder: number | null
  parentId: number | null
}

/** 总结模板（content=结构要求文本；builtin=true 为内置模板 id 0/-1，名称固定；modified=true 表示内置文案已被修改） */
export interface SummaryTemplateVO {
  id: number
  name: string
  content: string
  builtin: boolean
  modified: boolean
}

export interface PageVO<T> {
  records: T[]
  total: number
  current: number
  size: number
}

export interface Cue {
  s: number
  e: number
  t: string
  /** 说话人全局编号（说话人分离转写时由豆包聚类产生，0 起）；undefined=无说话人信息 */
  spk?: number
  /** 强制句边界（编辑拆行/换行拆句产生的 cue 置 true）：groupSentences 遇到它收句——
   *  拆出的中间行通常没有句末标点，不标记会被按宽度上限并回一句（单句复读回不到拆句粒度） */
  brk?: boolean
}

/** 重新生成目标：transcript=文稿（强制语音识别，总结/导图联动）；summary=总结（导图联动）；mindmap=导图；vocab=词汇表 */
export type RegenTarget = 'transcript' | 'summary' | 'mindmap' | 'vocab' | 'chunks'

/** 产物历史版本条目（重新生成前自动快照的旧产物） */
export interface ArtifactHistoryVO {
  id: number
  type: 'cues' | 'summary' | 'map' | 'vocab' | string
  /** 原产物生成时间 */
  createdAt: string
  size: number | null
}

/** 历史版本内容：按 type 只填对应字段（summary→text、cues→cues、map→mapTree、vocab→vocab） */
export interface HistoryContentVO {
  id: number
  type: string
  createdAt: string
  text: string | null
  cues: Cue[] | null
  mapTree: MapNode | null
  vocab: VocabData | null
}

export interface MapNode {
  content: string
  children?: MapNode[]
  /** 节点对应视频时间（秒；来自总结时间标记，点击时间戳胶囊跳转） */
  t?: number
  /** 根节点元数据：生成来源 llm / parser（旧数据缺失） */
  source?: 'llm' | 'parser'
  /** 根节点元数据：生成导图时 summary.md 原文版本号（过期指纹） */
  sourceSummaryRevision?: string
}

/** 预生成词汇表词条（VocabStep 产物 vocab.json，转写完成后由 LLM 批量生成，仅英文视频） */
export interface VocabWord {
  word: string
  lemma: string
  uk: string
  us: string
  senses: { pos: string; def: string }[]
  /** 视频中出现次数 */
  count: number
}

export interface VocabData {
  lang: string
  words: VocabWord[]
}

/** 词块级高亮（P1）：每句值得学习的短语+级别（渲染端按词序列匹配上色；1=基础搭配蓝 2=进阶表达绿 3=高级地道红） */
export interface ChunkItem {
  w: string
  lv: 1 | 2 | 3
}

export interface ChunkLine {
  /** cue 开始秒（与 cue.s 对齐） */
  s: number
  items: ChunkItem[]
}

export interface ChunksData {
  version: number
  chunks: ChunkLine[]
}

export interface NoteVO {
  taskId: number
  title: string | null
  duration: number | null
  coverUrl: string | null
  /** 封面本地直链（cover.jpg 落盘后签名地址，1h 网格稳定可缓存）；播放器 poster 优先用它 */
  coverFileUrl?: string | null
  mediaUrl: string | null
  /** 链路任务的在线视频流代理地址（无声视频轨）；null 时按 mediaUrl 单媒体播放 */
  streamVideoUrl: string | null
  /** 视频下载端点（后端合流管道输出，不落盘）；null 表示直接用 mediaUrl */
  downloadVideoUrl: string | null
  srtUrl: string | null
  cues: Cue[]
  summaryMd: string | null
  mapTree: MapNode | null
  /** 生成该笔记所用的总结模板：null=标准总结，-1=灵活总结，>0=自定义模板 id */
  templateId: number | null
  /** 原始视频来源链接（上传任务为 null） */
  sourceUrl: string | null
  /** 预生成视频词汇表（未生成/非英文视频为 null） */
  vocab: VocabData | null
  /** 词块级高亮（P1）：未生成/试看为 null */
  chunks?: ChunksData | null
  /** C 端平台内容访问级别：full=全库可看 preview=试看（前 previewSentences 句）；个人任务无此字段 */
  access?: 'full' | 'preview' | null
  /** 试看句数（access=preview 时有意义） */
  previewSentences?: number | null
  /** #60（2026-12-04）视频信息页签：作者/频道名 */
  authorName?: string | null
  /** 平台作者唯一 ID（#47 关注去重也用） */
  authorId?: string | null
  /** 发布时间（ISO 字符串） */
  publishedAt?: string | null
  /** 视频简介（≤2000 字） */
  description?: string | null
  /** 平台标识（local/bilibili/douyin/…） */
  platform?: string | null
  /** 总结内容版本号（自动保存冲突检测；试看/无总结时为 null） */
  summaryRevision?: string | null
  /** 实际生成总结的方式：full=全文单次 / chunked=分段摘要；旧任务/试看为 null */
  summaryMode?: 'full' | 'chunked' | null
  /** 全文单次自动降级为分段摘要的原因：context_length / truncated；未降级/旧任务为 null */
  summaryFallbackReason?: string | null
  /** 总结是否基于旧文稿（指纹不匹配；旧任务未知为 false） */
  summaryStale?: boolean
  /** 导图是否基于旧总结（指纹不匹配或上游已过期） */
  mapStale?: boolean
  /** 导图 LLM 生成失败原因（仅导图缺失时非 null；导图页签失败原因占位） */
  mapError?: string | null
  /** 当前是否存在真实总结产物（历史快照回填 summaryMd 时仍为 false；导图重构前判断用） */
  hasSummary?: boolean
  /** 翻译状态（#105/#113）：按第一/第二语言分桶的总结/导图译文与同步元数据；试看/预览为 null */
  translation?: TranslationState | null
}

/** 翻译目标语言码（与第一/第二语言选项一致） */
export type TranslateLang = 'zh' | 'en' | 'ja' | 'ko'

/** 某目标语言的总结译文版本（#113）：文本/修订号/相对原文的块级同步状态与两侧最后修改时间 */
export interface SummaryTranslationVersion {
  lang: string
  langLabel: string
  text: string
  revision: string
  outOfSync: boolean
  sourceChanged: boolean
  transChanged: boolean
  bothChanged: boolean
  sourceUpdatedAt: string | null
  transUpdatedAt: string | null
}

/** 某目标语言的导图译文版本（#113）：译文树（结构/层级/t 锚点不变）与最近更新时间 */
export interface MapTranslationVersion {
  lang: string
  langLabel: string
  tree: MapNode
  revision: string
  updatedAt: string | null
}

/**
 * 翻译状态（#105 2026-12-29；#113 分语言多版本）：
 * - summarySourceLang/mapSourceLang 为实际检测的源内容语言码（无法识别为 null）；
 * - summaryVersions/mapVersions 按目标语言分桶，各自独立失效/同步；
 * - 顶部 lang/langLabel/summaryTrans/... 字段为旧版兼容（后端按第二语言版本下发），新前端只读分桶字段。
 */
export interface TranslationState {
  lang: string
  langLabel: string
  summarySourceLang?: string | null
  mapSourceLang?: string | null
  summaryVersions?: Record<string, SummaryTranslationVersion>
  mapVersions?: Record<string, MapTranslationVersion>
  summaryTrans: string | null
  summaryTransRevision: string | null
  summaryOutOfSync: boolean
  summarySourceChanged: boolean
  summaryTransChanged: boolean
  summaryBothChanged: boolean
  summarySourceUpdatedAt: string | null
  summaryTransUpdatedAt: string | null
  mapTransTree: MapNode | null
  mapTransRevision: string | null
}

/** 总结原文/译文同步结果：conflict=true 需弹窗选边；synced=true 时 summaryMd 为同步后的原文 */
export interface SummarySyncResult {
  conflict: boolean
  synced: boolean
  side: 'source' | 'translation' | null
  summaryMd: string | null
  summaryRevision: string | null
  translation: TranslationState
}

/** 总结编辑保存响应：保留的现有导图树（不自动重建）+ 版本号 + 导图是否待更新 + 最新翻译状态 */
export interface SummarySavedVO {
  mapTree: MapNode | null
  revision?: string
  mapStale?: boolean
  translation?: TranslationState | null
}

export interface TaskProgressEvent {
  taskId: number
  status: TaskStatus
  progress: number
  stepDetail: string | null
  errorCode: string | null
  errorMsg: string | null
}

/** Cookie管理卡片（2026-11-20）：设置→Cookie管理 每平台一张（savedAt/expiresAt 为 ISO 字符串或 null） */
export interface CookieCardVO {
  platform: string
  name: string
  has: boolean
  savedAt: string | null
  expiresAt: string | null
  expireNote: string | null
  checkedAt: string | null
  checkOk: boolean | null
  checkMsg: string | null
  qrSupported: boolean
  checkSupported: boolean
}

/** 用户基础设置（LLM/ASR 供应商配置走 /api/providers 的 ProviderVO） */
export interface SettingsVO {
  llmNoThinking: boolean
  hasBilibiliCookie: boolean
  hasDouyinCookie: boolean
  hasYoutubeCookie: boolean
  /** 精选平台 Cookie 状态（2026-11-09 双层支持模型） */
  hasTwitterCookie: boolean
  hasInstagramCookie: boolean
  hasFacebookCookie: boolean
  noSummary: boolean
  /** 语言学习模式查词来源：llm（默认）/youdao/baidu */
  dictProvider: 'llm' | 'youdao' | 'baidu'
  hasYoudao: boolean
  hasBaidu: boolean
  /** 学习模式：第一语言（zh/en/ja/ko，NULL=zh；AI 讲解与默认总结输出） */
  learnNativeLang: 'zh' | 'en' | 'ja' | 'ko' | null
  /** 第二语言（2026-12-28 #105）：仅用于总结/导图翻译目标语言（默认 en，与第一语言不同） */
  learnSecondLang: 'zh' | 'en' | 'ja' | 'ko' | null
  /** 学习模式：单句复读遍数（NULL/0=手动停止，1-9=复读 N 遍后自动下一句） */
  learnRepeatCount: number | null
  /** 学习模式：单句复读完后的停顿秒数（NULL/0=无停顿，0-30） */
  learnRepeatPauseSec: number | null
  /** 学习模式：播放器切到后台自动暂停 */
  learnPauseHidden: boolean
  /** 学习模式：查词自动发音（NULL/us=美音，uk=英音，off=关闭） */
  learnPronVoice: 'us' | 'uk' | 'off' | null
  /** 词块级高亮：true/NULL=显示短语 chunk 分色（默认开），false=隐藏 */
  learnChunkHints: boolean
  /** 整句 IPA：true=句卡下方显示音标行（默认关），false=不显示 */
  learnSentIpa: boolean
  /** 词汇表展开自动发音：true=展开词条时读一次（口音跟随 learnPronVoice，off 按美音兜底）（默认关） */
  learnVocabAutoPron: boolean
  /** 重新生成旧内容提示开关：true=播放器不显示「重新生成期间旧内容」提示条（旧内容仍回显） */
  regenOldHintOff: boolean
  /** 视频加载双语字幕：true=任务完成后自动预生成另一语言的字幕译文（双语字幕秒开） */
  bilingualSubAuto: boolean
  /** 总结定位时间戳格式：point=单点 [12:34]（默认）/ range=时间段 [12:34-13:20] */
  summaryTsMode: 'point' | 'range'
  /** 总结方式（2026-12-28）：full=全文单次（默认）/ chunked=分段摘要 */
  summaryMode?: 'full' | 'chunked'
  /** 总结/导图默认语言（2026-12-28 #105）：false（默认）=第一语言，true=视频语言 */
  summaryVideoLanguageDefault?: boolean
  /** 翻译同步（#105）：原文与译文同时修改时自动按最后修改侧同步（默认 false=弹窗选择） */
  translationAutoSync?: boolean
  /** 重新生成文稿时清空该视频的句子收藏与笔记：true=清空（默认），false=保留（按时间重映射） */
  regenClearLearn: boolean
  /** 清空收藏/笔记前弹确认提示：true=有收藏/笔记时提示（默认），false=直接清空 */
  regenClearPrompt: boolean
  /** 本地媒体库根目录：换行分隔的 Windows 路径（空=D:\Videos 默认） */
  localMediaRoots: string
  /** 双语字幕关联：true=视频画面字幕与文稿/全屏板块双语开关联动（默认），false=分开控制 */
  subBilingualLink: boolean
  /** 转写说话人分离：true=豆包转写时区分不同声音（重新生成文稿后生效，仅火山转写支持） */
  speakerDiarization: boolean
  /** 词块标注生成开关：true=流水线自动标注词块表达（默认开），false=不标注（播放器打开显示开关时按需补标） */
  chunkAnnotation: boolean
  /** 文稿标点优先（2026-12-09）：true=平台字幕无标点时改走语音识别（默认关）；false=沿用字幕原文 */
  punctPreferAsr: boolean
  /** AI 助手人设（#65 L3）：空=默认口径 */
  aiPersona: string | null
  /** 关注回填条数（#47，默认 10） */
  followBackfill: number
  /** AI 助手名称（2026-12-18，默认 Vino） */
  aiName: string
  /** 空会话推荐问题（2026-12-18，默认单条；按顺序显示最多 3 条） */
  aiSuggestions: string[]
}

/** 用户自配供应商（大模型 / 语音识别）；apiKey 只回尾 4 位掩码 */
export interface ProviderVO {
  id: number
  kind: 'llm' | 'asr'
  name: string
  preset: string | null
  baseUrl: string | null
  model: string | null
  apiKeyMasked: string | null
  /** 扩展配置（火山 ASR 的 AppID） */
  extra: string | null
  enabled: boolean
}

export interface ProviderTestResult {
  ok: boolean
  latencyMs: number
  message: string
}

export interface LlmTestResult {
  ok: boolean
  latencyMs: number
  message: string
}

export interface AsrTestResult {
  ok: boolean
  latencyMs: number
  message: string
}

export const PROCESSING_STATUSES: TaskStatus[] = [
  'PENDING',
  'DOWNLOADING',
  'TRANSCRIBING',
  'SUMMARIZING',
  'MINDMAPPING',
]

export const STATUS_LABELS: Record<string, string> = trMap({
  PENDING: 'ui.ce238edb',
  DOWNLOADING: 'ui.dfc41249',
  TRANSCRIBING: 'ui.cf1d0ed3',
  SUMMARIZING: 'ui.b9f456af',
  MINDMAPPING: 'ui.6d90505d',
  DONE: 'ui.4ef3cf5b',
  FAILED: 'ui.9960add0',
  DELETED: 'ui.7e3b3b27',
})

export const PLATFORM_LABELS: Record<string, string> = trMap({
  bilibili: 'ui.f31ab320',
  douyin: 'ui.cba2bf81',
  xhs: 'ui.2711bf3c',
  youtube: 'YouTube',
  wechat_finder: 'ui.1be8e1c6',
  // 精选平台（2026-11-09 双层支持模型；西瓜/快手实测不可用已移除）
  weibo: 'ui.adb59842',
  toutiao: 'ui.f18a4bcd',
  tiktok: 'TikTok',
  vimeo: 'Vimeo',
  twitch: 'Twitch',
  twitter: 'Twitter/X',
  instagram: 'Instagram',
  facebook: 'Facebook',
  // 通用兜底：yt-dlp 试探通过的未识别站点（实验性支持）
  generic: 'ui.c50427b0',
  local: 'ui.d4f7b19c',
  // #87 M2（2026-12-15）：网盘视频生成笔记的任务来源
  netdisk: 'ui.4381cca4',
})
