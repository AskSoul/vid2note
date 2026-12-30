<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'; import { t as tr } from '@/i18n'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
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
  type UnsubscribeGroupMode,
  type UnsubscribeTaskAction,
} from '@/api/follow'
import { getSettings as loadSettings } from '@/api/settings'
import { httpsSafeUrl } from '@/utils/mediaUrl'
import { backLabelOf, readBack } from '@/utils/nav'
import { analyzeLink, creatorHomeUrl, creatorInitial, extractSubscribeUrl, fmtDur, fmtTime, parseCreatorInput, PLATFORM_LABEL } from '@/utils/follow'
import { uiPrefs } from '@/stores/uiPrefs'
import { usePendingTitleRefresh } from '@/composables/usePendingTitleRefresh'
import { useSummaryToggle } from '@/composables/useSummaryToggle'
import { useFollowTemplatePick } from '@/composables/useFollowTemplatePick'
import { useFollowBubbles } from '@/composables/useFollowBubbles'
import { isUnreadNew } from '@/utils/followViewed'
import ContextMenu from '@/components/ContextMenu.vue'
import FollowTemplatePickDialog from '@/components/FollowTemplatePickDialog.vue'
import FollowCollectionsPane from '@/components/follow/FollowCollectionsPane.vue'
import UnsubscribeDialog from '@/components/follow/UnsubscribeDialog.vue'
import { useFollowDynamics } from '@/components/follow/useFollowDynamics'
import { useFollowBlankMenu } from '@/components/follow/useFollowBlankMenu'
import { useFollowDrag } from '@/components/follow/useFollowDrag'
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
const exitLabel = computed(() => backLabelOf(backTo) || tr('follow.facda97a'))
function goExit() {
  router.push(backTo || '/workbench')
}

/** 当前板块：dynamics=动态（新视频收件箱）/ channels=频道（已订阅创作者）/ collections=合集（合集/播放列表订阅）
 *  2026-12-05-8 用户要求：刷新页面不重置板块选择 → 落 localStorage
 *  2026-12-06：从播放器返回时带 ?tab= 显式指定板块（优先于 localStorage），
 *  保证「从哪个板块点开的视频，回来还停在哪」 */
type FollowTab = 'dynamics' | 'channels' | 'collections'
const TAB_KEY = 'v2n_follow_tab'
function tabFromStorage(): FollowTab {
  const saved = localStorage.getItem(TAB_KEY)
  if (saved === 'channels' || saved === 'collections') return saved
  return 'dynamics'
}
const tabFromQuery: FollowTab | null =
  route.query.tab === 'channels' || route.query.tab === 'dynamics' || route.query.tab === 'collections'
    ? route.query.tab
    : null
const tab = ref<FollowTab>(tabFromQuery ?? tabFromStorage())
watch(tab, (v, old) => {
  try {
    localStorage.setItem(TAB_KEY, v)
  } catch {
    /* ignore */
  }
  if (old === 'dynamics') void flushSeen()
  if (v === 'collections') void collectionsPane.value?.reload()
  if (v === 'dynamics') recordSeen()
})

/* 合集板块（2026-12-26）：独立组件维护列表与详情，这里只保留 tab 角标计数 */
const collectionsPane = ref<InstanceType<typeof FollowCollectionsPane> | null>(null)
const collectionCount = ref(0)
const collectionNew = ref(0)
function onCollectionCounts(p: { count: number; newCount: number }) {
  collectionCount.value = p.count
  collectionNew.value = p.newCount
}

const subs = ref<FollowSub[]>([])
const videos = ref<FollowVideo[]>([])
const loading = ref(true)
const checking = ref(false)
/** 单卡检查中（按订阅 id）：同一订阅检查中再次点击直接忽略，按钮显示 loading/禁用（#106） */
const checkingIds = reactive(new Set<number>())
const inboxLoaded = ref(false)
const {
  recordSeen,
  flushSeen,
  videoMenu,
  videoMenuItems,
  onVideoContextMenu,
  closeVideoMenu,
  clearDynamicsRed,
  clearCollectionsRed,
} = useFollowDynamics({
  tab,
  videos,
  subs,
  inboxLoaded,
  load: () => load(),
  doGenerate: (v) => doGenerate(v),
  doIgnore: (v) => void doIgnore(v),
  reloadCollections: () => void collectionsPane.value?.reload(),
})

/* #90（2026-12-15）：空白右键「总结开启/关闭」（=设置→大模型「生成总结」） */
const { summary, refreshSummary, toggleSummary } = useSummaryToggle()
const checkMsg = ref('')

