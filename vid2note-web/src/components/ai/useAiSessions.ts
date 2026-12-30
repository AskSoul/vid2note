import { computed, reactive, ref, watch, type Ref } from 'vue'
import { useRoute } from 'vue-router'
import { getChatContext } from '@/composables/chatContext'
import { archiveAiSession, deleteAiSession, getSessionMessages, type ArchiveMessagePayload } from '@/api/aiMemory'
import type { ChatMsg, Session } from './types'
import {
  baseKeyOf,
  mapServerMessages,
  mergeStoredSessions,
  normalizeSessionKey,
  parseClearedPages,
  planLocalMissing,
  preserveLocalRichFields,
  serializeSessions,
  type RawServerMsg,
  type ServerSnapshot,
} from './sessionSync'
import { t as tr } from '@/i18n'

export interface AiSessionsCtx {
  open: Ref<boolean>
  streaming: Ref<boolean>
  historyOpen: Ref<boolean>
  jumpToBottom: () => void
  /** 切换线程前清理编辑态/展开态、退出排队编辑（由面板编排层按当前组件状态处理） */
  beforeSwitch: () => void
  /** 切页/切会话与服务端合并完成后调度本会话排队消息 */
  onSwitched: () => void
  /** 刷新历史面板列表（静默） */
  reloadHistory: () => void
  /** 正在只读查看的历史线程键（无则 null） */
  viewingHistoryKey: () => string | null
  /** 刷新只读查看的历史会话消息 */
  refreshViewingHistory: (threadKey: string) => void
}

/**
 * AI 助手会话状态与跨设备同步（2026-12-25 从 AiAssistant 收口）：
 * 会话按任务隔离（note:<taskId> / 各路由页），任务内可有多条线程（任务键#t-xxx）；
 * localStorage 做离线首屏缓存（每会话 40 条 / 30 会话），服务端存档为主并通过
 * /api/ai-chat/sessions/messages + archive（clientMsgId 幂等）+ 清空墓碑（clearedSeq）合并；
 * 2026-12-22：SSE 实时推送 + 打开面板/切页/聚焦/可见/联网/重连/轮询兜底自动同步。
 */
