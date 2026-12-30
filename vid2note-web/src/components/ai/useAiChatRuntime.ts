import { computed, nextTick, onBeforeUnmount, reactive, ref, watch, type ComputedRef, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import { uiPrefs } from '@/stores/uiPrefs'
import { getChatContext, type ChatPageContext } from '@/composables/chatContext'
import { cancelAiRun, fetchActiveAiRun, openAiRunStream, streamAiChat } from '@/api/aiChat'
import type { ChatMsg, ConfirmCard, ConfirmField, PendAttach, Session, ThinkingDepth } from './types'; import { t as tr } from '@/i18n'

/** 会话上下文（useAiSessions 提供）：当前线程、消息读写、归档与持久化 */
export interface AiChatRuntimeSession {
  activeKey: Ref<string>
  msgs: ComputedRef<ChatMsg[]>
  ensureSession: (key: string, baseKey?: string) => Session
  genCmid: () => string
  archiveMessages: (pageKey: string, msgsToSave: ChatMsg[]) => void
  persistSessions: () => void
}
/** 视图上下文：滚动跟随与回底 */
export interface AiChatRuntimeView {
  scrollBottom: (force?: boolean) => void
  followBottom: Ref<boolean>
  jumpToBottom: () => void
}
/** 工作过程时间线与错误气泡定时器 */
export interface AiChatRuntimeWork {
  scheduleErrorDismiss: (m: ChatMsg) => void
  appendWorkReasoning: (m: ChatMsg, text: string) => void
  appendWorkToolNote: (m: ChatMsg, text: string) => void
}
/** 模型选择、思考深度与健康状态（useAiModels 提供） */
export interface AiChatRuntimeModel {
  storedThinkingDepth: Ref<ThinkingDepth | null>
  markActiveModelHealth: (ok: boolean, msg?: string) => void
  isModelCallError: (msg: string | null | undefined) => boolean
  pickedProviderId: Ref<number | null>
}

/** 运行上下文（11 项，按职责分组；避免把零散回调平铺在巨大 ctx） */
export interface AiChatRuntimeCtx {
  open: Ref<boolean>
  input: Ref<string>
  inputEl: Ref<HTMLTextAreaElement | null>
  streaming: Ref<boolean>
  permMode: ComputedRef<'confirm' | 'auto' | 'full'>
  pendingAttaches: Ref<PendAttach[]>
  session: AiChatRuntimeSession
  view: AiChatRuntimeView
  work: AiChatRuntimeWork
  model: AiChatRuntimeModel
  onConfirmClick: (c: ConfirmCard, approved: boolean) => Promise<void>
}

/** 发送 / 队列 / 流式回复（SSE 解析、断线恢复、排队与引导）——从 AiAssistant 拆出 */
export function useAiChatRuntime(ctx: AiChatRuntimeCtx) {
  const { open, input, inputEl, streaming, permMode, pendingAttaches, onConfirmClick, model, view, work } = ctx
  const { activeKey, msgs, ensureSession, genCmid, archiveMessages, persistSessions } = ctx.session
  const { scrollBottom, followBottom, jumpToBottom } = view
  const { scheduleErrorDismiss, appendWorkReasoning, appendWorkToolNote } = work
  const { storedThinkingDepth, markActiveModelHealth, isModelCallError, pickedProviderId } = model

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
    attBlock += tr('ai.3baa46b1', [docs.map((d) => tr('ai.c1cdbe08', [d.name, d.chars])).join(tr('common.listSep')), docs.map((d) => `【${d.name}】\n${d.text}`).join('\n\n')])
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
    ? tr('ai.9c89159f')
    : tr('ai.bf29f088'),
)
/** 待引导消息（已进入会话、带 steer 标记）：被中断的回复收尾后由 drainPending 最先取出 */
let steerPending: { key: string; msg: ChatMsg } | null = null
/** 中断原因=引导（区别于用户点「停止」：不弹「已停止生成」错误气泡） */
let steerAbort = false

/** 回复中继续发送的行为提示（仅发送按钮 title 用；输入框占位另用 inputPlaceholder 短句） */
const streamSendHint = computed(() =>
  uiPrefs.aiStreamSendMode === 'guide'
    ? tr('ai.7b4559ff')
    : tr('ai.33f25852'),
)
/** 输入框占位：编辑排队消息 / 空闲=原提示 / 回复中=当前模式说明（段落太窄，用短句） */
const inputPlaceholder = computed(() => {
  if (qEditId.value) return tr('ai.2a74f8bc')
  if (!streaming.value) return tr('ai.2265e032')
  return uiPrefs.aiStreamSendMode === 'guide' ? tr('ai.d0d09fbf') : tr('ai.24cc1359')
})
/** 队列因「队首在编辑」而挂起（AI 已空闲、队首就是正在编辑的这条）：编辑条上提示「编辑完成后发送」 */
const queueHeldByEdit = computed(
  () => !streaming.value && !!qEditId.value && curQueue.value[0]?.id === qEditId.value,
)
/** 发送键 title：编辑态=确认修改；回复中=当前模式说明；空闲=发送 */
const sendTitle = computed(() => {
  if (qEditId.value) return queueHeldByEdit.value ? tr('ai.61d52dc2') : tr('ai.33f7055f')
  return streaming.value ? streamSendHint.value : tr('ai.17212e49')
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
  cancelRemoteRun()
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
    ElMessage.warning(tr('ai.36f9dc13'))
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
  // #93：若正停在待确认的写操作卡片上，点停止=取消该确认（避免后端空等到超时）
  const lastMsg = msgs.value[msgs.value.length - 1]
  if (lastMsg?.role === 'assistant') {
    for (const c of lastMsg.confirms ?? []) {
      if (c.status === 'pending') void onConfirmClick(c, false)
    }
  }
  userAborted = true
  cancelRemoteRun()
  try {
    streamAbort?.abort()
  } catch {
    /* ignore */
  }
  // #85：还有排队消息时，停止=整个队列一起暂停（不自动发下一条），由用户点「立即」或发新消息再继续
  ElMessage.info(curQueue.value.length ? tr('ai.a00bc5b6') : tr('ai.d49e9461'))
}

/** #84/#85：一轮回复结束后结算本会话的队列暂停态（口径见 queuePaused） */
function settleQueuePause(key: string, manualStop: boolean, error: string | null, softError = false) {
  const hardFail = !!error && !softError
  if (!manualStop && !hardFail) {
    // 正常结束：之前暂停的队列自动继续（比如用户暂停后又发了条新消息，这一轮没出问题）
    queuePaused.delete(key)
    return
  }
  if (queue.value.some((x) => x.key === key)) queuePaused.set(key, manualStop ? 'stopped' : 'failed')
}

/* ---------- 2026-12-22 可恢复流式：SSE 事件处理抽成公共函数，初次发送与刷新重连共用 ---------- */
interface StreamEventData {
  type?: string
  text?: string
  code?: string
  message?: string
  id?: string
  tool?: string
  title?: string
  summary?: string
  risk?: string
  fields?: ConfirmField[]
  status?: string
  label?: string
  detail?: string
  result?: string
  domain?: string
  ok?: boolean
}
function handleStreamEvent(event: string, data: StreamEventData, assistant: ChatMsg) {
  if (event === 'delta' && data.text) {
    if (data.type === 'reasoning') {
      assistant.reasoning = (assistant.reasoning || '') + data.text
      appendWorkReasoning(assistant, data.text)
    } else if (data.type === 'tool') {
      // 旧式工具中间态（写操作提示等）：保留 toolNotes 兼容旧逻辑，同时进时间线
      if (!assistant.toolNotes) assistant.toolNotes = []
      assistant.toolNotes.push(data.text)
      appendWorkToolNote(assistant, data.text)
    } else assistant.content += data.text
  } else if (event === 'tool' && data.id) {
    // 2026-12-20 结构化工具事件：running/done（含参数摘要与结果，供时间线穿插展示与展开查看）
    if (!assistant.work) assistant.work = []
    let item = assistant.work.find((w) => w.kind === 'tool' && w.id === data.id)
    if (!item) {
      item = {
        id: data.id,
        kind: 'tool',
        text: data.label || data.tool || tr('ai.33c183e9'),
        tool: data.tool || '',
        detail: data.detail || '',
        status: 'running',
        expanded: false,
      }
      assistant.work.push(item)
    }
    if (data.label) item.text = data.label
    if (data.tool) item.tool = data.tool
    if (data.detail !== undefined) item.detail = data.detail || ''
    if (data.status) item.status = data.status === 'done' || data.status === 'failed' ? data.status : 'running'
    if (data.result !== undefined && data.result !== null) item.result = data.result
    if (data.summary !== undefined && data.summary !== null) item.summary = data.summary
    if (followBottom.value) scrollBottom()
  } else if (event === 'error') {
    assistant.error = data.message || tr('ai.a59973e4')
    if (isModelCallError(assistant.error)) {
      markActiveModelHealth(false, assistant.error)
    }
    scheduleErrorDismiss(assistant)
  } else if (event === 'memo') {
    // #65：哨兵记忆落库成功 → 回复气泡下方「已记住」胶囊（可撤销）
    const items = (data as { items?: { id: number; scope: string; title: string }[] }).items || []
    if (items.length) {
      assistant.memos = [...(assistant.memos || []), ...items]
    }
  } else if (event === 'confirm' && data.id) {
    // #93：写操作待确认 → 渲染确认卡片（参数预览 + 确认执行/取消）
    if (!assistant.confirms) assistant.confirms = []
    if (!assistant.confirms.some((x) => x.id === data.id)) {
      assistant.confirms.push({
        id: data.id,
        tool: data.tool || '',
        title: data.title || tr('ai.41f76d28'),
        summary: data.summary || '',
        risk: data.risk || 'low',
        fields: Array.isArray(data.fields) ? data.fields : [],
        status: 'pending',
      })
    }
  } else if (event === 'action' && data.id) {
    // #93：确认/执行状态回写（approved/rejected/expired/done/failed）
    const c = assistant.confirms?.find((x) => x.id === data.id)
    if (c) {
      const st = data.status || ''
      if (st === 'approved') {
        if (c.status === 'pending') c.status = 'running'
      } else if (st === 'rejected' || st === 'expired' || st === 'done' || st === 'failed') {
        c.status = st
      }
      if (data.text) c.resultText = data.text
      if (followBottom.value) scrollBottom()
    }
  } else if (event === 'data-changed') {
    // 2026-12-22：AI 写操作成功 → 通知当前页面立即刷新（工作台/笔记页/设置页监听）
    const domain = data.domain || 'all'
    window.dispatchEvent(new CustomEvent('v2n-ai-data-changed', { detail: { domain } }))
  }
}

/** 读取 SSE 响应流并应用到 assistant 消息；返回是否收到 done 事件 */
async function readSseStream(res: Response, assistant: ChatMsg): Promise<boolean> {
  if (!res.body) throw new Error(tr('ai.0ba79bff'))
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
      let data: StreamEventData
      try {
        data = JSON.parse(dataLines.join('\n'))
      } catch {
        continue
      }
      if (event === 'done') sawDone = true
      handleStreamEvent(event, data, assistant)
    }
  }
  return sawDone
}