/* ---------- 左下角操作气泡（2026-12-06 用户需求）----------
 * 原来「检查」用左下角悬浮气泡（checkMsg 单条），「回填」却用 ElMessage 弹在页面顶部居中，
 * 两套形态不统一、也不能同时看到。现在统一成左下角的「气泡栈」：
 *   · 检查 / 回填 共用同一个栈，可同时存在多个（比如连续点多个订阅的回填）
 *   · 先出现的排在上面，后出现的追加在下面；新的把旧的往上挤（flex-column-reverse 反向堆叠）
 *   · 进行中=深色半透明 + spinner；完成=绿色对勾；失败=红色感叹号，数秒后自动消失
 * checkMsg（单条检查气泡）保留：进页自动检查是串行的，用单条更简洁。 */
const { opBubbles, pushBubble, settleBubble, showNewVideosBubble, showCheckResult } = useFollowBubbles()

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
    const inbox = await listFollowInbox(300, uiPrefs.showCollectionInFollow)
    videos.value = inbox.items
    olderSkipped.value = inbox.olderSkipped || 0
    recordSeen()
  },
  hasPending: () => videos.value.some((v) => v.titlePending),
})
const totalNew = computed(() => subs.value.reduce((s, x) => s + (x.newCount || 0), 0))
const { blankMenu, blankMenuItems, onPageContextMenu } = useFollowBlankMenu({
  tab: () => tab.value,
  summaryOn: () => summary.on,
  summaryLoading: () => summary.loading,
  totalNew: () => totalNew.value,
  collectionNew: () => collectionNew.value,
  toggleSummary: () => void toggleSummary(),
  refreshSummary: () => void refreshSummary(),
  clearDynamics: () => void clearDynamicsRed(),
  clearCollections: () => void clearCollectionsRed(),
})

/** 频道列表分区：置顶 / 其余（2026-12-05-7 用户要求「置顶后的频道之间也可以改变顺序」） */
const pinnedSubs = computed(() => subs.value.filter((s) => s.pinned === 1))
const normalSubs = computed(() => subs.value.filter((s) => s.pinned !== 1))


