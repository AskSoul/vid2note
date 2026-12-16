import { http } from './http'
import type { Cue, VocabData } from './types'

/** 查词结果（后端 DictVO）：provider=vocab 为命中预生成词汇表，llm 为完整词典（音标/网络释义/例句），youdao/baidu 为翻译行 */
export interface DictSense {
  pos: string
  def: string
}

export interface DictWebSense {
  key: string
  def: string
}

/** 词形变化（仅本地词典来源，展开「更多释义」时展示） */
export interface DictWordForm {
  label: string
  word: string
}

export interface DictResult {
  provider: 'dict' | 'vocab' | 'llm' | 'youdao' | 'baidu'
  word: string
  /** 还原后的原形（如 meaning→mean），为空表示与查询词相同 */
  lemma: string
  uk: string
  us: string
  senses: DictSense[]
  web: DictWebSense[]
  example: { en: string; zh: string } | null
  /** 词形变化（仅本地词典来源） */
  forms?: DictWordForm[]
  /** 释义来源：词典名（本地词典）/模型名（大模型生成）/平台名，展示在查词窗与生词本 */
  source: string | null
}

/** 查词：taskId 传入时优先命中该视频的预生成词汇表（快且释义固定），未命中再走设置所选来源；
 *  lang=任务语言（#38 日语试点：ja 时汉字词走日汉词典，拉丁词仍走英文词典） */
export const lookupWord = (word: string, context?: string, taskId?: number, lang?: string | null) =>
  http.post<DictResult>('/learn/lookup', {
    word,
    context: context || undefined,
    taskId: taskId || undefined,
    lang: lang || undefined,
  })

/** AB 复读历史条目（tStart/tEnd 单位秒） */
export interface AbHistoryVO {
  id: number
  taskId: number
  tStart: number
  tEnd: number
  createdAt: string
}

export const listAbHistory = (taskId: number) => http.get<AbHistoryVO[]>('/learn/ab', { params: { taskId } })

export const saveAbHistory = (taskId: number, start: number, end: number) =>
  http.post<AbHistoryVO>('/learn/ab', { taskId, start, end })

export const deleteAbHistory = (id: number) => http.delete<void>(`/learn/ab/${id}`)

/* ================= 语言学习模式：句子收藏 / 句子笔记 / AI 讲解 / 生词本 / 视频词汇表 ================= */

/** 句子收藏行（sentIdx=分句后句子首条 cue 下标） */
export interface SentFavVO {
  sentIdx: number
  createdAt: string
}

/** 句子笔记行 */
export interface SentNoteVO {
  sentIdx: number
  content: string
  updatedAt: string
}

/** 收藏/取消收藏句子（幂等切换），返回切换后的收藏状态 */
export const toggleSentFav = (taskId: number, sentIdx: number) =>
  http.post<boolean>('/learn/sent/fav', { taskId, sentIdx })

export const listSentFavs = (taskId: number) => http.get<SentFavVO[]>('/learn/sent/favs', { params: { taskId } })

export const listSentNotes = (taskId: number) => http.get<SentNoteVO[]>('/learn/sent/notes', { params: { taskId } })

/** 保存句子笔记（content 空白 = 删除该句笔记）；返回 null 表示已删除 */
export const saveSentNote = (taskId: number, sentIdx: number, content: string) =>
  http.put<SentNoteVO | null>('/learn/sent/note', { taskId, sentIdx, content })

/** AI 讲解多轮历史 */
export interface ExplainTurn {
  q: string
  a: string
}

/** AI 讲解：sentences=要讲解的句子（一/多句，按顺序编号），返回 Markdown 文本。
 *  深度思考型模型单次讲解可能远超默认 120s（实测 150s+），单独放宽到 5 分钟。 */
export const explainSentence = (
  taskId: number,
  payload: { sentences?: string[]; question?: string; history?: ExplainTurn[] },
) => http.post<string>('/learn/sent/explain', { taskId, ...payload }, { timeout: 300_000 })

/** 首页「笔记」聚合行（以视频为单位统计字幕笔记数+句收藏数；仅收藏无笔记的视频也返回） */
export interface NoteSummaryVO {
  taskId: number
  title: string | null
  coverUrl: string | null
  noteCount: number
  favCount: number
  /** 分组/分类/棋盘序号/创建时间：笔记页复用工作台同套管理（分类筛选/分组导航/自定义排序/拖拽落位换算）
   *  ★2026-12-06 分组隔离：笔记页改用下面 notesGroupId / notesBoardOrder（与工作台独立）；groupId/boardOrder 保留兼容 */
  groupId: number | null
  categoryId: number | null
  boardOrder: number | null
  /** 笔记页分组归属（独立于工作台 groupId） */
  notesGroupId: number | null
  /** 笔记页层内顺序（独立于工作台 boardOrder） */
  notesBoardOrder: number | null
  createdAt: string
  lastNoteAt: string
  /** 素材期号（2026-11-16 买家侧「按期号排序」；null=未编期号） */
  issueNo: string | null
  /** 是否有非空随手笔记（2026-12-15：随记也把视频带进笔记页） */
  hasQuickNote?: boolean
}

export const listNoteSummaries = () => http.get<NoteSummaryVO[]>('/learn/notes/summary')

/** 生词本行（多本管理；selected=当前收词本，preview=封面预览词，boardOrder=封面拖拽顺序） */
export interface WordbookVO {
  id: number
  name: string
  selected: boolean
  wordCount: number
  preview: string[]
  boardOrder: number
  createdAt: string
}

export const listWordbooks = () => http.get<WordbookVO[]>('/learn/wordbooks')

