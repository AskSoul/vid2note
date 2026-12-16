<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Bottom, ChatDotRound, Close, Cpu, Delete, DocumentCopy, EditPen, Loading, Microphone, Picture, Paperclip, Promotion, QuestionFilled, RefreshLeft, Search, RefreshRight, CollectionTag, Top, Warning } from '@element-plus/icons-vue'
import { renderMd } from '@/utils/markdown'
import { stripTsTokens } from '@/utils/timestamp'
import { fetchAiChatConfig, type AiChatConfig } from '@/api/aiChat'
import { listProviders } from '@/api/providers'
import type { ProviderVO } from '@/api/types'
import { useAuthStore } from '@/stores/auth'
import { uiPrefs } from '@/stores/uiPrefs'
import { useDevice } from '@/composables/useDevice'
import { aiPanelOpen } from '@/stores/aiPanel'
import {
  CHAT_TS_TOKEN,
  chatCtxBudget,
  chatHostEl,
  chatSeek,
  getChatContext,
  parseChatTs,
  type ChatPageContext,
} from '@/composables/chatContext'

/**
 * 全局 AI 助手（2026-11-16 一期，仅 ADMIN 渲染——端点 /api/admin/** 双保险）：
 * 悬浮球 → 聊天面板（思考模式/联网搜索两开关，localStorage 记忆；会话按页面隔离——每路由页独立、LRU 8 页持久化，笔记页按任务隔离）。
 * 流式=POST + fetch ReadableStream 解析 SSE（delta{content|reasoning}/done/error）；思考模式分层渲染可折叠思考区。
 * 上下文白名单：播放器页（note）/数据分析页（analytics）/工作台（workbench）自动注入页面数据做针对性问答，其余页面纯聊天；
 * 回复中的【mm:ss】与区间【m:ss-m:ss】（#41，2026-11-30）由 chatContext.ts 解析成胶囊，点击经 chatSeek 跳播放器对应位置（区间=起点）。
 * 播放器真全屏时 Teleport 进视频面板（fixed 元素在 top layer 外不可见，参照全屏查词 a517912）。
 */

interface ChatMsg {
  role: 'user' | 'assistant'
  content: string
  reasoning?: string
  error?: string | null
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
}

const auth = useAuthStore()
const { isNarrow } = useDevice()

const open = ref(false)
// #61（2026-12-04）：开合状态同步到共享模块，播放器据此暂停/恢复视频
watch(open, (v) => { aiPanelOpen.value = v }, { immediate: true })
const input = ref('')
/**
 * 聊天输入框 ref（2026-12-07 用户需求「打开 AI 助手聊天窗口后，输入框要获得键盘焦点」）。
 * 打开面板后聚焦它，用户可以立刻打字，不用先点一下输入框。
 */
const inputEl = ref<HTMLTextAreaElement | null>(null)
const streaming = ref(false)
const listEl = ref<HTMLElement | null>(null)
const thinkExpanded = reactive(new Set<number>())

/* ---------- 开关（localStorage 持久化；联网搜索置灰原因也持久化，禁止哑开关） ---------- */
const thinkOn = ref(localStorage.getItem('v2n_ai_thinking') !== '0')
const webOn = ref(localStorage.getItem('v2n_ai_web') === '1')
const webOffReason = ref(localStorage.getItem('v2n_ai_web_off') || '')
/** 二期：按当前生效卡 flavor 预置开关能力（GET /api/ai-chat/config；报错置灰兜底保留） */
const chatCfg = ref<AiChatConfig | null>(null)
const thinkOffReason = computed(() => {
  if (!chatCfg.value) return ''
  if (!chatCfg.value.thinkingSupported) {
    return chatCfg.value.flavor === 'OPENAI_GENERIC'
      ? '当前卡为通用 OpenAI 兼容接口，无标准思考参数'
      : '当前模型不支持思考开关'
  }
  if (chatCfg.value.thinkingFixedOn) return '该模型思考恒开（如 GLM-5.3），不能关闭'
  return ''
})
const webOffPre = computed(() => {
  if (!chatCfg.value) return ''
  return chatCfg.value.webSearchSupported
    ? ''
    : '当前供应商卡/模型不支持联网搜索（按各家当期文档判定），已关闭该开关'
})
const visionOffReason = computed(() => {
  if (!chatCfg.value) return ''
  return chatCfg.value.visionSupported ? '' : '当前模型不支持图片输入，已禁用图片上传'
})
/* ---------- ★2026-12-08 #8③ 语音输入：🎤 录一段 → 后端用已配置的 ASR 卡转文字 → 填进输入框 ----------
 * 只用浏览器原生 MediaRecorder（不引第三方库）：Chrome/Edge/Firefox/Safari 14+ 都支持；
 * 录出的 blob 格式各浏览器不同（webm/ogg/mp4），后端按内容嗅探，扩展名只影响临时文件名。
 * 转写在服务端做（复用 设置→语音识别 里已配的云 ASR 卡），前端不直接碰 ASR key。 */
const voiceRec = ref<MediaRecorder | null>(null)
const voiceOn = ref(false)
const voiceBusy = ref(false)
const voiceErr = ref('')
/** 录音计时（超过上限自动停，避免用户录太久） */
const voiceSec = ref(0)
let voiceTimer: number | undefined
let voiceChunks: BlobPart[] = []
/** 单次录音上限（秒）：与后端 8MB 上限对齐，webm/opus 约 32kbps → 8MB≈33分钟，这里按用户体验收紧到 120s */
const VOICE_MAX_SEC = 120

function fmtVoiceSec(n: number): string {
  const m = Math.floor(n / 60)
  const ss = String(n % 60).padStart(2, '0')
  return `${m}:${ss}`
}

function stopVoiceTimer() {
  if (voiceTimer) window.clearInterval(voiceTimer)
  voiceTimer = undefined
}

/** 开始录音（首次会弹麦克风授权） */
async function startVoice() {
  if (voiceOn.value || voiceBusy.value) return
  voiceErr.value = ''
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    voiceErr.value = '当前浏览器不支持录音（需 HTTPS 或 localhost 环境）'
    return
  }
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: true })
    // 优先 webm/opus（Chrome/Edge 体积小）；Safari 只支持 mp4，交给浏览器自己挑
    const mime = MediaRecorder.isTypeSupported('audio/webm;codecs=opus')
      ? 'audio/webm;codecs=opus'
      : MediaRecorder.isTypeSupported('audio/webm')
        ? 'audio/webm'
        : ''
    const rec = mime ? new MediaRecorder(stream, { mimeType: mime }) : new MediaRecorder(stream)
    voiceChunks = []
    rec.ondataavailable = (e) => {
      if (e.data && e.data.size > 0) voiceChunks.push(e.data)
    }
    rec.onstop = () => {
      // 录音结束：释放麦克风（不释放会一直亮着录音指示灯）
      stream.getTracks().forEach((t) => t.stop())
      void uploadVoice(rec.mimeType || 'audio/webm')
    }
    rec.start()
    voiceRec.value = rec
    voiceOn.value = true
    voiceSec.value = 0
    stopVoiceTimer()
    voiceTimer = window.setInterval(() => {
      voiceSec.value += 1
      if (voiceSec.value >= VOICE_MAX_SEC) endVoice() // 到上限自动收尾并转写
    }, 1000)
  } catch (e) {
    const name = (e as DOMException)?.name
    voiceErr.value =
      name === 'NotAllowedError'
        ? '麦克风权限被拒绝（点浏览器地址栏的锁图标可重新授权）'
        : name === 'NotFoundError'
          ? '没有检测到麦克风设备'
          : '无法开始录音：' + ((e as Error)?.message || '未知错误')
  }
}

/** 停止录音（自动触发上传转写） */
function endVoice() {
  stopVoiceTimer()
  const rec = voiceRec.value
  voiceRec.value = null
  voiceOn.value = false
  if (rec && rec.state !== 'inactive') rec.stop()
}

/** 上传转写：把音频贴到输入框光标处（不清空用户已输入的内容） */
async function uploadVoice(mimeType: string) {
  if (!voiceChunks.length) return
  voiceBusy.value = true
  try {
    const blob = new Blob(voiceChunks, { type: mimeType })
    const ext = mimeType.includes('mp4') ? 'mp4' : mimeType.includes('ogg') ? 'ogg' : 'webm'
    const fd = new FormData()
    fd.append('file', blob, `voice.${ext}`)
    const resp = await fetch('/api/ai/voice/transcribe', {
      method: 'POST',
      body: fd,
    })
    const j = (await resp.json()) as { code?: number; msg?: string; data?: { text?: string } }
    if (j.code !== 0) {
      voiceErr.value = j.msg || '语音识别失败'
      return
    }
    const text = (j.data?.text || '').trim()
    if (!text) {
      voiceErr.value = '没听清内容，请重录一次'
      return
    }
    // 追加到输入框（保留原有文字，中间补空格）
    input.value = input.value ? `${input.value.trimEnd()} ${text}` : text
  } catch (e) {
    voiceErr.value = '语音识别请求失败：' + ((e as Error)?.message || '网络错误')
  } finally {
    voiceBusy.value = false
    voiceChunks = []
  }
}

/* ---------- ★2026-12-08 #6④ 对话模型可选卡：面板内切换本次对话用哪张 LLM 卡 ----------
 * 原实现固定用「对话专用卡 KIND_CHAT → 回退大模型启用卡」，想换模型只能去设置里改启用卡。
 * 现在面板顶部给一个下拉，选择持久化到 localStorage（v2n_ai_provider），随请求 providerId 下发。
 * 切卡后要重拉 config：不同卡的 thinking/联网/视觉支持面不同，不重取会留下哑开关。 */
const PROVIDER_KEY = 'v2n_ai_provider'
const chatProviders = ref<ProviderVO[]>([])
/** 当前选中的卡 id（null=跟随默认口径，即对话专用卡/大模型启用卡） */
const pickedProviderId = ref<number | null>(Number(localStorage.getItem(PROVIDER_KEY)) || null)
/** 当前实际生效的卡名（服务端回传，可能与 pickedProviderId 不同——指定的卡失效时会回退） */
const activeProviderName = computed(() => chatCfg.value?.providerName || chatCfg.value?.model || '默认模型')

async function loadChatProviders() {
  try {
    // 只取大模型类（对话卡本身也是 llm 语义；不列 chat 专用槽，避免同一张卡出现两次）
    const list = await listProviders('llm')
    chatProviders.value = list.filter((p) => p.enabled)
  } catch {
    chatProviders.value = [] // 拉取失败=不显示切换入口（不影响对话）
  }
}

/** 切卡：写偏好 → 重拉能力配置（开关置灰状态跟随新卡） */
async function onPickProvider(id: number | null) {
  pickedProviderId.value = id
  try {
    if (id) localStorage.setItem(PROVIDER_KEY, String(id))
    else localStorage.removeItem(PROVIDER_KEY)
  } catch { /* ignore */ }
  await loadConfig()
  if (pickedProviderId.value && chatCfg.value?.providerId !== pickedProviderId.value) {
    // 服务端回退说明该卡已不可用（被删/停用）→ 清掉本地偏好，回到跟随默认
    pickedProviderId.value = null
    try { localStorage.removeItem(PROVIDER_KEY) } catch { /* ignore */ }
  }
}

async function loadConfig() {
  try {
    chatCfg.value = await fetchAiChatConfig(pickedProviderId.value)
    // 上下文档位下发（2026-11-18 文稿全量注入）：页面上下文提供者（Player noteCtxProvider）读此预算分配注入量
    chatCtxBudget.value = chatCfg.value.ctxBudget ?? 16000
    // 联网置灰一律以 config（当前生效卡真能力）为准（2026-11-16 修复：一期把报错原因持久化到
    // localStorage 后无自愈路径——换卡/升级后旧报错（如 tools 格式 422）一直挂着不消失）：
    // 支持则清掉历史遗留报错；不支持则用预置通用原因覆盖过时报错。报错置灰只在本会话内存生效。
    if (chatCfg.value.webSearchSupported) {
      if (webOffReason.value) webOffReason.value = ''
      localStorage.removeItem('v2n_ai_web_off')
    } else {
      if (webOn.value) webOn.value = false
      webOffReason.value = webOffPre.value || '当前供应商卡/模型不支持联网搜索'
      try {
        localStorage.setItem('v2n_ai_web_off', webOffReason.value)
      } catch { /* ignore */ }
    }
  } catch { /* 配置拉取失败=开关保持本地状态，报错兜底 */ }
}
watch([thinkOn, webOn], () => {
  try {
    localStorage.setItem('v2n_ai_thinking', thinkOn.value ? '1' : '0')
    localStorage.setItem('v2n_ai_web', webOn.value ? '1' : '0')
  } catch { /* ignore */ }
})

/* ---------- 会话按页面隔离（2026-11-16）：每个路由页独立会话，localStorage 持久化（LRU 上限 8 页） ---------- */
interface Session {
  key: string
  updatedAt: number
  msgs: ChatMsg[]
}
const SESSIONS_KEY = 'v2n_ai_sessions'
/** 主动清空过的页会话标记（2026-12-05）：清空后即使本地为空也不要再从服务端拉回旧消息。
 *  存 pageKey 列表；发新消息或重新 archive 时移除对应标记。 */
const CLEARED_KEY = 'v2n_ai_cleared_pages'
function clearedPages(): string[] {
  try {
    const v = JSON.parse(localStorage.getItem(CLEARED_KEY) ?? '[]')
    return Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string') : []
  } catch {
    return []
  }
}
function markCleared(pageKey: string) {
  try {
    const list = clearedPages()
    if (!list.includes(pageKey)) {
      list.push(pageKey)
      localStorage.setItem(CLEARED_KEY, JSON.stringify(list.slice(-20)))
    }
  } catch {
    /* ignore */
  }
}
function unmarkCleared(pageKey: string) {
  try {
    const list = clearedPages().filter((k) => k !== pageKey)
    localStorage.setItem(CLEARED_KEY, JSON.stringify(list))
  } catch {
    /* ignore */
  }
}
/** 旧版单会话键（2026-11-16 前仅一条全局历史）——恢复时迁移进当前页会话 */
const OLD_HISTORY_KEY = 'v2n_ai_history'
const MAX_SESSIONS = 8
const route = useRoute()
const sessions = reactive<Record<string, Session>>({})
const activeKey = ref('')
/** 旧版历史迁移暂存（恢复阶段读出，落到首个切进的页面会话） */
let migrated: ChatMsg[] | null = null

/** 当前页会话的消息数组（计算属性转发到底层响应式数组，模板自动解包） */
const msgs = computed<ChatMsg[]>(() => sessions[activeKey.value]?.msgs ?? [])
const activeLabel = computed(() => pageLabelOf(activeKey.value))

/** 会话键：笔记页按任务隔离（不同视频上下文不同），数据分析页签独立，其余按路由路径。
 *  #83（2026-12-11）：/home 与 /workbench 是同一个工作台，统一归一到 /workbench——
 *  否则两端停在不同入口时会话对不上（存量 /home 会话由后端启动迁移合并）。 */
function pageKeyOf(): string {
  if (route.path.startsWith('/player/')) return `note:${String(route.params.id ?? '')}`
  if (getChatContext()?.page === 'analytics') return 'analytics'
  return route.path === '/home' ? '/workbench' : route.path
}
function pageLabelOf(key: string): string {
  if (key.startsWith('note:')) return '笔记页'
  const map: Record<string, string> = {
    analytics: '数据分析',
    '/workbench': '工作台',
    '/home': '工作台',
    '/library': '素材库',
    '/admin': '管理后台',
    '/settings': '设置',
    '/history': '历史记录',
    '/notes': '笔记',
    '/vocab': '生词本',
    '/redeem': '兑换激活',
  }
  return map[key] || key
}
function ensureSession(key: string): Session {
  let s = sessions[key]
  if (!s) s = sessions[key] = { key, updatedAt: Date.now(), msgs: reactive<ChatMsg[]>([]) }
  return s
}
/** 切换页面会话（清编辑/思考展开态防索引错位；旧版历史迁移落到首个切进的业务页——登录页跳过，/login 会话用户不可见） */
function switchSession(key: string) {
  cancelEdit()
  // 排队消息编辑态随会话走（编辑的是某一页的排队项）：切页先退出并还原输入草稿，不触发调度——
  // 该页队列等切回来时由下方 drainPending 接着处理
  if (qEditId.value) finishQueueEdit(false)
  thinkExpanded.clear()
  activeKey.value = key
  const s = ensureSession(key)
  if (migrated?.length && key !== '/login') {
    s.msgs.push(...migrated)
    migrated = null
    persistSessions()
  }
  if (open.value) jumpToBottom()
  // #65 P1（2026-12-04）→ #83（2026-12-11）：切页时**始终**与服务端合并（不再只在本地为空时恢复）——
  // 另一台设备在该页问过的内容，切过来即可看到；本地新产生的消息先补传，再以服务端为准回填。
  // 2026-12-11：合并完成后再调度本页排队消息（避免同步替换 msgs 时与流式写入打架）
  if (key !== '/login') void syncFromServer(key).then(() => drainPending())
}

watch(pageKeyOf, (k) => {
  if (k && k !== activeKey.value) switchSession(k)
})

/* ==================== #83（2026-12-11）AI 会话跨设备互通（方案 A） ====================
 * 语义（用户 2026-12-09 拍板）：
 *  · 打开面板 / 切页时**始终**拉服务端与本地合并（服务端为准补缺），不做历史会话列表、不做实时推送；
 *  · 会话仍按页面隔离（note:<taskId> / 各路由页各一条），不做账号全局单会话；
 *  · archive 带 clientMsgId 幂等键：网络重试/跨设备补传不会把同一轮写两遍；
 *  · 清空语义：服务端保留 clearedSeq 墓碑，另一端刷新时丢弃清空前的本地旧消息，不复活；
 *  · 展示以服务端为准（恢复上限 200），localStorage 仍只做每页 40 条 / 8 页的离线首屏缓存。
 */
const SYNC_MIN_GAP_MS = 1000
const syncingKeys = new Set<string>()
/** 是否正在与云端同步（头部刷新按钮的转圈态；自动同步也会亮，代表真实网络活动） */
const syncing = ref(false)
const lastSyncAt = new Map<string, number>()

function genCmid(): string {
  try {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
      return 'c-' + crypto.randomUUID()
    }
  } catch {
    /* ignore */
  }
  return 'c-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10)
}

interface ServerSnapshot {
  messages: ChatMsg[]
  /** 清空墓碑：最近一次清空前的最大服务端消息 id；null=从未清空 */
  clearedSeq: number | null
}

/** 拉取某页服务端存档。失败（未登录/无网/接口异常）返回 null，调用方保持本地现状。 */
async function fetchServerSession(key: string): Promise<ServerSnapshot | null> {
  if (!key || key === '/login') return null
  try {
    const r = await fetch(`/api/ai-chat/sessions/messages?pageKey=${encodeURIComponent(key)}&limit=200`)
    const j = (await r.json()) as {
      code?: number
      data?: unknown
    }
    if (j.code !== 0) return null
    // 兼容旧后端（data=裸数组）与本版（data={messages, clearedSeq}）
    const obj = Array.isArray(j.data) ? null : (j.data as { messages?: unknown; clearedSeq?: unknown } | null)
    const raw = Array.isArray(j.data) ? j.data : (obj?.messages ?? null)
    if (!Array.isArray(raw)) return null
    type RawMsg = {
      id?: number
      role?: string
      content?: string | null
      reasoning?: string | null
      imageUrls?: string[]
      attachNames?: string[]
      clientMsgId?: string | null
    }
    const list: ChatMsg[] = (raw as RawMsg[])
      .filter((m) => m && (m.role === 'user' || m.role === 'assistant'))
      .map((m) => ({
        role: m.role === 'assistant' ? 'assistant' : 'user',
        content: m.content || '',
        reasoning: m.reasoning || undefined,
        images: m.imageUrls?.length ? m.imageUrls : undefined,
        attachments: m.attachNames?.length ? m.attachNames.map((n) => ({ name: n, chars: 0 })) : undefined,
        sid: typeof m.id === 'number' ? m.id : undefined,
        cmid: typeof m.clientMsgId === 'string' && m.clientMsgId ? m.clientMsgId : undefined,
      }))
    const clearedSeq = obj && typeof obj.clearedSeq === 'number' ? (obj.clearedSeq as number) : null
    return { messages: list, clearedSeq }
  } catch {
    return null
  }
}