/** 手动停止/引导中断时通知服务端取消后台 run（刷新页面不调用，后台继续生成） */
function cancelRemoteRun(pageKey = activeKey.value) {
  if (!pageKey || pageKey === '/login') return
  void cancelAiRun(pageKey).catch(() => { /* ignore */ })
}

/** 从用户消息发起流式回复（首次发送与「修改重发」共用；2026-11-16 撤回/修改） */
async function streamReply(userMsg: ChatMsg) {
  if (!userMsg.cmid) userMsg.cmid = genCmid()
  const assistant = reactive<ChatMsg>({ role: 'assistant', content: '', reasoning: '', error: null, cmid: genCmid() })
  msgs.value.push(assistant)
  const turnKey = activeKey.value // 本轮所属会话（队列暂停态按它结算；中途切页不影响）
  streaming.value = true
  userAborted = false
  streamAbort = new AbortController()
  jumpToBottom() // 发送新消息=想看最新回复的明确意图，强制回底恢复跟随（#32）
  const ctx: ChatPageContext | null = getChatContext()
  // 历史回传：图片不回传 dataURL（内存直传仅当轮），文字消息恒 String
  // 2026-12-22：历史消息清洗——失败回复被过滤后可能留下连续 user / 截断后以 assistant 开头，
  // 严格供应商（如 DeepSeek）会报 400 "an assistant message must follow a user message"，发送前合并同角色并去掉开头 assistant。
  const rawTurns = msgs.value
    .filter((m) => (m === userMsg || !m.steer) && (m.content || m.images?.length) && !m.error)
    .map((m) => {
      const isLast = m === userMsg
      if (isLast && (m.images?.length || m.attachments?.length)) {
        const parts: unknown[] = [{ type: 'text', text: m.content }]
        for (const img of m.images ?? []) {
          parts.push({ type: 'image_url', image_url: { url: img } })
        }
        return { role: m.role, content: parts as unknown }
      }
      return { role: m.role, content: m.content }
    })
  while (rawTurns.length && rawTurns[0].role !== 'user') rawTurns.shift()
  const mergedTurns: { role: string; content: unknown }[] = []
  for (const t of rawTurns) {
    const prev = mergedTurns[mergedTurns.length - 1]
    if (prev && prev.role === t.role) {
      if (typeof prev.content === 'string' && typeof t.content === 'string') {
        prev.content = `${prev.content}\n\n${t.content}`
      } else {
        const pa = Array.isArray(prev.content) ? (prev.content as unknown[]) : [{ type: 'text', text: String(prev.content || '') }]
        const pb = Array.isArray(t.content) ? (t.content as unknown[]) : [{ type: 'text', text: String(t.content || '') }]
        prev.content = [...pa, ...pb]
      }
    } else {
      mergedTurns.push({ ...t })
    }
  }
  const turns = mergedTurns.slice(-10)
  while (turns.length && turns[0].role !== 'user') turns.shift()
  try {
    const payload = JSON.stringify({
      messages: turns,
      // 思考模式跟随 设置→大模型「关闭深度思考」、联网搜索自动（由后端按模型能力与模型自行判断），前端不再传开关
      context: ctx,
      // ★2026-12-08 #6④：面板内选定的卡；null=服务端按默认口径（对话专用卡/大模型启用卡）
      providerId: pickedProviderId.value,
      // 2026-12-18：当前页面会话键（与 /api/ai-chat/sessions 同口径），服务端按它记录真实 Token 用量
      pageKey: turnKey,
      // #93：操作确认粒度（confirm / auto / full）
      permissionMode: permMode.value,
      // 2026-12-21：思考深度（off/low/high/max；未显式选择则不传，后端跟随「关闭深度思考」设置）
      ...(storedThinkingDepth.value ? { thinkingDepth: storedThinkingDepth.value } : {}),
      // 2026-12-22：可恢复流式——服务端后台生成完成时按 cmid 幂等落库（刷新页面也不丢回复）
      userMsgId: userMsg.cmid,
      assistantMsgId: assistant.cmid,
    })
    const post = () =>
      streamAiChat(payload, streamAbort?.signal) // 需求 2026-12-05：停止按钮中断流
    const isJsonEnvelope = (r: Response) => (r.headers.get('content-type') || '').includes('application/json')
    const res = await post()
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
    const sawDone = await readSseStream(res, assistant)
    if (!assistant.content && !assistant.reasoning && !assistant.error) {
      assistant.error = tr('ai.0ba79bff'); assistant.softError = true
    } else if (!sawDone && !assistant.error) {
      assistant.error = tr('ai.efcf9b1d'); assistant.softError = true
    }
    if (!assistant.error && (sawDone || assistant.content || assistant.reasoning)) {
      markActiveModelHealth(true)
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
        assistant.error = tr('ai.d49e9461')
      }
    } else {
      assistant.error = tr('ai.d8e05e82') + (e instanceof Error ? e.message : tr('ai.b9269ace'))
      if (isModelCallError(assistant.error)) markActiveModelHealth(false, assistant.error)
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
    // 2026-12-22：记录回复完成时间（悬浮 AI 消息时在底部显示）
    if (assistant.content && assistant.content.trim()) assistant.doneAt = Date.now()
    persistSessions()
    // #53（2026-12-04）：流式结束不无条件抢滚——用户停在底部才贴底（看得到结尾），已滚离则保持阅读位置
    if (followBottom.value) scrollBottom(true)
    scheduleErrorDismiss(assistant)
    // #84/#85：先按「本轮怎么结束的」结算队列暂停态，再调度——暂停中 drainPending 不会发
    settleQueuePause(turnKey, userAborted && !wasSteerAbort, assistant.error ?? null, !!assistant.softError)
    // 2026-12-11：本轮结束 → 处理排队/引导消息（无则不做）
    drainPending()
  }
}

