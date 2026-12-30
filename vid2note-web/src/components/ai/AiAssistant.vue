<script setup lang="ts">
import { computed, inject, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch, type Component } from 'vue'; import { t as tr } from '@/i18n'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, ArrowUp, Bottom, CircleCheck, Close, Delete, EditPen, Lock, Microphone, Plus, Top, Unlock, Warning } from '@element-plus/icons-vue'
import type { AiChatConfig } from '@/api/aiChat'
import { uiPrefs } from '@/stores/uiPrefs'
import { useDevice } from '@/composables/useDevice'
import { actionForBinding, eventBinding } from '@/stores/shortcuts'
import { chatCtxBudget, chatHostEl, chatSeek } from '@/composables/chatContext'

/** AI 助手重型面板（异步块，由 AiAssistantShell 懒加载）：
 *  聊天会话/SSE 流式/历史/模型/布局等；悬浮球、开合持久化与全局快捷键入口在同步外壳。 */

import type { ConfirmField, WorkItem, ConfirmCard, ChatMsg } from './types'
export type { ConfirmField, WorkItem, ConfirmCard, ChatMsg }
import { fmtHistoryTime } from './time'
import AiHistoryPanel from './AiHistoryPanel.vue'
import { useAiVoice } from './useAiVoice'
import AiModelPop from './AiModelPop.vue'
import AiUsageSheet from './AiUsageSheet.vue'
import AiMessageItem from './AiMessageItem.vue'
import { useAiAttachments } from './useAiAttachments'
import { useAiPanelLayout } from './useAiPanelLayout'
import { useAiModels } from './useAiModels'
import { useAiSessions } from './useAiSessions'
import { useAiChatRuntime } from './useAiChatRuntime'
import { useAiHistory } from './useAiHistory'
import { useAiUsage } from './useAiUsage'
import { useAiMessageActions } from './useAiMessageActions'
import { useAiTips } from './useAiTips'
import { isInternalEntry, mdOf } from './markdown'
import { withBack } from '@/utils/nav'
import {
  AI_BALL_KEY, AI_OPEN_KEY, AI_PANEL_API_KEY, AI_PREVIEW_IMAGE_KEY, AI_ROOT_EL_KEY,
  AI_SHORTCUT_ACTIONS,
} from './aiShellContext'

const { isNarrow } = useDevice()

const injectedOpen = inject(AI_OPEN_KEY)
const injectedPreview = inject(AI_PREVIEW_IMAGE_KEY)
const injectedRoot = inject(AI_ROOT_EL_KEY)
const injectedBall = inject(AI_BALL_KEY)
const registerPanelApi = inject(AI_PANEL_API_KEY)
if (!injectedOpen || !injectedPreview || !injectedRoot || !injectedBall) {
  throw new Error(tr('ai.2572b83c'))
}
const open = injectedOpen
const previewImage = injectedPreview
const rootEl = injectedRoot
const ball = injectedBall
const input = ref('')
/** 聊天输入框 ref：打开面板后自动聚焦（2026-12-07） */
const inputEl = ref<HTMLTextAreaElement | null>(null)
/** 输入框容器 + 聚焦态（2026-12-18 参考 Mika：未聚焦单行胶囊 / 聚焦展开为多行编辑卡，工具行在底部） */
const inputBoxEl = ref<HTMLElement | null>(null)
const inputFocused = ref(false)
/** 2026-12-19 用户需求：输入框里有文字时，无论是否聚焦都保持展开编辑卡（图三/图四）状态；
 *  仅「空输入 + 未聚焦」才收成单行胶囊；空输入聚焦仍展开（旧行为）。 */
const inputExpanded = computed(() => inputFocused.value || input.value.length > 0)
const streaming = ref(false)
const listEl = ref<HTMLElement | null>(null)
const thinkExpanded = reactive(new Set<number>())
/** 历史面板开关（由 useAiHistory 消费、useAiSessions/useAiModels 感知） */
const historyOpen = ref(false)
/** 输入区/消息列表跟随底部（流式期间对话增长时贴底） */
const followBottom = ref(true)
/** 底部弹层类型：usage=对话用量与上下文 / plus=输入框左侧「+」面板 / model=模型与思考深度浮层 */
const sheetKind = ref<'usage' | 'plus' | 'model' | null>(null)

/** 当前生效卡能力（GET /api/ai-chat/config）：视觉支持（图片上传提示）+ 模型名/上下文预算（用量面板）。
 *  2026-12-18 用户需求：面板不再提供「思考/联网」开关——思考跟随 设置→大模型「关闭深度思考」（后端读取），
 *  联网改为自动模式（后端按当前卡能力附带联网工具，由模型自行判断是否/何时使用）。 */
const chatCfg = ref<AiChatConfig | null>(null)
const visionOffReason = computed(() => {
  if (!chatCfg.value) return ''
  return chatCfg.value.visionSupported ? '' : tr('ai.27c2373b')
})
const { voiceOn, voiceBusy, voiceErr, voiceSec, fmtVoiceSec, startVoice, endVoice } = useAiVoice(input)

/* #93 操作确认粒度（confirm=变更前确认 / auto=自主模式 / full=完全访问）：uiPrefs.aiPermMode 账号级同步，
 * 入口在「+ → 权限」，随对话下发 permissionMode 由后端决定是否发 confirm 事件 */
type PermMode = 'confirm' | 'auto' | 'full'
const permMode = computed<PermMode>(() => {
  const v = uiPrefs.aiPermMode
  return v === 'confirm' || v === 'full' || v === 'auto' ? v : 'confirm'
})
const permOptions = (): { value: PermMode; title: string; desc: string; short: string; icon: Component }[] => [
  { value: 'confirm', title: tr('ai.b28db4bb'), desc: tr('ai.8c4feab0'), short: tr('ai.3b6f7c10'), icon: Lock },
  { value: 'auto', title: tr('ai.6592480d'), desc: tr('ai.de60db34'), short: tr('ai.51260423'), icon: CircleCheck },
  { value: 'full', title: tr('ai.19262b5a'), desc: tr('ai.24ec234f'), short: tr('ai.15c50dad'), icon: Unlock },
]
const permCurrent = computed(() => permOptions().find((o) => o.value === permMode.value) ?? permOptions()[0])
function setPermMode(v: PermMode) {
  // 写入 uiPrefs（账号级同步）：设置页下拉与 AI 面板「+ → 权限」实时双向一致
  uiPrefs.aiPermMode = v
}

const router = useRouter(); const route = useRoute()