/** 服务端消息匹配：优先 clientMsgId（跨设备稳定），其次服务端 id，最后 role+content 相邻顺序兜底 */
function matchServerIndex(m: ChatMsg, server: ChatMsg[], used: Set<number>): number {
  if (m.cmid) {
    const i = server.findIndex((x, idx) => !used.has(idx) && x.cmid === m.cmid)
    if (i >= 0) return i
  }
  if (m.sid != null) {
    const i = server.findIndex((x, idx) => !used.has(idx) && x.sid === m.sid)
    if (i >= 0) return i
  }
  return server.findIndex((x, idx) => !used.has(idx) && x.role === m.role && x.content === m.content)
}

/** 原始 archive（返回是否成功；#83 起每轮都带 clientMsgId，服务端按会话去重） */
async function archiveRaw(pageKey: string, msgsToSave: ChatMsg[]): Promise<boolean> {
  if (!pageKey || pageKey === '/login' || !msgsToSave.length) return false
  const payload = msgsToSave.map((m) => ({
    role: m.role,
    content: m.content || '',
    reasoning: m.reasoning || null,
    imageUrls: m.images || [],
    attachNames: (m.attachments || []).map((a) => a.name),
    clientMsgId: m.cmid || null,
  }))
  try {
    const r = await fetch('/api/ai-chat/sessions/archive', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pageKey, messages: payload }),
    })
    if (!r.ok) return false
    const j = (await r.json().catch(() => null)) as { code?: number } | null
    return j?.code === 0
  } catch {
    return false
  }
}

/** #65 P1（2026-12-04）：会话服务端存档——localStorage 仍是首屏来源（离线可用），
 *  每轮问答完成后异步补写服务端（跨设备续聊 / 换浏览器不丢 / 图片 URL 可回放）。失败静默降级本地。 */
function archiveMessages(pageKey: string, msgsToSave: ChatMsg[]) {
  if (!pageKey || pageKey === '/login' || !msgsToSave.length) return
  unmarkCleared(pageKey) // 有新内容入档 → 该页恢复可拉取
  for (const m of msgsToSave) if (!m.cmid) m.cmid = genCmid()
  persistSessions() // #83：新分配的 cmid 立即落盘，刷新后合并仍能按幂等键对齐
  void archiveRaw(pageKey, msgsToSave)
}

/**
 * 与服务端合并某页会话（#83 方案 A 的核心）。
 * 步骤：① 拉服务端快照（含清空墓碑）；② 本地「服务端没有」的消息先补传（幂等键去重）；
 * ③ 再拉一次以服务端全量为准替换本地（保留 service id 供后续比对）。
 * @param manual 手动点「从云端刷新」：跳过 1s 防抖并以提示反馈结果
 */
async function syncFromServer(key: string, manual = false): Promise<'merged' | 'empty' | 'fail'> {
  if (!key || key === '/login' || streaming.value) return 'fail'
  if (syncingKeys.has(key)) return 'fail'
  const now = Date.now()
  const last = lastSyncAt.get(key) || 0
  // 打开面板 + 切页可能同一瞬间双触发：1 秒内只同步一次（手动刷新不受限）
  if (!manual && now - last < SYNC_MIN_GAP_MS) return 'merged'
  syncingKeys.add(key)
  lastSyncAt.set(key, now)
  syncing.value = true
  try {
    const first = await fetchServerSession(key)
    if (!first) return 'fail'
    const s = ensureSession(key)

    // 本机刚清空但服务端还没删成功（如断网时 DELETE 失败）：先不拉回，否则清空操作会被「复活」
    if (clearedPages().includes(key)) {
      if (first.clearedSeq == null) return 'fail'
      unmarkCleared(key) // 服务端确认已清空 → 本地标记完成使命
    }

    // ① 对齐：已在服务端的本地消息不重复补传；服务端没有的先收集起来
    // 2026-12-11：待引导消息还没真正发送，不参与补传、也不被服务端回填挤掉（最后原样保留）。
    // 排队等待的消息不在 msgs 里（见 QueueItem），天然不受同步影响
    const pendingLocal = s.msgs.filter((m) => m.steer)
    const used = new Set<number>()
    const missing: ChatMsg[] = []
    for (const m of s.msgs) {
      if (m.steer) continue
      if (!m.content && !m.images?.length) continue // 空壳/报错气泡不参与
      const idx = matchServerIndex(m, first.messages, used)
      if (idx >= 0) {
        used.add(idx)
        continue
      }
      if (first.clearedSeq != null) {
        // 清空墓碑：清空前的本地消息（旧 sid/无 sid）不再补传，防止一端清空后另一端刷新复活
        if (m.sid != null && m.sid > first.clearedSeq) missing.push(m)
        continue
      }
      missing.push(m)
    }
    for (const m of missing) if (!m.cmid) m.cmid = genCmid()

    // ② 补传本地有、服务端没有的消息（离线期间产生的 / 换设备后新聊的）
    let finalMsgs = first.messages
    if (missing.length) {
      const ok = await archiveRaw(key, missing)
      const second = ok ? await fetchServerSession(key) : null
      // 补传后重整（拿到服务端 id）；刷新失败则先保留本地内容（下次同步按 cmid 对齐）
      if (second) finalMsgs = second.messages
      else finalMsgs = first.messages.concat(missing)
    }

    // ③ 同步过程中用户开始新一轮对话：不要覆盖（本轮结束后下一次同步会合回）
    if (streaming.value) {
      persistSessions()
      return 'fail'
    }
    s.msgs.splice(0, s.msgs.length, ...finalMsgs, ...pendingLocal)
    s.updatedAt = Date.now()
    persistSessions()
    if (open.value) jumpToBottom()
    return finalMsgs.length ? 'merged' : 'empty'
  } finally {
    syncingKeys.delete(key)
    syncing.value = false
  }
}

/** 手动「从云端刷新」（#83）：头部按钮；失败只提示不打断，已有本地内容不动 */
async function manualSync() {
  if (streaming.value) {
    ElMessage.info('回复生成中，完成后再刷新')
    return
  }
  const r = await syncFromServer(activeKey.value, true)
  if (r === 'merged') ElMessage.success('已从云端同步')
  else if (r === 'empty') ElMessage.info('云端暂无该页会话')
  else ElMessage.warning('云端同步失败，已保留本地会话')
}

/** #65 修复（2026-12-05）：删除会话时必须同步删服务端存档，否则刷新后 restoreFromServer 会把旧消息拉回来。
 *  clear=清空整页会话（DELETE /sessions?pageKey=；#83 起服务端保留 clearedSeq 墓碑）；
 *  单条删除=整页重写（DELETE 后重新 archive 剩余消息）。 */
async function deleteServerSession(pageKey: string) {
  if (!pageKey || pageKey === '/login') return
  try {
    await fetch(`/api/ai-chat/sessions?pageKey=${encodeURIComponent(pageKey)}`, {
      method: 'DELETE',
    })
  } catch {
    /* 服务端不可用：本地已清，下次进入可能被拉回——属可接受降级（无网时无法同步） */
  }
}

/** 删除后按当前本地消息重建服务端存档（单条删除用：先删整页再回写剩余） */
async function rebuildServerSession(pageKey: string, remaining: ChatMsg[]) {
  await deleteServerSession(pageKey)
  unmarkCleared(pageKey)
  if (remaining.length) archiveMessages(pageKey, remaining)
}

function persistSessions() {
  try {
    const list = Object.values(sessions)
      .filter((s) => s.msgs.length > 0) // 空会话不落盘（路由路过创建的壳不入存储）
      .sort((a, b) => b.updatedAt - a.updatedAt)
      .slice(0, MAX_SESSIONS)
      .map((s) => ({
        key: s.key,
        updatedAt: s.updatedAt,
        // 每页各存 40 条；图片不存 dataURL（带图消息存「[图片]」占位）；错误永不写入历史（瞬时化）
        // #83：sid/cmid 一并落盘——跨设备合并按 cmid 去重、清空墓碑按 sid 判定
        // 2026-12-11：待引导的消息还没真正发送，不落 localStorage（刷新即丢弃，避免出现无回复的悬空消息）；
        // 排队等待的消息不在 msgs 里，天然不落盘
        msgs: s.msgs.filter((m) => !m.steer).slice(-40).map((m) => ({
          role: m.role,
          content: ((m.content || '') + (m.images?.length ? (m.content ? '\n' : '') + '[图片]' : '')).slice(0, 8000),
          reasoning: (m.reasoning || '').slice(0, 2000) || undefined,
          sid: m.sid,
          cmid: m.cmid,
        })),
      }))
    localStorage.setItem(SESSIONS_KEY, JSON.stringify(list))
  } catch { /* ignore */ }
}
function restoreSessions() {
  try {
    const raw = localStorage.getItem(SESSIONS_KEY)
    if (raw) {
      for (const s of JSON.parse(raw) as Session[]) {
        if (s?.key && Array.isArray(s.msgs)) {
          // #83：历史 /home 会话归一到 /workbench（与工作台合并；顺序=home 在前、workbench 在后）
          const key = s.key === '/home' ? '/workbench' : s.key
          const msgs = s.msgs.filter((m) => m && (m.role === 'user' || m.role === 'assistant') && typeof m.content === 'string')
          const prev = sessions[key]
          sessions[key] = {
            key,
            updatedAt: Math.max(s.updatedAt || 0, prev?.updatedAt || 0),
            msgs: prev ? [...msgs, ...prev.msgs] : msgs,
          }
        }
      }
      return
    }
    const old = localStorage.getItem(OLD_HISTORY_KEY)
    if (old) {
      migrated = ((JSON.parse(old) as { msgs?: ChatMsg[] }).msgs ?? []).filter(
        (m) => m && (m.role === 'user' || m.role === 'assistant') && typeof m.content === 'string',
      )
      localStorage.removeItem(OLD_HISTORY_KEY)
    }
  } catch { /* ignore */ }
}
function clearHistory() {
  const key = activeKey.value
  // 正在编辑的就是本页排队项：先退出编辑态（还原输入草稿），再清队列
  if (qEditId.value && queue.value.some((x) => x.key === key && x.id === qEditId.value)) {
    finishQueueEdit(false)
  }
  const s = sessions[key]
  if (s) s.msgs.splice(0, s.msgs.length)
  // 2026-12-11：排队/待引导消息一并清掉（否则清空后它们还会自动发出去）
  queue.value = queue.value.filter((x) => x.key !== key)
  if (steerPending?.key === key) steerPending = null
  queuePaused.delete(key)
  cancelEdit()
  thinkExpanded.clear()
  persistSessions()
  // 2026-12-05 修复：同步删服务端存档（原来只清 localStorage，刷新后被 restoreFromServer 拉回）
  markCleared(key)
  void deleteServerSession(key)
  ElMessage.success('本页会话已清空')
}

/* ---------- 流式请求（POST + fetch ReadableStream 解析 SSE） ---------- */
function send() {
  // 排队消息编辑态：发送键 / Enter = 确认修改（写回队列，不新发消息）
  if (qEditId.value) {
    confirmQueueEdit()
    return
  }
  const text = input.value.trim()
  if (!text && !pendingAttaches.value.length) return
  // #57：取走待发送附件（图片→parts、文档→文本块并入正文）
  const atts = pendingAttaches.value.splice(0)
  input.value = ''
  // 2026-12-11：回复生成中允许继续发送——按设置排队或引导
  if (streaming.value) {
    // 引导槽位一次只容一条：已有一条待引导时，后续消息按排队处理（避免覆盖后永远不会发送）
    if (uiPrefs.aiStreamSendMode === 'guide' && !steerPending) {
      const msg = buildUserMsg(text, atts)
      msgs.value.push(msg)
      steerNow(msg)
    } else {
      queue.value.push({ id: genCmid(), key: activeKey.value, text, atts })
    }
    return
  }
  const userMsg = buildUserMsg(text, atts)
  msgs.value.push(userMsg)
  void streamReply(userMsg)
}

/** 文字 + 附件 → 用户消息（直接发送与排队消息出队共用）。#57：图片内存直传（仅当轮）、文档文本块并入正文 */
function buildUserMsg(text: string, atts: PendAttach[]): ChatMsg {
  const imgs = atts.filter((a) => a.kind === 'image').map((a) => a.dataUrl!)
  const docs = atts.filter((a) => a.kind === 'doc')
  let attBlock = ''
  const docMeta = docs.map((d) => ({ name: d.name, chars: d.chars || 0 }))
  if (docs.length) {
    attBlock += `

---
📎 附件：${docs.map((d) => `${d.name}（抽取 ${d.chars} 字）`).join('、')}（见下方引用块）
---

${docs.map((d) => `【${d.name}】\n${d.text}`).join('\n\n')}

---
附件引用结束
---`
  }
  return reactive<ChatMsg>({
    role: 'user',
    content: attBlock + text,
    images: imgs.length ? imgs : undefined,
    attachments: docMeta.length ? docMeta : undefined,
    // #83：幂等键——archive 重试/跨设备补传按它去重
    cmid: genCmid(),
  })
}

/** 需求 2026-12-05：流式中「停止」——AbortController 中断 fetch 流；userAborted 标记用于区分
 *  「用户主动停止」与「网络中断」，前者不报错、保留已收到内容 */
let streamAbort: AbortController | null = null
let userAborted = false

/* ---------- 回复生成中继续发送消息（2026-12-11 用户需求；同日按参考图优化为「队列条」）----------
 * 两种模式（设置→常规→AI 助手与订阅「回复中发送消息」，默认排队）：
 *  · queue（排队）：消息不进消息列表，进输入框上方的队列条等待；当前回复结束后按顺序逐条发送，每条都有完整回复。
 *    队列条每行可：立即（中断当前回复、这条作为下一轮）/ 编辑 / 删除 / 按住左侧把手拖动调整顺序。
 *  · guide（引导）：立即中断本轮回复（**已生成内容保留**），把新消息作为下一轮立即发送，
 *    模型能看到「已生成的部分回复 + 新指令」，从而按引导继续/调整。
 * 队列按会话 pageKey 归属：切到别的页面时该页队列暂存，切回来再继续（避免把回复写错会话）。
 * 队首正在编辑/被拖动时整个队列挂起——AI 回复完也不发，等它结束：取消=原样回队再发，确认=按新内容发。 */
interface QueueItem {
  /** 客户端 id（编辑/删除/拖拽按它定位） */
  id: string
  /** 所属会话 pageKey */
  key: string
  /** 用户输入的文字 */
  text: string
  /** 附件（图片 dataURL / 文档抽取文本）——编辑时可增删，真正发送时才并入消息 */
  atts: PendAttach[]
}
const queue = ref<QueueItem[]>([])
/** 当前页的排队消息（按发送顺序，队列条数据源） */
const curQueue = computed(() => queue.value.filter((x) => x.key === activeKey.value))
/** 队列暂停（#84/#85，2026-12-13）：pageKey → 原因。暂停期间该会话的排队消息原地等待、不自动发送：
 *  · failed（#84）：上一轮以「硬失败」收尾——一个字没吐出来就断了（连接失败 / 登录已过期 / 服务端错误事件）。
 *    这种故障多半还在，接着发只会把队列一条条烧成失败。「响应为空」「回复可能不完整」是单条回复的质量问题，不算。
 *  · stopped（#85）：用户手动点了「停止」。
 *  解除：点某条「立即」；或发一条新消息、那一轮正常结束后自动接着发后面的。 */
const queuePaused = reactive(new Map<string, 'failed' | 'stopped'>())
const curQueuePause = computed(() => queuePaused.get(activeKey.value))
const queuePauseTitle = computed(() =>
  curQueuePause.value === 'stopped'
    ? '已手动停止：排队消息不会自动发送。点某条的「立即」从这条开始继续；或直接发新消息'
    : '上一条回复没发出去（连接失败 / 登录过期）。为避免把后面的排队消息也发失败，先停在这里：点某条的「立即」重试继续；或直接发新消息',
)
/** 待引导消息（已进入会话、带 steer 标记）：被中断的回复收尾后由 drainPending 最先取出 */
let steerPending: { key: string; msg: ChatMsg } | null = null
/** 中断原因=引导（区别于用户点「停止」：不弹「已停止生成」错误气泡） */
let steerAbort = false

/** 回复中继续发送的行为提示（输入框占位/发送按钮 title 用） */
const streamSendHint = computed(() =>
  uiPrefs.aiStreamSendMode === 'guide'
    ? '回复生成中：发送将中断并引导当前回复'
    : '回复生成中：发送会排队，等当前回复结束后按顺序发送',
)
/** 输入框占位：编辑排队消息 / 空闲=原提示 / 回复中=当前模式说明（段落太窄，用短句） */
const inputPlaceholder = computed(() => {
  if (qEditId.value) return '修改这条排队消息…'
  if (!streaming.value) return '问点什么…（可直接粘贴图片）'
  return uiPrefs.aiStreamSendMode === 'guide' ? '回复中…发送将引导当前回复' : '回复中…发送会排队等待'
})
/** 队列因「队首在编辑」而挂起（AI 已空闲、队首就是正在编辑的这条）：编辑条上提示「编辑完成后发送」 */
const queueHeldByEdit = computed(
  () => !streaming.value && !!qEditId.value && curQueue.value[0]?.id === qEditId.value,
)
/** 发送键 title：编辑态=确认修改；回复中=当前模式说明；空闲=发送 */
const sendTitle = computed(() => {
  if (qEditId.value) return queueHeldByEdit.value ? '确认修改并发送' : '确认修改（写回队列）'
  return streaming.value ? streamSendHint.value : '发送'
})
/**
 * 发送键位只有一个键（2026-12-13 用户需求：原先回复中「停止」「发送」并排两个键，只留一个）：
 * AI 回复中且输入框没有内容（无文字、无附件）= 这个键是「停止」；输入框一有内容 / 不在回复中 = 换回「发送」
 * （回复中发送=排队或引导；编辑排队消息时输入框里是那条消息的文字，所以编辑态自然也是发送=确认修改）。
 */
const sendBtnIsStop = computed(
  () => streaming.value && !input.value.trim() && !pendingAttaches.value.length,
)

/** 引导：中断当前回复（已生成内容保留）并把 msg 作为下一轮立即发送 */
function steerNow(msg: ChatMsg) {
  msg.steer = true
  steerPending = { key: activeKey.value, msg }
  // steerAbort=true 时不弹「已停止生成」
  steerAbort = true
  userAborted = true
  try {
    streamAbort?.abort()
  } catch {
    /* ignore */
  }
}

/** 队列条「立即」：这条不等了——AI 回复中=中断当前回复（等同引导）作为下一轮发送；空闲=直接发送 */
function sendQueueNow(it: QueueItem) {
  const i = queue.value.findIndex((x) => x.id === it.id)
  if (i < 0) return
  // 上一条「立即」/引导还在收尾（引导槽位一次只容一条）：排到队首，紧接着发送
  if (streaming.value && steerPending?.key === it.key) {
    queue.value.splice(i, 1)
    const head = queue.value.findIndex((x) => x.key === it.key)
    queue.value.splice(head < 0 ? queue.value.length : head, 0, it)
    return
  }
  queue.value.splice(i, 1)
  queuePaused.delete(it.key) // 「立即」= 用户明确要继续：解除本会话的暂停，这条发完后后面的按顺序接着发
  const msg = buildUserMsg(it.text, it.atts)
  msgs.value.push(msg)
  if (streaming.value) steerNow(msg)
  else void streamReply(msg)
}

/** 队列条「删除」：这条不发了 */
function removeQueueItem(it: QueueItem) {
  const i = queue.value.findIndex((x) => x.id === it.id)
  if (i >= 0) queue.value.splice(i, 1)
}

/* ---------- 队列条「编辑」（复用主输入框，参照图：输入区顶部出现「正在编辑排队消息 · 取消」） ---------- */
/** 正在编辑的排队消息 id（null=非编辑态）。编辑期间：发送键 / Enter=确认，Esc /「取消」=原样回队 */
const qEditId = ref<string | null>(null)
/** 进入编辑前暂存的输入草稿（文字 + 附件），编辑结束后还原——不打断用户本来在打的内容 */
let qDraft: { text: string; atts: PendAttach[] } | null = null

