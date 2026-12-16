<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, CloseBold, Delete, Link, Refresh, Select, Star, VideoPlay } from '@element-plus/icons-vue'
import {
  addFollowSub,
  backfillFollowSub,
  checkFollowDue,
  checkFollowSub,
  createTaskFromFollowVideo,
  coverDirect,
  onCoverError,
  listFollowBacklog,
  listFollowInbox,
  listFollowSubs,
  removeFollowSub,
  reorderFollowSubs,
  resolveCreator,
  setFollowSubEnabled,
  setFollowSubPinned,
  setFollowVideoState,
  updateFollowSub,
  skipAllFollowNew,
  type FollowSub,
  type FollowVideo,
} from '@/api/follow'
import { getSettings as loadSettings } from '@/api/settings'
import { backLabelOf, readBack } from '@/utils/nav'
import { workbenchTemplateId } from '@/utils/template'
import { uiPrefs } from '@/stores/uiPrefs'
import { usePendingTitleRefresh } from '@/composables/usePendingTitleRefresh'
import { useSummaryToggle } from '@/composables/useSummaryToggle'
import ContextMenu from '@/components/ContextMenu.vue'
import type { ContextMenuItem } from '@/components/contextMenuTypes'
import FollowTemplatePickDialog from '@/components/FollowTemplatePickDialog.vue'

/**
 * 订阅页（原「关注/追更」，2026-12-05-7 用户改版）。
 *
 * 改版要点（用户原话）：
 *  · 把「关注」改成「订阅」，导航栏的「关注/追更」也改成「订阅」；
 *  · 页面分两个板块：「动态」和「频道」，页面内只展示一个，顶部有板块导航切换（参考 B 站订阅页）；
 *  · 订阅的创作者按「频道」卡片展示（头像 + 名称 + 按钮），点击头像进入该创作者的专属任务页；
 *  · 频道可拖动改变排序，支持置顶（置顶内部仍可排序）。
 *
 * ★核心语义不变：只探测新视频并提示，绝不自动建任务——每条视频都要用户点「生成」。
 */
const router = useRouter()
const route = useRoute()

/** 2026-12-08「从哪进回哪」：从频道页/工作台点「订阅」进来时按 ?back= 回来源，否则回工作台 */
const backTo = readBack(route.query)
const exitLabel = computed(() => backLabelOf(backTo) || '工作台')
function goExit() {
  router.push(backTo || '/workbench')
}

/** 当前板块：dynamics=动态（新视频收件箱）/ channels=频道（已订阅创作者）
 *  2026-12-05-8 用户要求：刷新页面不重置板块选择 → 落 localStorage
 *  2026-12-06：从播放器返回时带 ?tab= 显式指定板块（优先于 localStorage），
 *  保证「从哪个板块点开的视频，回来还停在哪」 */
const TAB_KEY = 'v2n_follow_tab'
const tabFromQuery = route.query.tab === 'channels' || route.query.tab === 'dynamics' ? route.query.tab : null
const tab = ref<'dynamics' | 'channels'>(
  tabFromQuery ?? (localStorage.getItem(TAB_KEY) === 'channels' ? 'channels' : 'dynamics'),
)
watch(tab, (v) => {
  try {
    localStorage.setItem(TAB_KEY, v)
  } catch {
    /* ignore */
  }
})

const subs = ref<FollowSub[]>([])
const videos = ref<FollowVideo[]>([])
const loading = ref(true)
const checking = ref(false)

/* #90（2026-12-15）：空白右键「总结开启/关闭」（=设置→大模型「生成总结」） */
const { summary, refreshSummary, toggleSummary } = useSummaryToggle()
const blankMenu = reactive({ visible: false, x: 0, y: 0 })
const blankMenuItems = computed<ContextMenuItem[]>(() => [
  {
    key: 'summary',
    label: summary.on ? '总结开启' : '总结关闭',
    checked: summary.on,
    disabled: summary.loading,
    action: () => toggleSummary(),
  },
])

function onPageContextMenu(e: MouseEvent) {
  const t = e.target as Element | null
  if (t?.closest('.follow-video, .sub-card, .follow-topbar, .follow-paste-wrap, .seg-tabs, button, a, input, textarea, .el-popper')) {
    return
  }
  e.preventDefault()
  blankMenu.x = e.clientX
  blankMenu.y = e.clientY
  blankMenu.visible = true
  void refreshSummary()
}
const checkMsg = ref('')

/* ---------- 左下角操作气泡（2026-12-06 用户需求）----------
 * 原来「检查」用左下角悬浮气泡（checkMsg 单条），「回填」却用 ElMessage 弹在页面顶部居中，
 * 两套形态不统一、也不能同时看到。现在统一成左下角的「气泡栈」：
 *   · 检查 / 回填 共用同一个栈，可同时存在多个（比如连续点多个订阅的回填）
 *   · 先出现的排在上面，后出现的追加在下面；新的把旧的往上挤（flex-column-reverse 反向堆叠）
 *   · 进行中=深色半透明 + spinner；完成=绿色对勾；失败=红色感叹号，数秒后自动消失
 * checkMsg（单条检查气泡）保留：进页自动检查是串行的，用单条更简洁。 */
interface OpBubble {
  id: number
  text: string
  state: 'running' | 'done' | 'error'
}
const opBubbles = ref<OpBubble[]>([])
let bubbleSeq = 0
const bubbleTimers = new Map<number, number>()

/** 开一个气泡，返回 id（用于后续更新状态） */
function pushBubble(text: string): number {
  const id = ++bubbleSeq
  opBubbles.value.push({ id, text, state: 'running' })
  return id
}
/** 更新气泡文案/状态；state 为 done/error 时安排自动移除 */
function settleBubble(id: number, text: string, state: 'done' | 'error') {
  const b = opBubbles.value.find((x) => x.id === id)
  if (!b) return
  b.text = text
  b.state = state
  const t = window.setTimeout(() => removeBubble(id), state === 'error' ? 6000 : 3500)
  bubbleTimers.set(id, t)
}
function removeBubble(id: number) {
  const t = bubbleTimers.get(id)
  if (t) { window.clearTimeout(t); bubbleTimers.delete(id) }
  opBubbles.value = opBubbles.value.filter((x) => x.id !== id)
}

/* ---------- 工作台后台检查的「新视频」交接（2026-12-11 用户需求）----------
 * 口径：开关开启时，非订阅页（工作台）后台检查保持静默；但用户进入订阅页时**仍要看到左下角提示**。
 * 两层交接保证不丢：
 *  ① sessionStorage：后台先查完、订阅页后挂载时补提示（跨组件、跨一次路由切换）；
 *  ② 自定义事件：订阅页已经打开时后台刚好查完，立即收到并提示。
 * 若订阅页自己的进页检查正在进行，则先累积，并入同一次结果气泡，避免出现两条「发现 N 个新视频」。 */
const BG_NEW_KEY = 'v2n_follow_bg_new'
let bgPendingNew = 0
function takeBgNewCount(): number {
  try {
    const n = Number(sessionStorage.getItem(BG_NEW_KEY) || 0)
    sessionStorage.removeItem(BG_NEW_KEY)
    return Number.isFinite(n) && n > 0 ? Math.floor(n) : 0
  } catch {
    return 0
  }
}
function showNewVideosBubble(n: number) {
  if (n <= 0) return
  const bid = pushBubble(`发现 ${n} 个新视频`)
  settleBubble(bid, `发现 ${n} 个新视频`, 'done')
}
/** 工作台后台检查完成事件：订阅页已打开时直接提示；本页检查中则并入结果 */
function onBgChecked(ev: Event) {
  const n = Number((ev as CustomEvent<{ added?: number }>).detail?.added || 0)
  if (!Number.isFinite(n) || n <= 0) return
  if (checking.value) {
    bgPendingNew += n
    return
  }
  showNewVideosBubble(n)
}

const pendingVideos = computed(() => videos.value.filter((v) => v.state === 'new'))
/** 已忽略（2026-12-06 用户口径改版）。
 *  原来叫「已处理」，同时含 queued（已生成任务）+ skipped（已忽略）；用户反馈两点：
 *  ①「生成了的视频不需要在已处理中显示」——已生成的任务去工作台/频道页看，留在订阅页只是噪音，
 *    故本区**只留 skipped**，标题也改成「已忽略」；
 *  ②「已忽略的数量也会随着使用而增加」——后端只下发最近 30 天的 skipped，
 *    窗口外记录保留在库里（还要用于「忽略过的不再推送」去重）、仅不展示，
 *    条数经 olderSkipped 回显在折叠区底部。 */
const doneVideos = computed(() => videos.value.filter((v) => v.state === 'skipped'))
const showDone = ref(false)
/** 已忽略总数（含窗口外已收起的；后端窗口默认 30 天，2026-12-06） */
const olderSkipped = ref(0)
/** #86（2026-12-13）：YouTube 条目的标题后台才换成视频页原始标题（见 usePendingTitleRefresh）。
 *  只重拉收件箱、不动 loading——用户不该看到列表闪一下。 */
const titleRefresh = usePendingTitleRefresh({
  reload: async () => {
    const inbox = await listFollowInbox(300)
    videos.value = inbox.items
    olderSkipped.value = inbox.olderSkipped || 0
  },
  hasPending: () => videos.value.some((v) => v.titlePending),
})
const totalNew = computed(() => subs.value.reduce((s, x) => s + (x.newCount || 0), 0))