export function useAiSessions(ctx: AiSessionsCtx) {
  const { open, streaming, historyOpen, jumpToBottom } = ctx
  const route = useRoute()

  const SESSIONS_KEY = 'v2n_ai_sessions'
  /** 每个任务记住当前打开的会话线程键（baseKey → threadKey） */
  const ACTIVE_THREAD_KEY = 'v2n_ai_active_threads'
  /** 主动清空过的页会话标记（2026-12-05）：清空后即使本地为空也不要再从服务端拉回旧消息。
   *  存 pageKey 列表；发新消息或重新 archive 时移除对应标记。 */
  const CLEARED_KEY = 'v2n_ai_cleared_pages'
  /** 旧版单会话键（2026-11-16 前仅一条全局历史）——恢复时迁移进当前页会话 */
  const OLD_HISTORY_KEY = 'v2n_ai_history'
  const MAX_SESSIONS = 30
  const SYNC_MIN_GAP_MS = 1000

  const activeThreadByPage = reactive<Record<string, string>>({})
  const sessions = reactive<Record<string, Session>>({})
  const activeKey = ref('')
  /** 旧版历史迁移暂存（恢复阶段读出，落到首个切进的页面会话） */
  let migrated: ChatMsg[] | null = null

  /** 当前会话的消息数组（计算属性转发到底层响应式数组，模板自动解包） */
  const msgs = computed<ChatMsg[]>(() => sessions[activeKey.value]?.msgs ?? [])
  const activeLabel = computed(() => pageLabelOf(activeKey.value))

  /** 任务键（baseKey）：笔记页按任务隔离（不同视频上下文不同），数据分析页签独立，其余按路由路径。
   *  #83（2026-12-11）：/home 与 /workbench 是同一个工作台，统一归一到 /workbench。
   *  2026-12-22：同一任务多条会话的线程键 = baseKey 或 `${baseKey}#t-xxx`（默认会话兼容存量数据）。 */
  function pageKeyOf(): string {
    if (route.path.startsWith('/player/')) return `note:${String(route.params.id ?? '')}`
    if (getChatContext()?.page === 'analytics') return 'analytics'
    return route.path === '/home' ? '/workbench' : route.path
  }
  function pageLabelOf(key: string): string {
    const base = baseKeyOf(key)
    if (base.startsWith('note:')) return tr('ai.427e8c42')
    const map: Record<string, string> = {
      analytics: tr('ai.fbe75656'),
      '/workbench': tr('ai.ec82cc9b'),
      '/home': tr('ai.ec82cc9b'),
      '/library': tr('ai.f2fe5906'),
      '/admin': tr('ai.8f2e6581'),
      '/settings': tr('ai.e22eda7e'),
      '/history': tr('ai.a7c0851a'),
      '/notes': tr('ai.915a2e05'),
      '/vocab': tr('ai.c1a4f9e1'),
      '/redeem': tr('ai.ea6511a4'),
    }
    return map[base] || base
  }
  function ensureSession(key: string, baseKey?: string): Session {
    let s = sessions[key]
    if (!s) {
      s = sessions[key] = {
        key,
        baseKey: baseKey || baseKeyOf(key),
        updatedAt: Date.now(),
        msgs: reactive<ChatMsg[]>([]),
      }
    }
    return s
  }
  /** 取某任务当前应打开的会话线程键（上次选择的线程，否则默认会话=任务键本身） */
  function resolveThreadForPage(baseKey: string): string {
    const saved = activeThreadByPage[baseKey]
    if (saved && baseKeyOf(saved) === baseKey) return saved
    return baseKey
  }
  /** 切换会话线程（清编辑/思考展开态防索引错位；旧版历史迁移落到首个切进的业务页——登录页跳过，/login 会话用户不可见） */
  function switchThread(key: string, baseKey?: string) {
    const base = baseKey || baseKeyOf(key) || pageKeyOf()
    ctx.beforeSwitch()
    activeKey.value = key
    activeThreadByPage[base] = key
    const s = ensureSession(key, base)
    if (migrated?.length && key !== '/login') {
      s.msgs.push(...migrated)
      migrated = null
      persistSessions()
    }
    if (open.value) jumpToBottom()
    persistSessions() // 记录当前任务选择的会话（即使当前会话为空）
    // #65 P1（2026-12-04）→ #83（2026-12-11）：切页/切会话时**始终**与服务端合并（不再只在本地为空时恢复）——
    // 另一台设备在该会话问过的内容，切过来即可看到；本地新产生的消息先补传，再以服务端为准回填。
    // 2026-12-11：合并完成后再调度本会话排队消息（避免同步替换 msgs 时与流式写入打架）
    if (key !== '/login') void syncFromServer(key).then(() => ctx.onSwitched())
  }
  /** 切换到某任务（按上次记住的会话线程；无则默认会话=任务键） */
  function switchSession(baseKey: string) {
    switchThread(resolveThreadForPage(baseKey), baseKey)
  }

  watch(pageKeyOf, (k) => {
    if (k && baseKeyOf(activeKey.value) !== k) switchSession(k)
  })

  /* ==================== #83（2026-12-11）AI 会话跨设备互通（方案 A） ====================
   * 语义（用户 2026-12-09 拍板；2026-12-22 扩展为同任务多条会话 + 自动同步）：
   *  · 打开面板 / 切页 / 切会话时**始终**拉服务端与本地合并（服务端为准补缺）；
   *  · archive 带 clientMsgId 幂等键：网络重试/跨设备补传不会把同一轮写两遍；
   *  · 清空语义：服务端保留 clearedSeq 墓碑，另一端刷新时丢弃清空前的本地旧消息，不复活；
   *  · 展示以服务端为准（恢复上限 200），localStorage 仍只做每会话 40 条 / 30 会话的离线首屏缓存；
   *  · 2026-12-22：去掉手动刷新按钮，改为 SSE 实时推送 + 打开面板/切回窗口/联网/重连兜底自动同步。
   */
  const syncingKeys = new Set<string>()
  const lastSyncAt = new Map<string, number>()
  /** 被 1s 防抖挡下的同步请求：补一次延后重试，避免连续事件（清空后立刻重新写入等）漏同步 */
  const syncRetryTimers = new Map<string, number>()
  /** 当前标签页标识：archive/SSE 事件据此忽略同端自回环 */
  const CLIENT_ID = (() => {
    try {
      if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') return 'tab-' + crypto.randomUUID()
    } catch {
      /* ignore */
    }
    return 'tab-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 8)
  })()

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

  function saveActiveThreads() {
    try {
      localStorage.setItem(ACTIVE_THREAD_KEY, JSON.stringify(activeThreadByPage))
    } catch {
      /* ignore */
    }
  }
  function restoreActiveThreads() {
    try {
      const raw = localStorage.getItem(ACTIVE_THREAD_KEY)
      if (!raw) return
      const obj = JSON.parse(raw) as Record<string, unknown>
      if (!obj || typeof obj !== 'object') return
      for (const [k, v] of Object.entries(obj)) {
        if (typeof v === 'string' && v) activeThreadByPage[normalizeSessionKey(k)] = normalizeSessionKey(v)
      }
    } catch {
      /* ignore */
    }
  }
  function clearedPages(): string[] {
    try {
      return parseClearedPages(localStorage.getItem(CLEARED_KEY))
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

  /** 拉取某页服务端存档。失败（未登录/无网/接口异常）返回 null，调用方保持本地现状。 */
  async function fetchServerSession(key: string): Promise<ServerSnapshot | null> {
    if (!key || key === '/login') return null
    try {
      const res = await getSessionMessages(key, 200)
      const data = res as unknown
      // 兼容旧后端（data=裸数组）与本版（data={messages, clearedSeq}）
      const obj = Array.isArray(data) ? null : (data as { messages?: unknown; clearedSeq?: unknown } | null)
      const raw: unknown = Array.isArray(data) ? data : (obj?.messages ?? null)
      if (!Array.isArray(raw)) return null
      const clearedSeq = obj && typeof obj.clearedSeq === 'number' ? obj.clearedSeq : null
      return { messages: mapServerMessages(raw as RawServerMsg[]), clearedSeq }
    } catch {
      return null
    }
  }

  /** 原始 archive（返回是否成功；#83 起每轮都带 clientMsgId，服务端按会话去重） */
  async function archiveRaw(pageKey: string, msgsToSave: ChatMsg[]): Promise<boolean> {
    if (!pageKey || pageKey === '/login' || !msgsToSave.length) return false
    const payload: ArchiveMessagePayload[] = msgsToSave.map((m) => ({
      role: m.role,
      content: m.content || '',
      reasoning: m.reasoning || null,
      imageUrls: m.images || [],
      attachNames: (m.attachments || []).map((a) => a.name),
      clientMsgId: m.cmid || null,
    }))
    try {
      await archiveAiSession(pageKey, payload, CLIENT_ID)
      return true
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
   * @param manual SSE 推送/重连等主动同步：跳过 1s 防抖
   */
  async function syncFromServer(key: string, manual = false): Promise<'merged' | 'empty' | 'fail'> {
    if (!key || key === '/login' || streaming.value) return 'fail'
    if (syncingKeys.has(key)) return 'fail'
    const now = Date.now()
    const last = lastSyncAt.get(key) || 0
    // 打开面板 + 切页可能同一瞬间双触发：1 秒内只同步一次（manual 可绕过）；
    // 被挡下的请求延后补一次，避免连续变更（如清空后立刻重新写入）丢最后一次同步
    if (!manual && now - last < SYNC_MIN_GAP_MS) {
      if (!syncRetryTimers.has(key)) {
        const delay = SYNC_MIN_GAP_MS - (now - last) + 50
        const t = window.setTimeout(() => {
          syncRetryTimers.delete(key)
          if (activeKey.value === key && !streaming.value) void syncFromServer(key)
        }, delay)
        syncRetryTimers.set(key, t)
      }
      return 'merged'
    }
    syncingKeys.add(key)
    lastSyncAt.set(key, now)
    const startMsgCount = sessions[key]?.msgs.length ?? 0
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
      const { missing, pendingLocal } = planLocalMissing(s.msgs, first)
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

      // ③ 同步过程中用户开始新一轮对话 / 刷新后恢复了活跃 run（本地消息数变化）：不要覆盖
      // （本轮结束后下一次同步会合回；实测刷新恢复回复时 syncFromServer 可能在恢复完成后到达并覆盖掉恢复的消息）
      if (streaming.value || s.msgs.length !== startMsgCount) {
        persistSessions()
        return 'fail'
      }
      // ④ 服务端只存 role/content/reasoning：同端合并时保留本地更丰富字段
      preserveLocalRichFields(finalMsgs, s.msgs)
      s.msgs.splice(0, s.msgs.length, ...finalMsgs, ...pendingLocal)
      s.updatedAt = Date.now()
      persistSessions()
      if (open.value) jumpToBottom()
      // 历史层打开时同步完成后刷新一次（避免清空事件先刷新历史、再清本地消息导致本地缓存把旧会话重新并入）
      if (historyOpen.value) ctx.reloadHistory()
      return finalMsgs.length ? 'merged' : 'empty'
    } finally {
      syncingKeys.delete(key)
    }
  }

  /* ==================== 2026-12-22 自动同步：SSE 实时推送 + 兜底 ====================
   * 服务端 /api/ai-chat/events 在 archive / 清空会话 / 后台 run 落库后广播 session-changed；
   * 其它设备收到后自动合并当前会话（无需手动刷新按钮）。断线/休眠期间漏掉的事件由
   * 打开面板、切任务/会话、窗口聚焦、页面可见、联网、SSE 重连以及 SSE 断开时的 15s 轮询兜底。 */
  let sessionEventsEs: EventSource | null = null
  let sessionEventsOpened = false
  let syncDebounceTimer: number | undefined
  let historyDebounceTimer: number | undefined
  let fallbackPollTimer: number | undefined
  let pageShowBound = false

  function scheduleSyncThread(key: string) {
    if (syncDebounceTimer) window.clearTimeout(syncDebounceTimer)
    syncDebounceTimer = window.setTimeout(() => {
      syncDebounceTimer = undefined
      if (key === activeKey.value && !streaming.value) void syncFromServer(key, true)
    }, 350)
  }
  function scheduleHistoryRefresh() {
    if (!historyOpen.value) return
    if (historyDebounceTimer) window.clearTimeout(historyDebounceTimer)
    historyDebounceTimer = window.setTimeout(() => {
      historyDebounceTimer = undefined
      if (historyOpen.value) ctx.reloadHistory()
    }, 300)
  }
  function onRemoteSessionChanged(threadKey: string) {
    if (threadKey === activeKey.value) scheduleSyncThread(threadKey)
    if (ctx.viewingHistoryKey() === threadKey) ctx.refreshViewingHistory(threadKey)
    scheduleHistoryRefresh()
  }
  function startSessionEvents() {
    if (sessionEventsEs) return
    try {
      const es = new EventSource('/api/ai-chat/events')
      sessionEventsEs = es
      es.addEventListener('session-changed', (ev) => {
        try {
          const data = JSON.parse((ev as MessageEvent).data) as { pageKey?: string; clientId?: string }
          if (!data?.pageKey) return
          if (data.clientId && data.clientId === CLIENT_ID) return // 同端 archive 回推：忽略自回环
          onRemoteSessionChanged(normalizeSessionKey(data.pageKey))
        } catch {
          /* 忽略坏帧 */
        }
      })
      es.onopen = () => {
        // 首次连接也会触发，此时切页/打开面板已同步过；重连后补一次，覆盖断线期间漏掉的事件
        if (sessionEventsOpened) autoSyncNow()
        sessionEventsOpened = true
      }
    } catch {
      sessionEventsEs = null
    }
  }
  function stopSessionEvents() {
    if (sessionEventsEs) {
      try {
        sessionEventsEs.close()
      } catch {
        /* ignore */
      }
      sessionEventsEs = null
    }
  }
  /** 兜底同步：当前会话 + 打开中的历史列表（流式中跳过，避免覆盖正在生成的消息） */
  function autoSyncNow() {
    if (document.hidden || streaming.value) return
    if (activeKey.value && activeKey.value !== '/login') void syncFromServer(activeKey.value)
    if (historyOpen.value) ctx.reloadHistory()
    const vk = ctx.viewingHistoryKey()
    if (vk) ctx.refreshViewingHistory(vk)
  }
  function startAutoSync() {
    startSessionEvents()
    if (!fallbackPollTimer) {
      fallbackPollTimer = window.setInterval(() => {
        if (document.hidden || !open.value) return
        if (sessionEventsEs && sessionEventsEs.readyState === EventSource.OPEN) return // SSE 正常时不轮询
        autoSyncNow()
      }, 15_000)
    }
    if (!pageShowBound) {
      pageShowBound = true
      window.addEventListener('focus', autoSyncNow)
      window.addEventListener('online', autoSyncNow)
      document.addEventListener('visibilitychange', onVisibilityAutoSync)
      // 整页跳转/刷新前主动关闭 SSE（避免旧文档的长连接占满浏览器同域连接池，导致后续资源/接口排队）
      window.addEventListener('pagehide', stopSessionEvents)
    }
  }
  function onVisibilityAutoSync() {
    if (!document.hidden) autoSyncNow()
  }
  function stopAutoSync() {
    stopSessionEvents()
    if (fallbackPollTimer) {
      window.clearInterval(fallbackPollTimer)
      fallbackPollTimer = undefined
    }
    if (syncDebounceTimer) {
      window.clearTimeout(syncDebounceTimer)
      syncDebounceTimer = undefined
    }
    if (historyDebounceTimer) {
      window.clearTimeout(historyDebounceTimer)
      historyDebounceTimer = undefined
    }
    for (const t of syncRetryTimers.values()) window.clearTimeout(t)
    syncRetryTimers.clear()
    if (pageShowBound) {
      pageShowBound = false
      window.removeEventListener('focus', autoSyncNow)
      window.removeEventListener('online', autoSyncNow)
      document.removeEventListener('visibilitychange', onVisibilityAutoSync)
      window.removeEventListener('pagehide', stopSessionEvents)
    }
  }

  /** #65 修复（2026-12-05）：删除会话时必须同步删服务端存档，否则刷新后 restoreFromServer 会把旧消息拉回来。
   *  clear=清空整页会话（DELETE /sessions?pageKey=；#83 起服务端保留 clearedSeq 墓碑）；
   *  单条删除=整页重写（DELETE 后重新 archive 剩余消息）。 */
  async function deleteServerSession(pageKey: string, resetUsage = false) {
    if (!pageKey || pageKey === '/login') return
    try {
      await deleteAiSession(pageKey, resetUsage)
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
      localStorage.setItem(SESSIONS_KEY, JSON.stringify(serializeSessions(sessions, MAX_SESSIONS)))
    } catch {
      /* ignore */
    }
    saveActiveThreads()
  }
  function restoreSessions() {
    try {
      restoreActiveThreads()
      const raw = localStorage.getItem(SESSIONS_KEY)
      if (raw) {
        Object.assign(sessions, mergeStoredSessions(JSON.parse(raw), sessions))
        return
      }
      const old = localStorage.getItem(OLD_HISTORY_KEY)
      if (old) {
        migrated = ((JSON.parse(old) as { msgs?: ChatMsg[] }).msgs ?? []).filter(
          (m) => m && (m.role === 'user' || m.role === 'assistant') && typeof m.content === 'string',
        )
        localStorage.removeItem(OLD_HISTORY_KEY)
      }
    } catch {
      /* ignore */
    }
  }

  /** 清空某会话本地消息 + 服务端存档（清空墓碑）；调用方负责队列/编辑态/推荐问题等 UI 侧清理 */
  function clearSessionMessages(key: string, resetUsage = true) {
    const s = sessions[key]
    if (s) s.msgs.splice(0, s.msgs.length)
    persistSessions()
    markCleared(key)
    void deleteServerSession(key, resetUsage)
  }

  /** 新建会话线程键：任务键#t-短随机id（默认会话=任务键本身，兼容存量数据） */
  function newThreadKey(baseKey: string): string {
    const rand = (() => {
      try {
        if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') return crypto.randomUUID().slice(0, 8)
      } catch {
        /* ignore */
      }
      return Math.random().toString(36).slice(2, 10)
    })()
    return `${baseKey}#t-${rand}`
  }

  return {
    sessions,
    activeKey,
    msgs,
    activeLabel,
    baseKeyOf,
    normalizeSessionKey,
    pageKeyOf,
    pageLabelOf,
    ensureSession,
    resolveThreadForPage,
    switchThread,
    switchSession,
    newThreadKey,
    genCmid,
    archiveMessages,
    persistSessions,
    restoreSessions,
    syncFromServer,
    clearSessionMessages,
    rebuildServerSession,
    deleteServerSession,
    startAutoSync,
    stopAutoSync,
    autoSyncNow,
  }
}

export type AiSessionsApi = ReturnType<typeof useAiSessions>