function startQueueEdit(it: QueueItem) {
  if (qEditId.value === it.id) return
  // 已在编辑另一条：先把那条的修改写回队列（不丢已改内容），再编辑这条
  if (qEditId.value) {
    confirmQueueEdit()
    // 那条被改成空内容、确认被拒 → 仍停在原编辑；或这条刚被调度发出去 → 不再进入编辑
    if (qEditId.value || !queue.value.some((x) => x.id === it.id)) return
  }
  qDraft = { text: input.value, atts: pendingAttaches.value.splice(0) }
  qEditId.value = it.id
  input.value = it.text
  pendingAttaches.value = it.atts.map((a) => ({ ...a }))
  void nextTick(() => {
    const ta = inputEl.value
    if (!ta) return
    ta.focus({ preventScroll: true })
    ta.setSelectionRange(ta.value.length, ta.value.length)
  })
}

/** 确认修改：新文字/附件写回队列原位置（空内容拒绝），随后按队列顺序继续调度 */
function confirmQueueEdit() {
  const it = queue.value.find((x) => x.id === qEditId.value)
  const text = input.value.trim()
  if (!it) {
    finishQueueEdit(true)
    return
  }
  if (!text && !pendingAttaches.value.length) {
    ElMessage.warning('排队消息的内容不能为空')
    return
  }
  it.text = text
  it.atts = pendingAttaches.value.splice(0)
  finishQueueEdit(true)
}

/** 取消修改：丢弃改动，这条排队消息原样回到队列 */
function cancelQueueEdit() {
  finishQueueEdit(true)
}

/** 退出编辑态并还原输入草稿；drain=true 时 AI 空闲就接着发队首（队首仍在编辑/拖动中则继续等） */
function finishQueueEdit(drain: boolean) {
  qEditId.value = null
  if (qDraft) {
    input.value = qDraft.text
    pendingAttaches.value = qDraft.atts
    qDraft = null
  }
  void nextTick(() => inputEl.value?.focus({ preventScroll: true }))
  if (drain) drainPending()
}

/** 输入框 Esc：排队消息编辑态=取消编辑并原样回队（拦住 window 上的 Esc 关面板） */
function onInputEsc(e: KeyboardEvent) {
  if (!qEditId.value) return
  e.stopPropagation()
  e.preventDefault()
  cancelQueueEdit()
}

/* ---------- 队列条拖拽排序：按住左侧把手上下拖（Pointer 事件桌面/触屏通用，做法同设置页卡片排序） ---------- */
const queueEl = ref<HTMLElement | null>(null)
/** 拖动状态：id=被拖行、moved=已过起拖阈值、y=指针纵坐标、dy=被拖行位移、edge=贴边自动滚动方向 */
const qDrag = reactive({ id: null as string | null, moved: false, startY: 0, y: 0, dy: 0, edge: 0 })
let qDragRaf = 0
let qDragSettleT = 0
/** 让位行 → 回位动画的收尾定时器（行再次让位 / 松手 / 卸载时清掉内联样式） */
const qFlipping = new Map<HTMLElement, number>()

function qRowEls(): HTMLElement[] {
  return queueEl.value ? (Array.from(queueEl.value.querySelectorAll<HTMLElement>('.ai-q-row')) as HTMLElement[]) : []
}
function qFlipSettle() {
  for (const [r, t] of qFlipping) {
    window.clearTimeout(t)
    r.style.transition = ''
    r.style.transform = ''
  }
  qFlipping.clear()
}
/** 行的布局位置（列表可视区坐标系；不含 transform 与回位动画）——槽位判定与位移计算都用它，不受动画干扰 */
function qLayoutTop(row: HTMLElement): number {
  const el = queueEl.value
  return row.offsetTop - (el ? el.scrollTop : 0)
}
/** 被拖行贴住指针：位移 = 指针 Y − 该行槽位中心；钳在 ±44px 内，拖出列表可视区太多时行不至于被裁没 */
function qPlaceDragged() {
  const el = queueEl.value
  const row = qRowEls().find((r) => r.dataset.qid === qDrag.id)
  if (!el || !row) return
  const raw = qDrag.y - el.getBoundingClientRect().top - (qLayoutTop(row) + row.offsetHeight / 2)
  qDrag.dy = Math.max(-44, Math.min(44, raw))
}
/** 按指针位置把被拖行移到目标槽位（越过哪条的槽位中心就落到哪条之前）；其余行 FLIP 平滑让位 */
async function qDragApply() {
  const id = qDrag.id
  const el = queueEl.value
  if (!id || !el) return
  const list = curQueue.value.slice()
  const from = list.findIndex((x) => x.id === id)
  if (from < 0) return
  const listTop = el.getBoundingClientRect().top
  const rest = qRowEls().filter((r) => r.dataset.qid !== id)
  let to = rest.length
  for (let i = 0; i < rest.length; i++) {
    if (qDrag.y - listTop < qLayoutTop(rest[i]) + rest[i].offsetHeight / 2) {
      to = i
      break
    }
  }
  qPlaceDragged()
  if (to === from) return
  // FLIP 的 First：让位行此刻的视觉位置（可能还在上一段回位动画途中，rect 含位移，正好无缝续接）
  const before = new Map(rest.map((r) => [r.dataset.qid, r.getBoundingClientRect().top] as [string, number]))
  // 只动本页排队项之间的相对顺序：它们在 queue 里占的全局槽位不变，按新顺序回填
  // （queue 里可能混着别的页面的排队项，不能直接用本页下标去 splice 全局数组）
  const [it] = list.splice(from, 1)
  list.splice(to, 0, it)
  let k = 0
  for (let i = 0; i < queue.value.length; i++) {
    if (queue.value[i].key === activeKey.value) queue.value[i] = list[k++]
  }
  await nextTick()
  if (qDrag.id !== id) return // 已松手
  for (const r of qRowEls()) {
    const qid = r.dataset.qid || ''
    if (qid === id || !before.has(qid)) continue
    // Last 的 rect 含上一段动画残留的位移，一并算进 d，保证钉住的那一帧与当前视觉位置重合
    const d = before.get(qid)! - r.getBoundingClientRect().top
    const old = qFlipping.get(r)
    if (old) window.clearTimeout(old)
    r.style.transition = 'none'
    r.style.transform = `translateY(${d}px)`
    void r.offsetHeight // 强制回流，把行钉在当前位置
    r.style.transition = 'transform 0.18s ease-out'
    r.style.transform = ''
    qFlipping.set(
      r,
      window.setTimeout(() => {
        r.style.transition = ''
        r.style.transform = ''
        qFlipping.delete(r)
      }, 220),
    )
  }
  qPlaceDragged()
}

function onQGripDown(e: PointerEvent, it: QueueItem) {
  if (e.pointerType === 'mouse' && e.button !== 0) return
  if (qDrag.id || qEditId.value === it.id) return // 编辑中的行锁定不拖
  // 阻止默认行为：拖动过程不选中文本、不抢输入框焦点（把手 touch-action:none，触屏不触发滚动）
  e.preventDefault()
  qDrag.id = it.id
  qDrag.moved = false
  qDrag.startY = qDrag.y = e.clientY
  qDrag.dy = 0
  qDrag.edge = 0
  // move/up 挂 window（指针出行仍跟手；setPointerCapture 对部分触摸事件不可靠，同悬浮球）
  window.addEventListener('pointermove', onQDragMove)
  window.addEventListener('pointerup', onQDragEnd)
  window.addEventListener('pointercancel', onQDragEnd)
  window.addEventListener('blur', onQDragEnd)
}
/** 队列条内容是否超出可视高度（按行的布局位置算，不含被拖行的 transform——否则拖到边缘会被误判成可滚动） */
function qOverflow(): boolean {
  const el = queueEl.value
  if (!el) return false
  const rows = el.querySelectorAll<HTMLElement>('.ai-q-row')
  const last = rows[rows.length - 1]
  return !!last && last.offsetTop + last.offsetHeight > el.clientHeight + 1
}
function onQDragMove(e: PointerEvent) {
  if (!qDrag.id) return
  qDrag.y = e.clientY
  if (!qDrag.moved) {
    if (Math.abs(qDrag.y - qDrag.startY) < 5) return
    qDrag.moved = true
  }
  // 指针贴近可滚动列表的上下边缘、且是朝那个边缘拖过去时：rAF 循环自动滚动（指针停住也持续滚）。
  // 必须带方向：按住贴着顶边的第一行往下拖时，起点就在顶缘区里，不带方向会反着把列表滚到顶
  const el = queueEl.value
  if (el && qOverflow()) {
    const lr = el.getBoundingClientRect()
    const edge = qDrag.y > lr.bottom - 30 ? 1 : qDrag.y < lr.top + 30 ? -1 : 0
    qDrag.edge = edge !== 0 && Math.sign(qDrag.y - qDrag.startY) === edge ? edge : 0
  } else {
    qDrag.edge = 0
  }
  if (qDrag.edge && !qDragRaf) qDragRaf = requestAnimationFrame(qDragTick)
  void qDragApply()
}
function qDragTick() {
  qDragRaf = 0
  const el = queueEl.value
  if (!qDrag.id || !qDrag.edge || !el) return
  el.scrollTop += qDrag.edge * 4
  void qDragApply()
  if (qDrag.edge) qDragRaf = requestAnimationFrame(qDragTick)
}
function onQDragEnd() {
  window.removeEventListener('pointermove', onQDragMove)
  window.removeEventListener('pointerup', onQDragEnd)
  window.removeEventListener('pointercancel', onQDragEnd)
  window.removeEventListener('blur', onQDragEnd)
  if (qDragRaf) {
    cancelAnimationFrame(qDragRaf)
    qDragRaf = 0
  }
  qFlipSettle()
  const { id, moved } = qDrag
  if (!id) return
  // 位移归零，行沿 transition 回到自己的槽位；动画结束后摘掉拖动态
  qDrag.dy = 0
  qDrag.edge = 0
  if (moved) {
    qDrag.moved = false
    window.clearTimeout(qDragSettleT)
    qDragSettleT = window.setTimeout(() => {
      if (qDrag.id !== id) return
      qDrag.id = null
      // 回位动画期间队首一直被按住（takeNextPending 不发被拖的行）：摘掉拖动态后补一次调度
      drainPending()
    }, 220)
  } else {
    qDrag.id = null
  }
  // 拖动期间队首被按住没发：松手后接着调度
  drainPending()
}
// 队列条 / 编辑条的高度变化（进队、出队、进入/退出编辑）都会压矮或撑高消息列表：
// 用户本来就贴底看最新回复时跟着重新贴底（否则最后一条会被长高的队列条盖住半截）；已滚离底部则不动。
// 新消息入队同时把队列条滚到底（最新一条可见）
watch([() => curQueue.value.length, qEditId], ([n], [o]) => {
  void nextTick(() => {
    const el = queueEl.value
    if (el && n > o) el.scrollTop = el.scrollHeight
    if (open.value && followBottom.value) scrollBottom()
  })
})

/** 取当前会话下一条待发送消息并送入会话（引导优先，再按队列顺序）；队首在编辑/拖动中=先不发，返回 null */
function takeNextPending(): ChatMsg | null {
  const key = activeKey.value
  // #84/#85：本会话队列暂停中（上一条回复失败 / 用户点了停止）——不自动发
  if (queuePaused.has(key)) return null
  if (steerPending && steerPending.key === key) {
    const m = steerPending.msg
    steerPending = null
    // 引导标记保留到本轮引导回复生成结束（界面显示「引导中」）；由 streamReply finally 清除
    return m
  }
  const i = queue.value.findIndex((x) => x.key === key)
  if (i < 0) return null
  if (queue.value[i].id === qEditId.value || queue.value[i].id === qDrag.id) return null
  const it = queue.value.splice(i, 1)[0]
  const m = buildUserMsg(it.text, it.atts)
  msgs.value.push(m)
  return m
}

/** 一轮流式结束后调度下一条（只在当前页面有排队消息时启动，避免回复写错会话） */
function drainPending() {
  if (streaming.value) return
  const next = takeNextPending()
  if (next) void streamReply(next)
}

/** 点击发送键的中断入口：仅流式中生效 */
function stopStream() {
  if (!streaming.value) return
  userAborted = true
  try {
    streamAbort?.abort()
  } catch {
    /* ignore */
  }
  // #85：还有排队消息时，停止=整个队列一起暂停（不自动发下一条），由用户点「立即」或发新消息再继续
  ElMessage.info(curQueue.value.length ? '已停止生成；排队消息已暂停，点「立即」继续' : '已停止生成')
}

/** #84/#85：一轮回复结束后结算本会话的队列暂停态（口径见 queuePaused） */
function settleQueuePause(key: string, manualStop: boolean, error: string | null) {
  const hardFail = !!error && error !== '响应为空' && error !== '连接中断，回复可能不完整'
  if (!manualStop && !hardFail) {
    // 正常结束：之前暂停的队列自动继续（比如用户暂停后又发了条新消息，这一轮没出问题）
    queuePaused.delete(key)
    return
  }
  if (queue.value.some((x) => x.key === key)) queuePaused.set(key, manualStop ? 'stopped' : 'failed')
}

/** 从用户消息发起流式回复（首次发送与「修改重发」共用；2026-11-16 撤回/修改） */
async function streamReply(userMsg: ChatMsg) {
  const assistant = reactive<ChatMsg>({ role: 'assistant', content: '', reasoning: '', error: null, cmid: genCmid() })
  msgs.value.push(assistant)
  const turnKey = activeKey.value // 本轮所属会话（队列暂停态按它结算；中途切页不影响）
  streaming.value = true
  userAborted = false
  streamAbort = new AbortController()
  jumpToBottom() // 发送新消息=想看最新回复的明确意图，强制回底恢复跟随（#32）
  const ctx: ChatPageContext | null = getChatContext()
  // 历史回传：图片不回传 dataURL（内存直传仅当轮），文字消息恒 String
  const turns = msgs.value
    .filter((m) => (m === userMsg || !m.steer) && (m.content || m.images?.length) && !m.error)
    .slice(-10)
    .map((m) => {
      const isLast = m === userMsg
      if (isLast && (m.images?.length || m.attachments?.length)) {
        const parts: unknown[] = [{ type: 'text', text: m.content }]
        for (const img of m.images ?? []) {
          parts.push({ type: 'image_url', image_url: { url: img } })
        }
        return { role: m.role, content: parts }
      }
      return { role: m.role, content: m.content }
    })
  try {
    const payload = JSON.stringify({
      messages: turns,
      thinking: thinkOn.value,
      webSearch: webOn.value && !webOffReason.value,
      context: ctx,
      // ★2026-12-08 #6④：面板内选定的卡；null=服务端按默认口径（对话专用卡/大模型启用卡）
      providerId: pickedProviderId.value,
    })
    const post = () =>
      fetch('/api/ai-chat/stream', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: payload,
        signal: streamAbort?.signal, // 需求 2026-12-05：停止按钮中断流
      })
    const isJsonEnvelope = (r: Response) => (r.headers.get('content-type') || '').includes('application/json')
    let res = await post()
    if (isJsonEnvelope(res)) {
      // 非流式的业务 JSON：直接报出后端 msg，不再落「响应为空」
      const msg = await res
        .json()
        .then((d) => (d as { msg?: string } | null)?.msg)
        .catch(() => undefined)
      throw new Error(msg || `HTTP ${res.status}`)
    }
    if (!res.ok || !res.body) {
      throw new Error(`HTTP ${res.status}`)
    }
    const reader = res.body.getReader()
    const dec = new TextDecoder()
    let buf = ''
    let sawDone = false
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      buf += dec.decode(value, { stream: true })
      let idx: number
      while ((idx = buf.indexOf('\n\n')) >= 0) {
        const frame = buf.slice(0, idx)
        buf = buf.slice(idx + 2)
        let event = 'message'
        const dataLines: string[] = []
        for (const line of frame.split('\n')) {
          if (line.startsWith('event:')) event = line.slice(6).trim()
          else if (line.startsWith('data:')) dataLines.push(line.slice(5).trim())
        }
        if (!dataLines.length) continue
        let data: { type?: string; text?: string; code?: string; message?: string }
        try {
          data = JSON.parse(dataLines.join('\n'))
        } catch {
          continue
        }
        if (event === 'delta' && data.text) {
          if (data.type === 'reasoning') assistant.reasoning = (assistant.reasoning || '') + data.text
          else if (data.type === 'tool') {
            // #23 文稿检索中间态：追加展示（后端每次检索推一条「正在检索文稿 x~y」）
            if (!assistant.toolNotes) assistant.toolNotes = []
            assistant.toolNotes.push(data.text)
          } else assistant.content += data.text
        } else if (event === 'error') {
          assistant.error = data.message || '请求失败'
          if (data.code === 'WEB_SEARCH_UNSUPPORTED') {
            // 仅本会话内存置灰（不持久化）：跨会话由 config 预置灰按当前卡判定（2026-11-16 修复一直显示问题）
            webOffReason.value = (data.message || '当前模型不支持联网搜索').split('。')[0]
            webOn.value = false
          }
          scheduleErrorDismiss(assistant)
        } else if (event === 'memo') {
          // #65：哨兵记忆落库成功 → 回复气泡下方「已记住」胶囊（可撤销）
          const items = (data as { items?: { id: number; scope: string; title: string }[] }).items || []
          if (items.length) {
            assistant.memos = [...(assistant.memos || []), ...items]
          }
        } else if (event === 'done') {
          sawDone = true
        }
      }
    }
    if (!assistant.content && !assistant.reasoning && !assistant.error) {
      assistant.error = '响应为空'
    } else if (!sawDone && !assistant.error) {
      assistant.error = '连接中断，回复可能不完整'
    }
    // #65 P1：本轮问答写服务端存档（成功/中断都存，内容可能不完整但可回放；错误空壳不存）
    if (assistant.content || assistant.reasoning) {
      archiveMessages(activeKey.value, [userMsg, assistant].filter(Boolean) as ChatMsg[])
    }
  } catch (e) {
    // 需求 2026-12-05：用户主动点「停止」→ 不落错误气泡（保留已生成内容），仅网络异常才报错
    if (userAborted || (e instanceof DOMException && e.name === 'AbortError')) {
      // 引导（steer）中断不算「停止生成」错误：已生成内容保留，马上发下一轮
      if (!assistant.content && !assistant.reasoning && !steerAbort) {
        assistant.error = '已停止生成'
      }
    } else {
      assistant.error = '连接失败：' + (e instanceof Error ? e.message : '网络错误')
    }
  } finally {
    const wasSteerAbort = steerAbort
    steerAbort = false
    streaming.value = false
    streamAbort = null
    // 引导中断且本轮还没吐出任何内容：移除空助手气泡，避免夹在两条用户消息之间
    if (wasSteerAbort && !assistant.content && !assistant.reasoning) {
      const idx = msgs.value.indexOf(assistant)
      if (idx >= 0) msgs.value.splice(idx, 1)
    }
    // 引导轮回复完成 → 清除该条消息的「引导中」标记
    if (userMsg.steer) {
      userMsg.steer = false
    }
    persistSessions()
    // #53（2026-12-04）：流式结束不无条件抢滚——用户停在底部才贴底（看得到结尾），已滚离则保持阅读位置
    if (followBottom.value) scrollBottom(true)
    scheduleErrorDismiss(assistant)
    // #84/#85：先按「本轮怎么结束的」结算队列暂停态，再调度——暂停中 drainPending 不会发
    settleQueuePause(turnKey, userAborted && !wasSteerAbort, assistant.error ?? null)
    // 2026-12-11：本轮结束 → 处理排队/引导消息（无则不做）
    drainPending()
  }
}

/** #65：撤销「已记住」记忆（软删除后从胶囊列表移除） */
async function undoMemo(m: ChatMsg, id: number) {
  try {
    const r = await fetch(`/api/ai-chat/memories/${id}`, {
      method: 'DELETE',
    })
    const j = await r.json().catch(() => ({}))
    if (j.code !== 0) {
      ElMessage.error(j.msg || '撤销失败')
      return
    }
    if (m.memos) {
      m.memos = m.memos.filter((x) => x.id !== id)
    }
    ElMessage.success('已撤销该记忆')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '撤销失败')
  }
}

/** 报错瞬时化（2026-11-16 用户要求）：错误气泡 6s 自动淡出移除，不留空泡；历史已剥离 error */
const errTimers = new Map<ChatMsg, number>()
function scheduleErrorDismiss(m: ChatMsg) {
  if (errTimers.has(m)) window.clearTimeout(errTimers.get(m))
  const t = window.setTimeout(() => {
    errTimers.delete(m)
    m.error = null
    // 仅报错无正文/思考的助手气泡整条消失，不留空泡
    const i = msgs.value.indexOf(m)
    if (i >= 0 && m.role === 'assistant' && !m.content && !m.reasoning) {
      msgs.value.splice(i, 1)
    }
    persistSessions()
  }, 6000)
  errTimers.set(m, t)
}

