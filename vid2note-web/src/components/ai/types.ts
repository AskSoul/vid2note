export interface ConfirmField {
  label: string
  value: string
}
/** 2026-12-20 工作过程时间线项：思考段与检索/工具记录按发生顺序穿插；每项可单独收起展开 */
export interface WorkItem {
  /** 结构化工具事件 id（后端 tool 事件 running/done 按它更新同一条） */
  id?: string
  kind: 'reasoning' | 'tool'
  /** reasoning=思考原文；tool=工具名/标签（结构化事件为 label，旧 delta tool 为原始文案） */
  text: string
  /** 结构化工具名（query_tasks/get_task_note/get_transcript/...）；旧 delta tool 为空 */
  tool?: string
  /** 参数摘要（如「关键词:实习 · 范围:全库」） */
  detail?: string
  /** 工具返回结果（任务列表/任务内容/文稿段等，展开查看） */
  result?: string
  /** 结果摘要（如「命中 15 条」「任务 988913 总结」） */
  summary?: string
  status?: 'running' | 'done' | 'failed'
  /** 单项收起/展开态：reasoning 默认展开，tool 结果默认收起 */
  expanded?: boolean
}
/** #93：写操作确认卡片（变更前确认/自主模式高风险操作时由后端 confirm 事件下发；仅内存态不落盘） */
export interface ConfirmCard {
  id: string
  tool: string
  title: string
  summary: string
  risk: string
  fields: ConfirmField[]
  status: 'pending' | 'running' | 'approved' | 'rejected' | 'expired' | 'done' | 'failed'
  resultText?: string
}

export interface ChatMsg {
  role: 'user' | 'assistant'
  content: string
  reasoning?: string
  error?: string | null
  /** 软错误（空回复/流中断）：队列不因它暂停 */
  softError?: boolean
  /** 用户消息图片（dataURL，仅本会话内存；localStorage 历史不存——刷新后仅文字+占位） */
  images?: string[]
  /** 用户消息附件（抽取后只留元信息展示；文本已并入 content） */
  attachments?: { name: string; chars: number }[]
  /** #23 工具检索中间态（「正在检索文稿 x~y」；仅流式过程展示，历史不落盘） */
  toolNotes?: string[]
  /** #65 哨兵协议写入的记忆（「已记住」胶囊；可点撤销） */
  memos?: { id: number; scope: string; title: string }[]
  /** #83（2026-12-11）跨设备合并：服务端存档消息 id（服务端恢复后回填，用于去重与清空墓碑判定） */
  sid?: number
  /** #83：客户端消息幂等键——archive 网络重试/跨设备补传不写重；localStorage 持久化 */
  cmid?: string
  /** 2026-12-11：引导消息（guide 模式 / 队列条「立即」）——已进入会话，会中断当前回复并作为下一轮立即发送；
   *  标记保留到本轮引导回复生成结束（界面显示「引导中」）。排队等待的消息不在此列，见 QueueItem */
  steer?: boolean
  /** #93：写操作确认卡片（流式期间由 confirm 事件生成） */
  confirms?: ConfirmCard[]
  /** 2026-12-20 工作过程时间线（思考段与检索记录穿插；结构化 tool 事件带结果） */
  work?: WorkItem[]
  /** 2026-12-22：AI 回复完成时间（毫秒时间戳；悬浮消息时在底部操作行显示，localStorage 持久化，服务端历史回退用 createdAt） */
  doneAt?: number
}


export interface HistoryEntry {
  /** 线程键：任务键 或 任务键#t-xxx */
  pageKey: string
  title: string | null
  updatedAt: string | null
  /** 2026-12-18：服务端补的 note:<taskId> 视频标题（优先于「笔记 #id」展示） */
  sourceTitle?: string | null
}
export interface HistoryGroup {
  baseKey: string
  label: string
  updatedAt: number
  items: HistoryEntry[]
}

/** 可选对话模型（供应商多模型：列全部供应商下的大模型） */
export interface ChatModelOption {
  id: number
  providerId: number
  providerName: string
  providerPreset: string
  model: string
  vision: boolean
  webSearch: boolean
  /** 2026-12-22 A+C：模型可用状态（null=未检测；服务端 10 分钟缓存 + 配额耗尽冷却 + 跨设备） */
  healthOk: boolean | null
  healthMsg: string
  healthCheckedAt: number | null
  healthRetryAt: number | null
  checking: boolean
}
export type ModelHealthState = 'ok' | 'fail' | 'unknown' | 'checking'
export interface ChatProviderGroup {
  providerId: number
  providerName: string
  providerPreset: string
  models: ChatModelOption[]
}
export type ThinkingDepth = 'off' | 'low' | 'high' | 'max'

export interface Session {
  /** 线程键：任务键（默认会话/兼容存量）或 任务键#t-xxx（新建会话） */
  key: string
  /** 所属任务键（路由页/视频任务），缺省由 key 按 # 截取 */
  baseKey?: string
  updatedAt: number
  msgs: ChatMsg[]
}

export interface PendAttach {
  kind: 'image' | 'doc'
  name: string
  /** 图片 dataURL */
  dataUrl?: string
  /** 文档抽取文本 */
  text?: string
  chars?: number
}