/* ---------- 会话状态 / 持久化 / 跨设备同步 / 自动同步（useAiSessions） ---------- */
const {
  sessions, activeKey, msgs, activeLabel,
  baseKeyOf, pageKeyOf, pageLabelOf,
  ensureSession, switchThread, switchSession, newThreadKey,
  genCmid, archiveMessages, persistSessions, restoreSessions, syncFromServer,
  clearSessionMessages, rebuildServerSession, startAutoSync, stopAutoSync,
} = useAiSessions({
  open,
  streaming,
  historyOpen,
  jumpToBottom,
  beforeSwitch: beforeSessionSwitch,
  onSwitched: onSessionSwitched,
  reloadHistory: reloadHistorySilent,
  viewingHistoryKey: currentViewingKey,
  refreshViewingHistory: refreshViewingThread,
})

/* ---------- 空会话欢迎语与推荐问题（useAiTips） ---------- */
const { aiName, visibleAiTips, greetingOfDay, aiTipIcon, onAiTipClick, resetTips } = useAiTips({
  activeKey,
  chatCfg,
  input,
  inputEl,
  inputFocused,
  onInputResize: resizeInput,
})

/* ---------- 附件（useAiAttachments） ---------- */
const {
  MAX_ATTACH,
  pendingAttaches,
  attachInput,
  attachAccept,
  pickAttach,
  onAttachChosen,
  onPaste,
  removeAttach,
} = useAiAttachments({ visionOffReason, chatCfg, closeSheet })

/* ---------- 模型选择 / 思考深度 / 健康状态（useAiModels） ---------- */
const {
  pickedProviderId, activeModelId, chatProviderGroups, modelPanelStep, modelSearch,
  modelPanelProviderId, modelPanelGroup, modelPanelModels, openProviderStep, backToModels,
  pickPanelProvider, storedThinkingDepth, setThinkingDepth, depthIndex, modelChipText,
  modelChipHealth, modelChipTitle, isModelCallError, markActiveModelHealth,
  ensureActiveModelHealth, loadChatProviders, onPickModelFromSheet, goProviderSettings, loadConfig,
} = useAiModels({ open, chatCfg, router, closeSheet, historyOpen, chatCtxBudget })

/* ---------- 确认卡片 / 记忆撤销 / 报错瞬时化（useAiMessageActions） ---------- */
const { onConfirmClick, undoMemo, scheduleErrorDismiss, copyMsg } = useAiMessageActions({ msgs, persistSessions })

/* ---------- 发送 / 队列 / 流式回复（useAiChatRuntime，11 项分组上下文） ---------- */
const {
  send, queue, curQueue, curQueuePause, queuePauseTitle,
  inputPlaceholder, queueHeldByEdit, sendTitle, sendBtnIsStop,
  sendQueueNow, removeQueueItem, qEditId, startQueueEdit, cancelQueueEdit,
  finishQueueEdit, onInputEsc, queueEl, qDrag, onQGripDown,
  drainPending, stopStream, streamReply, resumeActiveRun, clearQueueForPage,
} = useAiChatRuntime({
  open, input, inputEl, streaming, permMode, pendingAttaches, onConfirmClick,
  session: { activeKey, msgs, ensureSession, genCmid, archiveMessages, persistSessions },
  view: { scrollBottom, followBottom, jumpToBottom },
  work: { scheduleErrorDismiss, appendWorkReasoning, appendWorkToolNote },
  model: { storedThinkingDepth, markActiveModelHealth, isModelCallError, pickedProviderId },
})

/* ---------- 历史会话面板（useAiHistory，显式会话接口 + 直接传入 resumeActiveRun） ---------- */
const {
  historyLoading,
  historyList,
  expandedGroupKeys,
  viewingHistory,
  displayMsgs,
  historyGroups,
  toggleGroup,
  loadHistory,
  openHistory,
  historySourceLabel,
  openHistoryItem,
  exitHistoryView,
  refreshViewing,
} = useAiHistory({
  session: { activeKey, msgs, sessions, baseKeyOf, pageKeyOf, pageLabelOf, switchThread },
  historyOpen,
  streaming,
  thinkExpanded,
  listEl,
  resumeActiveRun,
  jumpToBottom,
})

/* ---------- 切换会话的清理/调度钩子（传给 useAiSessions，函数声明提升避免初始化顺序问题） ---------- */
function beforeSessionSwitch() {
  cancelEdit()
  // 排队消息编辑态随会话走（编辑的是某条排队项）：切换先退出并还原输入草稿，不触发调度——
  // 该会话队列等切回来时由 useAiSessions 同步完成后的 onSwitched 接着处理
  if (qEditId.value) finishQueueEdit(false)
  thinkExpanded.clear()
}
function onSessionSwitched() {
  drainPending()
}
function reloadHistorySilent() {
  void loadHistory(true)
}
function currentViewingKey(): string | null {
  return viewingHistory.value?.pageKey ?? null
}
function refreshViewingThread(threadKey: string) {
  void refreshViewing(threadKey)
}

/** 铅笔按钮：为当前任务新建一条会话（旧会话保留在历史，不清空） */
async function newThread() {
  historyOpen.value = false
  if (viewingHistory.value) {
    exitHistoryView()
    return
  }
  if (streaming.value) {
    ElMessage.info(tr('ai.5a01ad70'))
    return
  }
  if (!msgs.value.length) {
    await nextTick()
    window.setTimeout(() => inputEl.value?.focus({ preventScroll: true }), 30)
    return
  }
  const base = baseKeyOf(activeKey.value) || pageKeyOf()
  const key = newThreadKey(base)
  switchThread(key, base)
  await nextTick()
  window.setTimeout(() => inputEl.value?.focus({ preventScroll: true }), 30)
}
/** 右侧删除按钮：清空当前会话聊天记录（其他会话保留） */
async function clearChat() {
  historyOpen.value = false
  if (viewingHistory.value) {
    exitHistoryView()
    return
  }
  if (streaming.value) {
    ElMessage.info(tr('ai.5a01ad70'))
    return
  }
  if (!msgs.value.length) {
    ElMessage.info(tr('ai.4d59bf95'))
    return
  }
  try {
    await ElMessageBox.confirm(tr('ai.0b1b7bad'), tr('ai.46d4b137'), {
      type: 'warning',
      confirmButtonText: tr('ai.c8000f73'),
      cancelButtonText: tr('ai.f3dbc0b4'),
      draggable: false, // 2026-12-18：显式禁止拖动（EP 默认 false，防未来默认值变更）
    })
  } catch {
    return
  }
  clearHistory()
}
watch(activeKey, () => {
  historyOpen.value = false
  viewingHistory.value = null
})