function webRetry() {
  webOffReason.value = ''
  try {
    localStorage.removeItem('v2n_ai_web_off')
  } catch { /* ignore */ }
  ElMessage.success('已重置联网搜索开关，再次发送消息即可重试')
}

/* ---------- 撤回与修改（2026-11-16，参考主流 AI 聊天软件） ----------
 * 修改=就地编辑该用户消息，确认后截断其后所有内容（含原回复）按新文案重新生成（ChatGPT 语义）；
 * 撤回=移除该用户消息及其后的助手回复（主流 AI 聊天按问答成对撤回），历史同步落盘。 */
const editingIdx = ref(-1)
const editText = ref('')

function startEdit(i: number) {
  if (streaming.value) return
  editingIdx.value = i
  editText.value = msgs.value[i].content || ''
  void nextTick(() => {
    listEl.value?.querySelector<HTMLTextAreaElement>('.msg-edit textarea')?.focus()
  })
}
function cancelEdit() {
  editingIdx.value = -1
  editText.value = ''
}
function confirmEdit() {
  const i = editingIdx.value
  if (i < 0 || streaming.value) return
  const text = editText.value.trim()
  if (!text) {
    ElMessage.warning('修改后的内容不能为空')
    return
  }
  msgs.value.splice(i + 1)
  msgs.value[i].content = text
  cancelEdit()
  thinkExpanded.clear()
  void streamReply(msgs.value[i])
}
function recallMsg(i: number) {
  if (streaming.value) return
  if (editingIdx.value >= 0) cancelEdit()
  const count = msgs.value[i + 1]?.role === 'assistant' ? 2 : 1
  msgs.value.splice(i, count)
  thinkExpanded.clear()
  persistSessions()
  // 2026-12-05 修复：服务端存档同步（删整页 + 回写剩余消息），否则刷新后旧消息复活
  void rebuildServerSession(activeKey.value, msgs.value.filter((m) => m.content || m.reasoning))
}
/** 最近一条用户消息下标（无用户消息=-1）——#58 消息操作「仅最新一条」的判定依据（输入行快捷钮已按 #57 删除） */
const lastUserIdx = computed(() => {
  const list = msgs.value
  for (let i = list.length - 1; i >= 0; i--) {
    if (list[i].role === 'user') return i
  }
  return -1
})
/** 编辑框按键：Enter 确认 / Shift+Enter 换行 / Esc 只退编辑态不关面板（window Esc 关面板） */
function onEditKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    e.stopPropagation()
    e.preventDefault()
    cancelEdit()
  } else if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault()
    confirmEdit()
  }
}

/** 复制 AI 回复（2026-11-16）：clipboard API 优先，非安全上下文（局域网 http）回退 execCommand；复制 Markdown 原文 */
/** #55（2026-12-04）：复制时默认去掉原文定位时间戳（【mm:ss】/【m:ss-m:ss】/半角同形），
 *  只复制回复正文；界面胶囊与点击跳转不受影响。代码块内的时间示例原样保留（stripTsTokens 内部保护）。 */
async function copyMsg(m: ChatMsg) {
  const text = stripTsTokens(m.content || m.reasoning || '')
  if (!text) return
  try {
    if (navigator.clipboard?.writeText && window.isSecureContext) {
      await navigator.clipboard.writeText(text)
    } else {
      const ta = document.createElement('textarea')
      ta.value = text
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      ta.remove()
    }
    ElMessage.success('已复制')
  } catch {
    ElMessage.error('复制失败，请手动选择文本复制')
  }
}

/* ---------- #57（2026-12-04）统一附件区：图片与文档合并为一个入口，单条消息合计 ≤8 个 ---------- */
/** 待发送附件：要么是图片（dataURL），要么是抽取好文本的文档 */
interface PendAttach {
  kind: 'image' | 'doc'
  name: string
  /** 图片 dataURL */
  dataUrl?: string
  /** 文档抽取文本 */
  text?: string
  chars?: number
}
const MAX_ATTACH = 8
/** 2026-12-05 用户反馈「上传一个文件就用光」：原 8000 字对齐的是后端**非豁免**用户单条上限，
 *  过窄（一张 PDF 就是两三万字符）。参考主流 AI 助手（Claude 单文件即 200k 上下文、GPT 128k），
 *  这里放宽到后端**豁免档**的单条上限 32000 字符，仍留足余量给对话历史与页面上下文。 */
const ATTACH_TEXT_BUDGET = 32000
/** 单文档抽取上限（原 20000 → 放宽到 30000，与总预算 32000 匹配） */
const ATTACH_ONE_FILE_CAP = 30000
const pendingAttaches = ref<PendAttach[]>([])
const attachInput = ref<HTMLInputElement | null>(null)

/** 当前图片数（vision 关闭时只允许文档） */
const pendingImageCount = computed(() => pendingAttaches.value.filter((a) => a.kind === 'image').length)
const pendingTextChars = computed(() =>
  pendingAttaches.value.reduce((n, a) => n + (a.kind === 'doc' ? a.chars || 0 : 0), 0),
)

function pickAttach() {
  attachInput.value?.click()
}

/** 本地压缩：最长边 1600px / JPEG q0.85 → dataURL（内存直传，不落盘） */
async function compressImage(file: File): Promise<string> {
  const dataUrl = await new Promise<string>((resolve, reject) => {
    const fr = new FileReader()
    fr.onload = () => resolve(String(fr.result))
    fr.onerror = () => reject(new Error('读取图片失败'))
    fr.readAsDataURL(file)
  })
  const img = await new Promise<HTMLImageElement>((resolve, reject) => {
    const im = new Image()
    im.onload = () => resolve(im)
    im.onerror = () => reject(new Error('图片解析失败'))
    im.src = dataUrl
  })
  const max = 1600
  const scale = Math.min(1, max / Math.max(img.width, img.height))
  const w = Math.max(1, Math.round(img.width * scale))
  const h = Math.max(1, Math.round(img.height * scale))
  const canvas = document.createElement('canvas')
  canvas.width = w
  canvas.height = h
  canvas.getContext('2d')!.drawImage(img, 0, 0, w, h)
  return canvas.toDataURL('image/jpeg', 0.85)
}

/**
 * ★2026-12-08 #8①：把 PDF 逐页渲染成 JPEG dataURL（扫描版 PDF → 视觉模型可读的图片）。
 * - 只取前 PDF_IMG_MAX_PAGES 页（受单条消息 ≤8 附件与请求体 ≤16MB 双重约束）
 * - 目标宽度 1400px：扫描页文字在 1400px/JPEG q0.82 下足够 OCR，且单页约 150~400KB
 * - 用 pdfjs 的 viewport 渲染到 canvas → toDataURL（不依赖 DOM 挂载，屏幕外也能画）
 */
const PDF_IMG_MAX_PAGES = 6
const PDF_IMG_WIDTH = 1400
async function renderPdfToImages(
  doc: Awaited<ReturnType<typeof import('pdfjs-dist')['getDocument']>['promise']>,
): Promise<string[]> {
  const out: string[] = []
  const total = Math.min(doc.numPages, PDF_IMG_MAX_PAGES)
  for (let p = 1; p <= total; p++) {
    try {
      const page = await doc.getPage(p)
      // 先按 1 倍拿到原始宽度，再算出「目标宽度」对应的缩放比
      const base = page.getViewport({ scale: 1 })
      const scale = Math.min(2, PDF_IMG_WIDTH / base.width)
      const viewport = page.getViewport({ scale })
      const canvas = document.createElement('canvas')
      canvas.width = Math.max(1, Math.round(viewport.width))
      canvas.height = Math.max(1, Math.round(viewport.height))
      const ctx = canvas.getContext('2d')
      if (!ctx) continue
      // 白底：PDF 页面本身透明，直接转 JPEG 会变黑
      ctx.fillStyle = '#fff'
      ctx.fillRect(0, 0, canvas.width, canvas.height)
      // pdfjs 5.x RenderParameters：新版本要求 canvas 字段与 canvasContext 同给
      await page.render({ canvas, canvasContext: ctx, viewport } as Parameters<typeof page.render>[0]).promise
      out.push(canvas.toDataURL('image/jpeg', 0.82))
    } catch {
      // 单页失败跳过（加密页/字体缺失），其余页仍可用
    }
  }
  return out
}

/** 加入附件（统一上限/预算/vision 校验；返回是否加入） */
function addAttach(a: PendAttach): boolean {
  if (a.kind === 'image' && visionOffReason.value) {
    ElMessage.warning(visionOffReason.value)
    return false
  }
  if (pendingAttaches.value.length >= MAX_ATTACH) {
    ElMessage.info(`单条消息最多 ${MAX_ATTACH} 个附件`)
    return false
  }
  if (a.kind === 'doc') {
    const next = pendingTextChars.value + (a.chars || 0)
    if (next > ATTACH_TEXT_BUDGET) {
      ElMessage.warning(
        `文档文本合计超过 ${ATTACH_TEXT_BUDGET} 字（当前 ${next}），超出部分模型无法接收，请减少附件或裁剪内容`,
      )
      return false
    }
  }
  pendingAttaches.value.push(a)
  return true
}

/** 一个入口同时接图片与文档；按 MIME/扩展名分流 */
function onAttachChosen(ev: Event) {
  const files = (ev.target as HTMLInputElement).files
  if (!files?.length) return
  void (async () => {
    try {
      for (const f of Array.from(files)) {
        if (pendingAttaches.value.length >= MAX_ATTACH) {
          ElMessage.info(`单条消息最多 ${MAX_ATTACH} 个附件`)
          break
        }
        if (f.type.startsWith('image/')) {
          addAttach({ kind: 'image', name: f.name, dataUrl: await compressImage(f) })
        } else {
          const r = await extractFile(f)
          if (r.warning) ElMessage.warning(r.warning)
          if (r.images?.length) {
            // ★2026-12-08 #8① 扫描版 PDF：抽不出文字 → 已渲染成页面图片，按图片附件逐个加入
            let added = 0
            for (let i = 0; i < r.images.length; i++) {
              if (!addAttach({ kind: 'image', name: `${r.name} 第${i + 1}页`, dataUrl: r.images[i] })) break
              added++
            }
            if (added) {
              ElMessage.success(`已把扫描版 PDF 的 ${added} 页转为图片加入附件`)
            }
          } else {
            addAttach({ kind: 'doc', name: r.name, text: r.text, chars: r.chars })
          }
        }
      }
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : '附件处理失败')
    } finally {
      if (attachInput.value) attachInput.value.value = ''
    }
  })()
}

/** #57 粘贴图片：只有剪贴板里确实含图片时才拦截默认行为（纯文本粘贴不受影响） */
function onPaste(ev: ClipboardEvent) {
  const items = ev.clipboardData?.items
  if (!items?.length) return
  const imgs: File[] = []
  for (const it of Array.from(items)) {
    if (it.kind === 'file' && it.type.startsWith('image/')) {
      const f = it.getAsFile()
      if (f) imgs.push(f)
    }
  }
  if (!imgs.length) return
  ev.preventDefault()
  if (visionOffReason.value) {
    ElMessage.warning(visionOffReason.value)
    return
  }
  void (async () => {
    for (const f of imgs) {
      if (pendingAttaches.value.length >= MAX_ATTACH) {
        ElMessage.info(`单条消息最多 ${MAX_ATTACH} 个附件`)
        break
      }
      try {
        addAttach({ kind: 'image', name: f.name || '粘贴的图片', dataUrl: await compressImage(f) })
      } catch (e) {
        ElMessage.error(e instanceof Error ? e.message : '粘贴图片失败')
      }
    }
  })()
}

/**
 * 附件抽取：txt/md 直读；PDF=pdfjs-dist（懒加载）；docx=mammoth（懒加载）；单文件 20k 字符封顶。
 *
 * ★2026-12-08 #8① 视觉型 PDF：扫描版 PDF 抽不出文字时**不再只是提示「请改截图」**，
 * 而是逐页渲染成图片交给视觉模型（vision 支持的卡才走这条路，否则仍给提示）。
 * 返回的 images 由调用方按 vision 能力决定是否采用——抽不出文字又无视觉能力时，
 * 把 warning 上抛给用户（行为与改造前一致，不会静默丢内容）。
 */
async function extractFile(
  file: File,
): Promise<{ name: string; text: string; chars: number; warning?: string; images?: string[] }> {
  const ext = (file.name.split('.').pop() || '').toLowerCase()
  const cap = (t: string) => {
    const clipped = t.length > 20000 ? t.slice(0, 20000) + '\n…（内容因 20k 字符上限截断）' : t
    return { name: file.name, text: clipped, chars: clipped.length }
  }
  if (ext === 'txt' || ext === 'md') {
    return cap(await file.text())
  }
  if (ext === 'pdf') {
    const pdfjs = await import('pdfjs-dist')
    pdfjs.GlobalWorkerOptions.workerSrc = new URL('pdfjs-dist/build/pdf.worker.min.mjs', import.meta.url).href
    const doc = await pdfjs.getDocument({ data: await file.arrayBuffer() }).promise
    let text = ''
    for (let p = 1; p <= doc.numPages && text.length < ATTACH_ONE_FILE_CAP + 1000; p++) {
      const page = await doc.getPage(p)
      const tc = await page.getTextContent()
      text += tc.items.map((i) => ('str' in i ? i.str : '')).join(' ') + '\n'
    }
    if (text.replace(/\s/g, '').length >= 20) {
      return cap(text)
    }
    // ★2026-12-08 #8①：扫描版（抽不出文字）→ 逐页渲染成图片，交给视觉模型
    if (!chatCfg.value?.visionSupported) {
      // 没有视觉能力：保持旧行为，明确告知不能处理（不静默丢内容）
      return {
        ...cap(text),
        warning: '该 PDF 是扫描版（无可抽取文字），且当前模型不支持图片输入——请换支持视觉的模型，或截图后手动发送',
      }
    }
    const imgs = await renderPdfToImages(doc)
    if (!imgs.length) {
      return { ...cap(text), warning: '该 PDF 是扫描版，转图失败（可能是加密/损坏文件）——建议截图后发送' }
    }
    return {
      name: file.name,
      text: `（扫描版 PDF，已转为 ${imgs.length} 页图片交给视觉模型识别）`,
      chars: 0, // 图片不占文本预算（走图片通道，有独立护栏）
      images: imgs,
      warning:
        imgs.length < doc.numPages ? `该 PDF 是扫描版，已转 ${imgs.length}/${doc.numPages} 页（受页数上限限制）` : undefined,
    }
  }
  if (ext === 'docx') {
    const mammoth = await import('mammoth')
    const { value } = await mammoth.extractRawText({ arrayBuffer: await file.arrayBuffer() })
    return cap(value)
  }
  throw new Error('仅支持图片 / txt / md / pdf / docx 附件')
}

function removeAttach(i: number) {
  pendingAttaches.value.splice(i, 1)
}

/* ---------- 渲染：Markdown + 【mm:ss】胶囊 ---------- */
/**
 * 表格列数规范化（2026-11-24 用户三次反馈根因）：LLM 输出的 GFM 表格常出现**表头与数据行列数不一致**
 * （表头 3 列、数据行 4 个单元格），浏览器按最多列数渲染 → 表头第 4 列留空、列语义错位、
 * 内容挤在一起/右侧被裁（用户截图：「空|位置|评价」表头配 4 格数据行）。
 * 修法=以全表最大列数为准，给所有行补齐空单元格（thead 补 th / tbody 补 td）——列严格对齐、
 * 信息不丢失（不裁掉多余内容）。仅在内容含 <table> 时才走 DOMParser（其余消息零开销）。
 */
