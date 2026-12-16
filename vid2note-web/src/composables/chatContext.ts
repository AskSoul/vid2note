/**
 * 全局 AI 助手页面上下文白名单（2026-11-16 一期，管理员专属）：
 * 页面主动注册上下文提供者/seek 处理器，AI 助手组件按需取用。
 * 白名单允许三个页面：播放器笔记页（note=标题/时长/总结/文稿）、数据分析页（analytics=聚合数字 JSON）、
 * 工作台（workbench=当前显示的任务卡摘要+计数，2026-11-21 用户需求）；
 * 其余页面不注册 = context=null = 纯 AI 聊天。任何页面禁止把账号列表/兑换码/其他用户 PII 送进对话。
 */
import { ref } from 'vue'
import { tsTokenRe } from '@/utils/timestamp'

export type ChatPageContext = {
  page: 'note' | 'analytics' | 'workbench'
  data: Record<string, unknown>
}

type ContextProvider = () => ChatPageContext | null
type SeekHandler = (t: number) => void

let provider: ContextProvider | null = null
let seekHandler: SeekHandler | null = null

/**
 * 上下文注入字符预算（2026-11-18 文稿全量注入）：后端 ChatConfig 按豁免档下发（96k/普通 16k），
 * AiAssistant 载入 config 时写入；播放器 noteCtxProvider 据此给文稿分预算（后端仍按档位封顶兜底）。
 */
export const chatCtxBudget = ref(16000)

export function registerChatContext(p: ContextProvider): void {
  provider = p
}
export function unregisterChatContext(p: ContextProvider): void {
  if (provider === p) provider = null
}
export function getChatContext(): ChatPageContext | null {
  try {
    return provider?.() ?? null
  } catch {
    return null
  }
}

export function registerChatSeek(h: SeekHandler): void {
  seekHandler = h
}
export function unregisterChatSeek(h: SeekHandler): void {
  if (seekHandler === h) seekHandler = null
}
/** AI 回复中的时间戳胶囊点击 → 当前页面 seek（播放器页注册了才有响应） */
export function chatSeek(t: number): void {
  try {
    seekHandler?.(t)
  } catch {
    /* ignore */
  }
}

/**
 * 播放器真全屏时的挂载宿主（fixed 元素在 top layer 外不可见，参照全屏查词 WordPopup a517912）：
 * Player 在进入/退出真全屏时写入/清空（paneEl），AI 助手 Teleport 到它；null=普通页面挂 body。
 */
export const chatHostEl = ref<HTMLElement | null>(null)

/** 秒 → mm:ss / h:mm:ss（文稿行前缀与胶囊解析同口径） */
export function fmtChatTs(sec: number): string {
  const s = Math.max(0, Math.floor(sec))
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const r = s % 60
  const p2 = (n: number) => String(n).padStart(2, '0')
  return h > 0 ? `${h}:${p2(m)}:${p2(r)}` : `${m}:${p2(r)}`
}

/** 【mm:ss】/[mm:ss]/[h:mm:ss] → 秒（AI 回复胶囊解析） */
export function parseChatTs(s: string): number {
  const parts = s.split(':').map(Number)
  if (parts.some((n) => !Number.isFinite(n))) return NaN
  return parts.length === 3 ? parts[0] * 3600 + parts[1] * 60 + parts[2] : parts[0] * 60 + parts[1]
}

/** 聊天正文时间戳（AI 按约束输出【mm:ss】；兼容半角括号），渲染为可点胶囊用。
 *  #41（2026-11-30 用户拍板 A 方案）：兼容区间【m:ss-m:ss】/【m:ss~m:ss】（分隔符 - ~ ～ – —，
 *  模型常无视单点约束输出区间，此前不匹配=死文本不可点）——第二捕获组为区间终点，胶囊显示完整区间、
 *  点击取起点 seek（AiAssistant.mdOf 消费） */
export const CHAT_TS_TOKEN = tsTokenRe() // #56 单一真源（utils/timestamp，双括号+区间）