/** 输入框：空输入+未聚焦=单行胶囊（固定 34px 高）；否则=编辑卡（初始单行 30px，随内容长高至 140px，超出内部滚动） */
function resizeInput() {
  const el = inputEl.value
  if (!el) return
  if (!inputExpanded.value) {
    el.style.height = '34px'
    return
  }
  el.style.height = 'auto'
  el.style.height = `${Math.min(Math.max(el.scrollHeight, 30), 140)}px`
}
watch([input, inputExpanded], () => void nextTick(resizeInput))
/** 手机端点击模型胶囊时不唤醒软键盘：主动 blur textarea，但保留输入框展开视觉（不触发收起） */
let keepExpandedOnBlur = false
/** 点击工具按钮（@mousedown.prevent 保持输入框焦点）不收起聚焦态；点到容器外才收起 */
function onInputFocusOut(e: FocusEvent) {
  const next = e.relatedTarget as Node | null
  if (next && inputBoxEl.value?.contains(next)) return
  if (keepExpandedOnBlur) {
    keepExpandedOnBlur = false
    return
  }
  inputFocused.value = false
}
/** 只有 textarea 真正获得焦点才进入聚焦展开态（工具按钮 focusin 不算） */
function onInputFocusIn(e: FocusEvent) {
  const t = e.target as HTMLElement | null
  if (t && t.tagName === 'TEXTAREA') inputFocused.value = true
}

/* ---------- 对话用量与上下文（useAiUsage） ----------
 * 2026-12-21：与输入框「+」面板、模型面板统一为一个底部弹层（同一套遮罩 / 把手下拉收起）：
 *   usage=对话用量与上下文（标题胶囊或「+」面板上下文行打开）
 *   plus=输入框左侧「+」面板（附件 + 本对话上下文占比 + 权限入口；图三/图六）
 *   model=模型与思考深度面板（聚焦后点模型名打开；图七/图八）
 * 说明：后端回传真实 usage（按 pageKey 累计）；本地面板另用本地字符估算展示上下文构成。 */
/** 「+」面板二级页：main=本对话（上下文/权限） / perm=AI 操作确认方式三档 */
const plusView = ref<'main' | 'perm'>('main')
/** 当前底部弹层是否打开（在输入框工具按钮判断 / 外部点击逻辑里复用） */
const sheetOpen = computed(() => sheetKind.value !== null)
const {
  usageSheetRef,
  resetUsageDrag,
  openUsage,
  usageReal,
  usageRealLoading,
  usage,
  usageSegments,
  usagePct,
  ctxUsedPct,
  usageReported,
  usageTotalText,
  usageTotalTitle,
  usageInputText,
  usageOutputText,
  usageCacheRateText,
  usageCacheRateTitle,
  usageLast,
  usageModelLabel,
  usageProviderLabel,
} = useAiUsage({ activeKey, msgs, chatCfg, historyOpen, sheetKind, plusView })

function closeSheet() {
  resetUsageDrag()
  sheetKind.value = null
  plusView.value = 'main'
  modelPanelStep.value = 'models'
  modelSearch.value = ''
  modelPanelProviderId.value = null
  modelPopStyle.value = {}
  // 手机端打开模型浮层时已主动让 textarea 失焦（不唤醒键盘）但保持展开视觉；关闭浮层后若输入框仍未聚焦则收起
  if (drawerMode.value && inputFocused.value && document.activeElement !== inputEl.value) {
    inputFocused.value = false
  }
}
function openPlusSheet() {
  historyOpen.value = false
  inputEl.value?.blur()
  resetUsageDrag()
  plusView.value = 'main'
  sheetKind.value = 'plus'
}
function openModelSheet() {
  historyOpen.value = false
  // 2026-12-22 用户反馈：打开模型面板不要取消输入框聚焦（输入框保持展开、模型胶囊位置不变；手机端也不主动收键盘）
  // 不再调用 inputEl.value?.blur()
  resetUsageDrag()
  plusView.value = 'main'
  modelPanelStep.value = 'models'
  modelSearch.value = ''
  modelPanelProviderId.value = null
  sheetKind.value = 'model'
  // 2026-12-22 A+C：打开面板加载模型状态后，后台自动检测当前模型（未检测/过期才请求）
  void (async () => {
    await loadChatProviders()
    ensureActiveModelHealth()
    await nextTick()
    updateModelPopPosition()
  })()
}
/** 模型浮层是否打开（2026-12-22 用户需求：打开后用「选择模型」代替模型名称，带切换动效；浮层打开期间胶囊常显） */
const modelPanelOpen = computed(() => sheetKind.value === 'model')
const modelChipDisplayText = computed(() => (modelPanelOpen.value ? tr('ai.63496f44') : modelChipText.value))
function onModelChipClick() {
  if (modelPanelOpen.value) {
    closeSheet()
    return
  }
  // 2026-12-22 用户需求：手机端点击模型名称/「选择模型」不唤醒软键盘——先主动 blur textarea，
  // 用 keepExpandedOnBlur 保留输入卡片展开视觉（不再触发 focusout 收起），桌面端仍保持 textarea 聚焦
  if (drawerMode.value && document.activeElement === inputEl.value) {
    keepExpandedOnBlur = true
    inputEl.value?.blur()
  }
  openModelSheet()
}
/* 2026-12-22 用户二次要求：模型浮层底部紧挨「选择模型」胶囊、整体靠窗口左边（12px 对齐输入栏左边）。
 * 通过测量胶囊 top 动态写 inline left/bottom：浮层底边贴胶囊上方 4px，左缘固定在面板左 12px。 */
const modelPopStyle = ref<Record<string, string>>({})
function updateModelPopPosition() {
  if (sheetKind.value !== 'model') return
  const panel = panelEl.value?.getBoundingClientRect()
  const chip = panelEl.value?.querySelector('.ai-model-chip')?.getBoundingClientRect()
  if (!panel || !chip || panel.height <= 0) return
  const left = 12
  const gap = 4
  const bottom = Math.max(8, Math.round(panel.bottom - chip.top + gap))
  modelPopStyle.value = { left: `${left}px`, right: 'auto', bottom: `${bottom}px` }
}
function onPickPermFromSheet(v: PermMode) {
  setPermMode(v)
  plusView.value = 'main'
}
watch(viewingHistory, (v) => {
  if (v) inputFocused.value = false
})