/** 频道列表分区：置顶 / 其余（2026-12-05-7 用户要求「置顶后的频道之间也可以改变顺序」） */
const pinnedSubs = computed(() => subs.value.filter((s) => s.pinned === 1))
const normalSubs = computed(() => subs.value.filter((s) => s.pinned !== 1))

const PLATFORM_LABEL: Record<string, string> = { bilibili: 'B站', youtube: 'YouTube' }

async function load() {
  loading.value = true
  try {
    const [s, inbox] = await Promise.all([listFollowSubs(), listFollowInbox(300)])
    subs.value = s
    videos.value = inbox.items
    // 2026-12-06：窗口外已收起的已忽略条数（记录仍在库里用于去重，只是不展示）
    olderSkipped.value = inbox.olderSkipped || 0
    // #86：有待校正标题的 YouTube 条目 → 隔几秒静默刷新，让换好的原始标题当场出现
    titleRefresh.start()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '加载订阅失败')
  } finally {
    loading.value = false
  }
}

/** 进页自动检查 / 顶部「检查更新」按钮（2026-12-11 提速）：一次批量接口，服务端 B站串行/YouTube 并行、
 *  单个最多 10 个、10 分钟冷却。原来前端逐个串行调用 + 1.5s 间隔，且每次检查都要等
 *  「已处理条目平台存在性探测」跑完（几十条时要几十秒），整页进来自动检查非常慢。
 *  ★2026-12-11 用户口径：不管「进入工作台自动检查」开关开/关，订阅页的检查提示都不能丢——
 *  即使后台已把本轮检查跑完（本页请求返回 checked=0），也要用左下角气泡告诉用户「已是最新」；
 *  工作台后台发现的 N 个新视频会交接过来补一条「发现 N 个新视频」。
 *  @param manual 顶部按钮点击=true：失败时也弹错误气泡；进页自动检查失败仍只留控制台（不打扰进页）。 */
async function autoCheck(manual = false) {
  if (checking.value) return
  // 先接住工作台后台检查留下的「新视频」计数（后台先完成、本页后挂载的情况）
  const bgBefore = bgPendingNew + takeBgNewCount()
  bgPendingNew = 0
  const dueCount = subs.value.filter((s) => s.enabled).length
  if (!dueCount) {
    showNewVideosBubble(bgBefore)
    return
  }
  checking.value = true
  let added = bgBefore
  let failed = 0
  let firstError = ''
  try {
    checkMsg.value = '正在检查订阅更新…'
    const r = await checkFollowDue()
    added += r.added || 0
    // 检查期间工作台后台刚好也查完（onBgChecked 会先累积，这里并入同一次提示）
    added += bgPendingNew
    bgPendingNew = 0
    failed = r.failed || 0
    for (const x of r.results || []) {
      if (x.error) {
        if (!firstError && !/刚刚检查过|稍后再试|正在检查中/.test(x.error)) firstError = x.error
        if (!/刚刚检查过|稍后再试|正在检查中/.test(x.error)) {
          console.warn('[subscribe] 检查失败', x.creatorName || x.subscriptionId, x.error)
        }
      }
    }
    if (added > 0) {
      // 2026-12-06：与其它操作统一到左下角气泡栈（这条原来弹顶部 toast）
      showNewVideosBubble(added)
    } else if (failed > 0) {
      const bid = pushBubble(`检查失败：${(firstError || '平台接口异常').slice(0, 100)}`)
      settleBubble(bid, `检查失败：${(firstError || '平台接口异常').slice(0, 100)}`, 'error')
    } else if ((r.checked || 0) > 0) {
      const bid = pushBubble('检查完成：暂无更新')
      settleBubble(bid, '检查完成：暂无更新', 'done')
    } else {
      // checked=0：所有订阅都在 10 分钟冷却/退避内（常见于工作台后台刚查过）→ 明确提示，不能静默
      const bid = pushBubble('已是最新（刚刚已检查过）')
      settleBubble(bid, '已是最新（刚刚已检查过）', 'done')
    }
    await load()
  } catch (e) {
    const msg = e instanceof Error ? e.message : '网络异常'
    console.warn('[subscribe] 批量检查失败', msg)
    if (manual) {
      const bid = pushBubble(`检查失败：${msg}`)
      settleBubble(bid, `检查失败：${msg}`, 'error')
    }
  } finally {
    checking.value = false
    checkMsg.value = ''
  }
}

/* ---------- 顶部粘贴框：自动识别平台 + 回填创作者与名称 ---------- */
const pasteUrl = ref('')
const resolving = ref(false)
const resolveHint = ref('')