/** 2026-12-22：页面刷新后恢复进行中的 AI 回复——查询服务端本页活跃 run，
 *  重放已生成事件并继续接收增量；后台生成不因刷新中断。 */
async function resumeActiveRun() {
  const key = activeKey.value
  if (!key || key === '/login' || streaming.value) return
  try {
    const info = await fetchActiveAiRun(key)
    if (!info?.active || !info.runId) return
    if (activeKey.value !== key || streaming.value) return
    const runId = info.runId
    const s = ensureSession(key)
    let userMsg = info.userCmid ? s.msgs.find((m) => m.cmid === info.userCmid) : undefined
    if (!userMsg) {
      userMsg = { role: 'user', content: info.userContent || '', cmid: info.userCmid || genCmid() } as ChatMsg
      s.msgs.push(userMsg)
    }
    let assistant = info.assistantCmid
      ? (s.msgs.find((m) => m.role === 'assistant' && m.cmid === info.assistantCmid) as ChatMsg | undefined)
      : undefined
    if (assistant) {
      // 服务端消息可能已有落库内容：重放事件前先清空，保证内容/时间线不重复
      assistant.content = ''
      assistant.reasoning = ''
      assistant.error = null
      assistant.work = []
      assistant.confirms = []
      assistant.toolNotes = []
      assistant.doneAt = undefined
    } else {
      assistant = reactive<ChatMsg>({ role: 'assistant', content: '', reasoning: '', error: null, cmid: info.assistantCmid || genCmid() })
      s.msgs.push(assistant)
    }
    const assistantMsg = assistant
    const userMsgRef = userMsg
    streaming.value = true
    userAborted = false
    streamAbort = new AbortController()
    jumpToBottom()
    try {
      const res = await openAiRunStream(runId, streamAbort.signal)
      if ((res.headers.get('content-type') || '').includes('application/json')) {
        const jj = (await res.json().catch(() => null)) as { msg?: string } | null
        throw new Error(jj?.msg || `HTTP ${res.status}`)
      }
      if (!res.ok || !res.body) throw new Error(`HTTP ${res.status}`)
      const sawDone = await readSseStream(res, assistantMsg)
      if (!assistantMsg.content && !assistantMsg.reasoning && !assistantMsg.error) {
        assistantMsg.error = tr('ai.0ba79bff'); assistantMsg.softError = true
      } else if (!sawDone && !assistantMsg.error) {
        assistantMsg.error = tr('ai.efcf9b1d'); assistantMsg.softError = true
      }
      if (!assistantMsg.error && (sawDone || assistantMsg.content || assistantMsg.reasoning)) {
        markActiveModelHealth(true)
      }
      if (assistantMsg.content || assistantMsg.reasoning) {
        archiveMessages(key, [userMsgRef, assistantMsg])
      }
    } catch (e) {
      if (userAborted || (e instanceof DOMException && e.name === 'AbortError')) {
        if (!assistantMsg.content && !assistantMsg.reasoning) assistantMsg.error = tr('ai.d49e9461')
      } else {
        assistantMsg.error = tr('ai.d8e05e82') + (e instanceof Error ? e.message : tr('ai.b9269ace'))
      }
    } finally {
      streaming.value = false
      streamAbort = null
      // 2026-12-22：恢复完成后同样记录回复完成时间
      if (assistantMsg.content && assistantMsg.content.trim()) assistantMsg.doneAt = Date.now()
      persistSessions()
      if (followBottom.value) scrollBottom(true)
      scheduleErrorDismiss(assistantMsg)
      drainPending()
    }
  } catch {
    /* 无活跃 run / 网络异常：保持现状 */
  }
}

  function clearQueueForPage(key: string) {
    queue.value = queue.value.filter((x) => x.key !== key)
    if (steerPending?.key === key) steerPending = null
    queuePaused.delete(key)
  }

  // 队列条拖拽未结束就卸载：摘掉 window 监听与定时器
  onBeforeUnmount(() => {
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

  return {
    send, buildUserMsg, queue, curQueue, queuePaused, curQueuePause, queuePauseTitle,
    steerPending, streamSendHint, inputPlaceholder, queueHeldByEdit, sendTitle, sendBtnIsStop,
    sendQueueNow, removeQueueItem, qEditId, startQueueEdit, confirmQueueEdit, cancelQueueEdit,
    finishQueueEdit, onInputEsc, queueEl, qDrag, onQGripDown, onQDragMove, onQDragEnd,
    takeNextPending, drainPending, stopStream, streamReply, resumeActiveRun, cancelRemoteRun, clearQueueForPage,
  }
}