async function load() {
  loading.value = true
  try {
    const [s, inbox] = await Promise.all([listFollowSubs(uiPrefs.showCollectionInFollow), listFollowInbox(300, uiPrefs.showCollectionInFollow)])
    subs.value = s
    videos.value = inbox.items
    olderSkipped.value = inbox.olderSkipped || 0
    inboxLoaded.value = true
    recordSeen()
    titleRefresh.start()
  } catch (e) {
    inboxLoaded.value = false
    ElMessage.error(e instanceof Error ? e.message : tr('follow.669ea7ff'))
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
/** 批量检查结果气泡（#106 手动 force 与自动共用，实现见 useFollowBubbles）：新增 > 失败 > 暂无更新 > 冷却内已是最新 */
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
    checkMsg.value = tr('follow.91467c6c')
    // 手动「检查更新」force=true 全量绕过冷却/退避/上限（#106）；自动检查保持原逻辑
    const r = await checkFollowDue(manual)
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
    showCheckResult(r, added, failed, firstError, manual)
    await load()
  } catch (e) {
    const msg = e instanceof Error ? e.message : tr('follow.b04194b2')
    console.warn('[subscribe] 批量检查失败', msg)
    if (manual) {
      const bid = pushBubble(tr('follow.e22112a4', [msg]))
      settleBubble(bid, tr('follow.e22112a4', [msg]), 'error')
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

async function onPasteResolve() {
  const raw = pasteUrl.value.trim()
  if (!raw) {
    ElMessage.warning(tr('follow.8094c893'))
    return
  }
  const a = analyzeLink(raw)
  if (!a) {
    resolveHint.value = tr('follow.14e2c992')
    return
  }
  if (a.collectionUrl) {
    resolveHint.value = ''
    tab.value = 'collections'
    await nextTick()
    await collectionsPane.value?.openResolve(raw)
    return
  }
  if (a.platform === 'douyin' || a.platform === 'xhs') {
    resolveHint.value = tr('follow.1a829d5c', [a.platform === 'douyin' ? tr('follow.d074b26d') : tr('follow.92c0363d')])
    return
  }
  resolving.value = true
  resolveHint.value = tr('follow.fe827a68')
  try {
    const r = await resolveCreator(raw)
    if (!r || !r.creatorUid) {
      resolveHint.value = tr('follow.e2e4a1ff')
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
      : tr('follow.1bdbeb3c', [r.creatorUid])
  } catch (e) {
    resolveHint.value = e instanceof Error ? e.message : tr('follow.b3ae83c0')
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
async function doAdd() {
  const uid = addDlg.creatorUid.trim()
  if (!uid) {
    ElMessage.warning(tr('follow.41199bb3'))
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
        ElMessage.info(tr('follow.4cc58c92', [r.creatorName || r.creatorUid]))
      } catch (e) {
        ElMessage.error(e instanceof Error ? e.message : tr('follow.b3ae83c0'))
        return
      }
    }
  }
  const parsed = parseCreatorInput(addDlg.platform, addDlg.creatorUid.trim())
  if (!parsed) {
    ElMessage.warning(addDlg.platform === 'bilibili'
      ? tr('follow.7fc6952e')
      : tr('follow.e614196e'))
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
      ElMessage.success(tr('follow.153124bc', [addDlg.backfill]))
    } else {
      ElMessage.success(tr('follow.4822c9d1'))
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
    ElMessage.error(e instanceof Error ? e.message : tr('follow.18ab9419'))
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
        const bid = pushBubble(tr('follow.bedc663f'))
        settleBubble(bid, tr('follow.88b949d2', [rows.length]), 'done')
        return
      }
    } catch {
      /* 单次失败继续轮询 */
    }
  }
  // 超时：静默结束（用户可手动点回填）
  await load()
}
/* ---------- 操作 ---------- */
/** 手动单卡检查（#106 force=true 跳过冷却/退避；同一订阅检查中忽略重复点击）；retry=true 用于错误行重试态 */
const retryingId = ref<number | null>(null)
function doCheckOne(s: FollowSub) {
  return runSubCheck(s, false)
}
function retryCheck(s: FollowSub) {
  return runSubCheck(s, true)
}
async function runSubCheck(s: FollowSub, isRetry: boolean) {
  if (checkingIds.has(s.id) || (isRetry && retryingId.value != null)) return
  if (isRetry) retryingId.value = s.id
  checkingIds.add(s.id)
  const who = s.creatorName || s.creatorUid
  const id = pushBubble(`${isRetry ? tr('follow.827f3430') : tr('follow.15d554cd')}${tr('common.punct.colon')}${who}`)
  try {
    const r = await checkFollowSub(s.id, true)
    settleBubble(id, tr('follow.4b340fa8', [who, (r.message || '').replace(/^ok:\s*/, '') || tr('follow.10ec6c57')]), 'done')
  } catch (e) {
    const m = e instanceof Error ? e.message : tr('follow.f822d68c')
    settleBubble(id, tr('follow.2d67d635', [who, m]), 'error')
  } finally {
    if (isRetry) retryingId.value = null
    checkingIds.delete(s.id)
    // 2026-12-06：失败时也要刷新——后端把 error 写进了 lastResult，不刷新卡片上看不到原因
    await load()
  }
}
async function doBackfill(s: FollowSub) {
  const who = s.creatorName || s.creatorUid
  // 气泡在同一行显示「回填：名称」，多个订阅同时回填时能分清上下两条是谁
  const id = pushBubble(tr('follow.e42e478f', [who]))
  try {
    const r = await backfillFollowSub(s.id, defaultBackfill.value)
    const msg = r.message || tr('follow.e2edcf53', [r.added])
    settleBubble(id, tr('follow.2796945e', [who, msg.replace(/^回填完成，?/, '')]), 'done')
    await load()
  } catch (e) {
    const m = e instanceof Error ? e.message : tr('follow.0b577230')
    settleBubble(id, tr('follow.5b826638', [who, m]), 'error')
  }
}
const unsubTarget = ref<FollowSub | null>(null)
const unsubVisible = ref(false)
const unsubBusy = ref(false)
function doRemove(s: FollowSub) {
  unsubTarget.value = s
  unsubVisible.value = true
}
async function confirmRemove(payload: { action: UnsubscribeTaskAction; groupMode: UnsubscribeGroupMode }) {
  const s = unsubTarget.value
  if (!s || unsubBusy.value) return
  unsubBusy.value = true
  try {
    await removeFollowSub(s.id, { generatedTaskAction: payload.action, groupMode: payload.groupMode })
    unsubVisible.value = false
    ElMessage.success(tr('follow.f201a498'))
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.4930d7f7'))
  } finally {
    unsubBusy.value = false
  }
}
async function toggleEnabled(s: FollowSub) {
  try {
    await setFollowSubEnabled(s.id, !s.enabled)
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}
async function doSkipAll(s: FollowSub) {
  try {
    const n = await skipAllFollowNew(s.id)
    ElMessage.success(tr('follow.94c0a739', [n]))
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}
/* 2026-12-15 用户反馈修复：原来是单个 creatingId，连点两张卡时后点会覆盖先点、
 * 先点请求结束又会把后点的 loading 清掉 → 任何时刻最多只有一个卡片显示「生成中」。
 * 改成按视频 id 记的集合，多张卡可以同时在生成，各自转各自的。 */
const creatingIds = reactive(new Set<number>())
/* 生成前选总结模板（2026-12-08）与合集详情共用 composable */
const { tplPickVisible, askTemplateThen, onTplPickConfirm, onTplPickCancel } = useFollowTemplatePick()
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
    const bid = pushBubble(tr('follow.5d29ff76', [label]))
    creatingIds.add(v.id)
    try {
      await createTaskFromFollowVideo(v.id, templateId)
      settleBubble(bid, tr('follow.f62689bd', [label]), 'done')
      await load()
    } catch (e) {
      settleBubble(bid, tr('follow.a5eb16a1', [label, e instanceof Error ? e.message : tr('follow.2ee71b5d')]), 'error')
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
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}
async function doRestore(v: FollowVideo) {
  try {
    await setFollowVideoState(v.id, 'new')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}
async function togglePin(s: FollowSub) {
  try {
    await setFollowSubPinned(s.id, s.pinned !== 1)
    await load()
    ElMessage.success(s.pinned === 1 ? tr('follow.a3734851') : tr('follow.a59f28d8'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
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
    ElMessage.success(tr('follow.ae24e786'))
    editDlg.visible = false
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.00eeaafb'))
  } finally {
    editSaving.value = false
  }
}
/* ---------- 频道拖拽排序（2026-12-05-7 用户需求） ----------
 * 口径：置顶区与普通区各自独立拖动排序，互不跨越（跨区排序容易让用户困惑「置顶怎么跑到后面了」）；
 * 松手后把**合并后的完整顺序**（置顶在前 + 普通在后）一次性提交，后端按序写 sort_order。 */
/** 拖动结束把当前 DOM 顺序提交后端 */
async function persistOrder() {
  const ids = subs.value.map((s) => s.id)
  try {
    await reorderFollowSubs(ids)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.624fdff1'))
    await load()
  }
}
const { dragId, dropTargetId, onDragStart, onDragOver, onDrop, onDragEnd } = useFollowDrag({
  subs,
  persistOrder,
})
/** 进入创作者的专属任务页（复用工作台笔记体系，去掉搜索栏） */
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
function openCreatorTasks(s: FollowSub) {
  router.push({
    path: `/channel/${s.id}`,
    // uid = 平台创作者 ID，频道任务页用它按 video_task.author_id 过滤
    // 2026-12-08「从哪进回哪」：back=订阅页当前状态（含所在板块），频道页「← 订阅」按它返回
    query: { name: s.creatorName || s.creatorUid, platform: s.platform, uid: s.creatorUid, back: route.fullPath },
  })
}
/** 顶部「检查更新」：手动（manual=true）强制全量检查创作者订阅 + 合集订阅；自动检查保持原冷却逻辑 */
async function checkAll(manual = false) {
  await autoCheck(manual)
  await collectionsPane.value?.checkDue(manual)
}
onMounted(async () => {
  // 2026-12-11：接住工作台后台检查的「发现新视频」提示（跨路由交接，见 BG_NEW_KEY / onBgChecked）
  window.addEventListener('v2n-follow-bg-check', onBgChecked)
  await load()
  autoCheck()
  void collectionsPane.value?.checkDue(false)
})
onBeforeUnmount(() => {
  window.removeEventListener('v2n-follow-bg-check', onBgChecked)
  void flushSeen()
})
</script>

<template>
  <div class="follow-page" @contextmenu="onPageContextMenu">
    <div class="follow-topbar">
      <el-button text :icon="ArrowLeft" @click="goExit">{{ exitLabel }}</el-button>
      <span class="follow-title">{{ $t('follow.2e08f7e3') }}</span>
      <div class="follow-actions">
        <el-button :icon="Refresh" :loading="checking" @click="checkAll(true)">{{ $t('follow.de020a6d') }}</el-button>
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
          :placeholder="$t('follow.ef8f0e0f')"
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
        <el-button type="primary" :loading="resolving" @click="onPasteResolve">{{ $t('follow.2758415d') }}</el-button>
      </div>
      <div v-if="resolveHint" class="paste-hint">{{ resolveHint }}</div>
    </div>

    <!-- 板块导航（参考 B 站订阅页：动态 / 频道） -->
    <div class="seg-tabs">
      <button class="seg-tab" :class="{ on: tab === 'dynamics' }" @click="tab = 'dynamics'">
        {{ $t('follow.29cb8b76') }}
        <span v-if="totalNew > 0" class="seg-badge">{{ totalNew }}</span>
      </button>
      <button class="seg-tab" :class="{ on: tab === 'channels' }" @click="tab = 'channels'">
        {{ $t('follow.79eed81d') }}
        <span class="seg-count">{{ subs.length }}</span>
      </button>
      <button class="seg-tab" :class="{ on: tab === 'collections' }" @click="tab = 'collections'">
        {{ $t('follow.c1e3f205') }}
        <span v-if="collectionNew > 0" class="seg-badge">{{ collectionNew }}</span>
        <span v-else class="seg-count">{{ collectionCount }}</span>
      </button>
    </div>

    <div v-loading="loading" class="follow-body">
      <!-- ============ 板块一：动态（新视频收件箱） ============ -->
      <template v-if="tab === 'dynamics'">
        <section class="follow-section">
          <div class="follow-sec-head">
            <span class="follow-sec-title">{{ $t('follow.0f4361c0') }}</span>
            <span class="follow-sec-hint">{{ $t('follow.b34b3793') }}</span>
          </div>
          <div v-if="!pendingVideos.length" class="follow-empty">
            {{ subs.length ? $t('follow.ea12c172') : $t('follow.e986c947') }}
          </div>
          <div v-else class="follow-videos">
            <div v-for="v in pendingVideos" :key="v.id" class="follow-video" @contextmenu="onVideoContextMenu($event, v)">
              <div class="fv-cover">
                <img v-if="v.cover" :src="coverDirect(v)" referrerpolicy="no-referrer" alt="" @error="(e: Event) => { if (!onCoverError(e, v)) (e.target as HTMLImageElement).style.display = 'none' }" />
                <el-icon v-else :size="22"><VideoPlay /></el-icon>
              </div>
              <div class="fv-main">
                <!-- 2026-12-06 用户需求「卡片上的视频名称要可以点进打开原视频」：
                     有 videoUrl 就是外链（新窗口打开，不打断订阅页的挑选流程）；
                     极少数缺链接的条目退回纯文本，不做成点了没反应的假链接。 -->
                <div class="fv-title-row">
                  <span v-if="isUnreadNew(v)" class="fv-new-dot" :title="$t('follow.b8bca902')" :aria-label="$t('follow.b8bca902')" />
                  <a
                    v-if="v.videoUrl"
                    class="fv-title fv-title-link"
                    :href="v.videoUrl"
                    target="_blank"
                    rel="noopener"
                    :title="$t('follow.a6510480', [PLATFORM_LABEL[v.platform || ''] || v.platform, v.title || ''])"
                  >{{ v.title || $t('follow.8ca27eff') }}</a>
                  <div v-else class="fv-title" :title="v.title || ''">{{ v.title || $t('follow.8ca27eff') }}</div>
                </div>
                <div class="fv-meta">
                  <span>{{ PLATFORM_LABEL[v.platform || ''] || v.platform }}</span>
                  <span>·</span>
                  <span>{{ v.creatorName || v.creatorUid }}</span>
                  <span v-if="v.duration">· {{ fmtDur(v.duration) }}</span>
                  <!-- 2026-12-06 用户口径：这里默认显示「博主视频发出来的时间」，不是「检查入库的时间」。
                       2026-12-11 起跟随设置「订阅/创作者视频页卡片时间」（uiPrefs.cardTimeModeFollow）：
                       published=发布时间（缺失回退 createdAt 并标注「发现于」）；created=始终显示发现时间。 -->
                  <span v-if="uiPrefs.cardTimeModeFollow === 'published' && v.publishedAt">· {{ fmtTime(v.publishedAt) }}</span>
                  <span v-else>{{ $t('follow.e9c5fd5b') }} {{ fmtTime(v.createdAt) }}</span>
                </div>
              </div>
              <div class="fv-actions">
                <el-button size="small" type="primary" :loading="creatingIds.has(v.id)" @click="doGenerate(v)">{{ $t('follow.a328d9a7') }}</el-button>
                <el-button size="small" text @click="doIgnore(v)">{{ $t('follow.bf836e0e') }}</el-button>
              </div>
            </div>
          </div>
        </section>

        <!-- 2026-12-06 用户口径改版：「已处理」→「已忽略」，且只含被忽略的视频。
               已生成任务的视频不再出现在这里（任务去工作台/频道页看），避免列表无限增长。 -->
        <section v-if="doneVideos.length || olderSkipped > 0" class="follow-section">
          <div class="follow-sec-head clickable" @click="showDone = !showDone">
            <span class="follow-sec-title">{{ $t('follow.e8b1004b') }}{{ doneVideos.length }}{{ $t('common.punct.rparen') }}</span>
            <span class="follow-sec-hint">{{ showDone ? $t('follow.ae43229c') : $t('follow.598d1f45') }}</span>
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
                  :title="$t('follow.a6510480', [PLATFORM_LABEL[v.platform || ''] || v.platform, v.title || ''])"
                >{{ v.title || $t('follow.8ca27eff') }}</a>
                <div v-else class="fv-title" :title="v.title || ''">{{ v.title || $t('follow.8ca27eff') }}</div>
                <div class="fv-meta">
                  <span>{{ v.creatorName || v.creatorUid }}</span>
                  <span>·</span>
                  <span>{{ $t('follow.f92a675d') }}</span>
                </div>
              </div>
              <div class="fv-actions">
                <el-button size="small" text @click="doRestore(v)">{{ $t('follow.6ff053a4') }}</el-button>
              </div>
            </div>
            <!-- 窗口外已收起的已忽略条数（记录仍在库里用于去重，只是不展示） -->
            <div v-if="olderSkipped > 0" class="follow-more-hint">
              {{ $t('follow.9fcb36ec') }} {{ olderSkipped }} {{ $t('follow.0cb41c43') }}
            </div>
          </div>
        </section>
      </template>

      <!-- ============ 板块二：频道（已订阅创作者卡片 + 拖拽排序 + 置顶） ============ -->
      <template v-else-if="tab === 'channels'">
        <div class="chan-hint">{{ $t('follow.4883138d') }}</div>

        <!-- 置顶区 -->
        <section v-if="pinnedSubs.length" class="follow-section">
          <div class="follow-sec-head">
            <span class="follow-sec-title">{{ $t('follow.484ade20') }}</span>
            <span class="follow-sec-hint">{{ pinnedSubs.length }} {{ $t('follow.590003c3') }}</span>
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
              <span class="chan-pin on" :title="$t('follow.daef1922')" @click.stop="togglePin(s)">
                <el-icon><Star /></el-icon>
              </span>
              <div class="chan-avatar" :title="$t('follow.9509c5df', [s.creatorName || s.creatorUid])" @click="openCreatorTasks(s)">
                <img v-if="s.avatar" :src="httpsSafeUrl(s.avatar)" referrerpolicy="no-referrer" alt="" />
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
                :title="$t('follow.49267d72', [PLATFORM_LABEL[s.platform] || s.platform, s.creatorName || s.creatorUid])"
                @click.stop
              >{{ s.creatorName || s.creatorUid }}</a>
              <div v-else class="chan-name" :title="s.creatorName || s.creatorUid">{{ s.creatorName || s.creatorUid }}</div>
              <div class="chan-meta">{{ PLATFORM_LABEL[s.platform] || s.platform }} · {{ fmtTime(s.lastCheckedAt) }}</div>
              <div class="chan-actions">
                <el-button size="small" text :loading="checkingIds.has(s.id)" :disabled="checkingIds.has(s.id)" @click="doCheckOne(s)">{{ $t('follow.cd5387f6') }}</el-button>
                <el-button size="small" text @click="doBackfill(s)">{{ $t('follow.b15cf729') }}</el-button>
                <el-dropdown trigger="click">
                  <el-button size="small" text>···</el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item @click="togglePin(s)">{{ s.pinned === 1 ? $t('follow.daef1922') : $t('follow.484ade20') }}</el-dropdown-item>
                      <el-dropdown-item @click="openEdit(s)">{{ $t('follow.1ccd564a') }}</el-dropdown-item>
                      <el-dropdown-item @click="toggleEnabled(s)">{{ s.enabled ? $t('follow.4c6f282c') : $t('follow.3c751759') }}</el-dropdown-item>
                      <el-dropdown-item v-if="s.newCount > 0" @click="doSkipAll(s)">{{ $t('follow.352c6374') }}{{ s.newCount }}{{ $t('common.punct.rparen') }}</el-dropdown-item>
                      <el-dropdown-item divided @click="doRemove(s)">
                        <el-icon><Delete /></el-icon>{{ $t('follow.640d3095') }}
                      </el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </div>
              <!-- 2026-12-06：错误行加重试按钮——失败后有 30 分钟退避，用户修好代理/Cookie 却点不动「检查」，
                   只能干等；点这里走 force 跳过退避直接重查。 -->
              <div v-if="s.lastResult?.startsWith('error')" class="chan-err" :title="s.lastResult">
                <span class="chan-err-text">{{ s.lastResult.slice(6) }}</span>
                <button type="button" class="chan-err-retry" :disabled="retryingId === s.id || checkingIds.has(s.id)" @click.stop="retryCheck(s)">
                  {{ retryingId === s.id ? $t('follow.b174dc4a') : $t('follow.2d186d1c') }}
                </button>
              </div>
            </div>
          </div>
        </section>

        <!-- 全部频道 -->
        <section class="follow-section">
          <div class="follow-sec-head">
            <span class="follow-sec-title">{{ pinnedSubs.length ? $t('follow.ce26fe9b') : $t('follow.637e98a7') }}</span>
            <span class="follow-sec-hint">{{ normalSubs.length }} {{ $t('follow.590003c3') }}</span>
          </div>
          <div v-if="!normalSubs.length && !pinnedSubs.length" class="follow-empty">
            {{ $t('follow.1e7a0f8d') }}
          </div>
          <div v-else-if="!normalSubs.length" class="follow-empty sm">{{ $t('follow.496474f1') }}</div>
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
              <span class="chan-pin" :title="$t('follow.484ade20')" @click.stop="togglePin(s)">
                <el-icon><Star /></el-icon>
              </span>
              <div class="chan-avatar" :title="$t('follow.9509c5df', [s.creatorName || s.creatorUid])" @click="openCreatorTasks(s)">
                <img v-if="s.avatar" :src="httpsSafeUrl(s.avatar)" referrerpolicy="no-referrer" alt="" />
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
                :title="$t('follow.49267d72', [PLATFORM_LABEL[s.platform] || s.platform, s.creatorName || s.creatorUid])"
                @click.stop
              >{{ s.creatorName || s.creatorUid }}</a>
              <div v-else class="chan-name" :title="s.creatorName || s.creatorUid">{{ s.creatorName || s.creatorUid }}</div>
              <div class="chan-meta">{{ PLATFORM_LABEL[s.platform] || s.platform }} · {{ fmtTime(s.lastCheckedAt) }}</div>
              <div class="chan-actions">
                <el-button size="small" text :loading="checkingIds.has(s.id)" :disabled="checkingIds.has(s.id)" @click="doCheckOne(s)">{{ $t('follow.cd5387f6') }}</el-button>
                <el-button size="small" text @click="doBackfill(s)">{{ $t('follow.b15cf729') }}</el-button>
                <el-dropdown trigger="click">
                  <el-button size="small" text>···</el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item @click="togglePin(s)">{{ $t('follow.484ade20') }}</el-dropdown-item>
                      <el-dropdown-item @click="openEdit(s)">{{ $t('follow.1ccd564a') }}</el-dropdown-item>
                      <el-dropdown-item @click="toggleEnabled(s)">{{ s.enabled ? $t('follow.4c6f282c') : $t('follow.3c751759') }}</el-dropdown-item>
                      <el-dropdown-item v-if="s.newCount > 0" @click="doSkipAll(s)">{{ $t('follow.352c6374') }}{{ s.newCount }}{{ $t('common.punct.rparen') }}</el-dropdown-item>
                      <el-dropdown-item divided @click="doRemove(s)">
                        <el-icon><Delete /></el-icon>{{ $t('follow.640d3095') }}
                      </el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </div>
              <!-- 2026-12-06：错误行加重试按钮——失败后有 30 分钟退避，用户修好代理/Cookie 却点不动「检查」，
                   只能干等；点这里走 force 跳过退避直接重查。 -->
              <div v-if="s.lastResult?.startsWith('error')" class="chan-err" :title="s.lastResult">
                <span class="chan-err-text">{{ s.lastResult.slice(6) }}</span>
                <button type="button" class="chan-err-retry" :disabled="retryingId === s.id || checkingIds.has(s.id)" @click.stop="retryCheck(s)">
                  {{ retryingId === s.id ? $t('follow.b174dc4a') : $t('follow.2d186d1c') }}
                </button>
              </div>
            </div>
          </div>
        </section>
      </template>

      <!-- ============ 板块三：合集（合集/播放列表订阅，独立组件） ============ -->
      <FollowCollectionsPane
        v-show="tab === 'collections'"
        ref="collectionsPane"
        :default-backfill="defaultBackfill"
        @counts="onCollectionCounts"
        @added="pasteUrl = ''"
      />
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
    <el-dialog v-model="editDlg.visible" :title="$t('follow.1ccd564a')" width="520px" :close-on-click-modal="false" :persistent="false">
      <div class="add-form">
        <div class="add-row">
          <span class="add-label">{{ $t('follow.a15a14ac') }}</span>
          <span class="edit-fixed">{{ PLATFORM_LABEL[editDlg.platform] || editDlg.platform }} · {{ editDlg.creatorUid }}</span>
        </div>
        <div class="add-row">
          <span class="add-label">{{ $t('follow.f0cfd997') }}</span>
          <el-input v-model="editDlg.creatorName" :placeholder="$t('follow.19bf21ba')" clearable />
        </div>
        <div class="add-row">
          <span class="add-label">{{ $t('follow.a1940dd7') }}</span>
          <el-input v-model="editDlg.avatar" :placeholder="$t('follow.42d2dd4b')" clearable />
        </div>
        <div class="edit-preview">
          <div class="chan-avatar sm">
            <img v-if="editDlg.avatar" :src="httpsSafeUrl(editDlg.avatar)" referrerpolicy="no-referrer" alt=""
              @error="($event.target as HTMLImageElement).style.display = 'none'" />
            <span v-else>{{ (editDlg.creatorName || editDlg.creatorUid || '?').trim().charAt(0).toUpperCase() }}</span>
          </div>
          <div class="edit-preview-text">
            <div class="edit-preview-name">{{ editDlg.creatorName || editDlg.creatorUid || $t('follow.c8895e70') }}</div>
            <div class="edit-preview-hint">{{ $t('follow.ff3d543e') }}</div>
          </div>
        </div>
      </div>
      <template #footer>
        <el-button @click="editDlg.visible = false">{{ $t('follow.be329399') }}</el-button>
        <el-button type="primary" :loading="editSaving" @click="doSaveEdit">{{ $t('follow.0d228337') }}</el-button>
      </template>
    </el-dialog>

    <!-- 新增订阅弹窗 -->
    <el-dialog v-model="addDlg.visible" :title="$t('follow.8905f4bb')" width="520px" :close-on-click-modal="false" :persistent="false">
      <div class="add-form">
        <div class="add-row">
          <span class="add-label">{{ $t('follow.a15a14ac') }}</span>
          <el-radio-group v-model="addDlg.platform">
            <el-radio-button value="bilibili">{{ $t('follow.7de749e4') }}</el-radio-button>
            <el-radio-button value="youtube">YouTube</el-radio-button>
          </el-radio-group>
        </div>
        <div class="add-row">
          <span class="add-label">{{ $t('follow.567cfa35') }}</span>
          <el-input
            v-model="addDlg.creatorUid"
            :placeholder="addDlg.platform === 'bilibili' ? $t('follow.b04b0677') : $t('follow.15d032ed')"
            clearable
          />
        </div>
        <div class="add-row">
          <span class="add-label">{{ $t('follow.f0cfd997') }}</span>
          <el-input v-model="addDlg.creatorName" :placeholder="$t('follow.bf9807a0')" clearable />
        </div>
        <div class="add-row">
          <span class="add-label">{{ $t('follow.b15cf729') }}</span>
          <el-select v-model="addDlg.backfill" style="width: 180px">
            <el-option :value="0" :label="$t('follow.4580708d')" />
            <el-option v-for="n in [10, 20, 30, 50]" :key="n" :value="n" :label="$t('follow.d4d6401c', [n])" />
          </el-select>
        </div>
        <div class="add-tip">
          {{ $t('follow.396da0fd') }}
          <template v-if="addDlg.platform === 'bilibili'">{{ $t('follow.77784ad2') }}</template>
        </div>
      </div>
      <template #footer>
        <el-button @click="addDlg.visible = false">{{ $t('follow.be329399') }}</el-button>
        <el-button type="primary" @click="doAdd">{{ $t('follow.2e08f7e3') }}</el-button>
      </template>
    </el-dialog>

    <!-- 生成前选总结模板（2026-12-08）：设置→常规「生成时选择总结模板」开时才弹 -->
    <FollowTemplatePickDialog v-model:visible="tplPickVisible" @confirm="onTplPickConfirm" @cancel="onTplPickCancel" />

    <UnsubscribeDialog
      v-model="unsubVisible"
      kind="channel"
      :display-name="unsubTarget?.creatorName || unsubTarget?.creatorUid || ''"
      :generated-task-count="unsubTarget?.generatedTaskCount || 0"
      :busy="unsubBusy"
      @confirm="confirmRemove"
    />

    <ContextMenu
      :visible="blankMenu.visible"
      :x="blankMenu.x"
      :y="blankMenu.y"
      :items="blankMenuItems"
      @close="blankMenu.visible = false"
    />
    <ContextMenu
      :visible="videoMenu.visible"
      :x="videoMenu.x"
      :y="videoMenu.y"
      :items="videoMenuItems"
      @close="closeVideoMenu"
    />
  </div>
</template>

<style scoped src="./following.css"></style>