function analyzeLink(raw: string): { platform: string; creatorUid?: string; videoUrl?: string } | null {
  const s = raw.trim()
  if (!s) return null
  const bSpace = s.match(/space\.bilibili\.com\/(\d+)/)
  if (bSpace) return { platform: 'bilibili', creatorUid: bSpace[1] }
  const ytCh = s.match(/youtube\.com\/channel\/(UC[\w-]+)/)
  if (ytCh) return { platform: 'youtube', creatorUid: ytCh[1] }
  const ytAt = s.match(/youtube\.com\/(@[\w.-]+)/)
  if (ytAt) return { platform: 'youtube', creatorUid: ytAt[1] }
  if (/bilibili\.com\/video\/|b23\.tv\//.test(s)) return { platform: 'bilibili', videoUrl: s }
  if (/youtu\.be\/|youtube\.com\/watch/.test(s)) return { platform: 'youtube', videoUrl: s }
  if (/douyin\.com|iesdouyin\.com/.test(s)) return { platform: 'douyin', videoUrl: s }
  if (/xiaohongshu\.com|xhslink\.com/.test(s)) return { platform: 'xhs', videoUrl: s }
  return null
}

async function onPasteResolve() {
  const raw = pasteUrl.value.trim()
  if (!raw) {
    ElMessage.warning('请先粘贴链接')
    return
  }
  const a = analyzeLink(raw)
  if (!a) {
    resolveHint.value = '没认出这个链接。支持：B站主页/视频、YouTube 频道/视频'
    return
  }
  if (a.platform === 'douyin' || a.platform === 'xhs') {
    resolveHint.value = `${a.platform === 'douyin' ? '抖音' : '小红书'}暂不支持订阅创作者（平台没提供可靠的作者视频列表接口），这类视频请直接用工作台建任务。`
    return
  }
  resolving.value = true
  resolveHint.value = '正在识别创作者…'
  try {
    const r = await resolveCreator(raw)
    if (!r || !r.creatorUid) {
      resolveHint.value = '这个链接拿不到创作者信息，可以试试粘贴创作者主页链接'
      return
    }
    addDlg.platform = r.platform || a.platform
    addDlg.creatorUid = r.creatorUid
    addDlg.creatorName = r.creatorName || ''
    addDlg.avatar = r.avatar || ''
    addDlg.backfill = defaultBackfill.value
    addDlg.visible = true
    resolveHint.value = r.creatorName
      ? ''
      : `已识别创作者 ID（${r.creatorUid}），但没拿到名称，请在弹窗里补一下`
  } catch (e) {
    resolveHint.value = e instanceof Error ? e.message : '识别失败'
  } finally {
    resolving.value = false
  }
}

/* ---------- 新增订阅 ---------- */
const addDlg = reactive({
  visible: false,
  platform: 'bilibili',
  creatorUid: '',
  creatorName: '',
  avatar: '',
  backfill: 10,
})
const defaultBackfill = ref(10)
onMounted(async () => {
  try {
    const s = await loadSettings()
    defaultBackfill.value = s.followBackfill && s.followBackfill > 0 ? s.followBackfill : 10
  } catch {
    /* 取不到用默认 10 */
  }
})
function openAdd() {
  addDlg.platform = 'bilibili'
  addDlg.creatorUid = ''
  addDlg.creatorName = ''
  addDlg.avatar = ''
  addDlg.backfill = defaultBackfill.value
  addDlg.visible = true
}
async function doAdd() {
  const uid = addDlg.creatorUid.trim()
  if (!uid) {
    ElMessage.warning('请填写创作者 ID 或主页链接')
    return
  }
  if (/bilibili\.com\/video\/|b23\.tv\/|youtu\.be\/|youtube\.com\/watch/.test(uid)) {
    const a = analyzeLink(uid)
    if (a?.videoUrl) {
      try {
        const r = await resolveCreator(a.videoUrl)
        addDlg.creatorUid = r.creatorUid
        if (!addDlg.creatorName.trim() && r.creatorName) addDlg.creatorName = r.creatorName
        if (r.avatar) addDlg.avatar = r.avatar
        ElMessage.info(`已从视频识别出创作者：${r.creatorName || r.creatorUid}`)
      } catch (e) {
        ElMessage.error(e instanceof Error ? e.message : '识别失败')
        return
      }
    }
  }
  const parsed = parseCreatorInput(addDlg.platform, addDlg.creatorUid.trim())
  if (!parsed) {
    ElMessage.warning(addDlg.platform === 'bilibili'
      ? '请填写 B站 UID 或 space.bilibili.com/{uid} 链接'
      : '请填写 YouTube 频道 ID（UC…）、@handle 或频道链接')
    return
  }
  try {
    const res = await addFollowSub({
      platform: addDlg.platform,
      creatorUid: parsed,
      creatorName: addDlg.creatorName.trim() || null,
      avatar: addDlg.avatar || null,
      backfill: addDlg.backfill > 0 ? addDlg.backfill : 0,
    })
    // 2026-12-06：回填已改后台异步（订阅请求只建基线，约 1s 返回）。
    // 提示要说明「正在回填」而不是「已回填完」，否则用户切到频道页看不到历史会以为没生效。
    if (addDlg.backfill > 0) {
      ElMessage.success(`已订阅，正在后台回填最近 ${addDlg.backfill} 条（稍后自动出现）`)
    } else {
      ElMessage.success('已订阅（存量视频不打扰，点「回填」可补历史）')
    }
    const subId = res.id
    addDlg.visible = false
    pasteUrl.value = ''
    await load()
    tab.value = 'channels'
    // 后台回填通常几秒~十几秒完成：这里轻量轮询频道页的 backlog 数量，
    // 完成（或超时 30s）后自动刷新一次，用户不用手动点。
    if (addDlg.backfill > 0) {
      void pollBackfillDone(subId, addDlg.backfill)
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '订阅失败')
  }
}

/** 后台回填完成后自动刷新（2026-12-06）：订阅请求已改成异步回填，
 *  这里轮询 backlog 数量，够了就 load() 一次，用户不用手动刷新。
 *  超时 30 秒停止（回填失败或很慢时不让用户干等，反正频道页也能手动点「回填」）。 */
async function pollBackfillDone(subId: number, want: number) {
  for (let i = 0; i < 15; i++) {
    await new Promise((r) => setTimeout(r, 2000))
    try {
      const rows = await listFollowBacklog(subId, 300)
      if (rows.length >= want) {
        await load()
        // 2026-12-06：同样改用左下角气泡（原来弹顶部 toast）
        const bid = pushBubble('回填完成')
        settleBubble(bid, `回填完成，新增 ${rows.length} 条历史视频`, 'done')
        return
      }
    } catch {
      /* 单次失败继续轮询 */
    }
  }
  // 超时：静默结束（用户可手动点回填）
  await load()
}

function parseCreatorInput(platform: string, raw: string): string | null {
  const s = raw.trim()
  if (platform === 'bilibili') {
    const m = s.match(/space\.bilibili\.com\/(\d+)/)
    if (m) return m[1]
    if (/^\d+$/.test(s)) return s
    return null
  }
  const ch = s.match(/youtube\.com\/channel\/(UC[\w-]+)/)
  if (ch) return ch[1]
  const at = s.match(/youtube\.com\/(@[\w.-]+)/) || s.match(/^(@[\w.-]+)$/)
  if (at) return at[1]
  if (/^UC[\w-]{20,}$/.test(s)) return s
  return null
}

/* ---------- 操作 ---------- */
/** 手动检查单条（2026-12-06：结果也走左下角气泡，与回填统一；可多条并存） */
async function doCheckOne(s: FollowSub) {
  const who = s.creatorName || s.creatorUid
  const id = pushBubble(`正在检查：${who}`)
  try {
    const r = await checkFollowSub(s.id)
    settleBubble(id, `检查完成：${who} · ${(r.message || '').replace(/^ok:\s*/, '') || '无更新'}`, 'done')
  } catch (e) {
    const m = e instanceof Error ? e.message : '检查失败'
    settleBubble(id, `检查失败：${who} · ${m}`, 'error')
  } finally {
    // 2026-12-06：失败时也要刷新——后端把 error 写进了 lastResult，不刷新卡片上看不到原因
    await load()
  }
}

/** 错误行上的「重试」：force 跳过 30 分钟退避与冷却，用户修好代理/Cookie 后可立刻重查 */
const retryingId = ref<number | null>(null)
async function retryCheck(s: FollowSub) {
  if (retryingId.value != null) return
  retryingId.value = s.id
  const who = s.creatorName || s.creatorUid
  const bid = pushBubble(`正在重试检查：${who}`)
  try {
    const r = await checkFollowSub(s.id, true)
    settleBubble(bid, `检查完成：${who} · ${(r.message || '').replace(/^ok:\s*/, '') || '无更新'}`, 'done')
  } catch (e) {
    const m = e instanceof Error ? e.message : '检查失败'
    settleBubble(bid, `检查失败：${who} · ${m}`, 'error')
  } finally {
    retryingId.value = null
    await load()
  }
}

async function doBackfill(s: FollowSub) {
  const who = s.creatorName || s.creatorUid
  // 气泡在同一行显示「回填：名称」，多个订阅同时回填时能分清上下两条是谁
  const id = pushBubble(`正在回填：${who}`)
  try {
    const r = await backfillFollowSub(s.id, defaultBackfill.value)
    const msg = r.message || `已回填 ${r.added} 条`
    settleBubble(id, `回填完成：${who} · ${msg.replace(/^回填完成，?/, '')}`, 'done')
    await load()
  } catch (e) {
    const m = e instanceof Error ? e.message : '回填失败'
    settleBubble(id, `回填失败：${who} · ${m}`, 'error')
  }
}

async function doRemove(s: FollowSub) {
  try {
    await ElMessageBox.confirm(
      `取消订阅「${s.creatorName || s.creatorUid}」？收件箱里它的待处理条目会一并删除（已生成的任务不受影响）。`,
      '取消订阅',
      { type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await removeFollowSub(s.id)
    ElMessage.success('已取消订阅')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '取消失败')
  }
}

async function toggleEnabled(s: FollowSub) {
  try {
    await setFollowSubEnabled(s.id, !s.enabled)
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function doSkipAll(s: FollowSub) {
  try {
    const n = await skipAllFollowNew(s.id)
    ElMessage.success(`已忽略 ${n} 条`)
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

/* 2026-12-15 用户反馈修复：原来是单个 creatingId，连点两张卡时后点会覆盖先点、
 * 先点请求结束又会把后点的 loading 清掉 → 任何时刻最多只有一个卡片显示「生成中」。
 * 改成按视频 id 记的集合，多张卡可以同时在生成，各自转各自的。 */
const creatingIds = reactive(new Set<number>())

/* ---------- 生成前选总结模板（2026-12-08 用户需求） ----------
 * 设置→常规「生成时选择总结模板」开时，点「生成」先弹窗选模板；
 * 关时沿用**工作台左侧已选的模板**（2026-12-09 用户口径，不再硬用默认模板）。 */
const tplPickVisible = ref(false)
/** 弹窗确认后要执行的动作（关开关路径也走这里，统一一处收口） */
let pendingGen: ((templateId: number | null) => Promise<void>) | null = null

/** 统一的「生成」入口：按设置决定是弹窗选模板，还是直接用工作台当前模板 */
function askTemplateThen(next: (templateId: number | null) => Promise<void>) {
  if (!uiPrefs.followTemplatePick) {
    // 关：跟随工作台左侧选择（0=默认模板，-2 内容总结，-1 灵活总结，>0 自定义）
    void next(workbenchTemplateId())
    return
  }
  pendingGen = next
  tplPickVisible.value = true
}
async function onTplPickConfirm(templateId: number) {
  const fn = pendingGen
  pendingGen = null
  if (fn) await fn(templateId)
}

/** 动态板块「生成」（2026-12-06 用户口径）：**不跳播放器**——与频道页回填区同口径，
 *  这里是「列表里逐个挑」的场景，生成后任务通常还在排队/处理，跳进去只能看进度，
 *  反而打断继续挑选；留在原页刷新列表（该条移入「已处理」），挑完再去工作台看结果。
 *  2026-12-08：支持按设置先选总结模板。 */
async function doGenerate(v: FollowVideo) {
  if (creatingIds.has(v.id)) return // 同一张卡重复点（loading 下理论上点不到，兜底）
  askTemplateThen(async (templateId) => {
    // 2026-12-11 用户口径：生成任务也要走左下角气泡（此前只有顶部 toast，页面底部看不到进度/结果）
    const raw = (v.title || v.videoId || '').replace(/\s+/g, ' ').trim()
    const label = raw.length > 28 ? raw.slice(0, 28) + '…' : raw
    const bid = pushBubble(`正在生成任务：${label}`)
    creatingIds.add(v.id)
    try {
      await createTaskFromFollowVideo(v.id, templateId)
      settleBubble(bid, `任务已创建：${label}`, 'done')
      await load()
    } catch (e) {
      settleBubble(bid, `生成失败：${label} · ${e instanceof Error ? e.message : '未知错误'}`, 'error')
    } finally {
      creatingIds.delete(v.id)
    }
  })
}

async function doIgnore(v: FollowVideo) {
  try {
    await setFollowVideoState(v.id, 'skipped')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function doRestore(v: FollowVideo) {
  try {
    await setFollowVideoState(v.id, 'new')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function togglePin(s: FollowSub) {
  try {
    await setFollowSubPinned(s.id, s.pinned !== 1)
    await load()
    ElMessage.success(s.pinned === 1 ? '已取消置顶' : '已置顶')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

/* ---------- 编辑订阅（2026-12-05-8 用户需求：可修改名称与头像） ---------- */
const editDlg = reactive({ visible: false, id: 0, creatorName: '', avatar: '', platform: '', creatorUid: '' })
const editSaving = ref(false)
function openEdit(s: FollowSub) {
  editDlg.id = s.id
  editDlg.creatorName = s.creatorName || ''
  editDlg.avatar = s.avatar || ''
  editDlg.platform = s.platform
  editDlg.creatorUid = s.creatorUid
  editDlg.visible = true
}
async function doSaveEdit() {
  editSaving.value = true
  try {
    await updateFollowSub(editDlg.id, {
      creatorName: editDlg.creatorName.trim(),
      avatar: editDlg.avatar.trim(),
    })
    ElMessage.success('已保存')
    editDlg.visible = false
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  } finally {
    editSaving.value = false
  }
}

/* ---------- 频道拖拽排序（2026-12-05-7 用户需求） ----------
 * 口径：置顶区与普通区各自独立拖动排序，互不跨越（跨区排序容易让用户困惑「置顶怎么跑到后面了」）；
 * 松手后把**合并后的完整顺序**（置顶在前 + 普通在后）一次性提交，后端按序写 sort_order。 */
const dragId = ref<number | null>(null)
const dropTargetId = ref<number | null>(null)
/** 拖动结束把当前 DOM 顺序提交后端 */
async function persistOrder() {
  const ids = subs.value.map((s) => s.id)
  try {
    await reorderFollowSubs(ids)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存顺序失败')
    await load()
  }
}
/** 同区内移动（置顶内只与置顶交换，普通内只与普通交换） */
function moveWithin(list: FollowSub[], fromId: number, toId: number) {
  const fi = list.findIndex((s) => s.id === fromId)
  const ti = list.findIndex((s) => s.id === toId)
  if (fi < 0 || ti < 0 || fi === ti) return false
  const arr = [...list]
  const [moved] = arr.splice(fi, 1)
  arr.splice(ti, 0, moved)
  // 写回 subs：保持「置顶在前，普通在后」的全局顺序
  subs.value = [...arr.filter((s) => s.pinned === 1), ...arr.filter((s) => s.pinned !== 1)]
  return true
}
function onDragStart(s: FollowSub) {
  dragId.value = s.id
}
function onDragOver(s: FollowSub, e: DragEvent) {
  if (dragId.value == null || dragId.value === s.id) return
  const from = subs.value.find((x) => x.id === dragId.value)
  const to = s
  if (!from || !to) return
  // 只在同区（同为置顶或同为普通）之间允许放置
  if ((from.pinned === 1) !== (to.pinned === 1)) return
  e.preventDefault()
  dropTargetId.value = s.id
}
async function onDrop(s: FollowSub) {
  const fromId = dragId.value
  dragId.value = null
  dropTargetId.value = null
  if (fromId == null || fromId === s.id) return
  const list = s.pinned === 1 ? pinnedSubs.value : normalSubs.value
  if (moveWithin(list, fromId, s.id)) await persistOrder()
}
function onDragEnd() {
  dragId.value = null
  dropTargetId.value = null
}

/** 时长 mm:ss（超过 1 小时 -> h:mm:ss）；之前直接显示「2028s」不好读 */
function fmtDur(sec: number): string {
  const t = Math.max(0, Math.round(sec))
  const h = Math.floor(t / 3600)
  const m = Math.floor((t % 3600) / 60)
  const s = t % 60
  const mm = h > 0 ? String(m).padStart(2, '0') : String(m)
  const ss = String(s).padStart(2, '0')
  return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`
}

function fmtTime(s: string | null): string {
  if (!s) return '从未'
  const d = new Date(s)
  const diff = Date.now() - d.getTime()
  if (diff < 60_000) return '刚刚'
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`
  return `${d.getMonth() + 1}-${d.getDate()} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

function creatorInitial(s: FollowSub): string {
  return (s.creatorName || s.creatorUid || '?').trim().charAt(0).toUpperCase()
}

/** 进入创作者的专属任务页（复用工作台笔记体系，去掉搜索栏） */
/** 从任意文本里提取「订阅可用的链接」（2026-12-06：与工作台粘贴框同款体验）。
 *  与工作台 extractUrlsFromText 的差别：这里还要认**创作者主页**（space/tube @handle），
 *  而不只是视频链接——订阅页两种都接受（主页→直接订阅；视频→先反查作者）。
 *  只做粗筛，具体平台/ID 解析交给后面的 analyzeLink / 后端 resolveCreator。 */
function extractSubscribeUrl(raw: string): string | null {
  const text = (raw || '').trim()
  if (!text) return null
  // ① 带协议的链接（分享文本里通常夹在标题/推广语中间）
  const withProto = text.match(/https?:\/\/[A-Za-z0-9\-._~:/?#[\]@!$&'()*+,;=%]+/g) || []
  const cleaned = withProto.map((u) => u.replace(/[),.;!?'"]+$/, ''))
  const hit = cleaned.find((u) => /space\.bilibili\.com|bilibili\.com\/video|b23\.tv|youtube\.com|youtu\.be|youtu/.test(u))
  if (hit) return hit
  // ② 无协议裸串（用户直接复制 "space.bilibili.com/123" 或 "@handle"）
  const bare = text.match(/(space\.bilibili\.com\/\d+|bilibili\.com\/video\/BV[\w]+|b23\.tv\/[\w]+|youtube\.com\/(?:@[\w.-]+|channel\/UC[\w-]+|watch\?v=[\w-]+)|youtu\.be\/[\w-]+)/i)
  if (bare) return 'https://' + bare[1]
  // ③ 全无命中：整段原样交给后端报明确错误（不吞用户输入）
  return cleaned[0] || text
}

/** 点击输入框：剪贴板里有可用链接就自动填入（2026-12-06 用户需求「和工作台的连接框效果类似」）。
 *  非安全上下文（局域网 http 访问）或用户拒绝剪贴板权限时静默跳过，手动粘贴照常可用。 */
async function onPasteInputClick() {
  // 设置「点击链接输入框自动粘贴」关（2026-12-14，默认开）：点击只聚焦，不读剪贴板；手动粘贴不受影响
  if (!uiPrefs.autoPasteLink || !navigator.clipboard?.readText) return
  try {
    const raw = await navigator.clipboard.readText()
    const url = extractSubscribeUrl(raw)
    if (!url) return
    // 已经是同一段内容就不动，避免用户改了一半被覆盖
    if (pasteUrl.value.trim() === url) return
    pasteUrl.value = url
  } catch {
    /* 权限被拒/非安全上下文：忽略，不打扰 */
  }
}

/** 手动粘贴时同样只保留链接（分享文本里的标题/推广语自动剥掉） */
function onPasteInputPaste(e: ClipboardEvent) {
  const url = extractSubscribeUrl(e.clipboardData?.getData('text') ?? '')
  if (!url) return
  e.preventDefault()
  pasteUrl.value = url
}

/** 创作者平台主页 URL（2026-12-06 用户需求：点名称条跳到对应平台频道主页）。
 *  优先用后端给的 sourceUrl（订阅时落库的就是主页地址）；没有则按平台+uid 兜底拼。
 *  YouTube 的 sourceUrl 形如 .../channel/UC.../videos —— 去掉末尾 /videos 落到「首页」更符合「频道主页」语义。 */
function creatorHomeUrl(s: FollowSub): string | null {
  let u = (s.sourceUrl || '').trim()
  if (!u) {
    if (s.platform === 'bilibili') u = `https://space.bilibili.com/${s.creatorUid}`
    else if (s.platform === 'youtube') {
      u = s.creatorUid.startsWith('@')
        ? `https://www.youtube.com/${s.creatorUid}`
        : `https://www.youtube.com/channel/${s.creatorUid}`
    } else return null
  }
  // 去掉平台子页后缀：YouTube 的 /videos、B站 的 /video，落到创作者「首页」
  return u.replace(/\/(videos?)\/?$/, '')
}

function openCreatorTasks(s: FollowSub) {
  router.push({
    path: `/channel/${s.id}`,
    // uid = 平台创作者 ID，频道任务页用它按 video_task.author_id 过滤
    // 2026-12-08「从哪进回哪」：back=订阅页当前状态（含所在板块），频道页「← 订阅」按它返回
    query: { name: s.creatorName || s.creatorUid, platform: s.platform, uid: s.creatorUid, back: route.fullPath },
  })
}

onMounted(async () => {
  // 2026-12-11：接住工作台后台检查的「发现新视频」提示（跨路由交接，见 BG_NEW_KEY / onBgChecked）
  window.addEventListener('v2n-follow-bg-check', onBgChecked)
  await load()
  autoCheck()
})
onBeforeUnmount(() => window.removeEventListener('v2n-follow-bg-check', onBgChecked))
</script>

<template>
  <div class="follow-page" @contextmenu="onPageContextMenu">
    <div class="follow-topbar">
      <el-button text :icon="ArrowLeft" @click="goExit">{{ exitLabel }}</el-button>
      <span class="follow-title">订阅</span>
      <div class="follow-actions">
        <el-button :icon="Refresh" :loading="checking" @click="autoCheck(true)">检查更新</el-button>
      </div>
    </div>

    <!-- 2026-12-05-12：滚动交给这个容器（顶栏常驻、不参与滚动）→ 滚动条只出现在内容区，
         不会压到导航栏上 -->
    <div class="follow-scroll">
    <!-- 顶部粘贴框 -->
    <div class="follow-paste-wrap">
      <div class="follow-paste">
        <el-input
          v-model="pasteUrl"
          placeholder="粘贴创作者主页或视频链接：space.bilibili.com/{uid} / youtube.com/@xxx / bilibili.com/video/BV… / youtu.be/…"
          clearable
          class="paste-input"
          @click="onPasteInputClick"
          @paste="onPasteInputPaste"
          @keyup.enter="onPasteResolve"
        >
          <template #prefix>
            <el-icon><Link /></el-icon>
          </template>
        </el-input>
        <el-button type="primary" :loading="resolving" @click="onPasteResolve">识别并订阅</el-button>
      </div>
      <div v-if="resolveHint" class="paste-hint">{{ resolveHint }}</div>
    </div>

    <!-- 板块导航（参考 B 站订阅页：动态 / 频道） -->
    <div class="seg-tabs">
      <button class="seg-tab" :class="{ on: tab === 'dynamics' }" @click="tab = 'dynamics'">
        动态
        <span v-if="totalNew > 0" class="seg-badge">{{ totalNew }}</span>
      </button>
      <button class="seg-tab" :class="{ on: tab === 'channels' }" @click="tab = 'channels'">
        频道
        <span class="seg-count">{{ subs.length }}</span>
      </button>
    </div>

    <div v-loading="loading" class="follow-body">
      <!-- ============ 板块一：动态（新视频收件箱） ============ -->
      <template v-if="tab === 'dynamics'">
        <section class="follow-section">
          <div class="follow-sec-head">
            <span class="follow-sec-title">新视频</span>
            <span class="follow-sec-hint">订阅只探测不建任务，点「生成」才处理</span>
          </div>
          <div v-if="!pendingVideos.length" class="follow-empty">
            {{ subs.length ? '暂无新视频。有新投稿时进页会自动检查。' : '还没有订阅任何频道，切到「频道」板块添加。' }}
          </div>
          <div v-else class="follow-videos">
            <div v-for="v in pendingVideos" :key="v.id" class="follow-video">
              <div class="fv-cover">
                <img v-if="v.cover" :src="coverDirect(v)" referrerpolicy="no-referrer" alt="" @error="(e: Event) => { if (!onCoverError(e, v)) (e.target as HTMLImageElement).style.display = 'none' }" />
                <el-icon v-else :size="22"><VideoPlay /></el-icon>
              </div>
              <div class="fv-main">
                <!-- 2026-12-06 用户需求「卡片上的视频名称要可以点进打开原视频」：
                     有 videoUrl 就是外链（新窗口打开，不打断订阅页的挑选流程）；
                     极少数缺链接的条目退回纯文本，不做成点了没反应的假链接。 -->
                <a
                  v-if="v.videoUrl"
                  class="fv-title fv-title-link"
                  :href="v.videoUrl"
                  target="_blank"
                  rel="noopener"
                  :title="`在 ${PLATFORM_LABEL[v.platform || ''] || v.platform} 打开原视频：${v.title || ''}`"
                >{{ v.title || '(暂无标题)' }}</a>
                <div v-else class="fv-title" :title="v.title || ''">{{ v.title || '(暂无标题)' }}</div>
                <div class="fv-meta">
                  <span>{{ PLATFORM_LABEL[v.platform || ''] || v.platform }}</span>
                  <span>·</span>
                  <span>{{ v.creatorName || v.creatorUid }}</span>
                  <span v-if="v.duration">· {{ fmtDur(v.duration) }}</span>
                  <!-- 2026-12-06 用户口径：这里默认显示「博主视频发出来的时间」，不是「检查入库的时间」。
                       2026-12-11 起跟随设置「订阅/创作者视频页卡片时间」（uiPrefs.cardTimeModeFollow）：
                       published=发布时间（缺失回退 createdAt 并标注「发现于」）；created=始终显示发现时间。 -->
                  <span v-if="uiPrefs.cardTimeModeFollow === 'published' && v.publishedAt">· {{ fmtTime(v.publishedAt) }}</span>
                  <span v-else>· 发现于 {{ fmtTime(v.createdAt) }}</span>
                </div>
              </div>
              <div class="fv-actions">
                <el-button size="small" type="primary" :loading="creatingIds.has(v.id)" @click="doGenerate(v)">生成</el-button>
                <el-button size="small" text @click="doIgnore(v)">忽略</el-button>
              </div>
            </div>
          </div>
        </section>

        <!-- 2026-12-06 用户口径改版：「已处理」→「已忽略」，且只含被忽略的视频。
               已生成任务的视频不再出现在这里（任务去工作台/频道页看），避免列表无限增长。 -->
        <section v-if="doneVideos.length || olderSkipped > 0" class="follow-section">
          <div class="follow-sec-head clickable" @click="showDone = !showDone">
            <span class="follow-sec-title">已忽略（{{ doneVideos.length }}）</span>
            <span class="follow-sec-hint">{{ showDone ? '收起' : '展开' }}</span>
          </div>
          <div v-show="showDone" class="follow-videos">
            <div v-for="v in doneVideos" :key="v.id" class="follow-video done">
              <div class="fv-cover sm">
                <img v-if="v.cover" :src="coverDirect(v)" referrerpolicy="no-referrer" alt="" @error="(e: Event) => { if (!onCoverError(e, v)) (e.target as HTMLImageElement).style.display = 'none' }" />
                <el-icon v-else :size="18"><VideoPlay /></el-icon>
              </div>
              <div class="fv-main">
                <!-- 同上（2026-12-06）：已忽略的卡片同样可以点标题打开原视频 -->
                <a
                  v-if="v.videoUrl"
                  class="fv-title fv-title-link"
                  :href="v.videoUrl"
                  target="_blank"
                  rel="noopener"
                  :title="`在 ${PLATFORM_LABEL[v.platform || ''] || v.platform} 打开原视频：${v.title || ''}`"
                >{{ v.title || '(暂无标题)' }}</a>
                <div v-else class="fv-title" :title="v.title || ''">{{ v.title || '(暂无标题)' }}</div>
                <div class="fv-meta">
                  <span>{{ v.creatorName || v.creatorUid }}</span>
                  <span>·</span>
                  <span>已忽略</span>
                </div>
              </div>
              <div class="fv-actions">
                <el-button size="small" text @click="doRestore(v)">撤回</el-button>
              </div>
            </div>
            <!-- 窗口外已收起的已忽略条数（记录仍在库里用于去重，只是不展示） -->
            <div v-if="olderSkipped > 0" class="follow-more-hint">
              更早的 {{ olderSkipped }} 条已收起（仍记录在案，不会重复推送）
            </div>
          </div>
        </section>
      </template>

      <!-- ============ 板块二：频道（已订阅创作者卡片 + 拖拽排序 + 置顶） ============ -->
      <template v-else>
        <div class="chan-hint">点击头像进入该频道的任务页 · 拖动卡片调整顺序 · ⭐ 置顶</div>

        <!-- 置顶区 -->
        <section v-if="pinnedSubs.length" class="follow-section">
          <div class="follow-sec-head">
            <span class="follow-sec-title">置顶</span>
            <span class="follow-sec-hint">{{ pinnedSubs.length }} 个</span>
          </div>
          <div class="chan-grid">
            <div
              v-for="s in pinnedSubs"
              :key="s.id"
              class="chan-card"
              :class="{ dragging: dragId === s.id, 'drop-target': dropTargetId === s.id }"
              draggable="true"
              @dragstart="onDragStart(s)"
              @dragover="onDragOver(s, $event)"
              @drop.prevent="onDrop(s)"
              @dragend="onDragEnd"
            >
              <span class="chan-pin on" title="取消置顶" @click.stop="togglePin(s)">
                <el-icon><Star /></el-icon>
              </span>
              <div class="chan-avatar" :title="`进入「${s.creatorName || s.creatorUid}」的任务页`" @click="openCreatorTasks(s)">
                <img v-if="s.avatar" :src="s.avatar" referrerpolicy="no-referrer" alt="" />
                <span v-else>{{ creatorInitial(s) }}</span>
                <span v-if="s.newCount > 0" class="chan-badge">{{ s.newCount }}</span>
              </div>
              <!-- 2026-12-06 用户需求：点创作者名称跳到该平台频道主页（新窗口）。
                   注意与「点头像进频道任务页」区分：名称=外部平台主页，头像=站内任务页。 -->
              <a
                v-if="creatorHomeUrl(s)"
                class="chan-name chan-name-link"
                :href="creatorHomeUrl(s)!"
                target="_blank"
                rel="noopener"
                :title="`在 ${PLATFORM_LABEL[s.platform] || s.platform} 打开「${s.creatorName || s.creatorUid}」的主页`"
                @click.stop
              >{{ s.creatorName || s.creatorUid }}</a>
              <div v-else class="chan-name" :title="s.creatorName || s.creatorUid">{{ s.creatorName || s.creatorUid }}</div>
              <div class="chan-meta">{{ PLATFORM_LABEL[s.platform] || s.platform }} · {{ fmtTime(s.lastCheckedAt) }}</div>
              <div class="chan-actions">
                <el-button size="small" text @click="doCheckOne(s)">检查</el-button>
                <el-button size="small" text @click="doBackfill(s)">回填</el-button>
                <el-dropdown trigger="click">
                  <el-button size="small" text>···</el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item @click="togglePin(s)">{{ s.pinned === 1 ? '取消置顶' : '置顶' }}</el-dropdown-item>
                      <el-dropdown-item @click="openEdit(s)">编辑订阅</el-dropdown-item>
                      <el-dropdown-item @click="toggleEnabled(s)">{{ s.enabled ? '停用检查' : '启用检查' }}</el-dropdown-item>
                      <el-dropdown-item v-if="s.newCount > 0" @click="doSkipAll(s)">全部忽略（{{ s.newCount }}）</el-dropdown-item>
                      <el-dropdown-item divided @click="doRemove(s)">
                        <el-icon><Delete /></el-icon>取消订阅
                      </el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </div>
              <!-- 2026-12-06：错误行加重试按钮——失败后有 30 分钟退避，用户修好代理/Cookie 却点不动「检查」，
                   只能干等；点这里走 force 跳过退避直接重查。 -->
              <div v-if="s.lastResult?.startsWith('error')" class="chan-err" :title="s.lastResult">
                <span class="chan-err-text">{{ s.lastResult.slice(6) }}</span>
                <button type="button" class="chan-err-retry" :disabled="retryingId === s.id" @click.stop="retryCheck(s)">
                  {{ retryingId === s.id ? '重试中…' : '重试' }}
                </button>
              </div>
            </div>
          </div>
        </section>

        <!-- 全部频道 -->
        <section class="follow-section">
          <div class="follow-sec-head">
            <span class="follow-sec-title">{{ pinnedSubs.length ? '全部频道' : '已订阅频道' }}</span>
            <span class="follow-sec-hint">{{ normalSubs.length }} 个</span>
          </div>
          <div v-if="!normalSubs.length && !pinnedSubs.length" class="follow-empty">
            还没有订阅频道，用上方粘贴框或右上「＋订阅」添加。
          </div>
          <div v-else-if="!normalSubs.length" class="follow-empty sm">全部频道都已置顶</div>
          <div v-else class="chan-grid">
            <div
              v-for="s in normalSubs"
              :key="s.id"
              class="chan-card"
              :class="{ dragging: dragId === s.id, 'drop-target': dropTargetId === s.id }"
              draggable="true"
              @dragstart="onDragStart(s)"
              @dragover="onDragOver(s, $event)"
              @drop.prevent="onDrop(s)"
              @dragend="onDragEnd"
            >
              <span class="chan-pin" title="置顶" @click.stop="togglePin(s)">
                <el-icon><Star /></el-icon>
              </span>
              <div class="chan-avatar" :title="`进入「${s.creatorName || s.creatorUid}」的任务页`" @click="openCreatorTasks(s)">
                <img v-if="s.avatar" :src="s.avatar" referrerpolicy="no-referrer" alt="" />
                <span v-else>{{ creatorInitial(s) }}</span>
                <span v-if="s.newCount > 0" class="chan-badge">{{ s.newCount }}</span>
              </div>
              <!-- 2026-12-06 用户需求：点创作者名称跳到该平台频道主页（新窗口）。
                   注意与「点头像进频道任务页」区分：名称=外部平台主页，头像=站内任务页。 -->
              <a
                v-if="creatorHomeUrl(s)"
                class="chan-name chan-name-link"
                :href="creatorHomeUrl(s)!"
                target="_blank"
                rel="noopener"
                :title="`在 ${PLATFORM_LABEL[s.platform] || s.platform} 打开「${s.creatorName || s.creatorUid}」的主页`"
                @click.stop
              >{{ s.creatorName || s.creatorUid }}</a>
              <div v-else class="chan-name" :title="s.creatorName || s.creatorUid">{{ s.creatorName || s.creatorUid }}</div>
              <div class="chan-meta">{{ PLATFORM_LABEL[s.platform] || s.platform }} · {{ fmtTime(s.lastCheckedAt) }}</div>
              <div class="chan-actions">
                <el-button size="small" text @click="doCheckOne(s)">检查</el-button>
                <el-button size="small" text @click="doBackfill(s)">回填</el-button>
                <el-dropdown trigger="click">
                  <el-button size="small" text>···</el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item @click="togglePin(s)">置顶</el-dropdown-item>
                      <el-dropdown-item @click="openEdit(s)">编辑订阅</el-dropdown-item>
                      <el-dropdown-item @click="toggleEnabled(s)">{{ s.enabled ? '停用检查' : '启用检查' }}</el-dropdown-item>
                      <el-dropdown-item v-if="s.newCount > 0" @click="doSkipAll(s)">全部忽略（{{ s.newCount }}）</el-dropdown-item>
                      <el-dropdown-item divided @click="doRemove(s)">
                        <el-icon><Delete /></el-icon>取消订阅
                      </el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </div>
              <!-- 2026-12-06：错误行加重试按钮——失败后有 30 分钟退避，用户修好代理/Cookie 却点不动「检查」，
                   只能干等；点这里走 force 跳过退避直接重查。 -->
              <div v-if="s.lastResult?.startsWith('error')" class="chan-err" :title="s.lastResult">
                <span class="chan-err-text">{{ s.lastResult.slice(6) }}</span>
                <button type="button" class="chan-err-retry" :disabled="retryingId === s.id" @click.stop="retryCheck(s)">
                  {{ retryingId === s.id ? '重试中…' : '重试' }}
                </button>
              </div>
            </div>
          </div>
        </section>
      </template>
    </div>
    </div>  <!-- /follow-scroll -->

    <!-- 左下角气泡区（2026-12-06）：检查（单条）+ 回填/其它操作（可多条堆叠）统一在左下角。
         布局用 flex-direction: column-reverse —— DOM 里后 push 的在视觉上更靠下，
         于是「先出现的在上面、后出现的追加在下面，新的把旧的往上挤」自然成立，无需手动算位置。 -->
    <div class="bubble-stack">
      <!-- 操作气泡（回填等，可多个并存） -->
      <div v-if="opBubbles.length" class="bubble-group bubble-list">
        <!-- 2026-12-06：这里刻意**不用** transition-group。
             实测 transition-group 下元素从 running→done 时 class 会卡在
             `check-bubble-enter-from check-bubble-enter-active`，导致离开动画不触发、
             气泡永久留在 DOM（40s 不消失）。气泡是短生命周期的状态提示，
             动画收益远小于可靠性，故用普通 v-for + CSS opacity 过渡。 -->
        <div v-for="b in opBubbles" :key="b.id" class="check-bubble" :class="b.state">
          <span v-if="b.state === 'running'" class="check-spin" />
          <el-icon v-else-if="b.state === 'done'" class="bubble-ico"><Select /></el-icon>
          <el-icon v-else class="bubble-ico"><CloseBold /></el-icon>
          <span class="check-text">{{ b.text }}</span>
        </div>
      </div>
      <!-- 检查进度气泡（2026-12-05-14 用户反馈：整条横幅太打扰 → 改悬浮气泡，不占布局、不推挤内容） -->
      <transition name="check-bubble">
        <div v-if="checkMsg" class="check-bubble">
          <span class="check-spin" />
          <span class="check-text">{{ checkMsg }}</span>
        </div>
      </transition>
    </div>

    <!-- 编辑订阅弹窗（2026-12-05-8 用户需求：可修改名称与头像） -->
    <el-dialog v-model="editDlg.visible" title="编辑订阅" width="520px" :close-on-click-modal="false" :persistent="false">
      <div class="add-form">
        <div class="add-row">
          <span class="add-label">平台</span>
          <span class="edit-fixed">{{ PLATFORM_LABEL[editDlg.platform] || editDlg.platform }} · {{ editDlg.creatorUid }}</span>
        </div>
        <div class="add-row">
          <span class="add-label">名称</span>
          <el-input v-model="editDlg.creatorName" placeholder="频道显示名称（留空则显示创作者 ID）" clearable />
        </div>
        <div class="add-row">
          <span class="add-label">头像</span>
          <el-input v-model="editDlg.avatar" placeholder="头像图片 URL（留空则显示名称首字母）" clearable />
        </div>
        <div class="edit-preview">
          <div class="chan-avatar sm">
            <img v-if="editDlg.avatar" :src="editDlg.avatar" referrerpolicy="no-referrer" alt=""
              @error="($event.target as HTMLImageElement).style.display = 'none'" />
            <span v-else>{{ (editDlg.creatorName || editDlg.creatorUid || '?').trim().charAt(0).toUpperCase() }}</span>
          </div>
          <div class="edit-preview-text">
            <div class="edit-preview-name">{{ editDlg.creatorName || editDlg.creatorUid || '未命名' }}</div>
            <div class="edit-preview-hint">卡片预览</div>
          </div>
        </div>
      </div>
      <template #footer>
        <el-button @click="editDlg.visible = false">取消</el-button>
        <el-button type="primary" :loading="editSaving" @click="doSaveEdit">保存</el-button>
      </template>
    </el-dialog>

    <!-- 新增订阅弹窗 -->
    <el-dialog v-model="addDlg.visible" title="订阅创作者" width="520px" :close-on-click-modal="false" :persistent="false">
      <div class="add-form">
        <div class="add-row">
          <span class="add-label">平台</span>
          <el-radio-group v-model="addDlg.platform">
            <el-radio-button value="bilibili">B站</el-radio-button>
            <el-radio-button value="youtube">YouTube</el-radio-button>
          </el-radio-group>
        </div>
        <div class="add-row">
          <span class="add-label">创作者</span>
          <el-input
            v-model="addDlg.creatorUid"
            :placeholder="addDlg.platform === 'bilibili' ? 'UID 或 space.bilibili.com/{uid} 链接' : '频道 ID（UC…）/ @handle / 频道链接'"
            clearable
          />
        </div>
        <div class="add-row">
          <span class="add-label">名称</span>
          <el-input v-model="addDlg.creatorName" placeholder="可选，便于识别（如「某 UP 主」）" clearable />
        </div>
        <div class="add-row">
          <span class="add-label">回填</span>
          <el-select v-model="addDlg.backfill" style="width: 180px">
            <el-option :value="0" label="不回填（只从今往后）" />
            <el-option :value="10" label="最近 10 条" />
            <el-option :value="20" label="最近 20 条" />
            <el-option :value="50" label="最近 50 条" />
          </el-select>
        </div>
        <div class="add-tip">
          订阅只探测更新、不会自动建任务；每个视频都要你点「生成」才会处理。
          <template v-if="addDlg.platform === 'bilibili'">检查 B站 需要登录 Cookie（Cookie 管理里扫码）。</template>
        </div>
      </div>
      <template #footer>
        <el-button @click="addDlg.visible = false">取消</el-button>
        <el-button type="primary" @click="doAdd">订阅</el-button>
      </template>
    </el-dialog>

    <!-- 生成前选总结模板（2026-12-08）：设置→常规「生成时选择总结模板」开时才弹 -->
    <FollowTemplatePickDialog v-model:visible="tplPickVisible" @confirm="onTplPickConfirm" @cancel="pendingGen = null" />

    <ContextMenu
      :visible="blankMenu.visible"
      :x="blankMenu.x"
      :y="blankMenu.y"
      :items="blankMenuItems"
      @close="blankMenu.visible = false"
    />
  </div>
</template>

<style scoped>
.follow-page {
  min-height: 100vh; /* fallback */
  min-height: 100dvh; /* 与下方 height 同口径（2026-12-08） */
  background: var(--v2n-bg, #f5f6f8);
  display: flex;
  flex-direction: column;
}
/* 2026-12-05-12 用户反馈「滚动条挤到导航栏」：
   根因=顶栏 sticky 且页面整体滚动，浏览器滚动条从视口最顶端开始，压在顶栏右侧。
   修法=把滚动交给内部容器（.follow-page 固定高度 + .follow-scroll 自身 overflow-y），
   这样滚动条只在内容区出现，不覆盖顶栏；并给顶栏留出滚动条宽度的安全边距。 */
.follow-page {
  /* ★2026-12-08 用户反馈「手机端订阅页要拖两下才到底」：
     根因=height:100vh 在手机浏览器上取的是「大视口」高度（含可收起的地址栏/工具栏），
     而实际可见区是「小视口」——容器比屏幕高出一截，滚动到底时那截藏在地址栏后面，
     看起来已经到底、其实还没到；再滑一次让地址栏收起、视口变大，才真正触底。
     这不是「滚动一次」能解决的状态，而是容器高度与可见高度不一致。
     修法=优先用 dvh（动态视口，随地址栏收展实时更新），100vh 只作旧浏览器兜底。
     配套 max-height 双保险：部分 Android WebView 对 dvh 支持不完整，钳到 100% 兜住父级高度。 */
  height: 100vh; /* fallback：无 dvh 的旧浏览器 */
  height: 100dvh; /* 动态视口：地址栏收展时以实际可见高为准 */
  overflow: hidden;
  /* 检查进度气泡的定位参照（气泡悬浮在内容区之上，不参与布局） */
  position: relative;
}
.follow-topbar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 20px;
  background: var(--v2n-panel, #fff);
  border-bottom: 1px solid var(--v2n-border, #e6e8ee);
  /* 顶栏不再 sticky：它现在是固定高度的常驻行，滚动只发生在下方 .follow-scroll 内 */
  flex: none;
}
/* 内容滚动区：撑满剩余高度、自身滚动（滚动条只在这里出现，不覆盖顶栏） */
.follow-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  /* 滚动条与内容留一点呼吸（避免贴住卡片右缘） */
  scrollbar-gutter: stable;
}
.follow-title {
  font-size: 18px;
  font-weight: 700;
  color: var(--v2n-text);
}
.follow-actions {
  margin-left: auto;
  display: flex;
  gap: 8px;
}
/* 粘贴框 */
.follow-paste-wrap {
  padding: 14px 20px 0;
  max-width: 1180px;
  width: 100%;
  margin: 0 auto;
  box-sizing: border-box;
}
.follow-paste {
  display: flex;
  gap: 8px;
  align-items: center;
}
.follow-paste .paste-input {
  flex: 1;
  min-width: 0;
}
.paste-hint {
  margin-top: 6px;
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
  line-height: 1.6;
}
/* 板块导航（分段控件，参考 B 站风格） */
.seg-tabs {
  display: flex;
  gap: 4px;
  margin: 14px auto 0;
  padding: 4px;
  max-width: 1180px;
  width: calc(100% - 40px);
  box-sizing: border-box;
  background: rgba(0, 0, 0, 0.045);
  border-radius: 10px;
}
.seg-tab {
  flex: 1;
  border: none;
  background: transparent;
  border-radius: 8px;
  padding: 9px 12px;
  font-size: 15px;
  font-weight: 600;
  color: var(--v2n-text-dim, #667);
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  transition: background 0.15s, color 0.15s;
}
.seg-tab.on {
  background: var(--v2n-panel, #fff);
  color: var(--v2n-text);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
}
.seg-badge {
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 9px;
  background: #f56c6c;
  color: #fff;
  font-size: 11px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}
.seg-count {
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
  font-weight: 500;
}
/* 检查进度气泡（原为页面内的蓝色横幅 .follow-checking：会撑高页面、把内容整体下推，
   用户反馈「刷新后检查时不用显示这个提示 / 改成悬浮气泡」→ 改为浮层，不参与布局） */
/* 气泡栈容器（2026-12-06）：固定在左下角。
   这里用 column-reverse 是「从底部向上生长」——容器锚在 bottom，内容天然贴着底边；
   配合 .bubble-group 的 column（正向），最终视觉顺序是：
     · 操作气泡：先 push 的在上、后 push 的在下（新气泡把旧的往上顶）← 用户要求
     · 检查气泡：在容器 DOM 末尾 + column-reverse → 永远排在最下面 */
.bubble-stack {
  position: fixed;
  left: 24px;
  bottom: 24px;
  z-index: 2100;
  display: flex;
  flex-direction: column-reverse;
  align-items: flex-start;
  gap: 8px;
  pointer-events: none;
  max-width: min(420px, calc(100vw - 48px));
}
/* 操作气泡组：**正向 column**。
   上一版这里误写成 column-reverse，与外层再反向一次 → 顺序又正过来（实测先点的跑到了下面）。
   正向 + 父级 reverse 才是「先出现在上、后出现在下」。 */
.bubble-group {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
}
/* transition-group 渲染出的内层容器（气泡列表本体） */
.bubble-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: flex-start;
}
.check-bubble {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  max-width: 100%;
  padding: 9px 14px;
  border-radius: 999px;
  background: rgba(32, 36, 44, 0.9);
  color: #fff;
  font-size: 13px;
  line-height: 1.4;
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.18);
  backdrop-filter: blur(6px);
  pointer-events: none;
}
.check-text {
  overflow: hidden;
  text-overflow: ellipsis;
  /* 气泡宽度有上限（420px），回填文案带创作者名可能较长：
     允许换行最多 2 行，避免整条被截成省略号看不出结果 */
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  word-break: break-word;
}
/* 完成/失败态：换配色区分（进行中=深灰蓝，成功=绿，失败=红） */
.check-bubble.done {
  background: rgba(24, 122, 74, 0.94);
}
.check-bubble.error {
  background: rgba(170, 46, 46, 0.94);
}
.bubble-ico {
  font-size: 14px;
  flex: none;
}
.check-spin {
  width: 13px;
  height: 13px;
  flex: none;
  border-radius: 50%;
  border: 2px solid rgba(255, 255, 255, 0.35);
  border-top-color: #fff;
  animation: check-spin 0.8s linear infinite;
}
@keyframes check-spin {
  to {
    transform: rotate(360deg);
  }
}
.check-bubble-enter-active,
.check-bubble-leave-active {
  transition: opacity 0.2s, transform 0.2s;
}
.check-bubble-enter-from,
.check-bubble-leave-to {
  opacity: 0;
  transform: translateY(6px);
}
/* 手机端：贴左下、留给右下角 AI 悬浮按钮空间（避免重叠） */
@media (max-width: 768px) {
  .bubble-stack {
    left: 12px;
    bottom: 16px;
    max-width: calc(100vw - 96px);
  }
}
.follow-body {
  flex: 1;
  padding: 16px 20px 40px;
  max-width: 1180px;
  width: 100%;
  margin: 0 auto;
  box-sizing: border-box;
}
.follow-section {
  margin-bottom: 22px;
}
.follow-sec-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 10px;
}
.follow-sec-head.clickable {
  cursor: pointer;
}
.follow-sec-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--v2n-text);
}
.follow-sec-hint {
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
}
.follow-empty {
  padding: 22px;
  text-align: center;
  font-size: 13px;
  color: var(--v2n-text-dim, #889);
  background: var(--v2n-panel, #fff);
  border: 1px dashed var(--v2n-border, #dfe3ea);
  border-radius: 10px;
}
.follow-empty.sm {
  padding: 12px;
  font-size: 12px;
}
/* 动态：视频行 */
.follow-videos {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.follow-video {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  background: var(--v2n-panel, #fff);
  border: 1px solid var(--v2n-border, #e6e8ee);
  border-radius: 10px;
}
.follow-video.done {
  opacity: 0.72;
}
.fv-cover {
  width: 96px;
  height: 54px;
  flex: none;
  border-radius: 6px;
  overflow: hidden;
  background: #000;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #7b8394;
}
.fv-cover.sm {
  width: 72px;
  height: 41px;
}
.fv-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.fv-main {
  flex: 1;
  min-width: 0;
}
.fv-title {
  font-size: 13px;
  color: var(--v2n-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* 标题即原视频外链（2026-12-06 用户需求）：
   display:block 让单行省略号在 <a> 上也生效（<a> 默认 inline，text-overflow 无效）；
   颜色继承正文色、仅 hover 变主色 + 下划线，避免整行标题变成刺眼的蓝色链接；
   未访问/已访问同色（visited 会覆盖 color，需显式声明）。 */
.fv-title-link {
  display: block;
  text-decoration: none;
  cursor: pointer;
  transition: color 0.15s;
}
.fv-title-link:link,
.fv-title-link:visited {
  color: var(--v2n-text);
}
.fv-title-link:hover {
  color: var(--v2n-accent, #3b82f6);
  text-decoration: underline;
}
.fv-meta {
  margin-top: 3px;
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}
.fv-ok {
  color: #67c23a;
}
/* 「已忽略」列表底部的收起提示（2026-12-06）：窗口外记录仍在库里用于去重，只是不展示 */
.follow-more-hint {
  padding: 6px 2px 2px;
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
  text-align: center;
}
.fv-actions {
  flex: none;
  display: flex;
  align-items: center;
  gap: 2px;
}
/* 频道：卡片网格（参考 B 站订阅页：头像 + 名称 + 操作） */
.chan-hint {
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
  margin-bottom: 12px;
}
.chan-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(160px, 1fr));
  gap: 12px;
}
.chan-card {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 16px 10px 10px;
  background: var(--v2n-panel, #fff);
  border: 1px solid var(--v2n-border, #e6e8ee);
  border-radius: 12px;
  cursor: grab;
  transition: box-shadow 0.15s, border-color 0.15s, opacity 0.15s;
}
.chan-card:hover {
  box-shadow: 0 3px 10px rgba(0, 0, 0, 0.07);
}
.chan-card.dragging {
  opacity: 0.5;
}
.chan-card.drop-target {
  border-color: var(--v2n-accent, #3b82f6);
  box-shadow: 0 0 0 2px rgba(59, 130, 246, 0.25);
}
.chan-pin {
  position: absolute;
  top: 6px;
  right: 6px;
  width: 22px;
  height: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #c8ccd6;
  cursor: pointer;
  border-radius: 6px;
}
.chan-pin:hover {
  background: rgba(0, 0, 0, 0.06);
  color: #f7ba2a;
}
.chan-pin.on {
  color: #f7ba2a;
}
.chan-avatar {
  position: relative;
  width: 64px;
  height: 64px;
  border-radius: 50%;
  /* 2026-12-05-15 用户反馈：新视频数角标被圆形头像框裁掉一半（两位数看不全）。
     根因=这里原本 overflow:hidden 把自己溢出的子元素（.chan-badge）一并裁掉；
     改为不裁切、由 img 自带圆角，角标就能完整地压在头像框边缘上。 */
  background: var(--v2n-accent, #3b82f6);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 24px;
  font-weight: 700;
  cursor: pointer;
  transition: transform 0.12s;
}
.chan-avatar:hover {
  transform: scale(1.05);
}
.chan-avatar img {
  width: 100%;
  height: 100%;
  border-radius: 50%;
  object-fit: cover;
  display: block;
}
.chan-badge {
  position: absolute;
  /* 压在头像圆框的右下边缘（-3px 超出圆框，圆框已不裁切，数字完整可见） */
  right: -3px;
  bottom: -3px;
  min-width: 18px;
  height: 18px;
  padding: 0 4px;
  border-radius: 9px;
  background: #f56c6c;
  color: #fff;
  font-size: 11px;
  font-weight: 600;
  line-height: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 2px solid var(--v2n-panel, #fff);
  box-sizing: content-box;
  pointer-events: none;
}
.chan-name {
  margin-top: 8px;
  max-width: 100%;
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  text-align: center;
}
/* 创作者名称条（2026-12-06）：可点击跳该平台频道主页。
   用虚线下划线做「可点」提示，hover 变主色；display:block 让它独占一行、点击区域等于文字宽度。 */
.chan-name-link {
  display: block;
  text-decoration: none;
  color: inherit;
  cursor: pointer;
  border-bottom: 1px dashed transparent;
}
.chan-name-link:hover {
  color: var(--v2n-accent, #3b82f6);
  border-bottom-color: currentColor;
}
.chan-meta {
  margin-top: 2px;
  font-size: 11px;
  color: var(--v2n-text-dim, #889);
}
.chan-actions {
  margin-top: 8px;
  display: flex;
  align-items: center;
  gap: 0;
}
/* 错误行（2026-12-06）：原来整行单行省略，文案被截成「ER...」且无法操作；
   改为 flex：文本可省略 + 右侧「重试」按钮固定不被挤走。 */
.chan-err {
  margin-top: 4px;
  font-size: 11px;
  color: #f56c6c;
  max-width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.chan-err-text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.chan-err-retry {
  flex: 0 0 auto;
  border: 1px solid currentColor;
  background: transparent;
  color: #f56c6c;
  border-radius: 999px;
  padding: 0 8px;
  font-size: 11px;
  line-height: 1.6;
  cursor: pointer;
}
.chan-err-retry:hover:not(:disabled) {
  background: #f56c6c;
  color: #fff;
}
.chan-err-retry:disabled {
  opacity: 0.6;
  cursor: default;
}
/* 编辑订阅弹窗 */
.edit-fixed {
  font-size: 13px;
  color: var(--v2n-text-dim, #667);
}
.edit-preview {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  background: rgba(0, 0, 0, 0.03);
  border-radius: 10px;
}
.chan-avatar.sm {
  width: 48px;
  height: 48px;
  font-size: 18px;
  cursor: default;
}
.chan-avatar.sm:hover {
  transform: none;
}
.edit-preview-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--v2n-text);
}
.edit-preview-hint {
  font-size: 11px;
  color: var(--v2n-text-dim, #889);
}
/* 弹窗 */
.add-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.add-row {
  display: flex;
  align-items: center;
  gap: 12px;
}
.add-label {
  width: 56px;
  flex: none;
  font-size: 13px;
  color: var(--v2n-text-dim, #667);
}
.add-tip {
  font-size: 12px;
  line-height: 1.6;
  color: var(--v2n-text-dim, #889);
}

/* 手机端 */
@media (max-width: 768px) {
  /* 2026-12-06 用户反馈「检查更新没有与工作台、订阅文字在同一行」：
     原写法 flex-wrap:wrap + .follow-actions{width:100%} 等于强制按钮独占第二行
     （顶栏实测 89px 高、按钮 top 48 而「工作台」top 8）。
     竖屏 360/390/412 下「工作台 + 订阅 + 检查更新」横向完全放得下（实测总宽约 300px），
     故恢复单行：不换行、按钮靠右、空间不足时让「订阅」标题先收缩省略而不是折行。 */
  .follow-topbar {
    padding: 8px 12px;
    gap: 8px;
    flex-wrap: nowrap;
    min-width: 0;
  }
  /* 标题可收缩（极窄屏才触发省略），保证按钮永远留在同一行 */
  .follow-title {
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .follow-actions {
    margin-left: auto;
    width: auto;
    flex: none;
    justify-content: flex-end;
  }
  /* 按钮内边距收紧一档，为 320px 级窄屏留余量 */
  .follow-actions .el-button {
    padding-left: 10px;
    padding-right: 10px;
  }
  .follow-paste-wrap {
    padding: 10px 12px 0;
  }
  /* 2026-12-06 用户反馈：竖屏下「识别并订阅」被挤到第二行。
     原写法 flex-wrap:wrap + 输入框 flex:1 1 100% = 强制按钮换行；
     改为单行：输入框弹性占满剩余宽度、按钮不收缩，并收紧间距/内边距给窄屏留余量。 */
  .follow-paste {
    flex-wrap: nowrap;
    gap: 6px;
  }
  .follow-paste .paste-input {
    flex: 1 1 auto;
    min-width: 0;
  }
  .follow-paste .el-button {
    flex: 0 0 auto;
    padding-left: 10px;
    padding-right: 10px;
  }
  .seg-tabs {
    width: calc(100% - 24px);
  }
  .follow-body {
    padding: 12px 10px 32px;
  }
  .follow-video {
    flex-wrap: wrap;
    padding: 9px 10px;
  }
  .fv-cover {
    width: 76px;
    height: 43px;
  }
  .fv-actions {
    width: 100%;
    justify-content: flex-end;
    flex-wrap: wrap;
  }
  .chan-grid {
    grid-template-columns: repeat(auto-fill, minmax(130px, 1fr));
    gap: 10px;
  }
  .chan-avatar {
    width: 54px;
    height: 54px;
    font-size: 20px;
  }
}
</style>