function normalizeTableShape(html: string): string {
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

function mdOf(m: ChatMsg): string {
  // 表格裹横向滚动容器（2026-11-23 用户反馈：窄面板里时间列被压成一列、序号 10 被拆成 1/0）——
  // 窄面板（380px）下表格宽度不足时按内容断行会把「4:47」「10」这类短 token 逐字符拆开；
  // 修=表格不进面板宽度的挤压协商，超出时容器内横向滚动，表格本体保持完整列宽
  const html = normalizeTableShape(renderMd(m.content || ''))
    .replace(/<table>/g, '<div class="ai-table-wrap"><table>')
    .replace(/<\/table>/g, '</table></div>')
  // #41（2026-11-30）：区间【m:ss-m:ss】命中时 t2=终点——胶囊显示完整区间（match 去括号），
  // 点击 data-t=起点秒（跳到该段开头）；单点行为不变（显示 t 本身）
  return html.replace(CHAT_TS_TOKEN, (match, t: string, t2?: string) => {
    const sec = parseChatTs(t)
    if (!(Number.isFinite(sec) && sec >= 0)) return match
    const label = t2 ? match.slice(1, -1).trim() : t
    return `<span class="chat-ts" data-t="${sec}" title="点击跳转到 ${t}">${label}</span>`
  })
}
function onMsgClick(e: MouseEvent) {
  const el = (e.target as HTMLElement | null)?.closest?.('.chat-ts') as HTMLElement | null
  if (!el) return
  const t = Number(el.dataset.t)
  if (Number.isFinite(t)) {
    chatSeek(t)
  }
}
function toggleThink(i: number) {
  if (thinkExpanded.has(i)) thinkExpanded.delete(i)
  else thinkExpanded.add(i)
  // #53：展开/收起改变 scrollHeight 但不派发 scroll 事件，主动重算「回到底部」按钮态
  void nextTick(() => onListScroll())
}

/** force=false 时执行时再核意图：nextTick 排队期间用户已滚离底部则放弃拉底（防排队滚动任务抢滚一帧）。
 *  #53（2026-12-04）补时序竞态：用户向上滚的 scroll 事件要等下一帧才派发，排队中的 scrollBottom 此刻仍读到
 *  旧的 followBottom=true → 会把视图拽回底部（探针实测 st1=1152 而非 0）。用「上次自动贴底位置」比对兜底：
 *  当前 scrollTop 明显小于上次贴底值=用户已滚离 → 放弃并停跟。 */
let lastAutoTop = -1
function scrollBottom(force = false) {
  void nextTick(() => {
    const el = listEl.value
    if (!el) return
    if (!force) {
      if (lastAutoTop >= 0 && el.scrollTop < lastAutoTop - 8) {
        followBottom.value = false
        return
      }
      if (!followBottom.value) return
    }
    el.scrollTop = el.scrollHeight
    lastAutoTop = el.scrollTop
  })
}
/* ---------- #32 流式期间「用户意图跟随」（2026-11-23）：滚动钉底改为意图跟随——
 * 滚离底部 >40px 即停跟（流式生成继续、视图停住可回看），滚回底部自动恢复跟随；
 * 「回到底部」悬浮钮回底；发送新消息 / 流式结束 / 切会话 / 开面板强制回底恢复跟随 */
const FOLLOW_THRESHOLD = 40
const followBottom = ref(true)
/** 是否已滚到顶部（顶部态：胶囊显示「回到底部」朝下箭头——往回看已无处可回，只剩回底有意义） */
const atTop = ref(true)
/** 内容是否足够长到可滚动（不够长时胶囊无意义，隐藏） */
const canScroll = ref(false)
/** 最近一次滚动方向（2026-12-05 晚用户口径）：up=往回看历史（胶囊=回到本轮起点，上箭头）；
 *  down=往底部方向滚但还没到底（胶囊=回到底部，箭头转动朝下）。 */
const scrollDir = ref<'up' | 'down'>('up')
/** 点击「回到底部」的平滑动画期：scroll 事件会把中途帧读成「不在底部」，按住显隐/跟随防点完又闪回 */
const chipSuppress = ref(false)
let lastScrollTop = 0
/** 胶囊显隐（2026-12-05 晚用户口径，对齐主流 AI 聊天）：可滚动且不在底部才显示；
 *  滚到最底部即隐去，再次滚离底部又出现。 */
const showChip = computed(() => canScroll.value && !followBottom.value && !chipSuppress.value)
/** 胶囊语义：顶部或最近在往下滚 → 「回到底部」；往回翻历史（往上滚）→ 「回到本轮起点」 */
const chipToBottom = computed(() => atTop.value || scrollDir.value === 'down')
/** 当前视窗内「本轮」= 视口里可见的那一串消息所属的用户消息起点。
 *  口径（用户明确）：从可视区顶部往下找第一条「用户消息」，它的 offsetTop 就是本轮起点——
 *  用户看到的若是第三轮 AI 回复，其上方最近一条用户消息=第三轮提问，单击回到那里（该提问顶到窗口最上方）；
 *  双击则回整个聊天的绝对顶部。 */
function findCurrentTurnUserTop(): number {
  const el = listEl.value
  if (!el) return 0
  // 用 rect 相对滚动换算，不依赖 offsetParent（.ai-list 未必是定位祖先）
  const listTop = el.getBoundingClientRect().top
  const relTopOf = (r: HTMLElement) => r.getBoundingClientRect().top - listTop + el.scrollTop
  const rows = el.querySelectorAll<HTMLElement>('.ai-msg.user')
  let best = -1
  for (const r of rows) {
    const rel = relTopOf(r)
    // 取「顶边已越过视口顶部」的最后一条用户消息；下一条已在视口内时立即收口
    if (rel <= el.scrollTop + 8) best = rel
    else return best >= 0 ? best : rel // 还没越过任何一条：用最先出现的用户消息
  }
  return best >= 0 ? best : 0
}
function onListScroll() {
  const el = listEl.value
  if (!el) return
  const top = el.scrollTop
  // 方向只在真实位移时更新（静止帧/微小抖动不覆盖）
  if (Math.abs(top - lastScrollTop) > 2) {
    scrollDir.value = top > lastScrollTop ? 'down' : 'up'
  }
  lastScrollTop = top
  const atBottom = el.scrollHeight - top - el.clientHeight < FOLLOW_THRESHOLD
  canScroll.value = el.scrollHeight > el.clientHeight + 60
  atTop.value = top <= 4
  if (chipSuppress.value) {
    // 回底动画进行中：不因中途帧翻转为「停跟」；到底即解除抑制（此后由 followBottom 单管显隐）
    if (atBottom) {
      chipSuppress.value = false
      followBottom.value = true
      lastAutoTop = top
    }
    return
  }
  followBottom.value = atBottom
  if (atBottom) lastAutoTop = top
}

/** 平滑滚动 + 兜底到位：部分环境（内置浏览器 webview、被禁用平滑滚动的系统设置）会吞掉
 *  behavior:'smooth' 的滚动（实测：浏览器 CDP 里 2800→537 正常、内置浏览器里 scrollTop 纹丝不动）。
 *  做法：先发起平滑滚动，随后检查是否真的动了；没动就直接赋值——保证任何环境下点击都有效。 */
function scrollListTo(top: number) {
  const el = listEl.value
  if (!el) return
  const from = el.scrollTop
  el.scrollTo({ top, behavior: 'smooth' })
  window.setTimeout(() => {
    // 平滑动画约 300~500ms；仍未离开起点（且目标不等于起点）→ 认为被吞，直接落位
    if (Math.abs(el.scrollTop - from) < 2 && Math.abs(el.scrollTop - top) > 2) el.scrollTop = top
  }, 420)
}

/** 滚动到顶部（需求：双击胶囊 = 回到此次聊天的最顶部） */
function jumpToTop() {
  const el = listEl.value
  if (!el) return
  cancelBottomSettle() // 双击前的第一次 click 可能已排了回底落位，必须作废
  followBottom.value = false // 主动上滚 = 停跟
  scrollListTo(0)
  atTop.value = true
}
/** 滚到「本轮起点」：当前视窗内可见那一轮的用户提问顶到窗口最上方 */
function jumpToAnswerStart() {
  const el = listEl.value
  if (!el) return
  cancelBottomSettle()
  followBottom.value = false
  const target = Math.max(0, findCurrentTurnUserTop())
  scrollListTo(target)
  // 滚到本轮起点后：若这一轮就是最早的一轮（target≈0），视为已在顶部
  atTop.value = target <= 4
}
/** 平滑回底（胶囊在「回到底部」语义下点击用）：chipSuppress 按住显隐/跟随防闪回；
 *  500ms 后无条件落位并解除抑制——兼顾「平滑被 webview 吞掉」「距离过长时动画未完
 *  （390 模拟器实测 900ms 仍差 123px 钮会闪回）」两种情况，落位赋值同时取消进行中的平滑动画。 */
let bottomSettleTimer: number | undefined
/** 取消待执行的回底落位（双击回顶/回本轮起点会先触发 click 再触发 dblclick，必须作废那次落位） */
function cancelBottomSettle() {
  if (bottomSettleTimer !== undefined) {
    window.clearTimeout(bottomSettleTimer)
    bottomSettleTimer = undefined
  }
  chipSuppress.value = false
}
function jumpToBottomSmooth() {
  const el = listEl.value
  if (!el) return
  cancelBottomSettle()
  followBottom.value = true
  lastAutoTop = -1
  chipSuppress.value = true
  el.scrollTo({ top: el.scrollHeight, behavior: 'smooth' })
  bottomSettleTimer = window.setTimeout(() => {
    bottomSettleTimer = undefined
    if (listEl.value !== el) return // 面板关闭/组件卸载 → 放弃
    el.scrollTop = el.scrollHeight
    followBottom.value = true
    lastAutoTop = el.scrollTop
    chipSuppress.value = false
  }, 500)
}
/** 胶囊单击：顶部/往下滚（回到底部语义）→ 平滑回底；往上翻历史（回到本轮起点语义）→ 本轮提问置顶 */
function onFollowChipClick() {
  if (chipToBottom.value) jumpToBottomSmooth()
  else jumpToAnswerStart()
}
/** 胶囊双击：直接到聊天最顶部（需求：双击=回到此次聊天的最顶部） */
function onFollowChipDblClick() {
  jumpToTop()
}

/** 需求 2026-12-05：图片放大查看（lightbox） */
const previewImage = ref<string | null>(null)
function openImagePreview(src: string) {
  previewImage.value = src
}
function closeImagePreview() {
  previewImage.value = null
}

/** 强制回底并恢复跟随（发送新消息 / 切会话 / 开面板时调用） */
function jumpToBottom() {
  followBottom.value = true
  lastAutoTop = -1
  scrollBottom(true)
}
watch(
  () => msgs.value.map((m) => (m.content?.length || 0) + (m.reasoning?.length || 0)).join(','),
  () => {
    if (open.value && streaming.value && followBottom.value) scrollBottom()
  },
)

/* ---------- 开合与关闭 ---------- */
function toggle() {
  open.value = !open.value
  if (open.value) jumpToBottom()
}

/* ---------- 悬浮球拖动/贴边/闲置半隐（2026-11-21 用户需求，交互参照通用悬浮球：微信浮窗/客服球）----------
 * - 按住拖动：位移 >5px 判定为拖动（否则=点击开合，探针的合成 .click() 不受影响）；setPointerCapture
 *   全程跟手，touch-action:none 防触屏滚动冲突；位置按视口钳制不拖出屏幕
 * - 松手自动吸附最近左右边缘（12px 边距，0.25s 动画）；位置按比例存 localStorage 刷新保持、resize 钳回
 * - 20s 未与球交互 → 自动贴边+半隐（缩进 42%+降透明度），hover/按下即恢复；面板打开时不半隐 */
const ballEl = ref<HTMLButtonElement | null>(null)
const ballPosed = ref(false) // false=默认 CSS 右下角；true=按 left/top 定位
const ballLeft = ref(0)
const ballTop = ref(0)
const ballOnLeft = ref(false) // 贴哪侧边（半隐方向）
const ballDragging = ref(false)
const ballIdle = ref(false)
const BALL_MARGIN = 12
const BALL_IDLE_MS = 20000
const BALL_POS_KEY = 'v2n-ai-ball-pos-v1'
let dragStart: { x: number; y: number; left: number; top: number } | null = null
let dragMoved = false
let idleTimer: number | undefined

function ballSize(): number {
  return ballEl.value?.getBoundingClientRect().width || 46
}
function clampBall() {
  const s = ballSize()
  ballLeft.value = Math.max(BALL_MARGIN, Math.min(ballLeft.value, window.innerWidth - s - BALL_MARGIN))
  ballTop.value = Math.max(BALL_MARGIN, Math.min(ballTop.value, window.innerHeight - s - BALL_MARGIN))
}
const ballStyle = computed(() =>
  ballPosed.value ? { left: `${ballLeft.value}px`, top: `${ballTop.value}px`, right: 'auto', bottom: 'auto' } : undefined,
)

function saveBallPos() {
  try {
    const w = Math.max(1, window.innerWidth - ballSize())
    const h = Math.max(1, window.innerHeight - ballSize())
    ballFx.value = ballLeft.value / w
    ballFy.value = ballTop.value / h
    localStorage.setItem(BALL_POS_KEY, JSON.stringify({ fx: ballFx.value, fy: ballFy.value }))
  } catch {
    /* ignore */
  }
}
/* #34（2026-11-23 用户真机反馈：横竖屏旋转球位漂移）：像素与比例运行期脱钩是漂移本质——
 * 旧 onBallResize 只 clamp 钳界不按比例重映射（竖屏底部 y 转横屏钳到底缘，转回竖屏落在中部）。
 * 修法=比例为一等状态（拖动松手/restore 时同步），resize/旋转按当前视口重推像素；
 * 钳界只动像素不动比例本体——旋转往返精确还原，跨视口保持「贴边+纵向相对位置」 */
const ballFx = ref(0)
const ballFy = ref(0)
function applyBallRatio() {
  const s = ballSize()
  // 横向：拖过的球松手必已贴边（snapBallEdge 口径），旋转后横向直接重新贴同侧边（边距不随视口缩放）；
  // 纵向按 fy 比例重映射（跨旋转保持纵向相对位置）；clampBall 只钳像素不动比例本体
  ballLeft.value = ballOnLeft.value ? BALL_MARGIN : window.innerWidth - s - BALL_MARGIN
  ballTop.value = ballFy.value * Math.max(1, window.innerHeight - s)
  clampBall()
}
function restoreBallPos() {
  try {
    const raw = localStorage.getItem(BALL_POS_KEY)
    if (!raw) return
    const p = JSON.parse(raw) as { fx?: number; fy?: number }
    if (typeof p.fx !== 'number' || typeof p.fy !== 'number') return
    ballFx.value = p.fx
    ballFy.value = p.fy
    ballOnLeft.value = p.fx < 0.5 // 先定边再重推像素（applyBallRatio 按贴边侧重推横向）
    applyBallRatio()
    ballPosed.value = true
  } catch {
    /* ignore */
  }
}
restoreBallPos()

/** 松手贴边（调用方保证已拖过：resetBallIdle 有 posed 守卫、onBallWinUp 仅拖动后触发） */
function snapBallEdge() {
  ballOnLeft.value = ballLeft.value + ballSize() / 2 < window.innerWidth / 2
  ballLeft.value = ballOnLeft.value ? BALL_MARGIN : window.innerWidth - ballSize() - BALL_MARGIN
  clampBall()
  ballPosed.value = true
  saveBallPos()
}

function onBallDown(e: PointerEvent) {
  if (e.pointerType === 'mouse' && e.button !== 0) return
  const r = ballEl.value?.getBoundingClientRect()
  if (!r) return
  dragStart = { x: e.clientX, y: e.clientY, left: r.left, top: r.top }
  dragMoved = false
  ballIdle.value = false
  resetBallIdle()
  // move/up 挂 window（指针出球仍跟手）：setPointerCapture 对合成/部分触摸事件不可靠（探针实测拖不动）
  window.addEventListener('pointermove', onBallWinMove)
  window.addEventListener('pointerup', onBallWinUp)
  window.addEventListener('pointercancel', onBallWinUp)
}
function onBallWinMove(e: PointerEvent) {
  if (!dragStart) return
  const dx = e.clientX - dragStart.x
  const dy = e.clientY - dragStart.y
  if (!dragMoved && Math.hypot(dx, dy) < 5) return
  dragMoved = true
  ballDragging.value = true
  ballPosed.value = true
  const s = ballSize()
  ballLeft.value = Math.max(BALL_MARGIN, Math.min(dragStart.left + dx, window.innerWidth - s - BALL_MARGIN))
  ballTop.value = Math.max(BALL_MARGIN, Math.min(dragStart.top + dy, window.innerHeight - s - BALL_MARGIN))
}
function onBallWinUp() {
  if (!dragStart) return
  window.removeEventListener('pointermove', onBallWinMove)
  window.removeEventListener('pointerup', onBallWinUp)
  window.removeEventListener('pointercancel', onBallWinUp)
  dragStart = null
  ballDragging.value = false
  if (dragMoved) {
    snapBallEdge()
    if (open.value) placePanel() // 面板开着拖球：面板跟到球新位置一侧
    // 守卫只拦「本次拖动衍生」的 click：click 事件在 pointerup 同一输入序列内先到（宏任务前），
    // 之后下一宏任务清掉——程序化 .click()（无 pointerdown）也不会被残留守卫误吃
    window.setTimeout(() => {
      dragMoved = false
    }, 0)
  }
}
function onBallClick() {
  if (dragMoved) {
    dragMoved = false // 拖动结束衍生的 click 不开合面板
    return
  }
  ballIdle.value = false
  resetBallIdle()
  toggle()
}
function onBallEnter() {
  if (ballIdle.value) ballIdle.value = false
  resetBallIdle()
}
function resetBallIdle() {
  window.clearTimeout(idleTimer)
  idleTimer = window.setTimeout(() => {
    if (!open.value && !ballDragging.value) {
      // #34：从未拖过的球不做像素吸附（不转 posed、不落盘）——保持 CSS 默认右下角锚定，
      // 旋转后仍回默认角；被拖过的球照旧贴边归位再半隐
      if (ballPosed.value) snapBallEdge()
      ballIdle.value = true
    }
  }, BALL_IDLE_MS)
}
/* ---------- 面板锚定悬浮球（2026-11-21 用户反馈「聊天窗口位置怎么没有跟着悬浮球改变」）----------
 * 打开面板/拖动球松手时，把面板放到球旁边：球贴左缘→面板开在球右侧，贴右缘→开在球左侧（水平钳制不出屏），
 * 垂直=面板中心对齐球中心（上下钳制）。手机抽屉态与沉浸态（body 隐藏球类）保持原 CSS 口径不注入内联定位。
 * 2026-11-24 用户反馈「放大网页再缩小、缩小再放大，聊天窗口位置变了」：resize/浏览器缩放不再走「面板中心
 * 对齐球中心」重算（面板高固定 562px 而视口高随缩放变化 → 中心对齐使面板相对视口位置漂移），改为按
 * panelFy（面板在可移动行程中的纵向比例）重推——缩放往返闭合、视觉位置稳定；仅打开面板/拖球时重新锚定球。 */
const panelEl = ref<HTMLElement | null>(null)
const panelStyle = ref<Record<string, string> | undefined>(undefined)
const PANEL_PAD = 8
/** 面板纵向锚定比例（0~1，top 在 [8, vh-h-8] 行程中的位置）；null=尚未定位 */
const panelFy = ref<number | null>(null)
/* 矮视口（横屏手机等，高≤560）：与样式表 @media (max-height:560px) 同口径——该形态靠 CSS 的
 * top:48 + bottom:64 + height:auto 上下双锚定保证底部（输入框）完整可见；此时**禁止注入内联定位**，
 * 否则内联 bottom:auto 会覆盖 CSS 的 bottom 锚定 → 面板高度变 auto 按内容撑开、底部出屏被裁
 * （2026-11-24 用户真机横屏截图反馈「聊天窗口底部展示不全」，根因即此） */
const lowHeightMQ = window.matchMedia('(max-height: 560px)')
const lowViewport = ref(lowHeightMQ.matches)
function onLowHeightChange(e: MediaQueryListEvent) {
  lowViewport.value = e.matches
  if (!open.value) return
  if (e.matches) panelStyle.value = undefined // 进矮视口：立即回 CSS 上下双锚定
  else void nextTick(() => placePanel()) // 回正常视口：重新锚定悬浮球
}
lowHeightMQ.addEventListener('change', onLowHeightChange)
/** 面板可注入内联定位（桌面/平板视口）：抽屉态、矮视口、沉浸态均保持 CSS 口径 */
function panelInlineAllowed(): boolean {
  return open.value && !drawerMode.value && !lowViewport.value && !document.body.classList.contains('v2n-ai-ball-hide')
}
function panelLeftOf(br: DOMRect, pr: DOMRect): number {
  const margin = 10
  const raw = ballOnLeft.value ? br.right + margin : br.left - pr.width - margin
  return Math.max(PANEL_PAD, Math.min(raw, window.innerWidth - pr.width - PANEL_PAD))
}
function applyPanelStyle(left: number, top: number) {
  panelStyle.value = { left: `${Math.round(left)}px`, top: `${Math.round(top)}px`, right: 'auto', bottom: 'auto' }
}
/** 面板横向期望位（纯模型计算，不读球 rect）：resize 时球自身要等一帧才更新像素，
 *  同帧读 rect 会拿到旧视口位置（实测连续缩放横向漂 384px）——直接按「贴边规则」算等价结果 */
function panelLeftModel(prWidth: number): number {
  const margin = 10
  const bw = ballSize()
  const vw = window.innerWidth
  let raw: number
  if (ballPosed.value) {
    // 拖过的球：resize 后按比例模型重贴同侧边（12px 边距）
    raw = ballOnLeft.value ? BALL_MARGIN + bw + margin : vw - BALL_MARGIN - bw - margin - prWidth
  } else {
    // 未拖过：CSS 默认右下角（.ai-ball:not(.posed) 桌面 right:20 / ≤768 right:12）
    const right = isNarrow.value ? 12 : 20
    raw = vw - right - bw - margin - prWidth
  }
  return Math.max(PANEL_PAD, Math.min(raw, vw - prWidth - PANEL_PAD))
}
function placePanel() {
  if (!panelInlineAllowed()) {
    panelStyle.value = undefined
    return
  }
  const br = ballEl.value?.getBoundingClientRect()
  const pr = panelEl.value?.getBoundingClientRect()
  if (!br || !pr || !pr.width) return
  const span = Math.max(1, window.innerHeight - pr.height - PANEL_PAD * 2)
  const top = Math.max(PANEL_PAD, Math.min(br.top + br.height / 2 - pr.height / 2, window.innerHeight - pr.height - PANEL_PAD))
  panelFy.value = (top - PANEL_PAD) / span
  applyPanelStyle(panelLeftOf(br, pr), top)
}
/** resize/浏览器缩放：纵向按 panelFy 比例重推、横向按贴边模型重算——位置往返闭合且不依赖同帧 DOM */
function reflowPanel() {
  if (!panelInlineAllowed()) {
    panelStyle.value = undefined
    return
  }
  const pr = panelEl.value?.getBoundingClientRect()
  if (!pr || !pr.width) return
  const span = Math.max(1, window.innerHeight - pr.height - PANEL_PAD * 2)
  const fy = panelFy.value ?? 0.5
  const top = Math.max(PANEL_PAD, Math.min(PANEL_PAD + fy * span, window.innerHeight - pr.height - PANEL_PAD))
  applyPanelStyle(panelLeftModel(pr.width), top)
}
watch(open, (v) => {
  if (v) ballIdle.value = false
  resetBallIdle()
  if (v) void nextTick(() => placePanel())
  else panelStyle.value = undefined
  // 2026-12-07 用户需求：打开面板后输入框自动获得键盘焦点，可直接打字。
  // 2026-12-15 用户需求：电脑端/手机端分开控制（电脑默认聚焦、手机默认不聚焦，
  //   避免一打开抽屉就弹软键盘）；面板形态按 drawerMode（窄屏）取，与真实布局一致。
  // 用 nextTick 等 v-show 生效（v-show 元素在显示前无法 focus）；
  // 面板宽度/位置由 placePanel 计算，focus 不依赖它，两者可并行。
  // ★focus() 默认会把元素滚进视口 —— 这里输入框本来就在面板底部固定位置，
  //   传 preventScroll 避免页面被带着滚动（长聊天记录时尤其明显）。
  const autoFocus = drawerMode.value ? uiPrefs.aiFocusInputMobile : uiPrefs.aiFocusInputDesktop
  if (v && autoFocus) void nextTick(() => inputEl.value?.focus({ preventScroll: true }))
  // #83（2026-12-11）：打开面板时也与云端合并一次——另一端（手机/电脑）刚聊的内容打开就能看到；
  // 若正流式生成则 syncFromServer 内部自动跳过，不打断本轮对话。
  if (v && activeKey.value) void syncFromServer(activeKey.value)
})
let ballResizeRaf = 0
function onBallResize() {
  // 2026-11-24：延后一帧再重算——resize 事件可能先于视口尺寸生效（浏览器缩放/CDP 仿真实测
  // innerWidth 仍是旧值），同步读会按旧视口算球位与面板位（连续缩放累计漂移）
  if (ballResizeRaf) cancelAnimationFrame(ballResizeRaf)
  ballResizeRaf = requestAnimationFrame(() => {
    ballResizeRaf = 0
    // #34：拖过的球旋转/resize 按比例重推（横向重贴同侧边+纵向 fy 重映射，钳界只动像素不动比例）；
    // 未拖过的球走 CSS 默认角锚定（:not(.posed) right/bottom），旋转自动回默认角，无需处理
    if (ballPosed.value && !ballDragging.value) applyBallRatio()
    else if (ballPosed.value) clampBall() // 拖动进行中：像素跟手，仅钳进视口
    if (open.value) reflowPanel() // 面板纵向按比例、横向按贴边模型（纯计算，不读同帧 DOM）
  })
}
window.addEventListener('resize', onBallResize)
onBeforeUnmount(() => {
  aiPanelOpen.value = false
  window.clearTimeout(idleTimer)
  cancelBottomSettle()
  window.removeEventListener('resize', onBallResize)
  window.removeEventListener('pointermove', onBallWinMove)
  window.removeEventListener('pointerup', onBallWinUp)
  window.removeEventListener('pointercancel', onBallWinUp)
  lowHeightMQ.removeEventListener('change', onLowHeightChange)
  window.visualViewport?.removeEventListener('resize', onVvChange)
  window.visualViewport?.removeEventListener('scroll', onVvChange)
  window.removeEventListener('resize', onVvChange)
  cancelAnimationFrame(kbRaf)
  // 队列条拖拽未结束就卸载：摘掉 window 监听与定时器
  if (qDrag.id) {
    qDrag.id = null
    window.removeEventListener('pointermove', onQDragMove)
    window.removeEventListener('pointerup', onQDragEnd)
    window.removeEventListener('pointercancel', onQDragEnd)
    window.removeEventListener('blur', onQDragEnd)
    cancelAnimationFrame(qDragRaf)
    window.clearTimeout(qDragSettleT)
    qFlipSettle()
  }
})
function onKeydown(e: KeyboardEvent) {
  if (e.key !== 'Escape') return
  // 需求 2026-12-05：图片放大态优先退出放大，不直接关面板
  if (previewImage.value) {
    e.stopPropagation()
    previewImage.value = null
    return
  }
  if (open.value) {
    e.stopPropagation()
    open.value = false
  }
}
/**
 * 点击视频区域（画面 / 控制条）是「播放 / 暂停视频」操作——**不关闭 AI 面板**（2026-12-13 用户需求）：
 * 「有时可能需要边看 AI 的回复边看视频，所以点击视频区域播放和暂停视频最好不要影响 AI 助手窗口的收放，
 *  点击其他区域不变，保留以往的惯例」。
 * 只排除播放器视频区（`.video-pane`，含画面、控制条、全屏字幕板块等看视频相关的点击）；
 * 点文稿区、工作台卡片、顶栏等其它地方仍按旧惯例收起面板。
 */
function isInsideVideoZone(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null
  if (!el || typeof el.closest !== 'function') return false
  return !!el.closest('.video-pane')
}
function onDocClick(e: MouseEvent) {
  if (!open.value) return
  const root = rootEl.value
  if (root && root.contains(e.target as Node)) return
  // 视频区域：桌面端播放/暂停视频不牵连面板收放（用户要边看回复边看视频，2026-12-13）；
  // **手机抽屉态例外**（2026-12-14 用户反馈「手机端 AI 窗口不好收」）：抽屉几乎盖满下半屏，
  // 剩下的可点区域主要是上面的视频画面——点它要能收起面板，否则手机上没有顺手的地方关窗口。
  if (isInsideVideoZone(e.target) && !drawerMode.value) return
  open.value = false
}
const rootEl = ref<HTMLElement | null>(null)
onMounted(() => {
  restoreSessions()
  switchSession(pageKeyOf())
  window.addEventListener('keydown', onKeydown)
  document.addEventListener('click', onDocClick, true)
  void loadConfig()
  void loadChatProviders()
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  document.removeEventListener('click', onDocClick, true)
})

/** 手机端：全宽底部抽屉 */
const drawerMode = computed(() => isNarrow.value)

/* ---------- 手机端软键盘避让（2026-12-13 用户真机反馈「键盘弹出后看不到输入框，要打一个字才被顶上来」）----------
 * 根因：抽屉面板按「布局视口」定位（bottom:0 + height:72vh）。键盘弹出时安卓浏览器一般只缩小「可视视口」
 * （window.innerHeight 不变），面板底部的输入区整个落在键盘后面；要等光标位置变化（打字）浏览器才把
 * 可视视口往下挪（visualViewport.offsetTop 变大）露出输入框。
 * 做法：监听 visualViewport 的 resize/scroll，键盘弹出（可视视口明显变矮）时按「可视视口的底边」给面板写
 * 内联 bottom / height，让面板整体落在键盘上方的可见区里——键盘一出现输入框就在；键盘收起即撤掉内联样式
 * 回到 72vh。双指缩放（scale>1）同样会让可视视口变小，那不是键盘，不处理。 */
const KB_MIN_COVERED = 120 // 可视视口被占高度阈值（px）：软键盘 ≥ 180；地址栏收放时 innerHeight 同步变化、差值≈0
const KB_MIN_PANEL = 190 // 可见区太矮（横屏弹键盘）时面板的保底高度：标题栏+提示条+输入区约 140px，再给消息列表留一行
const KB_LIST_MIN = 24 // 保底高度里留给消息列表的高度（一行）
const KB_GAP = 8 // 键盘弹出时面板与可见区上下边缘的留白（2026-12-13 口径，2026-12-14 回退后保留）
const kbStyle = ref<Record<string, string> | undefined>(undefined)
/** 面板内联样式 = 桌面锚定定位（panelStyle）+ 键盘避让（kbStyle，仅抽屉态）；两者不同时出现 */
const panelCss = computed(() => ({ ...(panelStyle.value || {}), ...(kbStyle.value || {}) }))
let kbRaf = 0
/**
 * 键盘避让（2026-12-13 落地，2026-12-14 加「焦点门」）。
 *
 * 2026-12-14 结论 ①：用户手机上「输入区与键盘之间约一个浏览器地址栏的空隙」页面侧修不掉——
 * 那条空隙是浏览器自己的底部地址栏（悬浮在页面之上），页面内容画不到它所在的区域。
 * 2026-12-14 结论 ②：该浏览器的 `visualViewport` 差值**在没有键盘时也可能 ≥120px**（地址栏/工具条被算成遮挡），
 * 于是「键盘已收起、面板仍被压矮成避让高度」——用户截图「图一太矮了，图二（72dvh）才是原本的高度」。
 * 修法=**焦点门**：只有面板里的输入控件真正获得焦点（键盘必然弹起）时才允许应用避让；
 * 没有焦点（普通浏览状态 / 键盘收起后失焦）= 永远走 CSS 的 72dvh 原高度。
 * 其余口径不变：`bottom = innerHeight − offsetTop − vv.height`、`height = max(vv.height − 16, minH)`。
 * `index.html` 的 `interactive-widget=resizes-content` 保留（旧内核忽略，新内核可能天然无缝）。
 */
/** 面板内输入控件是否有焦点（键盘避让的门） */
const kbFocused = ref(false)
/** 面板打开时（键盘未弹）的布局视口高度：用来判断键盘是否真的把布局视口缩小了 */
let layoutBase = 0
function onPanelFocusIn() {
  if (layoutBase <= 0) layoutBase = window.innerHeight
  kbFocused.value = true
  onVvChange()
}
function onPanelFocusOut() {
  kbFocused.value = false
  // 点发送/删除等按钮会先 blur 再 click：延后一点再重算，避免键盘还开着时把避让样式撤掉
  window.setTimeout(() => {
    if (!kbFocused.value) onVvChange()
  }, 150)
}
function applyKeyboardAvoid() {
  const vv = window.visualViewport
  if (!vv || !open.value || !drawerMode.value || !kbFocused.value) {
    kbStyle.value = undefined
    // 无焦点时基线跟随当前布局视口（含旋转/分屏/窗口缩放）；失焦瞬间键盘还开着也无害：
    // 下一次聚焦若不满足「缩小 80px」就回落 vv 公式，resizes-content 下 CSS bottom:0 仍然贴键盘
    if (!kbFocused.value) layoutBase = window.innerHeight
    return
  }
  const I = window.innerHeight
  /*
   * ★2026-12-14 用户真机测试页数据（关键）：该浏览器 `interactive-widget=resizes-content` **已生效**——
   * 键盘弹起时布局视口从 844 缩到 399（测试页 diag: innerHeight=399 / vv.height=400）。
   * 旧逻辑仍用 `innerHeight − vv.height` 往上顶，但视觉视口/布局视口两个 resize 事件有时序差，
   * 会读到 innerHeight=844 + vv.height=400 → bottom=444px，比真实键盘上沿多顶出一条缝（页面内容露出）。
   * 修法=**布局视口已经被键盘缩小**（innerHeight 比打开面板时的基线少 80px 以上）时：
   *   · 不再做任何 vv 计算，CSS `bottom:0` 本身就在键盘上沿；
   *   · 面板高度 = 当前布局视口高（铺满键盘上方可见区，输入框贴底）。
   * 只有布局视口没缩（resizes-visual 浏览器）才回落旧的 vv 避让公式。
   */
  const layoutShrunk = layoutBase > 0 && I < layoutBase - 80
  if (layoutShrunk) {
    kbStyle.value = {
      top: 'auto',
      bottom: '0',
      height: `${Math.round(I)}px`,
      maxHeight: 'none',
    }
    return
  }
  if (vv.scale > 1 || I - vv.height < KB_MIN_COVERED) {
    kbStyle.value = undefined
    return
  }
  // 保底高度按面板实际内容算：除了消息列表以外的固定部分（标题栏/提示条/队列条/编辑条/附件条/输入区）+ 列表留一行。
  // 可见区不够高时宁可顶部标题被裁（面板底边锚在键盘上沿），也保证底部输入框完整、不被面板裁掉。
  const el = panelEl.value
  const list = el?.querySelector<HTMLElement>('.ai-list')
  const minH = Math.max(KB_MIN_PANEL, el && list ? el.scrollHeight - list.clientHeight + KB_LIST_MIN : 0)
  kbStyle.value = {
    top: 'auto',
    // 可视视口可能已被浏览器向下挪过（offsetTop>0）：面板底边始终对齐可视视口底边=贴住键盘上沿
    bottom: `${Math.round(I - vv.offsetTop - vv.height)}px`,
    height: `max(${Math.round(vv.height - KB_GAP * 2)}px, ${Math.round(minH)}px)`,
    maxHeight: 'none',
  }
}
function onVvChange() {
  if (kbRaf) return
  kbRaf = requestAnimationFrame(() => {
    kbRaf = 0
    applyKeyboardAvoid()
    // 面板高度变了（键盘弹出/收起压矮或撑高消息列表）：本来就贴底看最新回复的，跟着重新贴底
    if (open.value && followBottom.value) scrollBottom()
  })
}
window.visualViewport?.addEventListener('resize', onVvChange)
window.visualViewport?.addEventListener('scroll', onVvChange)
// window.resize 也要听：resizes-content 下布局视口的缩小事件可能晚于视觉视口事件，
// 只听 vv 会留下上一帧用旧 innerHeight 算出的 bottom（用户真机缝隙的时序根因）
window.addEventListener('resize', onVvChange)
watch([open, drawerMode], () => {
  if (open.value && !kbFocused.value) layoutBase = window.innerHeight
  onVvChange()
})
// 键盘开着时队列条/编辑条/附件条的高度变了：保底高度要跟着重算（可见区很矮时它们会把输入框挤出面板）。
// 放在 nextTick 之后量，DOM 已更新
watch([() => curQueue.value.length, qEditId, () => pendingAttaches.value.length], () => {
  if (kbStyle.value) void nextTick(onVvChange)
})
const host = computed(() => chatHostEl.value)
</script>

<template>
  <Teleport :to="host ?? 'body'" :key="host ? 'fs' : 'body'">
    <div ref="rootEl" class="ai-root" :class="{ open }">
      <!-- 悬浮球（#19：真全屏 Teleport 宿主存在即不渲染；网页全屏/宽屏/手机视频全屏由 body 类 CSS 隐藏，面板保留可用）。
           2026-11-21：可拖动+松手贴边+20s 闲置半隐（交互细节见脚本区悬浮球段）。
           2026-12-14 用户反馈「关闭面板的悬浮球夹在输入框和键盘之间」：抽屉态面板打开时不再渲染球
           （抽屉本来就会盖住球；键盘避让后面板变矮、球从下方露出来夹在中间）——抽屉态收面板靠点面板外/视频区。 -->
      <button
        v-if="!host && !(drawerMode && open)"
        ref="ballEl"
        class="ai-ball"
        :class="{ dragging: ballDragging, idle: ballIdle, onleft: ballOnLeft, posed: ballPosed }"
        :style="ballStyle"
        :title="open ? '收起 AI 助手' : 'AI 助手'"
        @click.stop="onBallClick"
        @pointerdown="onBallDown"
        @pointerenter="onBallEnter"
      >
        <el-icon :size="22"><ChatDotRound v-if="!open" /><Close v-else /></el-icon>
      </button>

      <!-- 聊天面板 -->
      <div ref="panelEl" class="ai-panel" :class="{ drawer: drawerMode }" :style="panelCss" v-show="open"
        @click.stop @focusin="onPanelFocusIn" @focusout="onPanelFocusOut">
        <div class="ai-head">
          <div class="ai-title">AI 助手<span class="ai-page"> · {{ activeLabel }}</span></div>
          <!-- ★2026-12-08 #6④ 模型卡切换：只在有多张可用卡时出现（单卡用户不必多一个控件）。
               括号里显示服务端「实际生效」的卡名——与选中项不同时说明指定的卡已失效、已回退。 -->
          <el-dropdown
            v-if="chatProviders.length > 1"
            trigger="click"
            class="ai-model-pick"
            @command="onPickProvider"
          >
            <button class="ai-tg plain ai-model-btn" :title="`当前模型：${activeProviderName}（点击切换）`">
              <el-icon :size="13"><Cpu /></el-icon>
              <span class="ai-model-name">{{ activeProviderName }}</span>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item :command="null" :class="{ 'is-active-pick': pickedProviderId === null }">
                  跟随默认（对话专用卡 / 启用卡）
                </el-dropdown-item>
                <el-dropdown-item
                  v-for="p in chatProviders"
                  :key="p.id"
                  :command="p.id"
                  :class="{ 'is-active-pick': pickedProviderId === p.id }"
                >
                  {{ p.name }}<span v-if="p.model" class="ai-model-sub"> · {{ p.model }}</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <div class="ai-toggles">
            <button
              class="ai-tg"
              :class="{ on: thinkOn && !thinkOffReason, off: !!thinkOffReason }"
              :disabled="!!thinkOffReason"
              :title="thinkOffReason || (thinkOn ? '思考模式：开（思考模型输出思考过程）' : '思考模式：关')"
              @click="!thinkOffReason && (thinkOn = !thinkOn)"
            >
              <el-icon :size="13"><QuestionFilled /></el-icon>思考
            </button>
            <button
              class="ai-tg"
              :class="{ on: webOn && !webOffReason && !webOffPre, off: !!(webOffReason || webOffPre) }"
              :disabled="!!(webOffReason || webOffPre)"
              :title="webOffReason || webOffPre || (webOn ? '联网搜索：开' : '联网搜索：关')"
              @click="!(webOffReason || webOffPre) && (webOn = !webOn)"
            >
              <el-icon :size="13"><Search /></el-icon>联网
            </button>
            <button class="ai-tg plain" title="清空本页会话" @click="clearHistory">
              <el-icon :size="13"><Delete /></el-icon>
            </button>
            <!-- #83（2026-12-11）手动「从云端刷新」：与另一端（手机/电脑）会话立即对齐；
                 失败只提示、不打断对话；自动同步在打开面板/切页时已经做过一次 -->
            <button
              class="ai-tg plain"
              :disabled="syncing || streaming"
              :title="streaming ? '回复生成中，完成后再刷新' : '从云端刷新本页会话（跨设备同步）'"
              @click="manualSync"
            >
              <el-icon :size="13" :class="{ 'is-loading': syncing }"><RefreshRight /></el-icon>
            </button>
          </div>
        </div>
        <div v-if="webOffReason" class="ai-web-off">
          {{ webOffReason }}
          <el-button size="small" text type="primary" :icon="RefreshRight" @click="webRetry">重试</el-button>
        </div>
        <div v-if="thinkOffReason" class="ai-web-off">{{ thinkOffReason }}</div>
        <div v-if="visionOffReason" class="ai-web-off">{{ visionOffReason }}</div>
        <div v-if="voiceErr" class="ai-web-off ai-voice-err">
          {{ voiceErr }}
          <el-button size="small" text type="primary" @click="voiceErr = ''">知道了</el-button>
        </div>

        <div class="ai-list-wrap">
          <div ref="listEl" class="ai-list" @scroll="onListScroll" @click="onMsgClick">
          <template v-if="msgs.length">
            <div v-for="(m, i) in msgs" :key="i" class="ai-msg" :class="m.role">
              <!-- 思考过程（可折叠）：流式思考中显示动画 -->
              <div v-if="m.role === 'assistant' && m.reasoning" class="ai-think">
                <button class="ai-think-head" @click="toggleThink(i)">
                  <template v-if="streaming && i === msgs.length - 1 && !m.content">
                    <el-icon class="is-loading" :size="12"><Loading /></el-icon> 思考中…
                  </template>
                  <template v-else>思考过程</template>
                  <span class="ai-think-arrow">{{ thinkExpanded.has(i) ? '收起' : '展开' }}</span>
                </button>
                <div v-show="thinkExpanded.has(i)" class="ai-think-body">{{ m.reasoning }}</div>
              </div>
              <template v-if="m.role === 'assistant'">
                <!-- #23 文稿检索中间态（流式过程可见；正文开始后仍保留，展示 AI 查过哪些段） -->
                <div v-if="m.toolNotes?.length" class="ai-tools">
                  <span v-for="(t, ti) in m.toolNotes" :key="ti" class="ai-tool">🔍 {{ t }}</span>
                </div>
                <div class="bubble" v-html="mdOf(m)" />
                <div v-if="m.content || m.reasoning" class="msg-acts">
                  <button class="msg-act" title="复制回复" @click="copyMsg(m)">
                    <el-icon :size="12"><DocumentCopy /></el-icon>
                  </button>
                </div>
              </template>
              <template v-else>
                <div v-if="m.images?.length" class="msg-imgs">
                  <!-- 需求 2026-12-05：点图放大查看（面板内 lightbox，Esc/点遮罩关闭） -->
                  <img
                    v-for="(src, i) in m.images"
                    :key="i"
                    :src="src"
                    alt=""
                    class="msg-img"
                    title="点击放大"
                    @click.stop="openImagePreview(src)"
                  />
                </div>
                <div v-if="m.attachments?.length" class="msg-atts">
                  <span v-for="(a, i) in m.attachments" :key="i" class="msg-att">📎 {{ a.name }}（抽取 {{ a.chars }} 字）</span>
                </div>
                <!-- 2026-12-11：引导消息状态（回复中断后作为下一轮立即发送；排队等待的消息在输入区上方的队列条里） -->
                <div v-if="m.steer" class="msg-queue-tag">
                  <span class="mqt-dot" />
                  引导中：当前回复停下后立即发送
                </div>
                <!-- 修改态：就地编辑，确认后截断其后内容重新生成 -->
                <div v-if="editingIdx === i" class="msg-edit">
                  <textarea v-model="editText" rows="3" @keydown="onEditKeydown" />
                  <div class="msg-edit-ops">
                    <button class="me-cancel" @click="cancelEdit">取消</button>
                    <button class="me-ok" @click="confirmEdit">发送</button>
                  </div>
                </div>
                <div v-else class="bubble">{{ m.content }}</div>
                <!-- #58（2026-12-04）：操作行只给最新一条用户消息；撤回实为删除 → 垃圾桶图标 -->
                <div v-if="editingIdx !== i && i === lastUserIdx" class="msg-acts">
                  <button class="msg-act" title="修改并重新生成" :disabled="streaming" @click="startEdit(i)">
                    <el-icon :size="12"><EditPen /></el-icon>
                  </button>
                  <button class="msg-act" title="删除该问答" :disabled="streaming" @click="recallMsg(i)">
                    <el-icon :size="12"><Delete /></el-icon>
                  </button>
                </div>
              </template>
              <!-- #65：「已记住」胶囊（哨兵协议写入成功；点 × 撤销该条记忆） -->
              <div v-if="m.role === 'assistant' && m.memos?.length" class="ai-memos">
                <span v-for="mm in m.memos" :key="mm.id" class="ai-memo-chip" :title="mm.scope === 'global' ? '账号级记忆' : `作用域：${mm.scope}`">
                  <el-icon :size="11"><CollectionTag /></el-icon>已记住「{{ mm.title }}」
                  <button class="ai-memo-x" title="撤销这条记忆" @click.stop="undoMemo(m, mm.id)">×</button>
                </span>
              </div>
              <div v-if="m.error" class="ai-err">{{ m.error }}</div>
            </div>
          </template>
          <div v-else class="ai-empty">
            AI 助手：每个页面独立记忆会话；播放器/数据分析/工作台页自动带上页面数据做针对性问答，其余页面纯聊天。
          </div>
          </div>
          <!-- 悬浮胶囊（2026-12-05 晚用户口径，对齐主流 AI 聊天）：
               ①显隐=仅在「不在底部」时出现，滚到最底部隐去、再滚离又出现；
               ②语义=往上翻历史时「回到本轮起点」（上箭头，单击=当前轮提问置顶，双击=回聊天最顶部）；
                 顶部或往下滚（仍未到底）时「回到底部」（箭头转动朝下，单击=平滑回底）。
               箭头用 rotate 过渡做出「转动」观感。 -->
          <button
            v-if="showChip"
            class="ai-follow-btn"
            :class="{ 'arrow-down': chipToBottom }"
            :title="chipToBottom ? '回到底部' : '单击回到本轮起点（本轮提问置顶） · 双击回到聊天顶部'"
            @click="onFollowChipClick"
            @dblclick.stop.prevent="onFollowChipDblClick"
          >
            <span class="ai-follow-arrow">
              <el-icon :size="12"><Bottom /></el-icon>
            </span>
            <span class="ai-follow-label">{{ chipToBottom ? '回到底部' : '回到本轮起点' }}</span>
          </button>
        </div>

        <!-- 2026-12-11 回复中发送消息的排队条（参考图）：每行 = 拖动把手 / 内容 / 立即 · 编辑 · 删除。
             队首正在编辑时整个队列挂起（见 takeNextPending）：AI 回复完也不发，等编辑结束 -->
        <div v-if="curQueue.length" ref="queueEl" class="ai-queue" :class="{ dragging: qDrag.moved }">
          <!-- #84/#85 队列暂停条：上一条回复失败 / 用户点了「停止」→ 排队消息原地等待不自动发，点某条「立即」才继续 -->
          <div v-if="curQueuePause" class="ai-q-pause" :class="curQueuePause" :title="queuePauseTitle">
            <el-icon :size="12"><Warning /></el-icon>
            <span class="ai-q-pause-tip">{{ curQueuePause === 'stopped' ? '已停止生成，队列已暂停' : '上一条回复失败，队列已暂停' }}</span>
            <b>点「立即」继续</b>
          </div>
          <div
            v-for="it in curQueue"
            :key="it.id"
            class="ai-q-row"
            :class="{ editing: qEditId === it.id, drag: qDrag.moved && qDrag.id === it.id }"
            :data-qid="it.id"
            :style="qDrag.moved && qDrag.id === it.id ? { transform: `translateY(${qDrag.dy}px)` } : undefined"
          >
            <span
              class="ai-q-grip"
              :title="qEditId === it.id ? '编辑中的消息不能拖动' : '按住上下拖动，调整发送顺序'"
              @pointerdown="onQGripDown($event, it)"
            >⠿</span>
            <div class="ai-q-body" :title="it.text">
              <span v-if="it.atts.length" class="ai-q-att">📎 {{ it.atts.length }}</span>
              <span class="ai-q-text">{{ it.text || '（仅附件）' }}</span>
            </div>
            <div class="ai-q-ops">
              <!-- 编辑中的行只留笔图标（同参考图）：改完点发送键确认，或点输入区上方的「取消」 -->
              <button v-if="qEditId === it.id" class="ai-q-op on" title="正在编辑：发送键 = 确认修改，Esc / 取消 = 原样回队列">
                <el-icon :size="13"><EditPen /></el-icon>
              </button>
              <template v-else>
                <button class="ai-q-now" title="立即发送：中断当前回复，这条作为下一轮" @click="sendQueueNow(it)">
                  <el-icon :size="12"><Top /></el-icon>立即
                </button>
                <button class="ai-q-op" title="编辑" @click="startQueueEdit(it)">
                  <el-icon :size="13"><EditPen /></el-icon>
                </button>
                <button class="ai-q-op" title="删除这条排队消息" @click="removeQueueItem(it)">
                  <el-icon :size="13"><Delete /></el-icon>
                </button>
              </template>
            </div>
          </div>
        </div>
        <!-- 排队消息编辑态（复用主输入框）：发送键 / Enter = 确认修改，Esc / 取消 = 原样回队 -->
        <div v-if="qEditId" class="ai-q-editbar">
          <el-icon :size="12"><EditPen /></el-icon>
          <span class="ai-q-edittip">正在编辑排队消息<template v-if="queueHeldByEdit"> · 回复已结束，完成后就发送</template></span>
          <button class="ai-q-cancel" @click="cancelQueueEdit">取消</button>
        </div>
        <!-- #57：统一待发送附件列表（图片缩略图 + 文档行 + 计数 x/8）；排队消息编辑态下显示的是那条消息的附件，可增删 -->
        <div v-if="pendingAttaches.length" class="ai-pending">
          <span v-for="(a, i) in pendingAttaches" :key="i" class="ai-pend-item">
            <template v-if="a.kind === 'image'">
              <img :src="a.dataUrl" class="ai-pend-img" alt="" />
            </template>
            <span v-else class="ai-pend-att">📎 {{ a.name }}（{{ a.chars }} 字）</span>
            <button class="ai-pend-x" @click="removeAttach(i)">×</button>
          </span>
          <span class="ai-pend-count">{{ pendingAttaches.length }}/{{ MAX_ATTACH }}</span>
        </div>
        <!-- 回复中继续发送的提示条（2026-12-11）：队列条出现后由队列条自解释，不再重复显示。
             2026-12-13 用户需求：设置里可关掉这行提示（默认开）——uiPrefs.aiStreamHint -->
        <div v-if="streaming && !curQueue.length && uiPrefs.aiStreamHint" class="ai-stream-hint">{{ streamSendHint }}</div>
        <div class="ai-input">
          <!-- #57：图片与文档合并为一个附件入口（2026-12-11：回复中也可发送附件→排队/引导） -->
          <button class="ai-ico" :title="visionOffReason || '附件（图片 / txt / md / pdf / docx，可直接粘贴图片）'" @click="pickAttach">
            <el-icon :size="16"><Paperclip /></el-icon>
          </button>
          <!-- ★2026-12-08 #8③ 语音输入：点一下开始录、再点停止并转写（转写中禁用） -->
          <button
            class="ai-ico ai-voice"
            :class="{ recording: voiceOn }"
            :disabled="streaming || voiceBusy"
            :title="voiceBusy ? '正在识别…' : voiceOn ? '点击结束录音并转文字' : '语音输入（用 设置→语音识别 里已配的卡转文字）'"
            @click="voiceOn ? endVoice() : startVoice()"
          >
            <el-icon :size="16"><Microphone /></el-icon>
            <span v-if="voiceOn" class="ai-voice-time">{{ fmtVoiceSec(voiceSec) }}</span>
          </button>
          <textarea
            ref="inputEl"
            v-model="input"
            rows="2"
            :placeholder="inputPlaceholder"
            @keydown.enter.exact.prevent="send"
            @keydown.esc="onInputEsc"
            @paste="onPaste"
          />
          <!-- 需求 2026-12-05：AI 回复中发送键位变「停止」；2026-12-11 起回复中也能继续发消息（排队/引导）。
               2026-12-13 用户需求：回复中「停止」「发送」并排两个键只留一个——回复中且输入框没有内容=停止，
               输入框有文字/附件=换回发送（sendBtnIsStop）；编辑排队消息时发送键 = 确认修改（title 见 sendTitle） -->
          <button
            class="ai-send"
            :class="{ 'ai-stop': sendBtnIsStop }"
            :disabled="!sendBtnIsStop && !input.trim() && !pendingAttaches.length"
            :title="sendBtnIsStop ? '停止生成' : sendTitle"
            @click="sendBtnIsStop ? stopStream() : send()"
          >
            <span v-if="sendBtnIsStop" class="ai-stop-sq" />
            <el-icon v-else :size="16"><Promotion /></el-icon>
          </button>
          <input ref="attachInput" type="file" accept="image/*,.txt,.md,.pdf,.docx" multiple hidden @change="onAttachChosen" />
        </div>
      </div>
    </div>
    <!-- 需求 2026-12-05：图片放大查看（点遮罩 / Esc 关闭） -->
    <div v-if="previewImage" class="ai-img-lightbox" @click="closeImagePreview">
      <img :src="previewImage" alt="" class="ai-img-zoom" @click.stop />
      <button class="ai-img-zoom-close" title="关闭" @click="closeImagePreview">×</button>
    </div>
  </Teleport>
</template>

<style scoped>
.ai-root {
  position: fixed;
  right: 20px;
  bottom: 20px;
  z-index: 3000;
}
.ai-ball {
  /* 2026-11-21 拖动悬浮球：fixed 定位。未拖过（:not(.posed)）用 right/bottom 显式锚右下
     ——球 fixed 后脱离文档流不再撑开 .ai-root，靠「静态位置」落位会掉到 root 的 0 尺寸点上
     （实测默认位半出视口：桌面 right:-26px、390 下 378+42>390）；拖过后内联 left/top 接管 */
  position: fixed;
  width: 46px;
  height: 46px;
  border-radius: 50%;
  border: 1px solid var(--v2n-border);
  background: var(--el-color-primary);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.25);
  /* left/top 贴边吸附动画 + 触屏拖动手势接管（防滚动冲突）+ 防选中 */
  transition: transform 0.15s, left 0.25s ease-out, top 0.25s ease-out, opacity 0.3s;
  touch-action: none;
  user-select: none;
  -webkit-user-select: none;
}
.ai-ball:not(.posed) {
  right: 20px;
  bottom: 20px;
}
.ai-ball:hover {
  transform: scale(1.06);
}
.ai-ball.dragging {
  transition: none !important;
  cursor: grabbing;
}
/* 闲置半隐：缩进边缘 42%+降透明度（hover 由 JS 先摘 idle 类，不与 hover scale 冲突） */
.ai-ball.idle {
  opacity: 0.55;
}
.ai-ball.idle.onleft {
  transform: translateX(-42%) scale(0.92);
}
.ai-ball.idle:not(.onleft) {
  transform: translateX(42%) scale(0.92);
}
/* #19（2026-11-17）：网页全屏/宽屏/手机视频全屏等 CSS 态沉浸布局中隐藏悬浮球（body 类由 Player 切换；真全屏走 v-if） */
:global(body.v2n-ai-ball-hide .ai-ball) {
  display: none;
}
.ai-root:not(.open) .ai-panel {
  display: none;
}
.ai-panel {
  position: fixed;
  right: 20px;
  bottom: 76px;
  width: 380px;
  height: 560px;
  max-height: calc(100vh - 110px);
  display: flex;
  flex-direction: column;
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  border-radius: 14px;
  box-shadow: 0 12px 40px rgba(0, 0, 0, 0.22);
  overflow: hidden;
}
.ai-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-bottom: 1px solid var(--v2n-border);
}
.ai-title {
  font-weight: 600;
  color: var(--v2n-heading);
  font-size: 14px;
  flex: 1;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.ai-page {
  font-size: 12px;
  font-weight: 400;
  color: var(--v2n-text-dim);
}
/* ★2026-12-08 #8③ 语音输入按钮 */
.ai-voice {
  position: relative;
}
/* 录音中：变红并轻微脉动，明确「正在录」 */
.ai-voice.recording {
  color: #f56c6c;
  animation: ai-voice-pulse 1.2s ease-in-out infinite;
}
@keyframes ai-voice-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.45; }
}
/* 录音中在图标旁显示计时（绝对定位，不挤占按钮宽度） */
.ai-voice-time {
  position: absolute;
  top: -7px;
  right: -12px;
  font-size: 10px;
  font-variant-numeric: tabular-nums;
  color: #f56c6c;
  background: var(--v2n-panel, #fff);
  padding: 0 2px;
  border-radius: 3px;
  white-space: nowrap;
}
.ai-voice-err {
  color: #e6a23c;
}

/* ★2026-12-08 #6④ 模型卡切换（面板顶部小按钮 + 下拉） */
.ai-model-pick {
  flex: none;
  margin-left: 6px;
}
.ai-model-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 150px;
}
/* 卡名过长省略（卡名是用户自己起的，可能很长） */
.ai-model-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 118px;
}
/* 下拉里的模型名小字 */
.ai-model-sub {
  color: var(--v2n-text-dim, #8b93a5);
  font-size: 12px;
}
/* 当前选中项加粗标记（el-dropdown-item 没有内置 active 态） */
:deep(.el-dropdown-menu__item.is-active-pick) {
  color: var(--v2n-accent, #3b82f6);
  font-weight: 600;
}
/* 手机端：标题占宽，模型按钮只留图标（卡名进 title） */
@media (max-width: 768px) {
  .ai-model-btn .ai-model-name {
    display: none;
  }
  .ai-model-btn {
    max-width: none;
  }
}

.ai-toggles {
  display: flex;
  gap: 6px;
}
.ai-tg {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel-2);
  color: var(--v2n-text-dim);
  border-radius: 12px;
  padding: 3px 9px;
  font-size: 12px;
  cursor: pointer;
}
.ai-tg.on {
  background: var(--el-color-primary-light-9);
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
}
.ai-tg.off {
  opacity: 0.55;
  cursor: not-allowed;
}
.ai-tg.plain {
  padding: 3px 7px;
}
.ai-web-off {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  font-size: 12px;
  color: var(--el-color-warning-dark-2);
  background: var(--el-color-warning-light-9);
  border-bottom: 1px solid var(--el-color-warning-light-7);
}
.ai-list-wrap {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  position: relative;
}
.ai-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden; /* 2026-11-24：聊天内容区禁止横向滚动（用户反馈回复内容撑出左右滚动条）——宽表格由 .ai-table-wrap 内部横滚 */
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
/* #32 流式停跟期间的「回到底部」悬浮钮（居中悬浮在消息列表底部） */
/* #65 「已记住」胶囊（哨兵协议写入成功，可点 × 撤销） */
.ai-memos {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
}
.ai-memo-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
  padding: 3px 8px;
  border-radius: 999px;
  font-size: 12px;
  color: var(--el-color-success);
  background: color-mix(in srgb, var(--el-color-success) 10%, transparent);
  border: 1px solid color-mix(in srgb, var(--el-color-success) 30%, transparent);
}
.ai-memo-chip .ai-memo-x {
  border: 0;
  background: transparent;
  color: inherit;
  cursor: pointer;
  font-size: 13px;
  line-height: 1;
  padding: 0 0 0 2px;
  opacity: 0.7;
}
.ai-memo-chip .ai-memo-x:hover { opacity: 1; }