export const createWordbook = (name: string) => http.post<WordbookVO>('/learn/wordbooks', { name })

export const renameWordbook = (id: number, name: string) =>
  http.put<WordbookVO>(`/learn/wordbooks/${id}`, { name })

/** 删除生词本（连同本内生词）；删的是当前收词本时后端自动选中排序第一的剩余本 */
export const deleteWordbook = (id: number) => http.delete<void>(`/learn/wordbooks/${id}`)

/** 选为当前收词本（查词收藏的生词进这本） */
export const selectWordbook = (id: number) => http.post<void>(`/learn/wordbooks/${id}/select`)

/** 封面拖拽排序：ids=按新顺序排列的全部生词本 id */
export const saveWordbookOrder = (ids: number[]) => http.put<void>('/learn/wordbooks/order', { items: ids })

/** 生词本行（bookId=所属生词本；taskTitle=来源视频标题，视频已删除为 null） */
export interface WordVO {
  bookId: number
  id: number
  word: string
  lemma: string | null
  uk: string | null
  us: string | null
  definition: string | null
  /** 释义来源：词典名（本地词典）或大模型模型名 */
  source: string | null
  taskId: number | null
  taskTitle: string | null
  createdAt: string
}

export const saveWord = (payload: {
  word: string
  lemma?: string
  uk?: string
  us?: string
  definition?: string
  taskId?: number
  source?: string
}) => http.post<WordVO>('/learn/words', payload)

/** 生词列表：opts.current=只看当前收词本（查词收藏去重），opts.bookId=只看指定本，都缺省=跨全部生词本 */
export const listWords = (query?: string, opts?: { bookId?: number; current?: boolean }) => {
  const params: Record<string, unknown> = {}
  if (query) params.query = query
  if (opts?.bookId != null) params.bookId = opts.bookId
  if (opts?.current) params.current = true
  return http.get<WordVO[]>('/learn/words', { params })
}

export const deleteWord = (id: number) => http.delete<void>(`/learn/words/${id}`)

/** 视频预生成词汇表（未生成/非英文视频返回 null） */
export const getVocab = (taskId: number) => http.get<VocabData | null>('/learn/vocab', { params: { taskId } })

/* ================= 双语字幕译文 ================= */

/** 字幕译文状态：videoLang=视频语言（文稿检测），zh/en=该语言整表译文（null=未翻译），translating*=翻译中 */
export interface SubtitleI18nVO {
  videoLang: 'zh' | 'en' | 'ja' | 'ko' | null
  zh: Cue[] | null
  en: Cue[] | null
  translatingZh: boolean
  translatingEn: boolean
  error: string | null
}

export const getSubtitleI18n = (taskId: number) =>
  http.get<SubtitleI18nVO>('/learn/subtitle-i18n', { params: { taskId } })

/** 发起字幕译文翻译（异步幂等；轮询 getSubtitleI18n 取进度与结果） */
export const translateSubtitle = (taskId: number, lang: 'zh' | 'en') =>
  http.post<void>('/learn/subtitle-i18n', { taskId, lang })

/** 保存人工编辑后的字幕译文（该语言整表覆盖；翻译进行中后端会拒绝） */
export const saveSubtitleI18n = (taskId: number, lang: 'zh' | 'en', cues: Cue[]) =>
  http.put<void>('/learn/subtitle-i18n', { taskId, lang, cues })

/** 字幕编辑保存：整表回写 cues.json 与 subtitle.srt */
export const saveCues = (taskId: number, cues: { s: number; e: number; t: string }[]) =>
  http.put<void>(`/tasks/${taskId}/cues`, { cues })

/* ================= 词典库（学习模式） ================= */

export interface DictLibraryVO {
  id: number
  name: string
  kind: 'builtin' | 'custom' | 'llm'
  wordCount: number
  enabled: boolean
  isDefault: boolean
  status: 'building' | 'ready' | 'error'
  errorMsg: string | null
}

export const listDicts = () => http.get<DictLibraryVO[]>('/learn/dicts')

/** 下载内置词典（ECDICT，MIT 可商用）并导入：异步，轮询 listDicts 看 status */
export const downloadBuiltinDict = () => http.post<DictLibraryVO>('/learn/dicts/builtin')

/** 生成 LLM 英汉词典（当前大模型为缺音标单词补齐英美音标）：异步，轮询 listDicts 看进度 */
export const generateLlmDict = () => http.post<DictLibraryVO>('/learn/dicts/llm')

/** 上传自定义词典 CSV（ECDICT 兼容表头或 word,phonetic,translation 三列） */
export const uploadDict = (file: File, name?: string) => {
  const fd = new FormData()
  fd.append('file', file)
  if (name) fd.append('name', name)
  return http.post<DictLibraryVO>('/learn/dicts/upload', fd)
}

export const setDictEnabled = (id: number, enabled: boolean) =>
  http.put<void>(`/learn/dicts/${id}/enabled`, { enabled })

export const setDictDefault = (id: number) => http.put<void>(`/learn/dicts/${id}/default`)

export const deleteDict = (id: number) => http.delete<void>(`/learn/dicts/${id}`)

// ================= 整句 IPA（P1：句卡下方音标行） =================

/** 一行 IPA（生成端逐 cue 产出，s=cue 开始秒，text=逐词音标斜杠包裹空格分隔；缺词省略不硬拼） */
export interface IpaLine {
  s: number
  text: string
}

export interface IpaVO {
  ipa: IpaLine[] | null
}

/** 整句 IPA（后端首访同步生成并缓存 ipa.json；试看模式返回 null） */
export const fetchIpa = (taskId: number) => http.get<IpaVO | null>(`/learn/ipa?taskId=${taskId}`)