function clearHistory() {
  const key = activeKey.value
  // 正在编辑的就是本页排队项：先退出编辑态（还原输入草稿），再清队列
  if (qEditId.value && queue.value.some((x) => x.key === key && x.id === qEditId.value)) {
    finishQueueEdit(false)
  }
  // 2026-12-11：排队/待引导消息一并清掉（否则清空后它们还会自动发出去）
  clearQueueForPage(key)
  cancelEdit()
  thinkExpanded.clear()
  // 2026-12-05 修复：同步删服务端存档（原来只清 localStorage，刷新后被 restoreFromServer 拉回）
  // 2026-12-18：清空/新建会话后推荐问题重新从最前面展示
  clearSessionMessages(key, true)
  resetTips(key)
  ElMessage.success(tr('ai.e648e30d'))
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
    ElMessage.warning(tr('ai.e0ebe44a'))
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
  // 2026-12-20 修复：删除该用户消息及其后**所有连续**的 AI 回复，而非只删 1 条。
  // 旧实现固定 count=2（用户 + 紧随的 1 条助手）；当同一用户消息后堆了多条 AI 回复时，
  // 额外回复会变成没有删除入口的孤儿消息（服务端/本地刷新后仍在）。
  let end = i + 1
  while (end < msgs.value.length && msgs.value[end].role === 'assistant') end++
  msgs.value.splice(i, end - i)
  thinkExpanded.clear()
  persistSessions()
  // 2026-12-05 修复：服务端存档同步（删整页 + 回写剩余消息），否则刷新后旧消息复活
  void rebuildServerSession(activeKey.value, msgs.value.filter((m) => m.content || m.reasoning))
}
/** 2026-12-20：删除单条 AI 回复（兜底孤儿回复 / 只想去掉某条多余回复）。 */
function removeAssistantMsg(i: number) {
  if (streaming.value) return
  const m = msgs.value[i]
  if (!m || m.role !== 'assistant') return
  msgs.value.splice(i, 1)
  thinkExpanded.clear()
  persistSessions()
  void rebuildServerSession(activeKey.value, msgs.value.filter((x) => x.content || x.reasoning))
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

function onMsgClick(e: MouseEvent) {
  const target = e.target as HTMLElement | null
  const el = target?.closest?.('.chat-ts') as HTMLElement | null
  if (el) {
    const t = Number(el.dataset.t)
    if (Number.isFinite(t)) {
      chatSeek(t)
    }
    return
  }
  // #93：AI 回复里的站内入口链接 → SPA 路由跳转（手机端跳转后收起面板，桌面保留面板与会话）
  const a = target?.closest?.('a.chat-entry') as HTMLAnchorElement | null
  if (a) {
    const path = a.dataset.path || ''
    if (isInternalEntry(path)) {
      e.preventDefault()
      void router.push(path.split('?')[0] === route.path ? path : withBack(path, route.fullPath))
      if (isNarrow.value) open.value = false
    }
  }
}
/** 2026-12-20 工作过程时间线：
 *  - 思考段与检索/工具记录按发生顺序穿插（reasoning → tool → reasoning → tool…）；
 *  - 外层摘要仍默认收起（流式只显示正在思考…/正在处理…）；
 *  - 展开后：每段思考/每条检索记录可单独收起展开；检索记录可展开查看参数与返回的任务列表/任务内容。 */
function appendWorkReasoning(m: ChatMsg, text: string) {
  if (!m.work) m.work = []
  const last = m.work[m.work.length - 1]
  if (last && last.kind === 'reasoning') {
    last.text += text
  } else {
    // 思考段默认展开（外层工作过程壳仍默认收起）
    m.work.push({ kind: 'reasoning', text, expanded: true })
  }
}
function appendWorkToolNote(m: ChatMsg, text: string) {
  if (!m.work) m.work = []
  m.work.push({ kind: 'tool', text, status: 'done', expanded: false })
}
function toggleWorkItem(w: WorkItem) {
  w.expanded = !w.expanded
  void nextTick(() => onListScroll())
}
function workStreamingNow(m: ChatMsg, i: number): boolean {
  return streaming.value && !viewingHistory.value && i === msgs.value.length - 1 && !m.content
}
function workSummaryText(m: ChatMsg, i: number): string {
  if (workStreamingNow(m, i)) {
    return m.reasoning || m.work?.some((w) => w.kind === 'reasoning') ? tr('ai.47c11e8b') : tr('ai.71d6afea')
  }
  const parts: string[] = []
  const hasReasoning = !!m.reasoning || !!m.work?.some((w) => w.kind === 'reasoning')
  if (hasReasoning) parts.push(tr('ai.a2b19f1c'))
  let tools: { tool?: string; text: string }[] = []
  if (m.work?.length) {
    tools = m.work.filter((w) => w.kind === 'tool')
  } else {
    tools = (m.toolNotes || []).map((t) => ({ text: t }))
  }
  if (tools.length) {
    const transcriptOnly = tools.every((w) => w.tool === 'get_transcript' || (!w.tool && w.text.includes('检索文稿')))
    if (transcriptOnly) parts.push(tr('ai.988572f1', [tools.length]))
    else parts.push(tr('ai.fbe0fd77', [tools.length]))
  }
  return parts.join(' · ') || tr('ai.df44df44')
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
const showChip = computed(() => canScroll.value && !followBottom.value && !chipSuppress.value && !viewingHistory.value)
/** 胶囊语义：顶部或最近在往下滚 → 「回到底部」；往回翻历史（往上滚）→ 「回到本轮起点」 */
const chipToBottom = computed(() => atTop.value || scrollDir.value === 'down')
/** 箭头累计旋转角（2026-12-17 用户需求「里面的箭头都顺时针转」）：下箭头=0° mod 360，上箭头=180° mod 360；
 *  每次语义切换固定 +180°（而不是 0↔180 来回反转），保证无论切上/切下视觉上都顺时针转 */
const arrowAngle = ref(0)
watch(
  chipToBottom,
  (toBottom) => {
    const target = toBottom ? 0 : 180
    const cur = ((arrowAngle.value % 360) + 360) % 360
    if (cur !== target) arrowAngle.value += 180
  },
  { immediate: true },
)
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

/** 需求 2026-12-05：图片放大查看（lightbox 由同步外壳渲染，共享 previewImage 注入状态） */
function openImagePreview(src: string) {
  previewImage.value = src
}

/** 强制回底并恢复跟随（发送新消息 / 切会话 / 开面板时调用） */
function jumpToBottom() {
  followBottom.value = true
  lastAutoTop = -1
  scrollBottom(true)
}
watch(
  () => msgs.value.map((m) => (m.content?.length || 0) + (m.reasoning?.length || 0) + (m.toolNotes?.length || 0) * 1000 + (m.confirms?.length || 0) * 1000 + (m.work || []).reduce((s, w) => s + (w.text?.length || 0) + (w.result?.length || 0) + (w.detail?.length || 0) + (w.summary?.length || 0), 0) + (m.work?.length || 0) * 100).join(','),
  () => {
    if (open.value && streaming.value && followBottom.value) scrollBottom()
  },
)

/* ---------- 开合与关闭（open 状态/持久化由同步外壳持有，这里消费注入 ref） ---------- */
const {
  panelEl, bottomEl, panelDragging, panelResizing,
  mobileSheetH, mobileSheetFull, mobileSheetDragging,
  lowViewport, updateMorphOrigin, placePanel, AI_RESIZE_ZONES,
  onHeadPointerDown, onHeadClickCapture, onPanelResizeDown,
  resetMobileSheet, panelCss, drawerMode,
  onPanelFocusIn, onPanelFocusOut, isGestureClickGuarded,
} = useAiPanelLayout({
  open, isNarrow, followBottom, scrollBottom, sheetKind,
  updateModelPopPosition, curQueue, qEditId, pendingAttaches, ball,
})
function onOpenChange(v: boolean) {
  if (v) {
    // 2026-12-18：打开时刷新助手配置（名称/推荐问题/模型能力在设置里改完，重新打开窗口即生效）
    void loadConfig()
    // 2026-12-21：供应商/模型也可能在设置里改过，重新打开窗口时一并刷新模型面板数据
    void loadChatProviders()
    // 2026-12-30：打开手机端抽屉恢复上次拖动高度（无记录默认 72dvh；拖到顶则全屏），关闭时清空拖动高度
    resetMobileSheet()
  } else {
    mobileSheetH.value = null
    mobileSheetDragging.value = false
  }
  if (v) {
    void nextTick(() => {
      placePanel()
      void nextTick(updateMorphOrigin)
    })
  } else {
    // 2026-12-21：面板收起时同步关掉底部弹层（下次打开不残留上次的模型/「+」面板）
    closeSheet()
    updateMorphOrigin()
  }
  // 打开面板自动聚焦输入框（电脑/手机分开控制；nextTick 等 v-show 生效；preventScroll 防页面被带滚）
  const autoFocus = drawerMode.value ? uiPrefs.aiFocusInputMobile : uiPrefs.aiFocusInputDesktop
  if (v && autoFocus) void nextTick(() => inputEl.value?.focus({ preventScroll: true }))
  // #83（2026-12-11）：打开面板时也与云端合并一次——另一端（手机/电脑）刚聊的内容打开就能看到；
  // 若正流式生成则 syncFromServer 内部自动跳过，不打断本轮对话。
  if (v && activeKey.value) void syncFromServer(activeKey.value)
}
let openInitHandled = false
watch(open, (v) => {
  openInitHandled = true
  onOpenChange(v)
})
onBeforeUnmount(() => {
  cancelBottomSettle()
})
/** 面板侧快捷键动作（由同步外壳分发；aiToggle 由外壳直接处理） */
function runShortcut(action: string): boolean {
  switch (action) {
    case 'aiNewChat': {
      open.value = true
      if (sheetOpen.value) closeSheet()
      if (viewingHistory.value) {
        exitHistoryView()
        void nextTick(() => { void newThread() })
      } else {
        void newThread()
      }
      return true
    }
    case 'aiFocusInput': {
      open.value = true
      historyOpen.value = false
      if (sheetOpen.value) closeSheet()
      if (viewingHistory.value) exitHistoryView()
      void nextTick(() => inputEl.value?.focus({ preventScroll: true }))
      return true
    }
    case 'aiStop':
      if (!streaming.value) return false
      stopStream()
      return true
    case 'aiHistory': {
      const wasOpen = open.value
      open.value = true
      if (wasOpen && historyOpen.value) {
        historyOpen.value = false
        return true
      }
      if (sheetOpen.value) closeSheet()
      void openHistory()
      return true
    }
    default:
      return false
  }
}
function onKeydown(e: KeyboardEvent) {
  if (e.isComposing) return
  const action = actionForBinding(eventBinding(e))
  if (action && AI_SHORTCUT_ACTIONS.has(action)) return // 全局快捷键由同步外壳分发，面板只处理 Esc
  if (e.key !== 'Escape') return
  // 需求 2026-12-05：图片放大态优先退出放大，不直接关面板
  if (previewImage.value) {
    e.stopPropagation()
    previewImage.value = null
    return
  }
  // 2026-12-21：底部弹层（用量 / 「+」面板 / 模型面板）优先关闭；「+」二级页先返回主视图
  if (sheetKind.value) {
    e.stopPropagation()
    if (sheetKind.value === 'plus' && plusView.value === 'perm') plusView.value = 'main'
    else closeSheet()
    return
  }
  // 2026-12-18：历史会话覆盖层优先于面板关闭（与「历史会话」快捷键「再按一次或 Esc 返回」一致）
  if (historyOpen.value) {
    e.stopPropagation()
    historyOpen.value = false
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
  // 2026-12-22：模型浮层（锚定输入栏上方、无遮罩）点浮层/模型胶囊以外区域先收起浮层；若点面板外下面继续收起整个面板
  const clickEl = e.target as Element | null
  if (sheetKind.value === 'model' && !clickEl?.closest?.('.ai-model-pop') && !clickEl?.closest?.('.ai-model-chip')) {
    closeSheet()
  }
  const root = rootEl.value
  if (root && root.contains(e.target as Node)) return
  // 2026-12-18：拖动顶栏/拖边缘改大小松手时紧随的 click 不得当「点外部」误关窗口
  if (isGestureClickGuarded()) return
  // Element Plus 弹层（确认框/下拉菜单/消息提示等）Teleport 到 body、在 .ai-root 之外：
  // 点它们（如「新建聊天」确认按钮、模型下拉项）不得误判为「点外部」把 AI 面板关掉（2026-12-18）
  const t = e.target as Element | null
  if (t?.closest?.('.el-overlay, .el-message-box, .el-popper, .el-message')) return
  // 视频区域：桌面端播放/暂停视频不牵连面板收放（用户要边看回复边看视频，2026-12-13）；
  // **手机抽屉态例外**（2026-12-14 用户反馈「手机端 AI 窗口不好收」）：抽屉几乎盖满下半屏，
  // 剩下的可点区域主要是上面的视频画面——点它要能收起面板，否则手机上没有顺手的地方关窗口。
  if (isInsideVideoZone(e.target) && !drawerMode.value) return
  open.value = false
}
onMounted(() => {
  restoreSessions()
  switchSession(pageKeyOf())
  window.addEventListener('keydown', onKeydown)
  document.addEventListener('click', onDocClick, true)
  void loadConfig()
  void loadChatProviders()
  // 2026-12-22：自动同步——SSE 推送会话变更 + 窗口聚焦/可见/联网/断线轮询兜底
  startAutoSync()
  registerPanelApi?.({ runShortcut, jumpToBottom, placePanel })
  if (open.value && !openInitHandled) {
    openInitHandled = true
    onOpenChange(true)
  }
  // 等路由就绪再恢复：首屏挂载时 route.path 可能还是 '/'，直接用 activeKey 会查到错误页面
  void router.isReady().then(() => {
    const k = pageKeyOf()
    if (k && baseKeyOf(activeKey.value) !== k) switchSession(k)
    void resumeActiveRun()
  })
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  document.removeEventListener('click', onDocClick, true)
  stopAutoSync()
})

const host = computed(() => chatHostEl.value)
</script>

<template>
  <!-- 聊天面板（2026-12-18：打开从悬浮球位置动态展开、关闭动态收缩回悬浮球；关闭走右上角 ✕/外部点击/Esc） -->
  <Transition :name="drawerMode ? 'ai-drawer' : 'ai-morph'" :css="uiPrefs.aiPanelAnim" @before-leave="updateMorphOrigin">
  <div ref="panelEl" class="ai-panel" :class="{ drawer: drawerMode, 'mobile-full': drawerMode && mobileSheetFull, 'is-dragging': panelDragging || mobileSheetDragging, 'is-resizing': !!panelResizing || mobileSheetDragging }" :style="panelCss" v-show="open"
    @click.stop @focusin="onPanelFocusIn" @focusout="onPanelFocusOut">
        <!-- 2026-12-22 手机端抽屉顶部把手提示（按住顶栏/把手拖动改高度：最小=初始 72dvh，拖到顶=占满网页） -->
        <div v-if="drawerMode && !lowViewport" class="ai-drawer-grip" :class="{ 'is-full': mobileSheetFull }" aria-hidden="true" />
        <!-- 顶栏（2026-12-18 参考 Mika；二次优化：悬浮在消息区上方，顶部由实到透明渐变+模糊遮罩，消息滚到下方自然淡出）：
             左右半透明胶囊图标组 + 居中标题胶囊；左：[☰ 历史会话][✎ 新建会话]；右：[🗑 清空聊天记录][收起]；
             2026-12-21：模型切换从副栏移到输入框工具行（聚焦后显示，见 .ai-model-chip）；
             2026-12-22：同任务多条会话——铅笔=新建当前任务会话，刷新按钮改为清空当前会话（同步改为自动推送+兜底） -->
        <div class="ai-top">
        <div class="ai-head" :class="{ 'is-dragging': panelDragging || mobileSheetDragging }" @pointerdown="onHeadPointerDown" @click.capture="onHeadClickCapture">
          <div class="ai-head-group">
            <button class="ai-head-btn" :title="$t('ai.51e32339')" :aria-label="$t('ai.51e32339')" @click="openHistory">
              <span class="ai-hamburger" aria-hidden="true"><span /><span /><span /></span>
            </button>
            <button class="ai-head-btn" :title="$t('ai.f534ed88')" :aria-label="$t('ai.f534ed88')" @click="newThread">
              <el-icon :size="17"><EditPen /></el-icon>
            </button>
          </div>
          <button class="ai-title-pill" type="button" :title="$t('ai.cc5c1f12')" @click="openUsage">
            <span class="ai-title">{{ aiName }}<span class="ai-page"> · {{ activeLabel }}</span></span>
          </button>
          <div class="ai-head-group">
            <button
              class="ai-head-btn"
              :disabled="streaming"
              :title="streaming ? $t('ai.9511438c') : $t('ai.46d4b137')"
              :aria-label="$t('ai.46d4b137')"
              @click="clearChat"
            >
              <el-icon :size="16"><Delete /></el-icon>
            </button>
            <button class="ai-head-btn" :title="$t('ai.5833120a')" :aria-label="$t('ai.5833120a')" @click="open = false">
              <el-icon :size="17"><Close /></el-icon>
            </button>
          </div>
        </div>
        </div>
        <!-- 历史会话面板（绝对覆盖整个面板）：按任务分组折叠树——任务名行点击展开该任务的历史会话列表 -->
        <AiHistoryPanel
          :open="historyOpen"
          :loading="historyLoading"
          :groups="historyGroups"
          :active-key="activeKey"
          :current-base-key="baseKeyOf(activeKey)"
          :total="historyList.length"
          :expanded="expandedGroupKeys"
          @close="historyOpen = false"
          @toggle-group="toggleGroup"
          @open-item="openHistoryItem"
        />
        <!-- 只读查看历史会话时的提示条（底部输入区换成「返回当前对话」） -->
        <div v-if="viewingHistory" class="ai-history-banner">
          <span class="ai-history-banner-tag">{{ $t('ai.51e32339') }}</span>
          <span class="ai-history-banner-text">{{ viewingHistory.title || $t('ai.56a517a3') }} · {{ historySourceLabel(viewingHistory.pageKey, viewingHistory.sourceTitle) }} · {{ fmtHistoryTime(viewingHistory.updatedAt) }}</span>
        </div>
        <!-- 能力提示横条 2026-12-17 移除（用户反馈信息噪音大）：思考/联网原因改为点灰置开关时 toast，
             联网失败重试走点「联网」开关（webRetry），图片不支持仍由附件入口 title + 选图 addAttach 提示；
             仅保留语音输入错误条（操作即时反馈） -->
        <div v-if="voiceErr" class="ai-web-off ai-voice-err">
          {{ voiceErr }}
          <el-button size="small" text type="primary" @click="voiceErr = ''">{{ $t('ai.40f926aa') }}</el-button>
        </div>

        <!-- 底部弹层（2026-12-21 统一）：usage=对话用量与上下文 / plus=输入框左侧「+」面板 -->
        <AiUsageSheet
          v-if="sheetKind === 'usage' || sheetKind === 'plus'"
          ref="usageSheetRef"
          :sheet-kind="sheetKind"
          :plus-view="plusView"
          :usage-total-text="usageTotalText"
          :usage-total-title="usageTotalTitle"
          :usage-input-text="usageInputText"
          :usage-output-text="usageOutputText"
          :usage-cache-rate-text="usageCacheRateText"
          :usage-cache-rate-title="usageCacheRateTitle"
          :usage-reported="usageReported"
          :usage-real="usageReal"
          :usage-real-loading="usageRealLoading"
          :usage-last="usageLast"
          :usage-model-label="usageModelLabel"
          :usage-provider-label="usageProviderLabel"
          :chat-cfg="chatCfg"
          :usage="usage"
          :usage-segments="usageSegments"
          :usage-pct="usagePct"
          :vision-off-reason="visionOffReason"
          :ctx-used-pct="ctxUsedPct"
          :perm-mode="permMode"
          :perm-current="permCurrent"
          :perm-options="permOptions()"
          @close="closeSheet"
          @update:plus-view="plusView = $event"
          @open-usage="openUsage"
          @pick-attach="pickAttach"
          @pick-perm="onPickPermFromSheet"
        />
        <!-- 模型选择浮层（2026-12-22 参考图重新设计）：锚定输入栏上方，默认只列当前使用供应商的模型；
             点顶部供应商头进入「上一步」供应商列表（可切换已配置的语言模型供应商 + 管理模型进设置） -->
        <AiModelPop
          v-if="sheetKind === 'model'"
          :step="modelPanelStep"
          :search="modelSearch"
          :provider-group="modelPanelGroup"
          :models="modelPanelModels"
          :all-groups="chatProviderGroups"
          :active-model-id="activeModelId"
          :depth-index="depthIndex"
          :thinking-fixed-on="!!chatCfg?.thinkingFixedOn"
          :pop-style="modelPopStyle"
          @update:search="modelSearch = $event"
          @open-provider-step="openProviderStep"
          @back-to-models="backToModels"
          @pick-provider="pickPanelProvider"
          @pick-model="onPickModelFromSheet"
          @manage="goProviderSettings"
          @set-depth="setThinkingDepth"
        />
        <div class="ai-list-wrap">
          <div ref="listEl" class="ai-list" @scroll="onListScroll" @click="onMsgClick">
          <template v-if="displayMsgs.length">
            <AiMessageItem
              v-for="(m, i) in displayMsgs"
              :key="i"
              :msg="m"
              :index="i"
              :viewing-history="!!viewingHistory"
              :streaming="streaming"
              :editing-idx="editingIdx"
              :edit-text="editText"
              :last-user-idx="lastUserIdx"
              :think-expanded="thinkExpanded.has(i)"
              :streaming-now="workStreamingNow(m, i)"
              :summary-text="workSummaryText(m, i)"
              :bubble-html="m.role === 'assistant' ? mdOf(m) : ''"
              @toggle-think="toggleThink(i)"
              @toggle-work-item="toggleWorkItem"
              @confirm="onConfirmClick"
              @copy="copyMsg"
              @remove-assistant="removeAssistantMsg"
              @open-image="openImagePreview"
              @start-edit="startEdit"
              @cancel-edit="cancelEdit"
              @confirm-edit="confirmEdit"
              @edit-keydown="onEditKeydown"
              @update:edit-text="editText = $event"
              @recall="recallMsg"
              @undo-memo="undoMemo"
            />
          </template>
          <div v-else class="ai-empty">
            <div class="ai-empty-greet">{{ greetingOfDay() }}</div>
            <div class="ai-empty-ask">{{ $t('ai.d0527fc5') }} {{ aiName }} {{ $t('ai.43f22576') }}</div>
            <div v-if="visibleAiTips.length" class="ai-empty-tips">
              <button
                v-for="tip in visibleAiTips"
                :key="tip.index + ':' + tip.text"
                type="button"
                class="ai-tip-pill"
                @click="onAiTipClick(tip)"
              >
                <el-icon :size="15"><component :is="aiTipIcon(tip.index)" /></el-icon>
                <span class="ai-tip-text">{{ tip.text }}</span>
              </button>
            </div>
          </div>
          </div>
          <!-- 悬浮圆钮（2026-12-17 用户需求参考图四改版；2026-12-21 去掉回复中持续旋转）：
               只保留圆形底 + 箭头，无文字；
               ①显隐=仅在「不在底部」时出现，滚到最底部隐去、再滚离又出现；
               ②语义不变=往上翻历史时「回到本轮起点」（上箭头，单击=当前轮提问置顶，双击=回聊天最顶部）；
                 顶部或往下滚（仍未到底）时「回到底部」（箭头切换朝下，单击=平滑回底）；
               ③AI 回复中不再叠加旋转光流/箭头自转，图标静止，只随用户滚动窗口切换上下箭头。 -->
          <button
            v-if="showChip"
            class="ai-follow-btn"
            :class="{ 'arrow-down': chipToBottom }"
            :title="chipToBottom ? $t('ai.410f935d') : $t('ai.32bb21b9')"
            :aria-label="chipToBottom ? $t('ai.410f935d') : $t('ai.286dbffc')"
            @click="onFollowChipClick"
            @dblclick.stop.prevent="onFollowChipDblClick"
          >
            <span class="ai-follow-arrow" :style="{ transform: `rotate(${arrowAngle}deg)` }">
              <el-icon :size="14"><Bottom /></el-icon>
            </span>
          </button>
        </div>

        <!-- 2026-12-18 参考 Mika 透明效果优化：底部输入区/队列/提示改为绝对悬浮覆盖层（.ai-bottom），
             消息列表铺满整窗并从输入胶囊后方滚过 —— 内容在胶囊与渐变遮罩下自然淡出/模糊，不再有白带断层 -->
        <div ref="bottomEl" class="ai-bottom">
        <!-- 只读查看历史会话时：底部输入区换成「返回当前对话」 -->
        <div v-if="viewingHistory" class="ai-history-exitbar">
          <button class="ai-history-exitbtn" @click="exitHistoryView">
            <el-icon :size="14"><ArrowLeft /></el-icon>{{ $t('ai.e137d1d1') }}
          </button>
        </div>
        <template v-else>
        <!-- 2026-12-11 回复中发送消息的排队条（参考图）：每行 = 拖动把手 / 内容 / 立即 · 编辑 · 删除。
             队首正在编辑时整个队列挂起（见 takeNextPending）：AI 回复完也不发，等编辑结束 -->
        <div v-if="curQueue.length" ref="queueEl" class="ai-queue" :class="{ dragging: qDrag.moved }">
          <!-- #84/#85 队列暂停条：上一条回复失败 / 用户点了「停止」→ 排队消息原地等待不自动发，点某条「立即」才继续 -->
          <div v-if="curQueuePause" class="ai-q-pause" :class="curQueuePause" :title="queuePauseTitle">
            <el-icon :size="12"><Warning /></el-icon>
            <span class="ai-q-pause-tip">{{ curQueuePause === 'stopped' ? $t('ai.efe4cfc8') : $t('ai.e4cae2ae') }}</span>
            <b>{{ $t('ai.6ec7b7a0') }}</b>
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
              :title="qEditId === it.id ? $t('ai.9655343d') : $t('ai.38d505c4')"
              @pointerdown="onQGripDown($event, it)"
            >⠿</span>
            <div class="ai-q-body" :title="it.text">
              <span v-if="it.atts.length" class="ai-q-att">📎 {{ it.atts.length }}</span>
              <span class="ai-q-text">{{ it.text || $t('ai.e8e45a45') }}</span>
            </div>
            <div class="ai-q-ops">
              <!-- 编辑中的行只留笔图标（同参考图）：改完点发送键确认，或点输入区上方的「取消」 -->
              <button v-if="qEditId === it.id" class="ai-q-op on" :title="$t('ai.c89dea7f')">
                <el-icon :size="13"><EditPen /></el-icon>
              </button>
              <template v-else>
                <button class="ai-q-now" :title="$t('ai.0c8181a1')" @click="sendQueueNow(it)">
                  <el-icon :size="12"><Top /></el-icon>{{ $t('ai.66deb6f3') }}
                </button>
                <button class="ai-q-op" :title="$t('ai.01cb5d69')" @click="startQueueEdit(it)">
                  <el-icon :size="13"><EditPen /></el-icon>
                </button>
                <button class="ai-q-op" :title="$t('ai.47b4c102')" @click="removeQueueItem(it)">
                  <el-icon :size="13"><Delete /></el-icon>
                </button>
              </template>
            </div>
          </div>
        </div>
        <!-- 排队消息编辑态（复用主输入框）：发送键 / Enter = 确认修改，Esc / 取消 = 原样回队 -->
        <div v-if="qEditId" class="ai-q-editbar">
          <el-icon :size="12"><EditPen /></el-icon>
          <span class="ai-q-edittip">{{ $t('ai.18bcabe4') }}<template v-if="queueHeldByEdit"> {{ $t('ai.92e6d663') }}</template></span>
          <button class="ai-q-cancel" @click="cancelQueueEdit">{{ $t('ai.f3dbc0b4') }}</button>
        </div>
        <!-- #57：统一待发送附件列表（图片缩略图 + 文档行 + 计数 x/8）；排队消息编辑态下显示的是那条消息的附件，可增删 -->
        <div v-if="pendingAttaches.length" class="ai-pending">
          <span v-for="(a, i) in pendingAttaches" :key="i" class="ai-pend-item">
            <template v-if="a.kind === 'image'">
              <img :src="a.dataUrl" class="ai-pend-img" alt="" />
            </template>
            <span v-else class="ai-pend-att">📎 {{ a.name }}{{ $t('common.punct.lparen') }}{{ a.chars }} {{ $t('ai.16431c16') }}</span>
            <button class="ai-pend-x" @click="removeAttach(i)">×</button>
          </span>
          <span class="ai-pend-count">{{ pendingAttaches.length }}/{{ MAX_ATTACH }}</span>
        </div>
        <!-- 输入区（2026-12-18 参考 Mika 改版）：单条圆角胶囊 = 左侧 + 附件 / 中间自适应高度输入框 / 右侧语音 + 圆形发送(停止) -->
        <!-- 输入区（2026-12-18 参考 Mika 图一~三）：未聚焦=单行胶囊（+ 输入框 语音 圆形发送）；
             聚焦=展开多行编辑卡（上方输入区域 → 下方工具行：+ 附贴左、语音/发送贴右），>4 行内部滚动 -->
        <div
          ref="inputBoxEl"
          class="ai-input"
          :class="{ focused: inputFocused, expanded: inputExpanded }"
          @focusin="onInputFocusIn"
          @focusout="onInputFocusOut"
        >
          <textarea
            ref="inputEl"
            v-model="input"
            rows="1"
            :placeholder="inputPlaceholder"
            @focus="inputFocused = true"
            @keydown.enter.exact.prevent="send"
            @keydown.esc="onInputEsc"
            @paste="onPaste"
          />
          <div class="ai-input-tools">
            <!-- 2026-12-21 用户需求（图三/图五/图六）：左侧 + 打开底部面板（附件 / 上下文 / 权限）；
                 原直接选附件改为面板内「图片 / 文档」入口；原输入框操作确认按钮移除，权限改由「+ → 权限」进入。
                 （保留 ai-attach 类名兼容旧探针选择器） -->
            <button
              class="ai-ico ai-attach ai-plus"
              :title="$t('ai.a2c33cb7')"
              :aria-label="$t('ai.54d2b7c1')"
              @mousedown.prevent
              @click="openPlusSheet"
            >
              <el-icon :size="18"><Plus /></el-icon>
            </button>
            <!-- 2026-12-21 用户需求（图五）：模型名仅在输入框聚焦后显示在工具行；点击展开模型与思考深度面板（图七/图八）
                 2026-12-22：面板打开时用「选择模型」代替模型名称（上下淡入淡出动效）；去掉尾部尖角箭头 -->
            <button
              v-if="inputFocused || modelPanelOpen"
              type="button"
              class="ai-model-chip"
              :class="{ 'is-open': modelPanelOpen }"
              :title="modelPanelOpen ? $t('ai.0eb73c08') : modelChipTitle"
              :aria-label="modelPanelOpen ? $t('ai.63496f44') : $t('ai.24d175f2')"
              :aria-expanded="modelPanelOpen"
              @mousedown.prevent
              @click="onModelChipClick"
            >
              <span class="ai-model-chip-bar" :class="{ 'is-off': modelChipHealth === 'fail', 'is-unknown': modelChipHealth === 'unknown', 'is-checking': modelChipHealth === 'checking' }" aria-hidden="true" />
              <span class="ai-model-chip-label">
                <Transition name="ai-chip-swap" mode="out-in">
                  <span :key="modelPanelOpen ? 'choose' : 'model'" class="ai-chip-text">{{ modelChipDisplayText }}</span>
                </Transition>
              </span>
            </button>
            <span class="ai-input-tools-spacer" />
            <!-- ★2026-12-08 #8③ 语音输入：点一下开始录、再点停止并转写（转写中禁用） -->
            <button
              class="ai-ico ai-voice"
              :class="{ recording: voiceOn }"
              :disabled="streaming || voiceBusy"
              :title="voiceBusy ? $t('ai.0c6ffcaa') : voiceOn ? $t('ai.459f8ee3') : $t('ai.9e53fe35')"
              :aria-label="$t('ai.c6572e64')"
              @mousedown.prevent
              @click="voiceOn ? endVoice() : startVoice()"
            >
              <el-icon :size="17"><Microphone /></el-icon>
              <span v-if="voiceOn" class="ai-voice-time">{{ fmtVoiceSec(voiceSec) }}</span>
            </button>
            <!-- 需求 2026-12-05：AI 回复中发送键位变「停止」；2026-12-11 起回复中也能继续发消息（排队/引导）。
                 2026-12-13 用户需求：回复中「停止」「发送」并排两个键只留一个——回复中且输入框没有内容=停止，
                 输入框有文字/附件=换回发送（sendBtnIsStop）；编辑排队消息时发送键 = 确认修改（title 见 sendTitle） -->
            <button
              class="ai-send"
              :class="{ 'ai-stop': sendBtnIsStop }"
              :disabled="!sendBtnIsStop && !input.trim() && !pendingAttaches.length"
              :title="sendBtnIsStop ? $t('ai.3b3b4acc') : sendTitle"
              @mousedown.prevent
              @click="sendBtnIsStop ? stopStream() : send()"
            >
              <span v-if="sendBtnIsStop" class="ai-stop-sq" />
              <el-icon v-else :size="17"><ArrowUp /></el-icon>
            </button>
          </div>
          <input ref="attachInput" type="file" :accept="attachAccept" multiple hidden @change="onAttachChosen" />
        </div>
        </template>
        </div>
        <!-- 2026-12-18：桌面悬浮窗口四边/四角拖拽改大小（最小 380×560，不能拖更小） -->
        <div v-if="!drawerMode && !lowViewport && !host" class="ai-resize-handles" aria-hidden="true">
          <div
            v-for="z in AI_RESIZE_ZONES"
            :key="z"
            class="ai-rz"
            :class="'ai-rz-' + z"
            @pointerdown.stop.prevent="onPanelResizeDown($event, z)"
          />
        </div>
      </div>
      </Transition>
</template>