.ai-follow-btn {
  position: absolute;
  bottom: 10px;
  left: 50%;
  transform: translateX(-50%);
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 5px 12px;
  border-radius: 999px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  color: var(--el-text-color-regular);
  font-size: 12px;
  line-height: 1;
  box-shadow: 0 4px 14px rgba(0, 0, 0, 0.14);
  cursor: pointer;
  z-index: 2;
  white-space: nowrap;
}
.ai-follow-btn:hover {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary-light-5);
}

/* 悬浮胶囊（2026-12-05 晚）：双语义箭头——「回到本轮起点」=上箭头（默认 rotate 180deg），
   「回到底部」=下箭头（.arrow-down 归零）；rotate 过渡做出「转动」观感。
   挂载/切换时 0.18s 淡入上浮，和主流 AI 聊天观感一致 */
.ai-follow-btn .ai-follow-arrow {
  display: inline-flex;
  transform: rotate(180deg); /* 默认（回到本轮起点）= 箭头朝上 */
  transition: transform 0.28s cubic-bezier(0.4, 0, 0.2, 1);
}
.ai-follow-btn.arrow-down .ai-follow-arrow {
  transform: rotate(0deg); /* 回到底部 = 箭头朝下（Bottom 图标本身朝下） */
}
.ai-follow-btn {
  animation: ai-follow-in 0.18s ease-out;
}
@keyframes ai-follow-in {
  from { opacity: 0; transform: translate(-50%, 6px); }
  to { opacity: 1; transform: translate(-50%, 0); }
}
.ai-follow-label {
  white-space: nowrap;
}
.ai-empty {
  margin: auto;
  font-size: 12px;
  color: var(--v2n-text-dim);
  text-align: center;
  padding: 0 20px;
  line-height: 1.7;
}
.ai-msg {
  display: flex;
  flex-direction: column;
  max-width: 92%;
}
.ai-msg.user {
  align-self: flex-end;
  align-items: flex-end;
}
.ai-msg.assistant {
  align-self: flex-start;
  align-items: flex-start;
}
.bubble {
  padding: 8px 12px;
  border-radius: 12px;
  font-size: 13px;
  line-height: 1.65;
  word-break: break-word;
  overflow-wrap: anywhere;
  max-width: 100%;
  box-sizing: border-box;
}
.ai-msg.user .bubble {
  background: var(--el-color-primary);
  color: #fff;
  white-space: pre-wrap;
}
.ai-msg.assistant .bubble {
  background: var(--v2n-panel-2);
  border: 1px solid var(--v2n-border);
  color: var(--v2n-text);
  /* 2026-11-24 用户反馈「回复内容导致聊天窗口可左右滚动」：.ai-msg.assistant 是 align-items:flex-start
     （气泡按内容宽左对齐）→ 气泡宽度=fit-content，内容里宽表格会把气泡撑到 572px 而无视 .ai-msg 的
     92% 上限（实测溢出 252px 撑出 .ai-list 横向滚动条）；max-width:100% 把气泡钉回父级宽度，
     min-width:0 解除 flex 自动最小尺寸，气泡内的宽表格交给 .ai-table-wrap 自己横滚 */
  max-width: 100%;
  min-width: 0;
  box-sizing: border-box; /* content-box 下 width:100% 不含 padding，仍会溢出 24px */
}
.ai-msg.assistant .bubble :deep(p) {
  margin: 0 0 6px;
}
.ai-msg.assistant .bubble :deep(p:last-child) {
  margin-bottom: 0;
}
.ai-msg.assistant .bubble :deep(ul),
.ai-msg.assistant .bubble :deep(ol) {
  margin: 4px 0;
  padding-left: 18px;
}
.ai-msg.assistant .bubble :deep(code) {
  background: var(--v2n-border);
  border-radius: 4px;
  padding: 0 4px;
  font-size: 12px;
}
/* ---------- 回复中的代码块 / 缩进块（2026-12-13 用户截图反馈「回复内容怎么溢出了」）-----------
 * 现象：模型用 ``` 围栏（或行首缩进）输出 ASCII 示意图时，marked 渲染成 <pre><code>；
 * pre 默认 `white-space: pre` **不折行**、也没有滚动，长行直接冲出气泡右边界、被面板裁掉
 * （截图里右侧的「3:1」「作者日」等被切断，且灰底条带延伸出气泡）。
 * 与表格（d0 已修）同一套口径：**代码块自己横向滚动**，保留原排版（ASCII 图的对齐不能靠折行破坏）。
 * ① pre = 滚动容器：overflow-x auto + thin 滚动条（与表格一致，提示可滑动）+ max-width:100% 防撑宽；
 * ② code 宽度 max-content（按内容真实宽排版，避免被压缩）+ min-width:100%（短内容仍铺满）；
 * ③ 背景/内边距挪到 pre 上、code 去掉行内 code 的灰底与 padding（否则整块会变成裁边的色块）；
 * ④ tab-size 固定，等宽字体，行高稍紧。 */
