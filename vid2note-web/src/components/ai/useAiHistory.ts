import { computed, nextTick, ref, type ComputedRef, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getSessionMessages, listAiSessions } from '@/api/aiMemory'
import type { ChatMsg, HistoryEntry, HistoryGroup, Session } from './types'
import { groupHistoryEntries, localHistoryEntries, mapServerMessages, mergeHistoryEntries } from './sessionSync'
import { t as tr } from '@/i18n'

/** 历史会话面板需要的会话状态与操作（由 useAiSessions 提供，保持接口显式） */
export interface AiHistorySessions {
  activeKey: Ref<string>
  msgs: ComputedRef<ChatMsg[]>
  sessions: Record<string, Session>
  baseKeyOf: (key: string) => string
  pageKeyOf: () => string
  pageLabelOf: (key: string) => string
  switchThread: (key: string, baseKey?: string) => void
}

export interface AiHistoryCtx {
  session: AiHistorySessions
  historyOpen: Ref<boolean>
  streaming: Ref<boolean>
  thinkExpanded: Set<number>
  listEl: Ref<HTMLElement | null>
  resumeActiveRun: () => Promise<void>
  jumpToBottom: () => void
}

type Viewing = HistoryEntry & { msgs: ChatMsg[] }

/** 历史面板异步操作共享状态（打开会话/切回当前线程/刷新只读查看） */
interface HistoryFlow extends AiHistoryCtx {
  historyLoading: Ref<boolean>
  viewingHistory: Ref<Viewing | null>
}

function historySourceLabelOf(
  pageKey: string,
  sourceTitle: string | null | undefined,
  baseKeyOf: (key: string) => string,
  pageLabelOf: (key: string) => string,
): string {
  if (sourceTitle && sourceTitle.trim()) return sourceTitle.trim()
  const base = baseKeyOf(pageKey)
  if (base.startsWith('note:')) return tr('ai.e2f12af4', [base.slice(5)])
  return pageLabelOf(base)
}

async function openHistoryItemFlow(f: HistoryFlow, h: HistoryEntry): Promise<void> {
  const { activeKey, baseKeyOf, pageKeyOf, switchThread } = f.session
  f.historyOpen.value = false
  const base = baseKeyOf(h.pageKey)
  if (base === baseKeyOf(activeKey.value) || base === pageKeyOf()) {
    // 当前任务下的会话：切换到该会话继续对话（不进入只读视图）
    exitHistoryViewFlow(f.viewingHistory, f.thinkExpanded, f.jumpToBottom)
    if (h.pageKey !== activeKey.value) {
      if (f.streaming.value) {
        ElMessage.info(tr('ai.6f1757b3'))
        return
      }
      switchThread(h.pageKey, base)
      await nextTick()
      if (!f.streaming.value) void f.resumeActiveRun()
    }
    return
  }
  f.historyLoading.value = true
  try {
    const res = await getSessionMessages(h.pageKey, 200)
    const msgsH = mapServerMessages(res.messages || [])
    f.thinkExpanded.clear()
    f.viewingHistory.value = { pageKey: h.pageKey, title: h.title, updatedAt: h.updatedAt, sourceTitle: h.sourceTitle ?? null, msgs: msgsH }
    await nextTick()
    if (f.listEl.value) f.listEl.value.scrollTop = 0
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('ai.dc5d5bcb'))
  } finally {
    f.historyLoading.value = false
  }
}

function exitHistoryViewFlow(viewingHistory: Ref<Viewing | null>, thinkExpanded: Set<number>, jumpToBottom: () => void): void {
  if (!viewingHistory.value) return
  viewingHistory.value = null
  thinkExpanded.clear()
  void nextTick(() => jumpToBottom())
}

/** 远端同步/自动同步后刷新正在只读查看的历史会话（不改当前对话） */
async function refreshViewingFlow(viewingHistory: Ref<Viewing | null>, threadKey: string): Promise<void> {
  const v = viewingHistory.value
  if (!v || v.pageKey !== threadKey) return
  try {
    const res = await getSessionMessages(threadKey, 200)
    if (viewingHistory.value?.pageKey !== threadKey) return
    viewingHistory.value = { ...v, msgs: mapServerMessages(res.messages || []) }
  } catch {
    /* 忽略：下次事件/打开再刷新 */
  }
}

/** 历史会话面板：加载、按任务分组、只读查看/切回当前会话、远端变更时刷新只读内容 */
export function useAiHistory(ctx: AiHistoryCtx) {
  const { session, historyOpen, thinkExpanded, jumpToBottom } = ctx
  const { activeKey, msgs, sessions, baseKeyOf, pageKeyOf, pageLabelOf } = session

  const historyLoading = ref(false)
  const historyList = ref<HistoryEntry[]>([])
  const expandedGroups = ref<Set<string>>(new Set())
  const expandedGroupKeys = computed(() => [...expandedGroups.value])
  const viewingHistory = ref<Viewing | null>(null)
  const displayMsgs = computed<ChatMsg[]>(() => (viewingHistory.value ? viewingHistory.value.msgs : msgs.value))
  /** 历史面板分组：按任务键（去掉 # 线程后缀）聚合，组内会话按最后聊天时间倒序，组间按最新会话倒序 */
  const historyGroups = computed<HistoryGroup[]>(() =>
    groupHistoryEntries(historyList.value, baseKeyOf, (base) => historySourceLabelOf(base, null, baseKeyOf, pageLabelOf)),
  )
  const flow: HistoryFlow = { ...ctx, historyLoading, viewingHistory }

  function toggleGroup(baseKey: string) {
    const next = new Set(expandedGroups.value)
    if (next.has(baseKey)) next.delete(baseKey)
    else next.add(baseKey)
    expandedGroups.value = next
  }
  async function loadHistory(silent = false) {
    if (!silent) historyLoading.value = true
    const local = localHistoryEntries(sessions)
    try {
      historyList.value = mergeHistoryEntries(await listAiSessions(), local)
    } catch {
      historyList.value = mergeHistoryEntries([], local)
    } finally {
      if (!silent) historyLoading.value = false
    }
  }
  async function openHistory() {
    historyOpen.value = true
    // 默认展开当前任务分组（其余任务折叠，点击任务名展开）
    const curBase = baseKeyOf(activeKey.value) || pageKeyOf()
    expandedGroups.value = new Set([...expandedGroups.value, curBase])
    await loadHistory(false)
  }
  function historySourceLabel(pageKey: string, sourceTitle?: string | null): string {
    return historySourceLabelOf(pageKey, sourceTitle, baseKeyOf, pageLabelOf)
  }

  return {
    historyOpen,
    historyLoading,
    historyList,
    expandedGroups,
    expandedGroupKeys,
    viewingHistory,
    displayMsgs,
    historyGroups,
    toggleGroup,
    loadHistory,
    openHistory,
    historySourceLabel,
    openHistoryItem: (h: HistoryEntry) => openHistoryItemFlow(flow, h),
    exitHistoryView: () => exitHistoryViewFlow(viewingHistory, thinkExpanded, jumpToBottom),
    refreshViewing: (threadKey: string) => refreshViewingFlow(viewingHistory, threadKey),
  }
}
