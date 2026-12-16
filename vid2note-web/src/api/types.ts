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
  /** 总结模板：null=默认五段模板，-1=灵活总结，>0=自定义模板 id */
  templateId: number | null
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
  createdAt: string
  updatedAt: string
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
  /** 生成该笔记所用的总结模板：null=默认五段模板，-1=灵活总结，>0=自定义模板 id */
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
}

/** 总结编辑保存响应：服务端按编辑后的总结本地重解析出的新导图树（前端即时同步，不走 LLM） */
export interface SummarySavedVO {
  mapTree: MapNode | null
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
  /** 学习模式：母语（zh/en/ja/ko，NULL=zh） */
  learnNativeLang: 'zh' | 'en' | 'ja' | 'ko' | null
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

export const STATUS_LABELS: Record<string, string> = {
  PENDING: '排队中',
  DOWNLOADING: '下载中',
  TRANSCRIBING: '转写中',
  SUMMARIZING: '总结中',
  MINDMAPPING: '生成导图中',
  DONE: '已完成',
  FAILED: '失败',
  DELETED: '已删除',
}

export const PLATFORM_LABELS: Record<string, string> = {
  bilibili: 'B站',
  douyin: '抖音',
  xhs: '小红书',
  youtube: 'YouTube',
  wechat_finder: '视频号',
  // 精选平台（2026-11-09 双层支持模型；西瓜/快手实测不可用已移除）
  weibo: '微博',
  toutiao: '今日头条',
  tiktok: 'TikTok',
  vimeo: 'Vimeo',
  twitch: 'Twitch',
  twitter: 'Twitter/X',
  instagram: 'Instagram',
  facebook: 'Facebook',
  // 通用兜底：yt-dlp 试探通过的未识别站点（实验性支持）
  generic: '实验性站点',
  local: '本地上传',
  // #87 M2（2026-12-15）：网盘视频生成笔记的任务来源
  netdisk: '网盘',
}