.ai-msg.assistant .bubble :deep(pre) {
  margin: 8px 0;
  padding: 8px 10px;
  background: var(--v2n-border);
  border-radius: 6px;
  overflow-x: auto;
  overflow-y: hidden;
  -webkit-overflow-scrolling: touch;
  scrollbar-width: thin;
  max-width: 100%;
  box-sizing: border-box;
  tab-size: 4;
}
.ai-msg.assistant .bubble :deep(pre)::-webkit-scrollbar {
  height: 6px;
}
.ai-msg.assistant .bubble :deep(pre)::-webkit-scrollbar-thumb {
  background: rgba(144, 147, 153, 0.45);
  border-radius: 3px;
}
.ai-msg.assistant .bubble :deep(pre)::-webkit-scrollbar-track {
  background: transparent;
}
.ai-msg.assistant .bubble :deep(pre code) {
  display: block;
  background: none;
  border-radius: 0;
  padding: 0;
  white-space: pre;
  width: max-content;
  min-width: 100%;
  font-size: 12px;
  line-height: 1.55;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, 'Liberation Mono', monospace;
}
/* ---------- 回复中的 Markdown 表格（2026-11-23 初修 + 2026-11-24 根本修复）----------
 * 现象演进：11-23 修了「短 token 被逐字符拆行」（bubble 的 word-break:anywhere）与「窗口被撑出横滚」；
 * 但表格仍是 width:auto —— **auto 布局会向容器宽度妥协**：把「可逐字断行的中文列」压到 min-content
 * （1 个字宽、30 行竖排），而 nowrap 列保住宽度，导致「含义列变单字柱、右侧列被裁」（11-24 用户截图）。
 * 根本修法（布局算法层）：
 * ① 表格 width:max-content + min-width:100%——按内容完整宽度排版，超出容器由 .ai-table-wrap 真横滚
 *   （内容少的短表 min-width:100% 仍铺满容器、不产生滚动）；
 * ② 每列 min-width:3.5em 保底（杜绝压成单字柱）+ max-width:16em 上限（超长单元格在此换行，
 *   防单列把表撑到几千 px）；
 * ③ 断行口径 word-break:normal + overflow-wrap:break-word——中文按字、英文按词正常换行，
 *   仅超长无空格串才强制断（「4:47」这类短 token 在 ASCII 断行规则下天然不断，无需 nowrap）；
 * ④ 只保留首列 nowrap（序号/条件等短列），末列放开换行——长文本列（如「在本案例里的对应」）
 *   不再撑宽或溢出；
 * ⑤ 细滚动条样式提示「可横向滑动」+ 视觉沿用站内表格语言（描边+表头强调+斑马纹+首列加粗） */
.ai-msg.assistant .bubble :deep(.ai-table-wrap) {
  margin: 8px 0;
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
  border-radius: 6px;
  scrollbar-width: thin;
}
.ai-msg.assistant .bubble :deep(.ai-table-wrap)::-webkit-scrollbar {
  height: 6px;
}
.ai-msg.assistant .bubble :deep(.ai-table-wrap)::-webkit-scrollbar-thumb {
  background: var(--v2n-border);
  border-radius: 3px;
}
.ai-msg.assistant .bubble :deep(.ai-table-wrap)::-webkit-scrollbar-track {
  background: transparent;
}
.ai-msg.assistant .bubble :deep(.ai-table-wrap table) {
  border-collapse: collapse;
  font-size: 12.5px;
  line-height: 1.5;
  margin: 0;
  width: max-content; /* 关键：不向容器宽妥协（auto 会把中文列压成单字柱）*/
  min-width: 100%; /* 短表铺满容器 */
  max-width: none;
}
.ai-msg.assistant .bubble :deep(th),
.ai-msg.assistant .bubble :deep(td) {
  border: 1px solid var(--v2n-border);
  padding: 4px 9px;
  text-align: left;
  vertical-align: top;
  word-break: normal;
  overflow-wrap: break-word;
  min-width: 3.5em; /* 每列保底约 4 个汉字宽 */
  max-width: 16em; /* 超长单元格在此换行，防单列撑爆 */
}
.ai-msg.assistant .bubble :deep(th) {
  background: rgba(91, 140, 255, 0.1);
  font-weight: 600;
  white-space: nowrap;
}
.ai-msg.assistant .bubble :deep(tbody tr:nth-child(2n)) {
  background: rgba(91, 140, 255, 0.06);
}
/* 首列加粗（序号/条件列）——**不 nowrap**：长首列内容允许换行，避免表格被撑得
 * 过宽（短 token 如「10」「A1」在 word-break:normal 下天然不断行） */
.ai-msg.assistant .bubble :deep(td:first-child) {
  font-weight: 600;
}
/* 表格单元格内的时间戳胶囊：与相邻文字留间距、自身不换行（用户截图：胶囊与文字挤在一起） */
.ai-msg.assistant .bubble :deep(td .chat-ts),
.ai-msg.assistant .bubble :deep(th .chat-ts) {
  margin: 0 2px;
  white-space: nowrap;
}
/* 首列冻结（sticky）已于 2026-11-30 按用户决定移除：横滑时整表一起移动，
 * 行语义列不驻留（此前 11-24 的冻结与左右滚动直觉冲突）。表格还原 collapse+全边框；
 * td:first-child 保持无 nowrap（长首列换行，防表格被撑得过宽） */
/* 时间戳胶囊（点击 seek） */
.ai-msg .bubble :deep(.chat-ts) {
  display: inline-block;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  border-radius: 4px;
  padding: 0 6px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}
.ai-think {
  width: 100%;
  margin-bottom: 4px;
}
/* #23 文稿检索中间态胶囊 */
.ai-tools {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-bottom: 4px;
}
.ai-tool {
  display: inline-flex;
  align-items: center;
  font-size: 12px;
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  border-radius: 8px;
  padding: 2px 8px;
}
.ai-think-head {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: 1px dashed var(--v2n-border);
  background: transparent;
  color: var(--v2n-text-dim);
  border-radius: 10px;
  padding: 3px 9px;
  font-size: 12px;
  cursor: pointer;
}
.ai-think-arrow {
  opacity: 0.7;
}
.ai-think-body {
  margin-top: 4px;
  padding: 8px 10px;
  border-radius: 10px;
  background: var(--v2n-panel-2);
  border: 1px dashed var(--v2n-border);
  font-size: 12px;
  color: var(--v2n-text-dim);
  white-space: pre-wrap;
  max-height: 200px;
  overflow-y: auto;
}
.ai-err {
  margin-top: 4px;
  font-size: 12px;
  color: var(--el-color-danger);
  background: var(--el-color-danger-light-9);
  border-radius: 8px;
  padding: 5px 9px;
  align-self: flex-start;
  /* 报错瞬时化：出现后 5.5s 开始淡出（6s 由 JS 移除），不永久占据聊天流 */
  animation: ai-err-fade 6s forwards;
}
@keyframes ai-err-fade {
  0%, 92% { opacity: 1; }
  100% { opacity: 0; }
}
.msg-imgs {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-bottom: 4px;
}
.msg-img {
  width: 120px;
  max-height: 90px;
  object-fit: cover;
  border-radius: 8px;
  border: 1px solid var(--v2n-border);
  display: block;
}
.msg-atts {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-bottom: 4px;
}
.msg-att {
  font-size: 12px;
  color: var(--v2n-text-dim);
  background: var(--v2n-panel-2);
  border: 1px dashed var(--v2n-border);
  border-radius: 8px;
  padding: 3px 8px;
}
/* 撤回/修改操作行：常显弱化（0.45）保证触屏可发现可点（部分安卓 WebView 报 hover:hover，
   依赖 hover:none 媒体查询不可靠），桌面悬停/聚焦加深 */
.msg-acts {
  display: flex;
  gap: 4px;
  margin-top: 3px;
  opacity: 0.45;
  transition: opacity 0.15s;
}
.ai-msg:hover .msg-acts,
.ai-msg:focus-within .msg-acts {
  opacity: 1;
}
/* 引导消息的状态胶囊（2026-12-11）：排队等待的消息不进消息列表，在输入区上方的队列条里 */
.msg-queue-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-top: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(91, 140, 255, 0.12);
  color: var(--v2n-accent, #3b82f6);
  font-size: 11px;
  line-height: 1.5;
}
.mqt-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
  opacity: 0.5;
  animation: mqtPulse 1.2s ease-in-out infinite;
}
@keyframes mqtPulse {
  0%, 100% { opacity: 0.35; }
  50% { opacity: 1; }
}
.msg-act {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 6px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel-2);
  color: var(--v2n-text-dim);
  cursor: pointer;
}
.msg-act:hover {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary);
}
.msg-act:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
/* 修改态：就地编辑框 + 取消/发送 */
.msg-edit {
  width: 100%;
}
.msg-edit textarea {
  width: 100%;
  box-sizing: border-box;
  resize: vertical;
  border: 1px solid var(--el-color-primary);
  background: var(--v2n-panel-2);
  color: var(--v2n-text);
  border-radius: 10px;
  padding: 8px 10px;
  font-size: 13px;
  font-family: inherit;
  line-height: 1.55;
  outline: none;
}
.msg-edit-ops {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 6px;
}
.msg-edit-ops button {
  border: 1px solid var(--v2n-border);
  border-radius: 8px;
  font-size: 12px;
  padding: 4px 12px;
  cursor: pointer;
  background: transparent;
  color: var(--v2n-text-dim);
}
.msg-edit-ops .me-ok {
  background: var(--el-color-primary);
  border-color: var(--el-color-primary);
  color: #fff;
}
.ai-pending {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px 0;
  flex-wrap: wrap;
}
.ai-pend-item,
.ai-pend-att {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--v2n-text-dim);
}
.ai-pend-img {
  width: 56px;
  height: 40px;
  object-fit: cover;
  border-radius: 6px;
  border: 1px solid var(--v2n-border);
  display: block;
}
/* #57 附件计数 x/8 */
.ai-pend-count {
  font-size: 11px;
  color: var(--v2n-text-dim);
  margin-left: auto;
}
.ai-pend-x {
  border: none;
  background: rgba(0, 0, 0, 0.55);
  color: #fff;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  font-size: 11px;
  line-height: 1;
  cursor: pointer;
  position: absolute;
  right: -4px;
  top: -4px;
}
.ai-ico {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel-2);
  color: var(--v2n-text-dim);
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}
.ai-ico:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
.ai-input {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  padding: 10px;
  border-top: 1px solid var(--v2n-border);
}
/* 回复中继续发送的说明条（2026-12-11）：贴在输入区上方，不占列表空间；队列条出现后隐藏（避免重复占高） */
.ai-stream-hint {
  padding: 6px 12px 0;
  font-size: 11.5px;
  line-height: 1.4;
  color: var(--v2n-text-dim);
}
/* ---------- 回复中发送消息的排队条（2026-12-11 按参考图优化）----------
   贴在输入区上方：每行 = 拖动把手 / 内容（单行省略）/ 立即 · 编辑 · 删除。
   操作常显不靠 hover（触屏可达，同 .msg-acts 的口径）；最多约 3.5 行（露出半行提示下面还有），
   滚动条隐藏：被拖行 transform 出可视区时 overflow 会瞬时变大，显示滚动条会让整条宽度抖动 */
.ai-queue {
  position: relative; /* 行的 offsetTop 以队列条为基准（拖拽槽位计算用） */
  flex: none;
  max-height: 147px;
  overflow-y: auto;
  overflow-x: hidden;
  overscroll-behavior: contain; /* 队列条滚到底不带动外层 */
  scrollbar-width: none;
  border-top: 1px solid var(--v2n-border);
}
.ai-queue::-webkit-scrollbar {
  display: none;
}
.ai-queue.dragging {
  user-select: none;
  -webkit-user-select: none;
}
/* 队列暂停条（#84/#85）：固定在队列条顶部，下方排队行照常可滚动/编辑/删除 */
.ai-q-pause {
  position: sticky;
  top: 0;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 6px 10px;
  font-size: 12px;
  line-height: 1.2;
  color: var(--v2n-text-dim);
  background: var(--v2n-panel-2);
  border-bottom: 1px dashed var(--v2n-border);
}
.ai-q-pause.failed {
  color: var(--el-color-warning);
  background: var(--el-color-warning-light-9);
  border-bottom-color: var(--el-color-warning-light-7);
}
.ai-q-pause-tip {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ai-q-pause b {
  flex: none;
  font-weight: 500;
  color: var(--v2n-heading);
}
.ai-q-row {
  position: relative;
  display: flex;
  align-items: center;
  gap: 4px;
  min-height: 42px;
  padding: 0 6px 0 2px;
  box-sizing: border-box;
  background: var(--v2n-panel);
  border-bottom: 1px solid color-mix(in srgb, var(--v2n-border) 55%, transparent);
  transition: transform 0.18s ease-out;
}
.ai-q-row:last-child {
  border-bottom: 0;
}
/* 编辑中的行（同参考图：底色加深 + 左侧主色条，只留笔图标） */
.ai-q-row.editing {
  background: var(--v2n-panel-2);
  box-shadow: inset 2px 0 0 var(--el-color-primary);
}
/* 被拖行：浮在上面跟手，位移由内联 transform 驱动（关掉 transition 才能即时跟随） */
.ai-q-row.drag {
  z-index: 2;
  transition: none;
  background: var(--v2n-panel-2);
  box-shadow: 0 4px 14px rgba(0, 0, 0, 0.2);
}
.ai-q-grip {
  flex: none;
  align-self: stretch;
  width: 24px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 14px;
  line-height: 1;
  color: var(--v2n-text-dim);
  cursor: grab;
  user-select: none;
  -webkit-user-select: none;
  touch-action: none; /* 触屏从把手起拖时不触发滚动 */
}
.ai-q-grip:active {
  cursor: grabbing;
}
.ai-q-row.editing .ai-q-grip {
  cursor: default;
  opacity: 0.35;
}
.ai-q-body {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--v2n-text);
  white-space: nowrap;
}
.ai-q-text {
  overflow: hidden;
  text-overflow: ellipsis;
}
.ai-q-att {
  flex: none;
  font-size: 11px;
  line-height: 16px;
  color: var(--v2n-text-dim);
  background: var(--v2n-panel-2);
  border: 1px solid var(--v2n-border);
  border-radius: 999px;
  padding: 0 6px;
}
.ai-q-row.editing .ai-q-att {
  background: var(--v2n-panel);
}
.ai-q-ops {
  flex: none;
  display: flex;
  align-items: center;
  gap: 4px;
}
.ai-q-now,
.ai-q-op {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 28px;
  border-radius: 8px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel-2);
  color: var(--v2n-text);
  font-size: 12px;
  cursor: pointer;
}
.ai-q-now {
  gap: 2px;
  padding: 0 8px;
}
.ai-q-op {
  width: 28px;
}
/* 触屏热区：按钮纵向撑到整行高（40px）；横向不扩，避免相邻按钮热区重叠 */
.ai-q-now::after,
.ai-q-op::after {
  content: '';
  position: absolute;
  inset: -6px 0;
}
.ai-q-now:hover,
.ai-q-op:hover {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary);
}
.ai-q-op.on {
  border-color: transparent;
  background: transparent;
  color: var(--el-color-primary);
}
/* 编辑态提示条（输入区顶部，同参考图）：「正在编辑排队消息 …… 取消」；文案单行省略，不把输入区往下顶 */
.ai-q-editbar {
  flex: none;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 12px 0;
  font-size: 12px;
  color: var(--v2n-text-dim);
}
.ai-q-edittip {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ai-q-cancel {
  flex: none;
  border: 0;
  background: transparent;
  color: var(--v2n-text);
  font-size: 12px;
  padding: 4px 6px;
  border-radius: 6px;
  cursor: pointer;
}
.ai-q-cancel:hover {
  color: var(--el-color-primary);
}
/* 手机端（≤768px）：编辑条与「取消」键加高到触屏好点的尺寸（桌面上 25px 高够用，手机上偏小） */
@media (max-width: 768px) {
  .ai-q-editbar {
    box-sizing: border-box;
    min-height: 41px;
    padding-top: 3px;
  }
  .ai-q-cancel {
    min-height: 34px;
    padding: 4px 10px;
  }
}
.ai-input textarea {
  flex: 1;
  resize: none;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel-2);
  color: var(--v2n-text);
  border-radius: 10px;
  padding: 8px 10px;
  font-size: 13px;
  font-family: inherit;
  outline: none;
}
.ai-input textarea:focus {
  border-color: var(--el-color-primary);
}
.ai-send {
  width: 38px;
  height: 38px;
  border-radius: 10px;
  border: none;
  background: var(--el-color-primary);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}
.ai-send:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
/* 2026-12-05 用户要求：停止态**保持与发送键同一配色**（primary），只把图案换成实心方块，
   不再用红色（视觉跳动过大）。保留轻微 pulse 提示正在生成。 */
.ai-send.ai-stop {
  background: var(--el-color-primary);
  animation: ai-stop-pulse 1.8s ease-in-out infinite;
}
.ai-send.ai-stop:hover {
  background: var(--el-color-primary-dark-2, #337ecc);
  animation: none;
}
.ai-stop-sq {
  width: 12px;
  height: 12px;
  border-radius: 2px;
  background: #fff;
  display: block;
}
@keyframes ai-stop-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.72; }
}

/* 手机端（≤768px）：悬浮球贴右下小尺寸，面板全宽底部抽屉 */
@media (max-width: 768px) {
  .ai-root {
    right: 12px;
    bottom: 14px;
  }
  .ai-ball {
    width: 42px;
    height: 42px;
  }
  .ai-ball:not(.posed) {
    right: 12px;
    bottom: 14px;
  }
  .ai-panel {
    left: 0;
    right: 0;
    bottom: 0;
    top: auto;
    width: 100%;
    /* 2026-12-14：vh→dvh——resizes-content（见 index.html 的 interactive-widget）下键盘弹起时
       动态视口会缩小，72vh 用「大视口」高会顶出屏幕；dvh 跟随动态视口，面板贴底且不出屏 */
    height: 72dvh;
    max-height: none;
    border-radius: 14px 14px 0 0;
    box-sizing: border-box; /* width:100% 需含 1px 边框：content-box 时 390 视口下实宽 392，右缘 2px 被裁出屏（2026-11-23 探针实测） */
  }
}
/* 横屏/矮视口（高≤560px）：面板上下两端锚定——Android WebView 的 100vh 偏大，
   bottom+height/max-height 钳制会顶部溢出屏幕（2026-11-16 用户截图反馈「横屏显示不完成」）；
   top/bottom 双锚定 + height:auto 数学上绝不出视口，消息列表 flex:1 自适应 */
@media (max-height: 560px) {
  .ai-panel {
    top: 48px;
    bottom: 64px;
    height: auto;
    max-height: none;
  }
  .ai-ball {
    width: 40px;
    height: 40px;
  }
  /* 矮屏（手机横屏）面板总共只有 ~250px 高：扣掉标题栏、输入区（73px）后，留给「消息列表 + 排队条」的
     只剩约 100px——排队条收到 1.5 行（露半行提示下面还有），再高列表就只剩内边距、会和排队条重叠 */
  .ai-queue {
    max-height: 63px;
  }
}

/* 需求 2026-12-05：消息图片点击放大（lightbox） */
.msg-img {
  cursor: zoom-in;
}
.ai-img-lightbox {
  position: fixed;
  inset: 0;
  z-index: 3000;
  background: rgba(0, 0, 0, 0.78);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  cursor: zoom-out;
}
.ai-img-zoom {
  max-width: 92vw;
  max-height: 90vh;
  object-fit: contain;
  border-radius: 8px;
  box-shadow: 0 8px 40px rgba(0, 0, 0, 0.5);
  cursor: default;
}
.ai-img-zoom-close {
  position: absolute;
  top: 16px;
  right: 20px;
  width: 34px;
  height: 34px;
  border-radius: 50%;
  border: none;
  background: rgba(255, 255, 255, 0.16);
  color: #fff;
  font-size: 22px;
  line-height: 1;
  cursor: pointer;
}
.ai-img-zoom-close:hover {
  background: rgba(255, 255, 255, 0.3);
}
</style>
