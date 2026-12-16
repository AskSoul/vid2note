<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { List, Grid, Postcard,  User, Upload, Link, Delete, RefreshRight, FolderOpened, FolderRemove, Setting, Box, Collection, FolderAdd, ArrowDown, Folder, Back, Search, Notebook, EditPen, Position, Operation, Check, Download, Clock, Star, VideoPlay } from '@element-plus/icons-vue'
import {
  createTask, deleteTask, listTasks, moveGroup, openAllTaskEvents, retryTask, archiveTask,
  setTaskCategory, listCategories, createCategory, renameCategory, deleteCategory,
  setTaskGroup, moveBoardCard, saveBoardGroupOrder, listGroups, createGroup, renameGroup, deleteGroup,
  regenTask, fetchCategoryCounts,
} from '@/api/tasks'
import { useAuthStore } from '@/stores/auth'
import { uiPrefs, speakerHintsOn } from '@/stores/uiPrefs'
import { isNarrow, isTouch } from '@/composables/useDevice'
import { PLATFORM_LABELS, PROCESSING_STATUSES, STATUS_LABELS } from '@/api/types'
import type { CategoryVO, Cue, GroupVO, NoteVO, TaskProgressEvent, TaskVO } from '@/api/types'
import { dateLabel, humanSize, shortTime } from '@/utils/format'
import {
  chatCtxBudget,
  registerChatContext,
  unregisterChatContext,
  type ChatPageContext,
} from '@/composables/chatContext'
import { fuzzyScore } from '@/utils/fuzzy'
import { readBack, withBack } from '@/utils/nav'
import { workbenchTemplateId } from '@/utils/template'
import { durFilterMatch, levelBadge, levelStar, parseLevelMetrics, levelDims } from '@/utils/level'
import LevelFilterPop from '@/components/LevelFilterPop.vue'
import { useProgressiveList } from '@/composables/useProgressiveList'
import { loadWbSnapshot, saveWbSnapshot, loadChannelSnapshot, saveChannelSnapshot, type WbSnapshot } from '@/composables/wbSession'
import UploadDialog from '@/components/UploadDialog.vue'
import BatchDownloadDialog from '@/components/BatchDownloadDialog.vue'
import TemplateSelect from '@/components/TemplateSelect.vue'
import FollowTemplatePickDialog from '@/components/FollowTemplatePickDialog.vue'
import BrandLogo from '@/components/BrandLogo.vue'
import FirstRunGuide from '@/components/FirstRunGuide.vue'
import DialogMaxBtn from '@/components/player/DialogMaxBtn.vue'
import DialogResizeHandles from '@/components/player/DialogResizeHandles.vue'
import { useDialogResize } from '@/composables/useDialogResize'
import { usePendingTitleRefresh } from '@/composables/usePendingTitleRefresh'
import { useSummaryToggle } from '@/composables/useSummaryToggle'
import {
  followBadge,
  checkFollowDue,
  addFollowSub,
  coverDirect,
  onCoverError as onFollowCoverError,
  listFollowBacklog,
  createTaskFromFollowVideo,
  setFollowVideoState,
  type FollowVideo,
} from '@/api/follow'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
/** 顶栏「订阅」角标（#47）：新视频数；进页拉一次，避免额外轮询 */
const followBadgeCount = ref(0)

/**
 * 进入工作台时后台检查订阅动态（2026-12-11 用户需求，设置开关默认开）。
 * 语义=纯后台：不打断任何操作、不弹提示，有新内容只刷新「订阅」角标；
 * 服务端有 10 分钟冷却 + 单次最多 10 个订阅，重复进入工作台不会重复请求。
 * 频道模式下（/workbench?channel=...）不算「进入工作台」，不触发。
 */
const followChecking = ref(false)
async function autoCheckFollowInBackground() {
  if (auth.isBuyer || followChecking.value || !uiPrefs.autoCheckFollow) return
  if (route.query.channel != null) return
  followChecking.value = true
  try {
    const r = await checkFollowDue()
    if (r && (r.added || 0) > 0) {
      // 2026-12-11 用户口径：非订阅页保持静默，但「发现 N 个新视频」的提示不能丢——
      // ① sessionStorage 交接（订阅页后挂载时补气泡）；② 事件通知（订阅页已打开时即时收到）。
      const added = r.added || 0
      try {
        const key = 'v2n_follow_bg_new'
        const prev = Number(sessionStorage.getItem(key) || 0)
        sessionStorage.setItem(key, String((Number.isFinite(prev) ? Math.max(0, prev) : 0) + added))
      } catch {
        /* 隐私模式/存储满：事件仍可送达 */
      }
      try {
        window.dispatchEvent(new CustomEvent('v2n-follow-bg-check', { detail: { added } }))
      } catch {
        /* ignore */
      }
      // 有新内容 → 更新角标（用户点到「订阅」即看到收件箱）
      try {
        const b = await followBadge()
        followBadgeCount.value = b?.newCount || 0
      } catch {
        followBadgeCount.value += added
      }
    }
  } catch {
    /* 后台检查失败静默：不打扰工作台使用，下次进入自动重试（服务端有退避） */
  } finally {
    followChecking.value = false
  }
}

onMounted(async () => {
  if (auth.isBuyer) return
  try {
    const r = await followBadge()
    followBadgeCount.value = r?.newCount || 0
  } catch {
    /* 角标失败不影响工作台 */
  }
  // 不 await：后台跑，工作台列表照常渲染
  void autoCheckFollowInBackground()
})

const urlInput = ref('')
/** 创建框占位提示：手机端输入框窄，长文案截断难看 → 短版（点击输入框仍会自动粘贴剪贴板）；
 *  285px 输入框 @16px 字号约容 17 全角位，13 字符实测完整显示 */
const urlPlaceholder = computed(() => {
  if (isNarrow.value) {
    return uiPrefs.autoPasteLink ? '粘贴 B站/抖音/微博/头条 链接' : '输入或粘贴 B站/抖音/微博/头条 链接'
  }
  return (
    (uiPrefs.autoPasteLink ? '点击自动粘贴剪贴板链接，或手动粘贴分享文本' : '输入链接，或手动粘贴分享文本')
    + '（自动提取其中的链接）；多条链接可批量创建并放入同一分组。B站/抖音/小红书/YouTube/微博/头条/TikTok/Vimeo/Twitch/X/Instagram/Facebook 完整支持，其它站点自动试探（实验性）'
  )
})

/* ---------- 频道模式（2026-12-05-18 用户需求） ----------
 * 用户口径：「不能把这一套（工作台的任务管理体系）都搬过去吗（不搬工作台的内容，只是搬工作台的
 * 任务管理体系，来管理订阅的创作者的已生成任务）？还有右键空白处、右键分组、右键卡片、三视图、
 * 任务状态、任务分类、排序、筛选、搜索、任务数量这些，放在已生成的任务里。」
 *
 * 实现口径=**不做第二套 UI**，而是让工作台多一个「频道模式」：
 *  · 进入条件：路由 query 带 `channel=<订阅id>&uid=<平台创作者ID>`（由 /channel/:id 重定向而来）；
 *  · 数据：任务查询统一带 authorId（后端 TaskService 已支持），只显示该创作者的任务；
 *  · 隐藏：建任务框 / 上传 / 本地媒体库 / 分组体系（分组是账号级的，没有创作者维度，搬过来只会
 *    与工作台重复——已与用户确认「频道页不显示分组」）/ 自定义拖动排序（board_order 是全局单一
 *    序号空间，子集拖动会把工作台的真实顺序写乱）；
 *  · 顶栏：返回按钮回订阅页、标题改成创作者名；
 *  · 其余（三视图 / 搜索 / 状态·分类·平台·难度筛选 / 按时间排序 / 右键菜单 / 批量管理 / 下载 /
 *    任务数量）与工作台**完全同一份代码**，因此永久不会再有「两边不一致」。 */
const channelMode = computed(() => typeof route.query.channel === 'string' && route.query.channel !== '')
/** 订阅 id（返回订阅页 / 拉回填历史用） */
const channelSubId = computed(() => Number(route.query.channel || 0))
/** 平台创作者 ID（后端按 video_task.author_id 过滤） */
const channelUid = computed(() => String(route.query.uid || ''))
/** 创作者名（顶栏标题）——沿用订阅页/播放器同一套 query key（name/platform） */
const channelName = computed(() => String(route.query.name || ''))
/** 频道来源的平台（顶栏平台标签） */
const channelPlatform = computed(() => String(route.query.platform || ''))
/** 频道模式下拖动排序关闭（全局序号空间不能只写子集） */
const canDragSort = computed(() => !channelMode.value)

/** 频道页「← 订阅」：按 ?back= 回订阅页（2026-12-08「从哪进回哪」；back 由订阅页 openCreatorTasks 写入，
 *  自带当时所在板块 tab）。没有 back（直接打开频道链接/老链接）回订阅页频道板块。 */
function goChanBack() {
  const b = readBack(route.query)
  router.push(b || '/following?tab=channels')
}
/** 频道页切到别的频道时（订阅页头像点第二个创作者）back 也要带着走——syncQuery 会把未知 query 丢掉，
 *  故单独在这里兜：channel 变化时若 URL 里原本有 back，重写后补回。 */

/* ---------- 频道模式的「回填的历史视频」（2026-12-05-18 从原 /channel/:id 页迁入） ----------
 * 这些是订阅时通过「回填」拉取的历史投稿，本身不是任务（state=backlog），
 * 点「生成」才创建任务 → 生成后出现在上面的任务网格里。 */
const channelBacklog = ref<FollowVideo[]>([])
/** #86（2026-12-13）：YouTube 回填条目的标题后台才换成视频页原始标题（见 usePendingTitleRefresh）。
 *  只重拉回填列表、不动页面加载态；批量选择按 id 记，列表换一批对象不影响已选中的条目。 */
const backlogTitleRefresh = usePendingTitleRefresh({
  reload: async () => {
    if (channelMode.value && channelSubId.value) {
      channelBacklog.value = await listFollowBacklog(channelSubId.value, 200)
    }
  },
  hasPending: () => channelBacklog.value.some((v) => v.titlePending),
})
/** 回填列表封面加载失败的条目（2026-12-06）：失败就渲染占位图标，而不是把 img 内联隐藏掉 */
const blCoverFailed = reactive(new Set<number>())
const backlogCreatingId = ref<number | null>(null)
async function loadChannelBacklog() {
  if (!channelMode.value || !channelSubId.value) {
    channelBacklog.value = []
    backlogTitleRefresh.stop()
    return
  }
  try {
    channelBacklog.value = await listFollowBacklog(channelSubId.value, 200)
    // #86：有待校正标题的 YouTube 条目 → 隔几秒静默刷新，让换好的原始标题当场出现
    backlogTitleRefresh.start()
  } catch {
    channelBacklog.value = []
  }
}
/** 回填历史「生成」（2026-12-06 用户口径）：**不跳播放器**——这里是「列表里逐个挑」的场景，
 *  生成后任务通常还在排队/处理，跳进去只能看进度，反而打断继续挑选；
 *  留在原页并即时刷新让该条从回填列表消失、新卡出现在上方任务网格，挑完一批再去工作台看结果更顺手。 */
/* ---------- 回填区「生成前选总结模板」（2026-12-08 用户需求，设置开关控制） ----------
 * 单条生成与批量生成共用同一个弹窗；批量时弹一次、对整批生效（弹窗里提示条数）。 */
const blTplPickVisible = ref(false)
const blTplPickCount = ref(1)
let blTplPickAction: ((templateId: number | null) => Promise<void>) | null = null
async function onBlTplPickConfirm(templateId: number) {
  const fn = blTplPickAction
  blTplPickAction = null
  if (fn) await fn(templateId)
}

async function genFromBacklog(v: FollowVideo) {
  // 2026-12-08：设置「生成时选择总结模板」开时先弹窗（与订阅页动态同一套开关）
  if (uiPrefs.followTemplatePick) {
    blTplPickCount.value = 1
    blTplPickVisible.value = true
    blTplPickAction = async (templateId) => {
      backlogCreatingId.value = v.id
      try {
        await createTaskFromFollowVideo(v.id, templateId)
        ElMessage.success('已创建任务，可在上方「已生成的任务」查看')
        await loadChannelBacklog()
        await refresh()
      } catch (e) {
        ElMessage.error(e instanceof Error ? e.message : '创建任务失败')
      } finally {
        backlogCreatingId.value = null
      }
    }
    return
  }
  backlogCreatingId.value = v.id
  try {
    // 开关关：跟随工作台左侧已选模板（2026-12-09 用户口径）
    await createTaskFromFollowVideo(v.id, workbenchTemplateId())
    ElMessage.success('已创建任务，可在上方「已生成的任务」查看')
    // 刷新两处：回填区该条变「已生成」，任务网格出现新卡
    await loadChannelBacklog()
    await refresh()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建任务失败')
  } finally {
    backlogCreatingId.value = null
  }
}
async function skipBacklog(v: FollowVideo) {
  try {
    await setFollowVideoState(v.id, 'skipped')
    await loadChannelBacklog()
    ElMessage.success('已忽略')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}
/** 回填历史行的时长显示（与订阅页同口径） */
function blFmtDur(sec: number): string {
  const t = Math.max(0, Math.round(sec))
  const h = Math.floor(t / 3600)
  const m = Math.floor((t % 3600) / 60)
  const s = t % 60
  return h > 0
    ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
    : `${m}:${String(s).padStart(2, '0')}`
}
/** 回填历史行的时间（跟随「订阅/创作者视频页卡片时间」第二组设置）：
 *  published=平台发布时间（缺失回退 createdAt）；created=发现/回填入库时间。 */
function blFmtTime(v: FollowVideo): string {
  const t = uiPrefs.cardTimeModeFollow === 'published' && v.publishedAt ? v.publishedAt : v.createdAt
  return t ? t.slice(0, 10) : ''
}

/* ---------- 回填历史视频的批量管理（2026-12-08 用户需求） ----------
 * 用户口径：「回填的历史视频列表卡片也可以有右键菜单，里面至少要包括批量管理，但是和右键视频卡片
 * 和空白处唤起的右键菜单里的功能不同，这个批量管理，只能多选回填的历史视频卡片，可以多选，
 * 然后批量生成、忽略。」
 *
 * 因此这是一套**独立于任务卡批量**的批量态（blBatchMode/blBatchKeys），二者互斥：
 *  · 任务卡批量 = 移动/分组/分类/归档/删除/下载（针对已生成任务）
 *  · 回填批量   = 生成（建任务）/ 忽略（state=skipped），只作用于 state=backlog 的条目
 * 入口：回填行右键菜单的「批量管理」（桌面）+ 区块标题旁的「批量管理」按钮（手机端兜底）。 */
const blBatchMode = ref(false)
const blBatchKeys = ref<number[]>([])
const blBatchBusy = ref(false)
/** 批量执行进度文案（生成/忽略时显示，如「正在生成 3/8」） */
const blBatchMsg = ref('')

function enterBlBatch(preselect?: FollowVideo) {
  closeBlCtxMenu()
  // 与任务卡批量互斥：进入回填批量先退出任务卡批量（两套勾选语义不同，混用会误操作）
  if (batchMode.value) exitBatch()
  blBatchMode.value = true
  blBatchKeys.value = preselect ? [preselect.id] : []
}
function exitBlBatch() {
  blBatchMode.value = false
  blBatchKeys.value = []
  blBatchMsg.value = ''
}
function toggleBlItem(v: FollowVideo) {
  if (blBatchBusy.value) return
  const i = blBatchKeys.value.indexOf(v.id)
  if (i >= 0) blBatchKeys.value.splice(i, 1)
  else blBatchKeys.value.push(v.id)
}
const blBatchAllSelected = computed(
  () => channelBacklog.value.length > 0 && blBatchKeys.value.length >= channelBacklog.value.length,
)
const blBatchSomeSelected = computed(() => blBatchKeys.value.length > 0 && !blBatchAllSelected.value)
function toggleBlBatchAll(checked: boolean) {
  if (blBatchBusy.value) return
  blBatchKeys.value = checked ? channelBacklog.value.map((v) => v.id) : []
}
/** 批量生成：串行 3 条并发（后端每用户并发上限之外的建任务只是入队 PENDING，开销小；
 *  但探测元数据会打平台接口，3 条并发已足够快且不容易触发风控）。
 *  单条失败不中断，结束汇总「成功 N / 失败 M」，并统一刷新任务网格与回填列表。 */
async function blBatchGenerate() {
  if (blBatchBusy.value || !blBatchKeys.value.length) return
  // 2026-12-08：设置「生成时选择总结模板」开时先弹窗（弹一次，对整批生效）
  if (uiPrefs.followTemplatePick) {
    blTplPickCount.value = blBatchKeys.value.length
    blTplPickVisible.value = true
    blTplPickAction = async (templateId) => blBatchGenerateWith(templateId)
    return
  }
  // 关：跟随工作台左侧已选模板（2026-12-09 用户口径）
  await blBatchGenerateWith(workbenchTemplateId())
}

/** 批量生成实际执行体（templateId=0/null 表示默认模板） */
async function blBatchGenerateWith(templateId: number | null) {
  if (blBatchBusy.value || !blBatchKeys.value.length) return
  const ids = new Set(blBatchKeys.value)
  const targets = channelBacklog.value.filter((v) => ids.has(v.id))
  if (!targets.length) return
  blBatchBusy.value = true
  let ok = 0
  let fail = 0
  const queue = [...targets]
  const worker = async () => {
    for (;;) {
      const v = queue.shift()
      if (!v) return
      blBatchMsg.value = `正在生成 ${ok + fail + 1}/${targets.length}`
      try {
        await createTaskFromFollowVideo(v.id, templateId)
        ok++
      } catch {
        fail++
      }
    }
  }
  try {
    await Promise.all([worker(), worker(), worker()])
    if (fail === 0) ElMessage.success(`已批量生成 ${ok} 条，可在上方「已生成的任务」查看`)
    else ElMessage.warning(`批量生成完成：成功 ${ok} 条，失败 ${fail} 条（失败项仍在列表里，可稍后重试）`)
    exitBlBatch()
    await loadChannelBacklog()
    await refresh()
  } finally {
    blBatchBusy.value = false
    blBatchMsg.value = ''
  }
}
/** 批量忽略：同样 3 并发、单条失败不中断 */
async function blBatchSkip() {
  if (blBatchBusy.value || !blBatchKeys.value.length) return
  const ids = new Set(blBatchKeys.value)
  const targets = channelBacklog.value.filter((v) => ids.has(v.id))
  if (!targets.length) return
  blBatchBusy.value = true
  let ok = 0
  let fail = 0
  const queue = [...targets]
  const worker = async () => {
    for (;;) {
      const v = queue.shift()
      if (!v) return
      blBatchMsg.value = `正在忽略 ${ok + fail + 1}/${targets.length}`
      try {
        await setFollowVideoState(v.id, 'skipped')
        ok++
      } catch {
        fail++
      }
    }
  }
  try {
    await Promise.all([worker(), worker(), worker()])
    if (fail === 0) ElMessage.success(`已忽略 ${ok} 条`)
    else ElMessage.warning(`批量忽略完成：成功 ${ok} 条，失败 ${fail} 条`)
    exitBlBatch()
    await loadChannelBacklog()
  } finally {
    blBatchBusy.value = false
    blBatchMsg.value = ''
  }
}

/** 批量态点整行=勾选/取消（点在标题外链/按钮上时让原行为优先，避免「想开视频结果勾上了」） */
function onBlRowClick(e: MouseEvent, v: FollowVideo) {
  if (!blBatchMode.value || blBatchBusy.value) return
  const t = e.target as HTMLElement | null
  if (t?.closest('a, button')) return
  toggleBlItem(v)
}

/* ---------- 回填行右键菜单（独立于任务卡/空白菜单：条目只有 打开原视频/生成/忽略/批量管理） ---------- */
const blCtx = reactive({ visible: false, x: 0, y: 0, item: null as FollowVideo | null })
const blCtxEl = ref<HTMLElement | null>(null)

function closeBlCtxMenu() {
  blCtx.visible = false
  blCtx.item = null
}

function onBlRowContextMenu(e: MouseEvent, v: FollowVideo) {
  // 批量选择中不弹单行菜单（操作走底部批量条，与任务卡批量同口径）
  if (blBatchMode.value) return
  e.preventDefault()
  e.stopPropagation()
  blCtx.item = v
  blCtx.x = e.clientX
  blCtx.y = e.clientY
  blCtx.visible = true
}
/** 菜单打开后按实际尺寸钳回视口（右/下边缘翻转） */
watch(
  () => blCtx.visible,
  async (v) => {
    if (!v) return
    await nextTick()
    const el = blCtxEl.value
    if (!el) return
    const r = el.getBoundingClientRect()
    blCtx.x = Math.max(8, Math.min(blCtx.x, window.innerWidth - r.width - 8))
    blCtx.y = Math.max(8, Math.min(blCtx.y, window.innerHeight - r.height - 8))
  },
)
/** 执行回填行菜单动作并收起 */
function onBlCtxCmd(fn: (v: FollowVideo) => void) {
  const v = blCtx.item
  closeBlCtxMenu()
  if (v) fn(v)
}
/* ---------- 会话快照（2026-11-18 #1/#2）：URL 缺项时回落到本标签页快照 ----------
   打开笔记返回=URL query 完整恢复；进设置再返回（push 不带 query）=快照恢复控件+滚动位置。
   新开标签页无快照 → 全默认。
   ★2026-12-08 频道模式（用户需求「各创作者页筛选独立」）：频道内**不读也不写**这份通用快照，
   改用 wbSession 里按 subId 分桶的频道快照——否则工作台选的分类会带进频道页、频道页选的
   又会带到下一个创作者。分类体系本身仍账号级共用（只隔离筛选状态）。 */
const wbSnap = loadWbSnapshot()
/** 频道筛选快照（频道模式专用；无频道/首次进入=空对象） */
const chanSnap = channelMode.value ? loadChannelSnapshot(channelSubId.value) : {}
/** 当前生效的快照源：频道模式=该频道的桶，普通模式=工作台通用快照 */
const snap = computed(() => (channelMode.value ? chanSnap : wbSnap))
/** 本实例「当前归属的桶」——离开页面（unmount）时用来决定筛选存哪。
 *  ★不能用 channelMode/channelSubId 现算：卸载时 route 已切到目标路由（回工作台时 channel 已消失、
 *  切频道时 id 已变），现算会把频道筛选错写进工作台快照/串到别的频道。 */
let ownedChannelSubId: number = channelMode.value ? channelSubId.value : 0
/** 待恢复的滚动位置（首帧数据渲染后贴回；恢复完置 0） */
let pendingScrollY = typeof snap.value.scrollY === 'number' ? snap.value.scrollY : 0
/** 最近一次滚动位置（滚动监听节流更新，随快照落盘） */
let lastScrollY = pendingScrollY

/** 总结模板：0=默认模板，-2=内容总结，-1=灵活总结，>0=自定义模板 id（快照记忆，2026-11-18 #2） */
const templateId = ref(typeof wbSnap.tpl === 'number' ? wbSnap.tpl : 0)
const creating = ref(false)
// 从 URL 恢复筛选(打开笔记返回工作台时保留之前的选择)；URL 缺项回落会话快照（设置返回场景）
const statusFilter = ref(
  typeof route.query.status === 'string' && ['ALL', 'PROCESSING', 'DONE', 'FAILED'].includes(route.query.status)
    ? route.query.status
    : ['ALL', 'PROCESSING', 'DONE', 'FAILED'].includes(String(snap.value.status))
      ? String(snap.value.status)
      : 'ALL',
)
// 排序方式:custom=自定义(拖动可调) / time=按创建时间(顺序固定,分组卡排最前)
const sortBy = ref<'custom' | 'time'>(route.query.sort === 'time' ? 'time' : wbSnap.sort === 'time' ? 'time' : 'custom')
/**
 * 实际生效的排序（2026-12-07 用户拍板）：频道模式下排序控件整块隐藏，
 * 任务卡**固定按创建时间倒序**（最新生成在前）。
 *
 * 为什么不直接改 sortBy：sortBy 是「工作台普通模式的偏好」，要保存/恢复（URL + 会话快照）。
 * 频道模式只**忽略**它、绝不改写它 —— 这样两边的排序偏好互不污染：
 *  · 工作台设「按创建时间」→ 进频道页 → 回工作台，仍是「按创建时间」；
 *  · 工作台设「自定义排序」→ 进频道页 → 回工作台，自定义排序原样保留。
 */
const effectiveSortBy = computed<'custom' | 'time'>(() => (channelMode.value ? 'time' : sortBy.value))
const catFilter = ref<'all' | 'none' | number>((() => {
  const c = route.query.cat ?? snap.value.cat
  if (c === 'none') return 'none'
  if (typeof c === 'string' && c !== '' && Number.isFinite(Number(c))) return Number(c)
  return 'all'
})())
// 难度筛选（2026-11-16 改弹层+可商用组合，原 2026-11-15 素材难度分级 docs/07）：前端本地过滤（列表全量加载口径）。
// 口径改 star 档（''=不限 / star1~star5 / none=未分级，与筛选弹层徽标严格一致）；URL 旧值迁移：CEFR 字母→starN、旧下拉值 'all'→''
const levelFilter = ref<string>((() => {
  // 设置→常规「卡片显示难度」关（2026-11-30 默认）=难度筛选态不恢复（弹层难度列隐藏，防 URL/快照存量值隐身过滤+按钮假 active）
  if (!uiPrefs.showLevel) return ''
  const l = route.query.level ?? snap.value.level
  if (typeof l !== 'string' || !l || l === 'all') return ''
  if (['star1', 'star2', 'star3', 'star4', 'star5', 'none'].includes(l)) return l
  const s = levelStar(l)
  return s ? `star${s}` : ''
})())
// 可商用筛选已下线（2026-12-14 用户要求「把可商用这个筛选项去掉」）：
// 工作台不再读写 ?cc= 与会话快照 cc 字段（存量 URL/快照里的 cc 值一律忽略）；admin 上架候选仍保留该行。
// #26b 时长档筛选（2026-11-20）：d1~d4（≤10/10~30/30~60/≥60min），与难度 AND；会话态不进 URL/快照
const durFilter = ref('')
// 语言筛选（2026-12-06 用户需求「筛选器里能不能加一个语言筛选」）：''=不限 / zh/en/ja/ko / none=未检测。
// 数据源 = video_task.lang（后端 LevelService detectLang 落库）；与难度/时长/可商用 AND。
// 进 URL（?lang=）与会话快照：从播放器返回工作台时语言筛选不能丢。
const LANG_FILTER_KEYS = ['zh', 'en', 'ja', 'ko', 'none']
const langFilter = ref<string>((() => {
  const l = route.query.lang ?? snap.value.lang
  return typeof l === 'string' && LANG_FILTER_KEYS.includes(l) ? l : ''
})())
const tasks = ref<TaskVO[]>([])
const uploadVisible = ref(false)

/** 账号下拉：显示名从本地用户资料来（开源单用户版） */
// 内容区滚动容器：顶栏固定后列表滚动发生在这里（拖拽贴边自动滚动也作用于此）
const pageScrollEl = ref<HTMLElement | null>(null)

// 搜索关键字：模糊匹配笔记标题与分组名称，同步进 URL（?q=）；URL 缺项回落会话快照（设置返回场景）
const searchQuery = ref(typeof route.query.q === 'string' ? route.query.q : String(snap.value.q || ''))
const searching = computed(() => searchQuery.value.trim().length > 0)

/** 模糊匹配打分：见 utils/fuzzy（工作台/笔记页搜索共用） */

const filters = [
  { key: 'ALL', label: '全部' },
  { key: 'PROCESSING', label: '处理中' },
  { key: 'DONE', label: '已完成' },
  { key: 'FAILED', label: '失败' },
]

/* ---------- 平台筛选（2026-12-14 从状态下拉迁入「筛选」弹层的平台列；全选/取消全选在弹层里）：
 * 默认全勾=全部；全勾/全不勾=不限平台；部分勾选才过滤。数据流/URL/快照口径不变。
 * ★2026-12-08 频道模式：平台列隐藏（同一创作者的视频必然同平台，勾选没有意义）——
 * 频道内固定全勾（=不限平台），不读频道快照里的 platforms、也不写回。 */
const PLATFORM_KEYS = Object.keys(PLATFORM_LABELS)
/** 2026-12-15 #87：新增 netdisk 平台后，旧 URL/会话快照里的「全勾」仍是旧 15 项集合；
 *  直接按长度判断会被当成「部分选中」→ 网盘任务被隐身过滤。这里把「旧全集」归一为全勾。 */
function normalizePlatformFilter(keys: string[]): string[] {
  const sel = keys.filter((k) => PLATFORM_KEYS.includes(k))
  if (sel.length === PLATFORM_KEYS.length - 1 && !sel.includes('netdisk')) return [...PLATFORM_KEYS]
  return sel
}
const platformFilter = ref<string[]>(
  channelMode.value
    ? [...PLATFORM_KEYS]
    : typeof route.query.platforms === 'string'
      ? normalizePlatformFilter(route.query.platforms.split(','))
      : typeof snap.value.platforms === 'string'
        ? normalizePlatformFilter(snap.value.platforms.split(','))
        : [...PLATFORM_KEYS],
)
const statusDd = ref()
/** 状态下拉展开态（触发器聚焦环+箭头旋转，2026-11-19 对齐 el-select 观感） */
const statusDdOpen = ref(false)
/** 键盘导航当前位（el-select 口径：展开即高亮当前值、↑↓ 步进、PgUp/PgDn=首尾、Enter 选中、Esc 关闭） */
const wbKbdIdx = ref(-1)
/** 键盘选中后把焦点还回触发器（EP 打开时把焦点偷进 popper content，关菜单后落 body 会丢焦点） */
function refocusTrigger() {
  setTimeout(() => (document.querySelector('.wb-filter-trigger') as HTMLElement | null)?.focus(), 60)
}
/** 打开时预点亮当前选中项（对齐 el-select 展开即高亮当前值） */
function initWbKbd() {
  const menu = document.querySelector('.wb-filter-menu')
  if (!menu) return
  const items = [...menu.querySelectorAll<HTMLElement>('.wb-filter-item')]
  const act = items.findIndex((el) => el.classList.contains('active'))
  wbKbdIdx.value = act
  if (act >= 0) {
    items[act].classList.add('kbd-active')
    items[act].scrollIntoView({ block: 'nearest' })
  }
}
/**
 * 菜单键盘导航——挂 window 捕获级（最上游）：EP 的 el-dropdown 打开时会 contentRef.focus() 把焦点
 * 偷进 popper content，触发器/菜单上的元素级监听收不到后续真实按键（实测 ArrowDown/Enter/Esc 全部失联）；
 * 捕获级不看焦点位置全部接住。接管 ↑↓/PgUp/PgDn/Home/End/Enter/Space/Esc 并 stopPropagation，
 * 防止 workbench 全局快捷键与页面滚动同键误触；未展开或无菜单时直接放行。
 */
function onWbFilterKeyCapture(e: KeyboardEvent) {
  if (!statusDdOpen.value) return
  const menu = document.querySelector('.wb-filter-menu')
  if (!menu) return
  const items = [...menu.querySelectorAll<HTMLElement>('.wb-filter-item')]
  if (!items.length) return
  const cur = wbKbdIdx.value >= 0 && wbKbdIdx.value < items.length
    ? wbKbdIdx.value
    : Math.max(0, items.findIndex((el) => el.classList.contains('active')))
  const go = (n: number) => {
    e.preventDefault()
    e.stopPropagation()
    wbKbdIdx.value = n
    menu.querySelectorAll('.wb-filter-item.kbd-active').forEach((el) => el.classList.remove('kbd-active'))
    items[n].classList.add('kbd-active')
    items[n].scrollIntoView({ block: 'nearest' })
  }
  switch (e.key) {
    case 'ArrowDown': return go((cur + 1) % items.length)
    case 'ArrowUp': return go((cur - 1 + items.length) % items.length)
    case 'PageDown':
    case 'End': return go(items.length - 1)
    case 'PageUp':
    case 'Home': return go(0)
    case 'Enter':
    case ' ':
      e.preventDefault()
      e.stopPropagation()
      items[cur].click() // 状态项→pickStatus（选完关菜单；2026-12-14 起菜单只剩状态项）
      refocusTrigger()
      return
    case 'Escape':
      e.preventDefault()
      e.stopPropagation()
      closeStatusDd()
      refocusTrigger()
      return
    default:
      return
  }
}
watch(statusDdOpen, (v) => {
  // 捕获级监听随展开挂/收（挂载期一次性 watch；卸载兜底见 onBeforeUnmount）
  if (v) window.addEventListener('keydown', onWbFilterKeyCapture, true)
  else window.removeEventListener('keydown', onWbFilterKeyCapture, true)
})
/** 关闭态触发器键盘：Enter/Space=打开菜单（div 触发器无 UA 内建 click 行为，手动派发） */
function onWbTriggerKeydown(e: KeyboardEvent) {
  if (statusDdOpen.value || (e.key !== 'Enter' && e.key !== ' ')) return
  e.preventDefault()
  ;(e.currentTarget as HTMLElement).dispatchEvent(new MouseEvent('click', { bubbles: true }))
}
/** 关闭状态下拉：EP 2.14 el-dropdown 未 expose handleClose（script setup 封闭实例），用 body 外点 click 走 clickoutside 关闭 */
function closeStatusDd() {
  // 用 setTimeout 而非 rAF：页面被遮挡时 rAF 永不执行（IAB 后台实测），宏任务不受影响
  setTimeout(() => {
    // clickoutside 监听 document 的按下/抬起对：补齐完整序列才会关菜单
    const o = { bubbles: true, cancelable: true }
    ;(['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'] as const).forEach((type) =>
      document.body.dispatchEvent(new MouseEvent(type, o)),
    )
  }, 0)
}
/** 状态单选并关闭菜单 */
function pickStatus(key: string) {
  statusFilter.value = key
  closeStatusDd()
}
/** 触发器标签 = 状态（2026-12-14 平台筛选迁入「筛选」弹层，触发器不再拼平台摘要） */
const filterLabel = computed(() => filters.find((f) => f.key === statusFilter.value)?.label ?? '全部')

/* ---------- 归档 + 自定义分类 ---------- */
const categories = ref<CategoryVO[]>([])
// 「显示已归档」在 设置→常规（uiPrefs 共享响应式，旧 localStorage key 沿用）
const catDialogVisible = ref(false)
const newCatName = ref('')
/** 弹窗全屏（像软件窗口最大化）：分组管理 / 分类管理内容多时放大查看 */
const catDlgFull = ref(false)
const groupDlgFull = ref(false)
/** 拖边缘/四角调整宽高（#22②）：分类/分组管理两弹窗，与各自全屏态互斥 */
const catDlgEl = ref()
const catRz = useDialogResize('wb-cat')
const groupDlgEl = ref()
const groupRz = useDialogResize('wb-group')
watch(catDlgFull, (v) => (v ? catRz.clear() : catRz.apply()))
watch(groupDlgFull, (v) => (v ? groupRz.clear() : groupRz.apply()))
watch(catDialogVisible, (v) => v && nextTick(() => catRz.attach(catDlgEl.value)))

const catNameOf = (t: TaskVO) => categories.value.find((c) => c.id === t.categoryId)?.name

/** #13 图文视图封面：本地 cover.jpg 稳定签名直链优先（#51 2026-12-04，URL 不随内存 JWT 变化，1h 内缓存命中）；
 *  其次平台封面走 cover-proxy（access_token 兜底，后端未升级时才有）；本地任务无 cover.jpg=占位图标（#49） */
function coverSrcOf(t: TaskVO): string | null {
  if (t.coverFileUrl) return t.coverFileUrl
  if (t.coverProxyUrl) return t.coverProxyUrl
  // 兜底：后端无稳定签名字段时直接走代理（开源单用户版无鉴权）
  if (t.coverUrl) return `/api/tasks/${t.id}/cover-proxy`
  return null
}

/** #51 封面失败态（2026-12-04）：失败不再内联 display:none（lazy + 隐藏会把后续重试也锁死），
 *  改记 taskId → 渲染占位图标；JWT 续期（token 变化 → cover-proxy URL 随之变化）时清空失败态自动重试。 */
const coverFailed = ref<Record<number, boolean>>({})
function onCoverError(taskId: number) {
  coverFailed.value = { ...coverFailed.value, [taskId]: true }
}
watch(
  () => auth.accessToken,
  () => { coverFailed.value = {} },
)
const fmtCreated = (s: string) => {
  const d = new Date(s)
  return `${d.getMonth() + 1}-${String(d.getDate()).padStart(2, '0')}`
}

/* ---------- 卡片时间口径（2026-12-08 用户需求；2026-12-11 拆分两组）----------
 * 设置→常规「卡片时间」分两组：工作台（普通模式）用 cardTimeMode；订阅页 + 创作者视频页
 * （频道模式）用 cardTimeModeFollow，两组可独立设置。三个视图（列表/卡片/图文）+ 右键菜单信息行
 * 全部走这里取，避免四处各写一份判断。
 * publishedAt 缺失（本地上传、部分站点不提供、老任务）→ 自动回退 createdAt，不留空白。 */
const effectiveCardTimeMode = computed(() => (channelMode.value ? uiPrefs.cardTimeModeFollow : uiPrefs.cardTimeMode))
const cardTime = (t: TaskVO): string =>
  effectiveCardTimeMode.value === 'published' && t.publishedAt ? t.publishedAt : t.createdAt
/** 卡片上的短格式（图文视图用）：M-D */
const cardTimeShort = (t: TaskVO): string => fmtCreated(cardTime(t))
/** 列表/卡片视图用完整格式：YYYY/M/D HH:mm */
const cardTimeFull = (t: TaskVO): string => new Date(cardTime(t)).toLocaleString()
/** 当前值是否回退成了创建时间（用于 title 提示「该视频未采集到发布时间」） */
const cardTimeFallback = (t: TaskVO): boolean => effectiveCardTimeMode.value === 'published' && !t.publishedAt
const cardTimeTitle = (t: TaskVO): string =>
  cardTimeFallback(t)
    ? '任务创建时间（该视频未采集到发布时间）'
    : effectiveCardTimeMode.value === 'published'
      ? '视频发布时间'
      : '任务创建时间'

/** 难度徽标悬停提示（#16 C 组展示层 2026-12-08）：除综合星级外，展开 词汇 / 语速 / 听力 三个子维度。
 *  解决「词简单、但听感难」看不出原因的问题（988409 词汇 B2 却定 B1 就是这类）。
 *  指标缺失（老任务未采集 metrics）时只显示综合等级，不编造子维度。 */
function levelTitle(t: TaskVO): string {
  const base = levelBadge(t.langLevel, 'plain') || (t.langLevel ?? '')
  const m = parseLevelMetrics(t.levelMetrics)
  const dims = levelDims(m)
  if (!dims.length) return base ? `综合难度：${base}` : ''
  const lines = dims.map((d) => `${d.name} ${'★'.repeat(d.dim.star)}${'☆'.repeat(5 - d.dim.star)} ${d.dim.label}（${d.dim.detail}）`)
  return `综合难度：${base}\n${lines.join('\n')}`
}

async function loadCategories() {
  try {
    categories.value = await listCategories()
  } catch (e) {
    if (e instanceof Error && e.message) ElMessage.error(e.message)
  }
}

async function onArchive(t: TaskVO) {
  try {
    await archiveTask(t.id, !t.archived)
    ElMessage.success(t.archived ? '已取消归档' : '已归档')
    await Promise.all([refresh(), loadCategories()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function onMoveCategory(t: TaskVO, categoryId: number | null) {
  try {
    await setTaskCategory(t.id, categoryId)
    ElMessage.success(categoryId === null ? '已移出分类' : '已移动到分类')
    await Promise.all([refresh(), loadCategories()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function onCatCommand(t: TaskVO, cmd: string | number | object) {
  if (cmd === '__new') {
    const box = await ElMessageBox.prompt('输入新分类名称', '新建分类', {
      inputPattern: /\S+/,
      inputErrorMessage: '名称不能为空',
      confirmButtonText: '创建',
      cancelButtonText: '取消',
    }).catch(() => null)
    if (!box) return
    const { value } = box
    try {
      const c = await createCategory(value.trim())
      ElMessage.success('分类已创建')
      await loadCategories()
      await onMoveCategory(t, c.id) // 创建后直接移入
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : '创建失败')
    }
    return
  }
  await onMoveCategory(t, Number(cmd) === -1 ? null : Number(cmd))
}

async function onCreateCategoryInline() {
  const name = newCatName.value.trim()
  if (!name) return
  try {
    await createCategory(name)
    newCatName.value = ''
    await loadCategories()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败')
  }
}

async function onRenameCategory(c: CategoryVO) {
  const box = await ElMessageBox.prompt('修改分类名称', '重命名', {
    inputValue: c.name,
    inputPattern: /\S+/,
    inputErrorMessage: '名称不能为空',
    confirmButtonText: '保存',
    cancelButtonText: '取消',
  }).catch(() => null)
  if (!box) return
  const { value } = box
  try {
    await renameCategory(c.id, value.trim())
    await loadCategories()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '重命名失败')
  }
}

async function onDeleteCategory(c: CategoryVO) {
  try {
    await ElMessageBox.confirm(
      `删除分类「${c.name}」？该分类下的任务将变为未分类（任务本身不受影响）。`,
      '删除分类',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    await deleteCategory(c.id)
    if (catFilter.value === c.id) catFilter.value = 'all'
    ElMessage.success('分类已删除')
    await Promise.all([loadCategories(), refresh()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

/** 仅状态过滤后的基础集（2026-12-14 平台列计数用：不把平台筛选自身算进基数，
 *  否则选了 B站 后其余平台全变 0，用户没法再改选） */
const statusTasks = computed(() => {
  let list = tasks.value
  if (statusFilter.value === 'PROCESSING') {
    list = list.filter((t) => PROCESSING_STATUSES.includes(t.status))
  } else if (statusFilter.value !== 'ALL') {
    list = list.filter((t) => t.status === statusFilter.value)
  }
  return list
})

/** 状态+平台过滤后的基础集（难度/语言/时长筛选与弹层计数的共同基数：计数=过滤结果一致口径） */
const baseTasks = computed(() => {
  let list = statusTasks.value
  // 平台筛选：部分选中=只显示所选平台；全选/全不选=不限
  if (platformFilter.value.length > 0 && platformFilter.value.length < PLATFORM_KEYS.length) {
    list = list.filter((t) => !!t.platform && platformFilter.value.includes(t.platform))
  }
  return list
})

const shownTasks = computed(() => {
  let list = baseTasks.value
  // 语言筛选（2026-12-06）：none=lang 为空（未检测，通常是老任务/无文稿）；其余严格等于 lang
  if (langFilter.value === 'none') {
    list = list.filter((t) => !t.lang)
  } else if (langFilter.value) {
    list = list.filter((t) => t.lang === langFilter.value)
  }
  // 难度筛选（2026-11-16 star 档口径）：★n=levelStar==n（★5 含 C1/C2）；未分级=langLevel 空（非英文/未定级）
  // 设置→常规「卡片显示难度」关（2026-11-30，默认）=难度档不参与过滤（弹层难度列一并隐藏，兜 URL/快照存量 level 值）
  if (uiPrefs.showLevel && levelFilter.value === 'none') {
    list = list.filter((t) => !t.langLevel)
  } else if (uiPrefs.showLevel && levelFilter.value) {
    const n = Number(levelFilter.value.replace('star', ''))
    list = list.filter((t) => levelStar(t.langLevel) === n)
  }
  // 可商用筛选已下线（2026-12-14）——不再有这一层过滤
  // #26b 时长档筛选（2026-11-20）：d1~d4（≤10/10~30/30~60/≥60min），与难度 AND
  if (durFilter.value) {
    list = list.filter((t) => durFilterMatch(durFilter.value, t.duration))
  }
  return list
})

/** 弹层各档命中数：语言/难度/时长基数=状态+平台过滤后；平台列基数=仅状态过滤后（平台自身不参与） */
const levelCounts = computed<Record<string, number>>(() => {
  const out: Record<string, number> = {}
  for (let n = 1; n <= 5; n++) {
    out[`star${n}`] = baseTasks.value.filter((t) => levelStar(t.langLevel) === n).length
  }
  for (const key of ['d1', 'd2', 'd3', 'd4']) {
    out[key] = baseTasks.value.filter((t) => durFilterMatch(key, t.duration)).length
  }
  // 语言档计数（2026-12-06）：键名 lang_<key>，与弹层 LANG_OPTIONS 的 key 对应
  for (const key of LANG_FILTER_KEYS) {
    out[`lang_${key}`] = key === 'none'
      ? baseTasks.value.filter((t) => !t.lang).length
      : baseTasks.value.filter((t) => t.lang === key).length
  }
  // 平台档计数（2026-12-14）：键名 plat_<key>，与弹层平台列对应
  for (const key of PLATFORM_KEYS) {
    out[`plat_${key}`] = statusTasks.value.filter((t) => t.platform === key).length
  }
  return out
})

/** 分类下拉计数（2026-12-04 #48 后端聚合）：按当前视图条件（状态/平台/归档档位）在服务端统计、**忽略分类筛选自身**，
 *  选中 A 时 B/未分类计数不归零；未分类单独 none 桶。切换状态/平台/归档时重拉。
 *  2026-12-08：频道模式传 authorId，计数只统计本创作者任务（与列表口径一致）。 */
const catCounts = ref<Record<number, number>>({})
const catCountNone = ref(0)
async function loadCategoryCounts() {
  try {
    const platforms = !channelMode.value && platformFilter.value.length > 0 && platformFilter.value.length < PLATFORM_KEYS.length
      ? platformFilter.value.join(',') : undefined
    const r = await fetchCategoryCounts({
      status: statusFilter.value !== 'ALL' ? statusFilter.value : undefined,
      archived: uiPrefs.showArchived,
      platforms,
      authorId: channelMode.value && channelUid.value ? channelUid.value : undefined,
      // 2026-12-14：与列表同口径——「显示订阅创作者的任务」关（默认）时列表隐藏这些任务，计数也要排除
      excludeSubscribedCreators: !channelMode.value && !uiPrefs.showSubscribedTasks ? true : undefined,
    })
    const out: Record<number, number> = {}
    for (const [k, v] of Object.entries(r.counts || {})) out[Number(k)] = Number(v) || 0
    catCounts.value = out
    catCountNone.value = Number(r.none) || 0
  } catch { /* 计数失败不影响列表（选项降级 0） */ }
}

/* ---------- 笔记分组（手机应用式：分组卡与笔记卡同尺寸混排） ---------- */
const groups = ref<GroupVO[]>([])
// 「显示分组」在 设置→常规（uiPrefs 共享响应式）；关闭时退出组内视图
const activeGroupId = ref<number | null>(null)
const groupDialogVisible = ref(false)
const newGroupName = ref('')
// #22② 分组管理弹窗拖边调尺寸（声明在其后，单独挂 watch）
watch(groupDialogVisible, (v) => v && nextTick(() => groupRz.attach(groupDlgEl.value)))

const activeGroup = computed(() => groups.value.find((g) => g.id === activeGroupId.value) ?? null)

watch(
  () => uiPrefs.showGroups,
  (v) => {
    if (!v) closeGroup() // 不显示分组时退出组内视图
  },
)

// 「卡片显示难度」切回关时清掉在选难度（弹层难度列隐藏后不留隐身过滤态，URL/快照同步走 levelFilter watch）
watch(
  () => uiPrefs.showLevel,
  (v) => {
    if (!v) levelFilter.value = ''
  },
)

/** 工作台视图状态（排序/分组/状态筛选/平台筛选/分类筛选/搜索）同步进 URL：打开笔记返回后完整恢复 */
function syncQuery() {
  const q: Record<string, string> = {}
  // 频道模式不往 URL 写 sort（2026-12-07）：排序控件在频道模式隐藏、固定按创建时间，
  // 写进去只会让「回工作台」时带上一个用户没主动选的排序值，污染工作台偏好。
  if (!channelMode.value && sortBy.value !== 'custom') q.sort = sortBy.value
  if (activeGroupId.value) q.group = String(activeGroupId.value)
  if (statusFilter.value !== 'ALL') q.status = statusFilter.value
  // 频道模式平台筛选隐藏且固定全勾：永不写 platforms（残留值会让「不限平台」变成隐身过滤）
  if (!channelMode.value && platformFilter.value.length > 0 && platformFilter.value.length < PLATFORM_KEYS.length) {
    q.platforms = platformFilter.value.join(',') // 全勾/全不勾=不限平台，不进 URL
  }
  if (catFilter.value !== 'all') q.cat = String(catFilter.value)
  if (levelFilter.value) q.level = levelFilter.value
  if (langFilter.value) q.lang = langFilter.value
  if (searchQuery.value.trim()) q.q = searchQuery.value.trim()
  // 频道模式（2026-12-05-18）：channel/uid/name/platform 必须原样保留，
  // 否则任一筛选/搜索动作都会把频道身份从 URL 冲掉（变成「工作台只剩这个创作者的任务」的怪状态）
  if (channelMode.value) {
    q.channel = String(channelSubId.value)
    if (channelUid.value) q.uid = channelUid.value
    if (channelName.value) q.name = channelName.value
    if (channelPlatform.value) q.platform = channelPlatform.value
    // 2026-12-08「从哪进回哪」：back 也一起保留，否则任何筛选动作都会让「← 订阅」失去来源
    const b = readBack(route.query)
    if (b) q.back = b
  }
  router.replace({ query: q })
  saveWbState()
}

/** 会话快照落盘（2026-11-18 #1/#2）：控件状态+滚动位置按标签页持久。
 * 与 URL 同口径（缺省项不存）；滚动监听只调本函数不碰路由，避免 replace 抖动。
 * ★2026-12-08：写到「本实例归属的桶」（ownedChannelSubId）——频道页写该频道的桶、
 *   工作台写通用快照。**不能用 channelMode/channelSubId 现算**：模式/频道切换的 watch 回调里
 *   route 已是新值，现算会把「离开前那一套筛选」写进目标桶（实测：工作台的「全部」覆盖掉
 *   频道 A 的「已完成」，回来时筛选丢失）。 */
function saveWbState() {
  if (ownedChannelSubId) {
    saveChannelSnapshot(ownedChannelSubId, {
      status: statusFilter.value !== 'ALL' ? statusFilter.value : undefined,
      cat: catFilter.value !== 'all' ? String(catFilter.value) : undefined,
      level: levelFilter.value || undefined,
      lang: langFilter.value || undefined,
      q: searchQuery.value.trim() || undefined,
      // 频道模式平台筛选隐藏且固定全勾 → 永不落 platforms
      scrollY: lastScrollY > 0 ? lastScrollY : undefined,
    })
    return
  }
  saveWbSnapshot({
    status: statusFilter.value !== 'ALL' ? statusFilter.value : undefined,
    sort: sortBy.value !== 'custom' ? sortBy.value : undefined,
    cat: catFilter.value !== 'all' ? String(catFilter.value) : undefined,
    level: levelFilter.value || undefined,
    lang: langFilter.value || undefined,
    q: searchQuery.value.trim() || undefined,
    platforms:
      platformFilter.value.length > 0 && platformFilter.value.length < PLATFORM_KEYS.length
        ? platformFilter.value.join(',')
        : undefined,
    group: activeGroupId.value ? String(activeGroupId.value) : undefined,
    tpl: templateId.value !== 0 ? templateId.value : undefined,
    scrollY: lastScrollY > 0 ? lastScrollY : undefined,
  })
}

watch([sortBy, statusFilter, catFilter, levelFilter, langFilter, activeGroupId, searchQuery, () => platformFilter.value.join(','), templateId], syncQuery)
// 分类下拉计数（#48）：只随状态/平台/归档档位变化重算，不随分类选择归零
watch([statusFilter, () => platformFilter.value.join(','), () => uiPrefs.showArchived, () => uiPrefs.showSubscribedTasks], () => { void loadCategoryCounts() })
// 搜索只在本地过滤（列表已全量加载），切换搜索不再拉取

/** 设置「显示筛选器」关（默认）→ 筛选项回落默认值（2026-12-08）：
 *  否则控件看不见、列表却仍被 URL/快照里的旧筛选过滤，用户会以为「任务少了」而找不到原因。
 *  只重置筛选项（状态/分类/难度/语言/平台），**不动搜索词**——搜索框仍显示且可用。 */
watch(
  () => uiPrefs.showFilters,
  (on) => {
    if (on) return
    statusFilter.value = 'ALL'
    catFilter.value = 'all'
    levelFilter.value = ''
    langFilter.value = ''
    durFilter.value = ''
    platformFilter.value = [...PLATFORM_KEYS]
  },
  { immediate: true },
)

/** 恢复滚动位置（2026-11-18 #1）：渐进渲染内容高度分块到位，rAF 反复贴直到贴满或超时（~2s） */
function restoreWbScroll() {
  if (pendingScrollY <= 0) return
  let tries = 0
  const step = () => {
    const el = pageScrollEl.value
    if (!el || pendingScrollY <= 0) return
    el.scrollTop = pendingScrollY
    if (el.scrollTop + 4 < pendingScrollY && tries++ < 120) {
      requestAnimationFrame(step)
      return
    }
    pendingScrollY = 0
    lastScrollY = Math.round(el.scrollTop)
  }
  nextTick(() => requestAnimationFrame(step))
}

/** 滚动位置跟踪：节流 400ms 更新 lastScrollY 并落快照（不经路由） */
let wbScrollTimer: number | undefined
function onWbScroll() {
  if (wbScrollTimer) return
  wbScrollTimer = window.setTimeout(() => {
    wbScrollTimer = undefined
    if (pageScrollEl.value) lastScrollY = Math.round(pageScrollEl.value.scrollTop)
    saveWbState()
  }, 400)
}

function openGroup(id: number) {
  disarm()
  activeGroupId.value = id // watch 统一同步 URL
}

function closeGroup() {
  disarm()
  // 嵌套分组：从子分组返回上一层（父分组）；顶级分组的上一层是工作台
  const parent = groups.value.find((g) => g.id === activeGroupId.value)?.parentId ?? null
  activeGroupId.value = parent
}

async function loadGroups() {
  try {
    groups.value = await listGroups()
    if (!groupTreeInitDone) {
      groupTreeInitDone = true
      expandedIds.value = new Set(groups.value.map((g) => g.id)) // 首次默认全部展开
    }
  } catch (e) {
    if (e instanceof Error && e.message) ElMessage.error(e.message)
  }
}

/* ---------- 新建分组（两步式）：选中树中分组作为父层 → 从对应层勾选至少一张卡片移入 ---------- */
/** 分组管理中选中的分组（新建的分组成为它的子分组）；null=未选中（建为顶级分组） */
const selectedManageGroupId = ref<number | null>(null)
const selectedManageGroup = computed(() => groups.value.find((g) => g.id === selectedManageGroupId.value) ?? null)
const newGroupPlaceholder = computed(() =>
  selectedManageGroup.value ? `新分组名称（建为「${selectedManageGroup.value.name}」的子分组）` : '新分组名称（建为顶级分组）',
)

/** 选中/取消选中分组行（点按钮和展开箭头不触发） */
function onSelectManageRow(g: GroupVO) {
  selectedManageGroupId.value = selectedManageGroupId.value === g.id ? null : g.id
}

/** 某一层的工作台卡片（分组卡+笔记卡，同工作台显隐与顺序：空组不出卡，状态/分类筛选生效） */
function cardsOfLayer(layerGroupId: number | null): CardItem[] {
  const items: CardItem[] = groups.value
    .filter((g) => (g.parentId ?? null) === layerGroupId && visibleCountOf(g.id) > 0)
    .map(toGroupItem)
  for (const t of shownTasks.value) {
    if ((t.groupId ?? null) === layerGroupId) items.push(toTaskItem(t))
  }
  return items.sort(cmpCard)
}

/** 卡片来源层：选中的分组；未选中则为当前工作台所在层（组页或主页顶层） */
const createSourceGroupId = computed(() => selectedManageGroupId.value ?? activeGroupId.value)

const managePickerVisible = ref(false)
const pickerCandidates = ref<CardItem[]>([])
const pickerChecked = ref<string[]>([])
const pickerSourceLabel = computed(() => {
  if (selectedManageGroup.value) return selectedManageGroup.value.name
  return activeGroup.value ? `分组「${activeGroup.value.name}」` : '工作台'
})

/** 第一步：校验名称与来源层卡片，有卡片可移入才进入勾选步骤 */
function onCreateGroupInline() {
  const name = newGroupName.value.trim()
  if (!name) return
  const source = cardsOfLayer(createSourceGroupId.value)
  if (!source.length) {
    ElMessage.warning(
      createSourceGroupId.value == null
        ? '当前没有可放入新分组的卡片（工作台为空或都被分组）'
        : `「${selectedManageGroup.value?.name}」内没有可放入新分组的卡片`,
    )
    return
  }
  pickerCandidates.value = source
  pickerChecked.value = []
  managePickerVisible.value = true
}

/** 第二步确认：建组（勾选的笔记一次移入）→ 勾选的分组挂为子分组 → 按勾选顺序落组内顺序 */
async function confirmManageCreate() {
  const name = newGroupName.value.trim()
  const picks = pickerCandidates.value.filter((c) => pickerChecked.value.includes(c.key))
  if (!name || !picks.length) return
  const parentGid = selectedManageGroupId.value
  try {
    const created = await createGroup(name, picks.filter((c) => c.type === 'task').map((c) => c.id), parentGid)
    const failedGroups: string[] = []
    for (const c of picks) {
      if (c.type === 'group') {
        try {
          await moveGroup(c.id, created.id)
        } catch {
          failedGroups.push(c.label)
        }
      }
    }
    // 组内顺序由后端 createGroup 的 taskIds 循环落（0..n-1），无需前端再保存
    // 无论子分组挂载是否全部成功都收尾弹窗并清空名称：旧实现中途失败后弹窗残留旧名，
    // 用户再点「创建」会建出同名重复分组
    if (failedGroups.length) {
      ElMessage.warning(`分组「${name}」已创建，但 ${failedGroups.length} 个子分组挂载失败：${failedGroups.join('、')}（可重新拖入）`)
    } else {
      ElMessage.success(`已创建分组「${name}」，${picks.length} 张卡片已移入`)
    }
    managePickerVisible.value = false
    newGroupName.value = ''
    const next = new Set(expandedIds.value)
    if (parentGid != null) next.add(parentGid)
    next.add(created.id)
    expandedIds.value = next
    await Promise.all([loadGroups(), refresh()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败')
  }
}

async function onRenameGroup(g: GroupVO) {
  const box = await ElMessageBox.prompt('修改分组名称', '重命名', {
    inputValue: g.name,
    inputPattern: /\S+/,
    inputErrorMessage: '名称不能为空',
    confirmButtonText: '保存',
    cancelButtonText: '取消',
  }).catch(() => null)
  if (!box) return
  const { value } = box
  try {
    await renameGroup(g.id, value.trim())
    await loadGroups()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '重命名失败')
  }
}

/** 递归收集分组自身 + 全部后代组 id（解散/真删的确认文案与关闭组页判断共用口径） */
function doomedGroupIds(g: GroupVO): number[] {
  const out = [g.id]
  const walk = (pid: number) => {
    for (const c of groups.value) {
      if ((c.parentId ?? null) === pid) {
        out.push(c.id)
        walk(c.id)
      }
    }
  }
  walk(g.id)
  return out
}

/** 分组内笔记总数（含子分组，按全量任务列表统计，含已归档） */
function noteCountWithin(g: GroupVO): number {
  const ids = new Set(doomedGroupIds(g))
  return tasks.value.filter((t) => t.groupId != null && ids.has(t.groupId)).length
}

/** 删除分组的公共执行体：解散（deleteTasks=false）= 笔记移出到上一层；真删 = 子分组与笔记一并永久删除 */
async function execGroupRemoval(g: GroupVO, deleteTasks: boolean) {
  try {
    const doomed = new Set(doomedGroupIds(g))
    await deleteGroup(g.id, deleteTasks || undefined)
    // 当前打开的组页若是被删组（或其后代）则回主页
    if (activeGroupId.value != null && doomed.has(activeGroupId.value)) closeGroup()
    ElMessage.success(deleteTasks ? '分组已删除' : '分组已解散')
    await Promise.all([loadGroups(), refresh()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : deleteTasks ? '删除失败' : '解散失败')
  }
}

/** 解散分组：组与子组删除，全部笔记移出到上一层（笔记本身不受影响） */
async function onDisbandGroup(g: GroupVO) {
  if (uiPrefs.groupDisbandConfirm) {
    try {
      const subCount = doomedGroupIds(g).length - 1
      const noteCount = noteCountWithin(g)
      const tip = subCount > 0
        ? `解散分组「${g.name}」？其中的 ${subCount} 个子分组将一并解散，${noteCount} 篇笔记（含子分组内）将移出到上一层，笔记本身不受影响。`
        : `解散分组「${g.name}」？组内 ${noteCount} 篇笔记将移出到上一层，笔记本身不受影响。`
      await ElMessageBox.confirm(tip, '解散分组', {
        type: 'warning',
        confirmButtonText: '解散',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
  }
  await execGroupRemoval(g, false)
}

/** 删除分组：组内全部子分组与笔记一并永久删除（不可恢复） */
async function onDeleteGroup(g: GroupVO) {
  if (uiPrefs.groupDeleteConfirm) {
    try {
      const subCount = doomedGroupIds(g).length - 1
      const noteCount = noteCountWithin(g)
      const tip = subCount > 0
        ? `删除分组「${g.name}」？其中的 ${subCount} 个子分组与 ${noteCount} 篇笔记（含子分组内）将一并永久删除，删除后不可恢复！`
        : `删除分组「${g.name}」？组内 ${noteCount} 篇笔记将一并永久删除，删除后不可恢复！`
      await ElMessageBox.confirm(tip, '删除分组', {
        type: 'error',
        confirmButtonText: '永久删除',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
  }
  await execGroupRemoval(g, true)
}

/** 自动命名：新建分组、新建分组2…（跳过已占用名） */
function autoGroupName(): string {
  const names = new Set(groups.value.map((g) => g.name))
  let name = '新建分组'
  for (let i = 2; names.has(name); i++) name = `新建分组${i}`
  return name
}

/* ---------- 分组管理：文件系统式树（子分组嵌套显示，可展开/收起） ---------- */
const expandedIds = ref<Set<number>>(new Set())
let groupTreeInitDone = false

function toggleExpand(id: number) {
  const s = new Set(expandedIds.value)
  if (s.has(id)) s.delete(id)
  else s.add(id)
  expandedIds.value = s
}

/** 树形行（深度优先）：父分组下缩进展示子分组，收起的分支不再下钻；同层按工作台中分组卡的顺序排列 */
const groupRows = computed(() => {
  const byParent = new Map<number | null, GroupVO[]>()
  for (const g of groups.value) {
    const key = g.parentId ?? null // 后端 NON_NULL 序列化省略 null，顶级组 parentId 是 undefined
    const arr = byParent.get(key)
    if (arr) arr.push(g)
    else byParent.set(key, [g])
  }
  // cmpCard 里分组卡在自定义/时间两种排序下同序：boardOrder 升序（未排的最前，同序号新建在前）
  for (const arr of byParent.values()) {
    arr.sort((a, b) => (a.boardOrder ?? -1) - (b.boardOrder ?? -1) || b.id - a.id)
  }
  const rows: { g: GroupVO; depth: number }[] = []
  const walk = (parent: number | null, depth: number) => {
    for (const g of byParent.get(parent) ?? []) {
      rows.push({ g, depth })
      if (expandedIds.value.has(g.id)) walk(g.id, depth + 1)
    }
  }
  walk(null, 0)
  return rows
})

/** 行内计数：直属子分组数 + 直属笔记数 */
function groupCountLabel(g: GroupVO): string {
  const subs = subGroupCountOf(g.id)
  return subs > 0 ? `${subs} 分组 · ${g.noteCount} 篇` : `${g.noteCount} 篇`
}

/* ---------- 工作台序列（混排：分组卡 + 未分组笔记卡） ---------- */
type CardItem = {
  key: string
  type: 'task' | 'group'
  id: number
  boardOrder: number | null
  label: string
  task?: TaskVO
}

/** 未分组笔记（主页显示）；组内笔记进入组页显示 */
const ungroupedTasks = computed(() => shownTasks.value.filter((t) => !t.groupId))
const groupTasks = computed(() =>
  activeGroupId.value == null ? [] : shownTasks.value.filter((t) => t.groupId === activeGroupId.value),
)

/** 所属分组名（全局搜索结果中给组内笔记标注出处） */
const groupNameOf = (t: TaskVO) => groups.value.find((g) => g.id === t.groupId)?.name

/** 当前筛选下每个分组的可见笔记（状态/分类/归档过滤后） */
const visibleNotesByGroup = computed(() => {
  const map = new Map<number, TaskVO[]>()
  for (const t of shownTasks.value) {
    if (t.groupId == null) continue
    const arr = map.get(t.groupId)
    if (arr) arr.push(t)
    else map.set(t.groupId, [t])
  }
  return map
})

/** 分组内总笔记数（递归含所有后代子分组）；只数直属笔记会导致中间层组被误判为空而整层隐藏 */
function visibleCountOf(groupId: number): number {
  let n = visibleNotesByGroup.value.get(groupId)?.length ?? 0
  for (const g of groups.value) {
    if (g.parentId === groupId) n += visibleCountOf(g.id)
  }
  return n
}

/** 下一层子分组数量 */
function subGroupCountOf(groupId: number): number {
  return groups.value.filter((g) => g.parentId === groupId).length
}

const toGroupItem = (g: GroupVO): CardItem => ({
  key: `g${g.id}`, type: 'group', id: g.id, boardOrder: g.boardOrder, label: g.name,
})

const toTaskItem = (t: TaskVO): CardItem => ({
  key: `t${t.id}`, type: 'task', id: t.id, boardOrder: t.boardOrder, label: t.title || '未命名笔记', task: t,
})

/** 显示分组且筛选后仍有笔记的分组才出组卡；不显示分组时组内笔记与未分组笔记一样平铺 */
const groupCardsVisible = computed(() =>
  // 频道模式不显示任何分组卡（分组是账号级的，没有创作者维度）
  channelMode.value
    ? []
    : uiPrefs.showGroups
      ? groups.value.filter((g) => g.parentId == null && visibleCountOf(g.id) > 0)
      : [],
)
const flatTasks = computed(() => (uiPrefs.showGroups && !channelMode.value ? ungroupedTasks.value : shownTasks.value))

function cmpCard(a: CardItem, b: CardItem): number {
  // 用 effectiveSortBy：频道模式固定走「按创建时间」分支（排序控件已隐藏，不可再切）
  if (effectiveSortBy.value === 'time') {
    // 按时间排序:分组卡固定排最前(组卡间保持自定义顺序),笔记按时间新在前
    if (a.type !== b.type) return a.type === 'group' ? -1 : 1
    if (a.type === 'group') {
      const oa = a.boardOrder ?? -1
      const ob = b.boardOrder ?? -1
      if (oa !== ob) return oa - ob
      return b.id - a.id
    }
    // ★2026-12-08：排序键跟随「卡片时间」设置（发布时间 / 创建时间），与卡片上显示的同一个值——
    //   否则会出现「卡片显示 11-01、顺序却按 12-07 排」的错位。publishedAt 缺失时 cardTime() 已回退 createdAt。
    // id 倒序做稳定 tie-breaker：同一时间的多张卡不会因排序不稳定而跳位
    return new Date(cardTime(b.task!)).getTime() - new Date(cardTime(a.task!)).getTime() || b.id - a.id
  }
  // 自定义排序
  const oa = a.boardOrder ?? -1
  const ob = b.boardOrder ?? -1
  if (oa !== ob) return oa - ob
  // 未排过序的：分组卡在前，同类型按新建在前（与列表「时间 desc」习惯一致）
  if (a.type !== b.type) return a.type === 'group' ? -1 : 1
  if (a.type === 'group') return b.id - a.id
  return new Date(cardTime(b.task!)).getTime() - new Date(cardTime(a.task!)).getTime()
}

/** 主页混排序列 */
const mainSequence = computed<CardItem[]>(() => {
  const items: CardItem[] = groupCardsVisible.value.map(toGroupItem)
  for (const t of flatTasks.value) items.push(toTaskItem(t))
  return items.sort(cmpCard)
})

/** 组内笔记序列 */
const groupSequence = computed<CardItem[]>(() => groupTasks.value.map(toTaskItem).sort(cmpCard))

/** 当前分组的子分组卡（组页内展示，像文件夹里再套文件夹）；按 cmpCard 排序使其可拖动调序 */
const subGroupCards = computed<CardItem[]>(() =>
  activeGroupId.value == null
    ? []
    : groups.value
        .filter((g) => g.parentId === activeGroupId.value && visibleCountOf(g.id) > 0)
        .map(toGroupItem)
        .sort((a, b) => cmpCard(a, b)),
)

/** 分组及所有后代分组的 id 集合（组页内搜索递归找组内笔记用） */
function groupWithDescendantIds(rootId: number): Set<number> {
  const ids = new Set<number>([rootId])
  let grew = true
  while (grew) {
    grew = false
    for (const g of groups.value) {
      if (g.parentId != null && ids.has(g.parentId) && !ids.has(g.id)) {
        ids.add(g.id)
        grew = true
      }
    }
  }
  return ids
}

/** 搜索结果：只搜笔记标题。主页=全局搜（组内笔记平铺并标注所属分组）；组页=当前分组及其所有后代子分组内递归搜。命中按相关度（前缀>包含>子序列）排序 */
const searchResultCards = computed<CardItem[]>(() => {
  const q = searchQuery.value
  const gid = activeGroupId.value
  const scopeIds = gid == null ? null : groupWithDescendantIds(gid)
  const pool =
    gid == null
      ? shownTasks.value
      : shownTasks.value.filter((t) => t.groupId != null && scopeIds!.has(t.groupId))
  return pool
    .map((t) => ({ it: toTaskItem(t), score: fuzzyScore(t.title || '未命名笔记', q) }))
    .filter((c) => c.score > 0)
    .sort((a, b) => b.score - a.score || cmpCard(a.it, b.it))
    .map((c) => c.it)
})

/* ---------- #13 三视图（2026-11-17）：列表 / 卡片 / 图文 ----------
 * 视图切换在筛选条最左（uiPrefs.workbenchView 持久化）；简洁模式仅作用于卡片视图（拍板口径）。
 * 分区视图（列表/图文）与卡片视图同一混排序列（数据模型同构）：分组卡只出分组卡（组内笔记进组才看）、
 * 分组按混排位置呈现；拖动=让位式纯排序（dragSeq/dropIdx，桌面图标式，见下方定义）。 */
const isSectionedView = computed(() => uiPrefs.workbenchView !== 'card')

/** 松手后的乐观顺序（2026-11-18 修「排序先回闪再变」）：拖动松手瞬间即按「ghost 位插入」的新序渲染，
 *  落库+refresh 返回前保持（否则拖动状态一清、服务端数据未到，会先闪回旧序再跳新序）；刷新完成即清空 */
const pendingOrder = ref<string[] | null>(null)

/** 拖拽引擎的目标序列：列表/图文与卡片视图数据模型同构（同一混排序列），共用 visibleCards（叠加乐观顺序） */
const activeCards = computed<CardItem[]>(() => {
  const base = visibleCards.value
  const po = pendingOrder.value
  if (!po) return base
  const map = new Map(base.map((c) => [c.key, c]))
  const out: CardItem[] = []
  for (const k of po) {
    const c = map.get(k)
    if (c) {
      out.push(c)
      map.delete(k)
    }
  }
  for (const c of base) if (map.has(c.key)) out.push(c) // 未在乐观序列里的（新出现）保持原序追加
  return out
})

/** 当前视图卡片（搜索中=搜索结果；主页=混排；组页=子分组卡+组内笔记按 cmpCard 混排一张序列，交互与主页一致） */
const visibleCards = computed(() => {
  if (searching.value) return searchResultCards.value
  if (activeGroupId.value == null) return mainSequence.value
  return [...subGroupCards.value, ...groupSequence.value].sort(cmpCard)
})

/** 全量列表可达 2000 条卡片，首屏渐进渲染摊薄挂载开销。
 *  首屏 40 张（比原 120 快约 3 倍出首屏）+ 每 120ms 补 80 张：取消分组的平铺视图（165+ 张笔记卡）
 *  也能亚秒级铺满，且不会像一次挂全量那样阻塞点击。 */
const { limit: gridLimitProgressive } = useProgressiveList(computed(() => visibleCards.value.length), 80, 40)
/** 拖动中强制渲染全量：落点几何判定与序列索引必须覆盖全部卡片 */
const gridLimit = computed(() =>
  // 拖动中按 dragSeq 全长切片（2026-11-19）：让位序列比 visibleCards 多出 ghost+隐藏本体各一位，
  // 仍按 visibleCards.length 截会把序列尾的隐藏被拖卡截掉=元素再次被卸载、触摸流又断（手机端冻结复发）
  armedKey.value || draggingKey.value ? dragSeq.value.length : gridLimitProgressive.value,
)

/** 搜索命中笔记数（搜索结果只含笔记卡） */
const searchMatchNotes = computed(() => visibleCards.value.length)

/** 拖拽落位（意图）：前端只传「把哪张卡移到第几格」，服务端事务内重读整层、稠密落库，前端刷新取回真实棋盘 */
/** 拖拽落位（意图）：把卡片插到「第 index 位」处相邻的锚点卡旁边。
 *
 * ★2026-12-08 重构：不再把 index 直接发给服务端。
 * 原因：前端可见序列受筛选影响（状态/平台/难度/时长/可商用/归档/订阅作者），
 * 服务端规范序列是全量未过滤集合——实测同一用户前端可见 10 张未分组卡、服务端 23 张，
 * 传 index=3 会落到另一张卡旁边，表现为「拖到 A 位置却落到 B / 顺序整体乱套」。
 * 改为从**当前渲染序列**里取插入位左右两张卡作为锚点（before/after），
 * 服务端在自己的序列里找锚点插入 —— 两边可见性不同也不会错位。
 *
 * @param index 基于 `base`（默认 activeCards）的插入位，口径 = 移除被拖卡后的序列下标
 * @param base  计算锚点用的序列（组页拖拽传组页自己的序列）
 */
async function moveCardTo(
  layerGroupId: number | null,
  type: 'task' | 'group',
  id: number,
  index: number,
  base?: CardItem[],
) {
  const seq = base ?? activeCards.value
  const selfKey = `${type === 'group' ? 'g' : 't'}${id}`
  // 计算锚点：移除自身后，index 位置「前一张」= anchor(before)，没有前一张就用后一张 anchor(after)
  const rest = seq.filter((c) => c.key !== selfKey)
  const i = Math.max(0, Math.min(index, rest.length))
  let anchor: { type: 'task' | 'group'; id: number } | null = null
  let side: 'before' | 'after' = 'after'
  if (i > 0) {
    const prev = rest[i - 1]
    anchor = { type: prev.type, id: prev.id }
    side = 'after' // 插到前一张卡的后面
  } else if (rest.length > 0) {
    const next = rest[0]
    anchor = { type: next.type, id: next.id }
    side = 'before' // 放最前 = 插到第一张卡前面
  }
  try {
    await moveBoardCard(layerGroupId, type, id, anchor, side)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存顺序失败')
  }
  await Promise.all([refresh(), loadGroups()])
}

/** 时间排序下的组卡重排落库（意图）：组卡新序由服务端合并进规范混排序列的组卡槽位（槽位保留、笔记卡不动） */
async function applyGroupOrderMerged(layerGroupId: number | null, orderedIds: number[]) {
  try {
    await saveBoardGroupOrder(layerGroupId, orderedIds)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存顺序失败')
  }
  await Promise.all([refresh(), loadGroups()])
}

/* ---------- 长按拖动：长按卡片约半秒进入拖动（桌面/触屏一致），拖到卡片上建组/入组，空白处排序 ---------- */
const LONG_PRESS_MS = 500
/* 手机端（≤768px）拖动提示用短文案：拖动的卡片克隆已跟随手指，提示里不重复长标题（isNarrow 来自 useDevice） */
const armedKey = ref<string | null>(null)
const armedLabel = ref('')
const draggingKey = ref<string | null>(null)
const dropTargetKey = ref<string | null>(null)
const overGroupBar = ref(false)
const gridEl = ref<HTMLElement | null>(null)

interface DragState {
  key: string
  type: 'task' | 'group'
  id: number
  el: HTMLElement
  clone: HTMLElement
  startX: number
  startY: number
  lastX: number
  lastY: number
  view: 'main' | 'group'
  /** 触屏起手的拖动：指针流被系统长按/滚动接管取消时由触摸事件流继续驱动 */
  touch: boolean
}
let drag: DragState | null = null
/** 拖动中视口边缘自动滚动 */
const EDGE_ZONE = 64
const EDGE_MAX_SPEED = 16
let autoScrollTimer: number | undefined
/** 按压中（等待长按计时）的卡片；touch=触屏按压（简洁模式下长按松手=弹菜单而非拖动） */
let press: { item: CardItem; el: HTMLElement; x: number; y: number; touch: boolean } | null = null
let pressTimer: number | null = null
/** 长按到点后的「悬而未决」态（仅简洁模式+触屏）：松手=打开操作菜单，移动=转入拖动排序。
 *  ref：提示条按此状态显示「已就绪可拖动」文案（此前悬而未决态无任何视觉反馈，用户不知道长按后能拖） */
const pressMenuPending = ref(false)

function disarm() {
  armedKey.value = null
}

/** Esc 取消进行中的拖拽：清理克隆与监听但不落库（旧实现只清 armedKey，拖拽照常在松手时提交） */
function cancelDrag() {
  if (!drag) return
  dragEndedAt = Date.now()
  document.removeEventListener('pointermove', onDragMove)
  document.removeEventListener('pointerup', onDragUp)
  document.removeEventListener('pointercancel', onDragPointerCancel)
  document.removeEventListener('touchmove', onDragTouchMove)
  document.removeEventListener('touchend', onDragTouchEnd)
  document.removeEventListener('touchcancel', onDragTouchCancel)
  stopAutoScroll()
  clearDragStyle()
  drag = null
  dropTargetKey.value = null
  dropIdx.value = null
  dragGhostSize.value = null
  overGroupBar.value = false
  armedKey.value = null
}

function isInteractive(t: EventTarget | null): boolean {
  return !!(t instanceof Element && t.closest('button, a, input, textarea, .el-dropdown, .el-checkbox, .el-progress'))
}

/** 按下卡片：批量模式不进入拖动/长按（点击=勾选）；已处于拖动模式则立即拖动，否则启动长按计时（移动超 10px 视为滚动，取消） */
function onCardPointerDown(e: PointerEvent, item: CardItem) {
  if (batchMode.value) return // 点击交给 onCardActivate 勾选，右键无菜单
  if (e.button !== 0) return // 右键留给卡片菜单（两种模式都可用），不进入长按/拖动流程
  if (isInteractive(e.target) || press) return
  if (searching.value) return // 搜索中禁用拖动：对过滤后的子序列落库会打乱整体顺序
  // 取消分组（uiPrefs.showGroups=false）的平铺视图：全部笔记平铺成一条长列表，
  // 拖动排序/拖到卡片上建组语义都不成立 → 一律禁用拖动（2026-12-05 用户需求 1）
  if (!uiPrefs.showGroups) return
  // 频道模式（2026-12-05-18）：board_order 是分组卡与笔记卡共用的全局单一序号空间，
  // 这里只拿得到该创作者的子集，写回 index 会把工作台里的真实顺序算乱 → 禁用拖动
  if (!canDragSort.value) return
  // 按创建时间排序下笔记卡顺序固定,不可拖动(分组卡仍可拖动调整分组间顺序)
  if (item.type === 'task' && sortBy.value === 'time') return
  if (armedKey.value === item.key) {
    beginDrag(e.currentTarget as HTMLElement, item, e.clientX, e.clientY, e.pointerType === 'touch')
    e.preventDefault()
    return
  }
  press = { item, el: e.currentTarget as HTMLElement, x: e.clientX, y: e.clientY, touch: e.pointerType === 'touch' }
  pressTimer = window.setTimeout(fireLongPress, LONG_PRESS_MS)
  document.addEventListener('pointermove', onPressMove)
  document.addEventListener('pointerup', onPressEnd)
  document.addEventListener('pointercancel', onPressPointerCancel)
  if (press.touch) {
    // 触摸流兜底：Android 长按接管（原生 contextmenu/滚动领取）会 pointercancel 掐断指针流，
    // 触摸事件流不受影响——按压/拖动的后续驱动由触摸监听续命（真机反馈「提示条出现但拖不动」）
    document.addEventListener('touchmove', onPressTouchMove, { passive: false })
    document.addEventListener('touchend', onPressTouchEnd)
    document.addEventListener('touchcancel', onPressTouchCancel)
  }
  e.preventDefault() // 阻止长按触发的文字选择起点
}

function onPressMove(e: PointerEvent) {
  if (!press) return
  const dx = e.clientX - press.x
  const dy = e.clientY - press.y
  if (Math.hypot(dx, dy) > 12) { // 12px：手指抖动余量（触屏长按易偏移），桌面鼠标不受影响
    if (pressMenuPending.value && press) {
      // 长按后移动：转入拖动排序（菜单不弹），从当前位置开始拖
      const { item, el, touch } = press
      e.preventDefault()
      cancelPress()
      armedKey.value = item.key
      armedLabel.value = item.label
      beginDrag(el, item, e.clientX, e.clientY, touch)
      return
    }
    cancelPress()
    return
  }
  // 悬而未决态不校准原点：阈值必须按「按下点」累计位移——逐事件校准会让慢速拖动永远跨不过
  // 阈值（真机反馈「要先快速滑一下才能拖动」），只有未武装阶段才按抖动余量校准起点
  if (!pressMenuPending.value) {
    press.x = e.clientX
    press.y = e.clientY
  }
}

function onPressEnd(e: PointerEvent) {
  if (pressMenuPending.value && press) {
    // 简洁模式触屏长按松手：打开卡片操作菜单（拖动排序见 onPressMove 分流）
    const item = press.item
    const { clientX, clientY } = e
    cancelPress()
    openCtxMenuAt(item, clientX, clientY)
    return
  }
  cancelPress()
}

function cancelPress() {
  pressMenuPending.value = false
  if (pressTimer != null) {
    window.clearTimeout(pressTimer)
    pressTimer = null
  }
  press = null
  document.removeEventListener('pointermove', onPressMove)
  document.removeEventListener('pointerup', onPressEnd)
  document.removeEventListener('pointercancel', onPressPointerCancel)
  document.removeEventListener('touchmove', onPressTouchMove)
  document.removeEventListener('touchend', onPressTouchEnd)
  document.removeEventListener('touchcancel', onPressTouchCancel)
}

/** 指针流被系统长按/滚动接管取消：绝不当松手处理（旧实现绑在 onPressEnd 上，
 *  真机 Android 长按 ≈500ms 被系统接管 → 误当松手弹菜单 + 掐断拖动链）。
 *  悬而未决态保留 press 与 armed，由 pointerdown 时挂上的触摸流监听继续驱动 */
function onPressPointerCancel() {
  if (!press) return
  document.removeEventListener('pointermove', onPressMove)
  document.removeEventListener('pointerup', onPressEnd)
  document.removeEventListener('pointercancel', onPressPointerCancel)
  if (!pressMenuPending.value) cancelPress() // 未到长按阈值（滚动意图）：整个按压作废
}

function onPressTouchMove(e: TouchEvent) {
  if (!press) return
  const t = e.touches[0]
  if (!t) return
  const dx = t.clientX - press.x
  const dy = t.clientY - press.y
  if (Math.hypot(dx, dy) > 12) {
    if (pressMenuPending.value && press) {
      // 长按后移动：转入拖动排序（与 onPressMove 悬未决分支同款）；过渡这一拍也要 preventDefault
      // 压住滚动领取（随后的拖动由 onDragTouchMove 逐拍 preventDefault）
      const { item, el } = press
      if (e.cancelable) e.preventDefault()
      cancelPress()
      armedKey.value = item.key
      armedLabel.value = item.label
      beginDrag(el, item, t.clientX, t.clientY, true)
      return
    }
    cancelPress()
    return
  }
  // 悬而未决态不校准原点（同 onPressMove：按按下点累计位移，慢速拖动也能跨过阈值）
  if (!pressMenuPending.value) {
    press.x = t.clientX
    press.y = t.clientY
  }
  if (e.cancelable) e.preventDefault() // 悬而未决/长按后移动不吃滚动（与全局 onTouchMove 同守卫）
}

function onPressTouchEnd(e: TouchEvent) {
  if (!press) return
  if (pressMenuPending.value && press) {
    // 简洁模式触屏长按松手：打开卡片操作菜单（与 onPressEnd 同款）
    const item = press.item
    const t = e.changedTouches[0]
    cancelPress()
    openCtxMenuAt(item, t?.clientX ?? 0, t?.clientY ?? 0)
    return
  }
  cancelPress()
}

function onPressTouchCancel() {
  cancelPress() // 系统级接管（来电等）：指针与触摸流都终止，只能整体取消
}

/** 长按到点：桌面=立即进入拖动模式；简洁模式+触屏=悬而未决（松手弹操作菜单 / 移动转拖动） */
function fireLongPress() {
  pressTimer = null
  if (!press) return
  const { item, el, x, y, touch } = press
  if (uiPrefs.compact && touch) {
    pressMenuPending.value = true // press 与监听保持，交由 onPressMove/onPressEnd 分流
    // 悬而未决即武装卡片（浮起+提示条）：用户立刻看到「已进入拖动模式」，松手才弹菜单、移动即拖动
    armedKey.value = item.key
    armedLabel.value = item.label
    return
  }
  cancelPress()
  armedKey.value = item.key
  armedLabel.value = item.label
  beginDrag(el, item, x, y, touch)
}

function beginDrag(el: HTMLElement, item: CardItem, x: number, y: number, fromTouch = false) {
  // 本体留在网格占位（半透明），用 fixed 克隆跟随指针——fixed 不产生滚动溢出，
  // 拖到页面边缘自动滚动时也无需坐标补偿
  const rect = el.getBoundingClientRect()
  const clone = el.cloneNode(true) as HTMLElement
  clone.classList.remove('drag-source', 'drag-armed')
  clone.classList.add('drag-clone')
  clone.style.width = `${rect.width}px`
  clone.style.left = `${rect.left}px`
  clone.style.top = `${rect.top}px`
  document.body.appendChild(clone)
  draggingKey.value = item.key
  dragGhostSize.value = { w: Math.round(rect.width), h: Math.round(rect.height) }
  drag = {
    key: item.key, type: item.type, id: item.id, el, clone,
    startX: x, startY: y, lastX: x, lastY: y,
    view: activeGroupId.value == null ? 'main' : 'group',
    touch: fromTouch,
  }
  document.addEventListener('pointermove', onDragMove)
  document.addEventListener('pointerup', onDragUp)
  document.addEventListener('pointercancel', onDragPointerCancel)
  if (fromTouch) {
    document.addEventListener('touchmove', onDragTouchMove, { passive: false })
    document.addEventListener('touchend', onDragTouchEnd)
    document.addEventListener('touchcancel', onDragTouchCancel)
  }
}

/** 拖动中指针流被取消：触屏起手的拖动由触摸流继续驱动，不当作松手落库 */
function onDragPointerCancel() {
  if (drag?.touch) return
  onDragUp()
}

function onDragTouchMove(e: TouchEvent) {
  if (!drag) return
  const t = e.touches[0]
  if (!t) return
  drag.lastX = t.clientX
  drag.lastY = t.clientY
  drag.clone.style.transform = `translate(${t.clientX - drag.startX}px, ${t.clientY - drag.startY}px)`
  updateDropTarget(t.clientX, t.clientY)
  startAutoScroll()
  if (e.cancelable) e.preventDefault()
}

function onDragTouchEnd(e: TouchEvent) {
  if (e.touches.length > 0) return
  onDragUp()
}

function onDragTouchCancel() {
  if (drag) cancelDrag() // 系统级接管：不落库取消
}

function onDragMove(ev: PointerEvent) {
  if (!drag) return
  drag.lastX = ev.clientX
  drag.lastY = ev.clientY
  drag.clone.style.transform = `translate(${ev.clientX - drag.startX}px, ${ev.clientY - drag.startY}px)`
  updateDropTarget(ev.clientX, ev.clientY)
  startAutoScroll()
}

/** 分区视图「卡中部=分组目标」判定（2026-11-18 用户二轮反馈：拖到卡片上方仍要能移入分组/新建分组）：
 *  列表行=行高中部（纵向 32%~68%）；图文卡=横纵中部（x 32%~68% 且 y 15%~85%）。
 *  卡边缘带与卡间空隙/空白=让位排序区（ghost 插入），两区不重叠、视觉各自高亮 */
function isGroupDropZone(el: HTMLElement, x: number, y: number): boolean {
  const r = el.getBoundingClientRect()
  if (!r.height || !r.width) return false
  const rx = (x - r.left) / r.width
  const ry = (y - r.top) / r.height
  if (el.classList.contains('list-row')) return ry > 0.32 && ry < 0.68
  return rx > 0.32 && rx < 0.68 && ry > 0.15 && ry < 0.85
}

function updateDropTarget(x: number, y: number) {
  const under = document.elementFromPoint(x, y)
  overGroupBar.value = !!(under && under.closest('.group-back-bar'))
  const hit = (under && under.closest('.task-card:not(.drag-clone)')) as HTMLElement | null
  // 三视图统一（2026-11-18）：卡片视图也走让位式——卡中部=分组目标（高亮该卡、不出 ghost）；
  // 边缘带/空隙/空白=让位排序（出 ghost、不高亮卡）
  const makeWayDrag = !!drag && !searching.value && sortBy.value === 'custom'
  if (makeWayDrag) {
    const groupZone = !!hit && !overGroupBar.value && isGroupDropZone(hit, x, y)
    dropTargetKey.value = groupZone ? (hit!.dataset.key ?? null) : null
    dropIdx.value = overGroupBar.value || groupZone ? null : dropIndexAt(x, y)
    return
  }
  dropTargetKey.value = overGroupBar.value ? null : (hit?.dataset.key ?? null)
  dropIdx.value = null
}

/** 指针贴近视口上/下边缘时页面自动滚动（滚到头自然停住） */
function startAutoScroll() {
  if (autoScrollTimer) return
  autoScrollTimer = window.setInterval(() => {
    if (!drag) {
      stopAutoScroll()
      return
    }
    const vh = window.innerHeight
    let dy = 0
    if (drag.lastY < EDGE_ZONE) {
      dy = -Math.ceil((1 - drag.lastY / EDGE_ZONE) * EDGE_MAX_SPEED)
    } else if (drag.lastY > vh - EDGE_ZONE) {
      dy = Math.ceil((1 - (vh - drag.lastY) / EDGE_ZONE) * EDGE_MAX_SPEED)
    }
    if (dy !== 0) {
      pageScrollEl.value?.scrollBy(0, dy)
      updateDropTarget(drag.lastX, drag.lastY)
    }
  }, 16)
}

function stopAutoScroll() {
  if (autoScrollTimer) {
    window.clearInterval(autoScrollTimer)
    autoScrollTimer = undefined
  }
}

function clearDragStyle() {
  if (!drag) return
  draggingKey.value = null
  drag.clone.remove()
}

async function onDragUp() {
  document.removeEventListener('pointermove', onDragMove)
  document.removeEventListener('pointerup', onDragUp)
  document.removeEventListener('pointercancel', onDragPointerCancel)
  document.removeEventListener('touchmove', onDragTouchMove)
  document.removeEventListener('touchend', onDragTouchEnd)
  document.removeEventListener('touchcancel', onDragTouchCancel)
  stopAutoScroll()
  dragEndedAt = Date.now() // 简洁模式：拖动松手后浏览器仍会在卡片派发 click，短暂窗口内忽略防误打开
  const d = drag
  const targetKey = dropTargetKey.value
  const toBar = overGroupBar.value
  // 空白落点用指针最后位置（本体留在原位占位，不能再用本体坐标）
  const dropX = d?.lastX ?? 0
  const dropY = d?.lastY ?? 0
  clearDragStyle()
  drag = null
  dropTargetKey.value = null
  dropIdx.value = null
  dragGhostSize.value = null
  overGroupBar.value = false
  disarm() // 松开即完成放置
  if (!d) return

  const target = targetKey ? activeCards.value.find((it) => it.key === targetKey) : undefined

  // 移出分组（拖到顶部返回条）：分区视图与卡片视图同路径（2026-11-18 修正：此前分区分支提前 return 导致组页拖返回条失效）
  if (toBar && d.view === 'group') {
    if (d.type === 'group') {
      const to = activeGroup.value?.parentId ?? null
      await moveGroupCard(d.id, to)
      await placeBeforeGroupCard('group', d.id)
    } else {
      await moveOutOfGroup(d.id) // 服务端 setTaskGroup 落上一层/工作台最前
    }
    return
  }

  // 三视图自定义排序（2026-11-18）：卡中部落点=分组操作（移入分组/新建分组/挂子分组），
  // 边缘带/空隙/空白=让位排序（ghost 位置落库）；dropTargetKey 只在分组区被设置，故 target 非空即分组意图
  if (!searching.value && sortBy.value === 'custom') {
    if (target) {
      if (target.key === d.key) return
      if (target.type === 'group' && d.type === 'task') {
        await moveIntoGroup(d.id, target.id)
      } else if (target.type === 'task' && d.type === 'task') {
        await mergeIntoNewGroup(d.id, target.id)
      } else if (target.type === 'group' && d.type === 'group') {
        await moveGroupCard(d.id, target.id)
      }
      return // 组卡拖到任务行=取消（与卡片视图一致）
    }
    const idx = Math.max(0, Math.min(dropIdx.value ?? dropIndexAt(dropX, dropY), activeCards.value.length - 1))
    // 乐观顺序：不含被拖卡的原序在 idx 处插回被拖卡 —— 松手瞬间就是最终序，等落库/刷新期间不回闪
    const rest = activeCards.value.filter((c) => c.key !== d.key)
    const keys = rest.map((c) => c.key)
    keys.splice(Math.min(idx, keys.length), 0, d.key)
    pendingOrder.value = keys
    try {
      await moveCardTo(activeGroupId.value, d.type, d.id, idx, activeCards.value)
    } finally {
      pendingOrder.value = null
    }
    return
  }

  if (d.view === 'main') {
    if (!target) {
      if (sortBy.value === 'time') {
        // 按创建时间排序:仅重排分组卡(固定在笔记卡前面),不动笔记顺序
        const ordered = [...groupCardsVisible.value].sort((a, b) => cmpCard(toGroupItem(a), toGroupItem(b)))
        const ids = ordered.filter((g) => g.id !== d.id).map((g) => g.id)
        const idx = Math.min(dropIndexAt(dropX, dropY), ids.length)
        ids.splice(idx, 0, d.id)
        await applyGroupOrderMerged(null, ids)
        return
      }
      // 空白处松开：按落点调整主页混排顺序（意图落位：服务端重读整层稠密落库）
      // 锚点基准用 mainSequence（主页混排序列，与当前可见卡一致）
      const idx = Math.min(dropIndexAt(dropX, dropY), mainSequence.value.length - 1)
      await moveCardTo(null, d.type, d.id, idx, mainSequence.value)
      return
    }
    if (target.key === d.key) return
    if (target.type === 'task' && d.type === 'task' && d.id !== target.id) {
      await mergeIntoNewGroup(d.id, target.id) // 笔记拖到笔记上 → 合并建组（卡片/图文视图；列表/图文已在上面的让位分支处理）
    } else if (target.type === 'group' && d.type === 'task') {
      await moveIntoGroup(d.id, target.id) // 笔记拖到分组卡上 → 移入分组
    } else if (target.type === 'group' && d.type === 'group' && d.id !== target.id) {
      await moveGroupCard(d.id, target.id) // 分组卡拖到分组卡上 → 挂为它的子分组
    }
    // 其余（分组卡拖到笔记上等）不做处理，视为取消
    return
  }

  // 组内视图
  if (toBar) {
    if (d.type === 'group') {
      // 子分组卡拖到顶部返回条 → 上移一层：挂到当前打开分组的父层（与它的原父分组同层）
      const to = activeGroup.value?.parentId ?? null
      await moveGroupCard(d.id, to)
      await placeBeforeGroupCard('group', d.id) // 落位到上一层序列中当前分组卡之前
    } else {
      await moveOutOfGroup(d.id) // 笔记拖到顶部返回条 → 移到当前分组的上一层（与子分组卡一致）
    }
    return
  }
  // 组内笔记拖到笔记上 → 在当前分组内创建子分组并移入（组内继续分组）；列表视图行上=排序（同上）
  if (d.type === 'task' && target && target.type === 'task' && d.id !== target.id) {
    await mergeIntoNewGroup(d.id, target.id)
    return
  }
  // 组内笔记拖到子分组卡上 → 移入该子分组
  if (d.type === 'task' && target && target.type === 'group') {
    await moveIntoGroup(d.id, target.id)
    return
  }
  // 组内子分组卡拖到另一张子分组卡上 → 挂为它的子分组
  if (d.type === 'group' && target && target.type === 'group' && d.id !== target.id) {
    await moveGroupCard(d.id, target.id)
    return
  }
  // 空白处松开：调整组页混排顺序（子分组卡+组内笔记一张序列，交互与主页一致）
  if (!target) {
    if (sortBy.value === 'time') {
      // 按创建时间：笔记位置固定，仅重排子分组卡（组卡固定排笔记前，与主页一致）
      const ordered = subGroupCards.value
      const ids = ordered.filter((it) => it.key !== d.key).map((it) => it.id)
      const idx = Math.min(dropIndexAt(dropX, dropY), ids.length)
      ids.splice(idx, 0, d.id)
      await applyGroupOrderMerged(activeGroupId.value, ids)
      return
    }
    // 自定义排序：任意卡（笔记/子分组卡）落到混排序列的对应位置（意图落位）
    // 锚点基准用 visibleCards（组页=子分组卡+组内笔记的混排序列）
    const idx = Math.min(dropIndexAt(dropX, dropY), visibleCards.value.length - 1)
    await moveCardTo(activeGroupId.value, d.type, d.id, idx, visibleCards.value)
    return
  }
  if (d.type === 'group') return // 分组卡拖到笔记卡上等其他落点视为取消
}

/** 列表视图判定（2026-11-18）：行本体=排序区（不触发拖拽建组） */
const listMode = computed(() => uiPrefs.workbenchView === 'list')
/** 让位式排序插入位（2026-11-18 桌面图标式，列表/图文）：拖动中实时计算的 ghost 位置
 *  （=不含被拖卡的序列坐标，与服务端 moveBoardCard 的 index 同口径） */
const dropIdx = ref<number | null>(null)
/** ghost 占位精确尺寸（拖动起始时源卡 rect）：占位与源卡同尺寸，列表/网格底部高度不因拖动抖动 */
const dragGhostSize = ref<{ w: number; h: number } | null>(null)
/** 让位式排序渲染序列：拖动中被拖行/卡从序列移除（克隆跟随指针），按实时插入位放置 ghost 占位——
 *  其他卡片让位腾出空位、所见即所得，松手即插入 ghost 位置。仅列表/图文自定义排序启用；
 *  时间排序（任务不可拖）走原有路径；三视图统一启用（2026-11-18） */
/** 拖动中分组落点提示（列表/图文卡中部的分组区）：松手会做什么，实时显示 */
const dragGroupHint = computed(() => {
  if (!draggingKey.value || !dropTargetKey.value) return ''
  const src = activeCards.value.find((c) => c.key === draggingKey.value)
  const t2 = activeCards.value.find((c) => c.key === dropTargetKey.value)
  if (!src || !t2) return ''
  // 名称截断（2026-11-18 用户反馈「提示太长」）：只保留 10 字，超出省略
  const n = t2.label.length > 10 ? t2.label.slice(0, 10) + '…' : t2.label
  if (src.type === 'task' && t2.type === 'group') return `→ 移入「${n}」`
  if (src.type === 'task' && t2.type === 'task') return `→ 新建分组「${n}」`
  if (src.type === 'group' && t2.type === 'group') return `→ 挂为子分组「${n}」`
  return ''
})

const dragSeq = computed<(CardItem | null)[]>(() => {
  if (!draggingKey.value || dropIdx.value == null || sortBy.value !== 'custom') return activeCards.value
  const src = activeCards.value.find((c) => c.key === draggingKey.value)
  if (!src) return activeCards.value
  const seq: (CardItem | null)[] = activeCards.value.filter((c) => c.key !== draggingKey.value)
  const idx = Math.max(0, Math.min(dropIdx.value, seq.length))
  seq.splice(idx, 0, null)
  // 触摸流保命（2026-11-19 用户反馈手机端拖动一半卡死）：触摸事件整个手势恒以 touchstart 元素为目标，
  // 被拖卡若从序列移除=元素被 Vue 卸载 → 后续 touchmove/touchend 全派发到游离节点，document 监听收不到 →
  // 拖动冻结在半途、松手也不清理（桌面没事：pointermove 每拍重新命中测试）。故把被拖卡以隐藏形态留在
  // 序列尾：keyed 复用不卸载、触摸流全程存活；视觉由 .drag-src-gone 网格类接管，
  // dropIndexAt 按 key+.dragging 双排除、elementFromPoint 对 display:none 不命中。
  seq.push(src)
  return seq
})
/** 让位式拖动进行中（隐藏被拖卡本体用；时间排序/搜索态不隐藏） */
const dragSrcGone = computed(() => !!draggingKey.value && !searching.value && sortBy.value === 'custom')

/** 计算落点对应的插入位置（遍历当前网格中其他卡片的几何位置）。
 *  列表视图（单列密集行，2026-11-18）：行高中点判定——中点上方=插行前，下方=插行后（行间空隙天然归属相邻行）；
 *  网格卡（卡片/图文）：上缘外 6px 或左半=前，否则后 */
function dropIndexAt(cx: number, cy: number): number {
  if (!gridEl.value) return 0
  // 排除被拖卡本体（让位式首轮 dragSeq 未重渲时本体仍在 DOM）与 ghost 占位——
  // 返回序位口径恒为「不含被拖卡、不含 ghost 的序列」，与 dragSeq.splice / 服务端 moveBoardCard index 同口径
  // （ghost 不排除会偏一位：扫描序位含 ghost 而 splice 序列不含）；指针停在 ghost 区=命中的第一行在其后=序位稳定
  const cards = [...gridEl.value.querySelectorAll<HTMLElement>('.task-card:not(.dragging)')]
    .filter((el) => el.dataset.key !== draggingKey.value && !el.classList.contains('drag-ghost'))
  const isListGrid = !!gridEl.value.classList.contains('is-list')
  for (let i = 0; i < cards.length; i++) {
    const cr = cards[i].getBoundingClientRect()
    if (isListGrid) {
      if (cy < cr.top + cr.height / 2) return i
      continue
    }
    if (cy < cr.top - 6) return i
    if (cy <= cr.bottom + 6 && cx < cr.left + cr.width / 2) return i
  }
  return cards.length
}

async function mergeIntoNewGroup(taskA: number, taskB: number) {
  // #54（2026-12-04，默认关）：开=松手弹命名面板；取消=不建组（与批量分组同口径「先命名后创建」）
  // 2026-12-05 用户反馈：原实现预填「新建分组N」要手动删掉再输入 → 改为**输入框留空**，
  // 直接点「创建」用自动名（不阻塞、不必删文本）；填了就用填的。
  let name = autoGroupName()
  if (uiPrefs.dragGroupPrompt) {
    try {
      const r = await ElMessageBox.prompt('', '新建分组', {
        inputValue: '',
        inputPlaceholder: `留空则使用默认名「${name}」`,
        inputValidator: () => true, // 允许留空（留空=用自动名）
        confirmButtonText: '创建',
        cancelButtonText: '取消',
      })
      const typed = String(r.value ?? '').trim()
      if (typed) name = typed
    } catch {
      return // 取消/关闭 = 不建组，两卡原位不动
    }
  }
  try {
    // 主页拖拽建顶级组；组内拖拽在当前分组下建子分组
    await createGroup(name, [taskA, taskB], activeGroupId.value)
    ElMessage.success(activeGroupId.value == null ? `已创建分组「${name}」` : `已在分组内创建「${name}」`)
    await Promise.all([refresh(), loadGroups()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建分组失败')
  }
}

/** 移动分组：toParentId=null 移出到工作台顶层；=某分组 id 则挂为它的子分组 */
async function moveGroupCard(groupId: number, toParentId: number | null) {
  try {
    const g = groups.value.find((v) => v.id === groupId)
    await moveGroup(groupId, toParentId)
    if (toParentId == null) {
      ElMessage.success(g ? `分组「${g.name}」已移出到工作台` : '已移出到工作台')
    } else {
      const t = groups.value.find((v) => v.id === toParentId)
      if (activeGroupId.value === groupId) closeGroup() // 分组被移入别的分组后，当前页不再显示它
      ElMessage.success(g && t ? `分组「${g.name}」已移入「${t.name}」` : '已移动分组')
    }
    await Promise.all([refresh(), loadGroups()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}


async function moveIntoGroup(taskId: number, groupId: number) {
  try {
    const g = groups.value.find((v) => v.id === groupId)
    await setTaskGroup(taskId, groupId)
    ElMessage.success(g ? `已移入分组「${g.name}」` : '已移入分组')
    await Promise.all([refresh(), loadGroups()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

/** 拖出分组后的落位：把该项插入上一层序列中「当前分组卡」之前。
 *  上一层=当前分组的父层（null 即工作台主页），序列=该层子分组卡+直属笔记混排。 */
async function placeBeforeGroupCard(type: 'task' | 'group', id: number) {
  const fromGroupId = activeGroupId.value
  if (fromGroupId == null) return
  const parent = groups.value.find((g) => g.id === fromGroupId)?.parentId ?? null
  const items: CardItem[] = groups.value
    .filter((g) => (g.parentId ?? null) === parent)
    .map(toGroupItem)
  for (const t of tasks.value) {
    if ((t.groupId ?? null) === parent) {
      items.push({ key: `t${t.id}`, type: 'task', id: t.id, boardOrder: t.boardOrder, label: t.title || '未命名笔记', task: t })
    }
  }
  items.sort(cmpCard)
  const item: CardItem =
    type === 'group'
      ? { key: `g${id}`, type: 'group', id, boardOrder: null, label: '' }
      : { key: `t${id}`, type: 'task', id, boardOrder: null, label: '' }
  const seq = items.filter((it) => it.key !== item.key) // 拖出项已在上一层集合里（刚移入），先去重
  const xi = seq.findIndex((it) => it.key === `g${fromGroupId}`)
  if (sortBy.value === 'time') {
    // 按创建时间：笔记位置由 createdAt 决定，仅重排组卡顺序（与主页 time 拖拽同策略）
    const groupIds = seq.filter((it) => it.type === 'group').map((it) => it.id)
    await applyGroupOrderMerged(parent, groupIds)
    return
  }
  await moveCardTo(parent, type, id, xi < 0 ? seq.length : xi, seq)
}

/** 笔记拖到顶部返回条 → 移到当前分组的上一层（父分组；顶级分组的上一层是工作台） */
async function moveOutOfGroup(taskId: number) {
  const parent = activeGroup.value?.parentId ?? null
  try {
    await setTaskGroup(taskId, parent)
    const t = parent != null ? groups.value.find((v) => v.id === parent) : null
    ElMessage.success(t ? `已移到「${t.name}」` : '已移出到工作台')
    await Promise.all([refresh(), loadGroups()])
    await placeBeforeGroupCard('task', taskId) // 落位到上一层序列中当前分组卡之前
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    if (ctxMenu.visible || blankMenu.visible || blCtx.visible) {
      closeCtxMenu()
      closeBlankMenu()
      closeBlCtxMenu()
      return // 菜单开着先只关菜单（再按 Esc 才退出批量）
    }
    if (blBatchMode.value) {
      exitBlBatch()
      return
    }
    if (batchMode.value) {
      exitBatch()
      return
    }
    cancelDrag()
    disarm()
  }
}

/** 触屏拖动时阻止页面滚动（iOS Safari 必须用非 passive 的 touchmove preventDefault）；长按悬而未决期同样阻止（移动=拖动意图） */
function onTouchMove(e: TouchEvent) {
  if (drag || pressMenuPending.value) e.preventDefault()
}

/* ---------- SSE 实时进度（F9.2） ---------- */
/** 关注中的任务（有进度可看）：聚合 SSE 连接承载全部进度 */
const watching = new Set<number>()
let aggEs: EventSource | null = null
let pollTimer: number | undefined

function subscribe(task: TaskVO) {
  if (watching.has(task.id) || !PROCESSING_STATUSES.includes(task.status) || !auth.accessToken) return
  watching.add(task.id)
  openAgg()
}

/** 打开聚合进度连接（已开则复用）；断线关闭后由轮询兜底、下次 subscribe 重连（token 已续期） */
function openAgg() {
  if (aggEs || !auth.accessToken) return
  aggEs = openAllTaskEvents(auth.accessToken, onAggProgress, () => closeAgg())
}

function onAggProgress(taskId: number, status: string, progress: number, stepDetail: string | null) {
  const t = tasks.value.find((x) => x.id === taskId)
  if (t) {
    t.status = status as TaskVO['status']
    t.progress = progress
    t.stepDetail = stepDetail
    if (status === 'DONE' || status === 'FAILED') {
      watching.delete(taskId)
      if (watching.size === 0) closeAgg()
      if (status === 'DONE') ElMessage.success(`「${t.title || '任务'}」已完成`)
    }
  }
}

function closeAgg() {
  aggEs?.close()
  aggEs = null
}

function closeStream(id: number) {
  watching.delete(id)
  if (watching.size === 0) closeAgg()
}

function applyEvent(evt: TaskProgressEvent) {
  const t = tasks.value.find((x) => x.id === evt.taskId)
  if (!t) return
  t.status = evt.status
  t.progress = evt.progress
  t.stepDetail = evt.stepDetail
}

/** 单次请求条数（后端单页上限 100） */
const TASK_PAGE_SIZE = 100
/** 拉取页数上限（20 页 = 2000 条），超出截断并在计数处提示 */
const TASK_MAX_PAGES = 20
/** 任务数超过上限、列表只加载了前 N 条（分组计数/整组可见性也只覆盖已加载部分） */
const listTruncated = ref(false)

async function fetchTasksPage(pageNo: number, size: number) {
  const params: {
    status?: string
    categoryId?: number
    archived?: boolean
    page: number
    size: number
    authorId?: string
    excludeSubscribedCreators?: boolean
  } = {
    status: 'ALL',
    // 归档与未归档分开显示（用户明确语义）：关=仅未归档、开=仅归档（独立视图），切换后 refresh 即时生效
    archived: uiPrefs.showArchived,
    page: pageNo,
    size,
  }
  if (catFilter.value !== 'all') {
    params.categoryId = catFilter.value === 'none' ? -1 : (catFilter.value as number)
  }
  // 频道模式（2026-12-05-18）：只拉该创作者的任务
  if (channelMode.value && channelUid.value) {
    params.authorId = channelUid.value
  } else if (!uiPrefs.showSubscribedTasks) {
    // 2026-12-06 设置「工作台显示订阅创作者的任务」（默认关）：
    // 非频道模式下排除订阅创作者的任务。**纯显示过滤**——后端只是加 where 条件，
    // 任务的 group_id/category_id/archived/board_order 全不动，开关来回切不丢分组。
    // 频道模式不能加（那里已经限定单个创作者，再排除就空了）。
    params.excludeSubscribedCreators = true
  }
  return listTasks(params)
}

/** 按页拉全任务列表：分组计数、组页内容、拖拽落位与分组管理勾选列表都要求全量数据。
 *  只取最近一页（原 50 条）会让窗口外笔记所属的分组被判为空而整组隐藏——笔记较老的分组/子分组直接不显示。 */
async function fetchAllTasks() {
  const first = await fetchTasksPage(1, TASK_PAGE_SIZE)
  const records = [...first.records]
  const pages = Math.min(Math.ceil(first.total / TASK_PAGE_SIZE), TASK_MAX_PAGES)
  const rest = await Promise.all(
    Array.from({ length: pages - 1 }, (_, i) => fetchTasksPage(i + 2, TASK_PAGE_SIZE)),
  )
  for (const p of rest) records.push(...p.records)
  return { records, truncated: first.total > pages * TASK_PAGE_SIZE }
}

async function refresh() {
  try {
    // 分组必须与任务同步拉全：heal 按渲染序全量落库时若 groups 是旧列表（缺刚建的组卡，
    // 如另一页签/本页批量建组后），会把新组卡排除在序列外——新组卡保留后端写的 0 与既有卡撞号，
    // 其余卡片整体重排（「创建任务后卡片后移」跨页签版根因）
    // 频道模式不显示分组体系（分组是账号级的，没有创作者维度）→ 不拉分组、不做序号 heal
    const jobs: Promise<unknown>[] = [fetchAllTasks(), loadCategoryCounts()]
    if (!channelMode.value) jobs.push(loadGroups())
    const [{ records, truncated }] = (await Promise.all(jobs)).slice(0, 1) as [
      { records: TaskVO[]; truncated: boolean },
    ]
    tasks.value = records
    listTruncated.value = truncated
    tasks.value.forEach(subscribe)
  } catch (e) {
    if (e instanceof Error && e.message) ElMessage.error(e.message)
  }
}

/* ---------- 创建链接任务（F3 + 分享文本提取，支持多条批量） ---------- */
/** 受支持平台链接（视频号可识别但需先下载，见创建时的引导提示）；精选平台批量提取保留，其它域名走后端 generic 试探 */
const SUPPORTED_URL_RE =
  /bilibili\.com|b23\.tv|douyin\.com|iesdouyin|xiaohongshu\.com|xhslink\.com|xhslink\.cn|rednote\.com|youtube\.com|youtu\.be|weixin\.qq\.com\/sph|channels\.weixin\.qq\.com|weibo\.com|weibo\.cn|t\.cn\/|toutiao\.com|tiktok\.com|vimeo\.com|twitch\.tv|twitter\.com|(^|\/\/|\.)(x\.com\/)|instagram\.com|facebook\.com|fb\.watch/i
/** 单次批量创建上限（与本地媒体库单次引入 IMPORT_MAX=50 对齐） */
const MAX_BATCH_URLS = 50

/** 从任意文本中提取全部受支持链接（分享文本常为"标题 + 链接 + 推广语"混合，多条链接批量创建进同一分组） */
function extractUrlsFromText(raw: string): string[] {
  const out: string[] = []
  const push = (u: string) => {
    if (u && !out.includes(u) && out.length < MAX_BATCH_URLS) out.push(u)
  }
  const matches = (raw.match(/https?:\/\/[A-Za-z0-9\-._~:/?#[\]@!$&'()*+,;=%]+/g) ?? []).map((u) =>
    u.replace(/[),.;!?'"]+$/, ''),
  )
  // 仅保留受支持平台（分享文本里的广告/无关链接自动过滤）
  for (const u of matches) if (SUPPORTED_URL_RE.test(u)) push(u)
  // 无协议裸短链兜底（b23.tv/xxxx 分享文本中常不带协议）
  // b23.tv=真 .tv 短链；xhslink 实际域名 .com/.cn（旧正则误写 xhslink.tv 永不命中，2026-11-13 修）
  for (const m of raw.matchAll(/(?:^|[^\w./])((?:b23\.tv|xhslink\.(?:com|cn))\/[A-Za-z0-9\-._~%!$&'()*+,;=:@?#]+)/g)) {
    push('https://' + m[1].replace(/[),.;!?'"]+$/, ''))
  }
  if (out.length) return out
  // 全无命中时的旧兜底：整段是不带协议的裸链接（任意域名）→ 单条交给后端报明确的平台错误
  const bare = raw.match(
    /[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.(?:tv|com|cn|net|org|top|xyz)(?:\/[A-Za-z0-9\-._~%!$&'()*+,;=:@?#]*)?/,
  )
  if (bare) push('https://' + bare[0])
  else if (matches.length) push(matches[0])
  return out
}

/** 点击输入框：剪贴板里若已有链接则自动提取填入（标题/推广语等非链接字符被过滤，多条用空格分隔）。
 *  非安全上下文（如手机经局域网 IP 访问）或未授权时静默跳过，Ctrl+V 粘贴仍可用。 */
async function onUrlInputClick() {
  // 设置「点击链接输入框自动粘贴」关（2026-12-14，默认开）：点击只聚焦，不读剪贴板；手动粘贴不受影响
  if (!uiPrefs.autoPasteLink || !navigator.clipboard?.readText) return
  try {
    const urls = extractUrlsFromText(await navigator.clipboard.readText())
    const joined = urls.join(' ')
    if (!joined || urlInput.value.trim() === joined) return
    urlInput.value = joined
  } catch {
    /* 剪贴板读取被拒绝时忽略，不打扰用户 */
  }
}

/** 手动 Ctrl+V / 长按粘贴时同样只保留链接（多条保留多条），分享文本直接粘贴进来也变成纯链接 */
function onUrlInputPaste(e: ClipboardEvent) {
  const urls = extractUrlsFromText(e.clipboardData?.getData('text') ?? '')
  if (!urls.length) return
  e.preventDefault()
  urlInput.value = urls.join(' ')
}

/** #47（2026-12-05）：识别「创作者主页」链接——这类 URL 不是单个视频，走建任务会让 yt-dlp
 *  逐集下载互相覆盖（历史静默坑）。改为弹「订阅确认」，把用户导到订阅流程。
 *  返回 null=不是创作者主页，照常建任务。 */
function detectCreatorUrl(raw: string): { platform: string; uid: string; name?: string } | null {
  const s = raw.trim()
  // B站个人空间（带或不带 /video /dynamic 后缀）
  const b = s.match(/space\.bilibili\.com\/(\d+)/)
  if (b) return { platform: 'bilibili', uid: b[1] }
  // YouTube 频道页（/@handle 或 /channel/UC...）
  const ytCh = s.match(/youtube\.com\/channel\/(UC[\w-]+)/)
  if (ytCh) return { platform: 'youtube', uid: ytCh[1] }
  const ytAt = s.match(/youtube\.com\/(@[\w.-]+)/)
  if (ytAt) return { platform: 'youtube', uid: ytAt[1] }
  return null
}

/** 订阅确认弹窗状态（#47） */
const followDlg = reactive({ visible: false, platform: '', uid: '', backfill: 10 })

async function onCreate() {
  const raw = urlInput.value.trim()
  if (!raw) {
    ElMessage.warning('请粘贴视频链接或包含链接的分享文本')
    return
  }
  // #47：创作者主页链接 → 弹订阅确认（不再静默走建任务逐集覆盖）
  const creator = detectCreatorUrl(raw)
  if (creator) {
    followDlg.platform = creator.platform
    followDlg.uid = creator.uid
    followDlg.backfill = 10
    followDlg.visible = true
    return
  }
  const urls = extractUrlsFromText(raw)
  if (!urls.length) {
    ElMessage.error('未在输入中找到有效链接，请检查后重试')
    return
  }
  creating.value = true
  try {
    if (urls.length === 1) {
      // 组页内创建：任务直接归入当前分组
      const task = await createTask(urls[0], templateId.value, activeGroupId.value)
      ElMessage.success(task.title ? `任务已创建：${task.title}` : '任务已创建，开始处理')
    } else {
      await createMany(urls)
    }
    urlInput.value = ''
    // 序号已由后端创建时单行落库（顶层=层内最小-1 永远置顶 / 组内=组尾），
    // 刷新即得正确位置；不再按渲染序全量固化——层内序号有历史撞号时固化会把新任务焊死在中间（「创建后移」根因）
    await refresh()
  } catch (e) {
    const msg = e instanceof Error ? e.message : '创建失败'
    if (msg.includes('视频号')) {
      // 视频号引导文案较长，用弹窗展示（toast 3 秒读不完）
      ElMessageBox.alert(msg, '视频号链接', { confirmButtonText: '知道了' }).catch(() => {})
    } else {
      ElMessage.error(msg)
    }
  } finally {
    creating.value = false
  }
}

/** 订阅确认（#47）：用户确认后调用订阅接口，可顺带回填最近 N 条 */
const followSubmitting = ref(false)
async function confirmFollow(mode: 'only' | 'backfill') {
  followSubmitting.value = true
  try {
    const sub = await addFollowSub({
      platform: followDlg.platform,
      creatorUid: followDlg.uid,
      backfill: mode === 'backfill' ? followDlg.backfill : 0,
    })
    ElMessage.success(
      mode === 'backfill'
        ? `已订阅并回填最近 ${followDlg.backfill} 条，去「订阅」页查看`
        : '已订阅（存量视频不打扰，可在订阅页「回填」补历史）',
    )
    followDlg.visible = false
    urlInput.value = ''
    await refresh()
    router.push('/following')
    return sub
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '订阅失败')
  } finally {
    followSubmitting.value = false
  }
}

/** 批量创建：顶层=先建分组卡、任务逐条直接建进组内（后端按组尾递增落 board_order，
 *  组内顺序=创建顺序，中途刷新/打断也不乱）；组页内=直接进当前分组。
 *  串行逐条建（单条失败不阻断后续），每条成功即上屏 */
async function createMany(urls: string[]) {
  const ids: number[] = []
  const errors = new Map<string, number>() // 错误信息 → 条数（同类报错聚合）
  let targetGroupId = activeGroupId.value
  let groupName = ''
  let createdGroupId = 0
  if (targetGroupId == null) {
    // 先建组再建任务：组卡先出现，任务依次进组。建组彻底失败则中止批量（任务不散落顶层）
    for (let attempt = 1; attempt <= 3; attempt++) {
      const name = attempt === 1 ? `批量视频 ${dateLabel()}` : `批量视频 ${dateLabel()} (${attempt})`
      try {
        const g = await createGroup(name, [])
        groupName = g.name
        createdGroupId = g.id
        targetGroupId = g.id
        break
      } catch (e) {
        const msg = e instanceof Error ? e.message : ''
        // 同一分钟内批量两次等重名场景自动换名重试；其余错误直接中止
        if (!msg.includes('已存在') || attempt === 3) {
          throw new Error(msg || '自动创建分组失败，请重试')
        }
      }
    }
    await loadGroups() // 组卡立即可用（首条任务进组后出现在工作台）
  }
  for (const u of urls) {
    try {
      const t = await createTask(u, templateId.value, targetGroupId)
      ids.push(t.id)
      tasks.value.push(t) // 立即上屏：board_order=组尾，组内顺序=创建顺序
      subscribe(t)
    } catch (e) {
      const msg = e instanceof Error ? e.message : '创建失败'
      errors.set(msg, (errors.get(msg) ?? 0) + 1)
    }
  }
  if (createdGroupId && !ids.length) {
    // 一条都没建成：撤掉空组，不留空壳
    await deleteGroup(createdGroupId).catch(() => {})
    await loadGroups()
  }
  const where = groupName
    ? `，已放入新分组「${groupName}」`
    : activeGroupId.value != null && ids.length
      ? '，已放入当前分组'
      : ''
  const failParts = [...errors.entries()].map(([msg, n]) => `${msg}×${n}`)
  if (errors.size) {
    ElMessage.warning(`已创建 ${ids.length} 个任务${where}，${urls.length - ids.length} 条失败（${failParts.join('；')}）`)
  } else {
    ElMessage.success(`已创建 ${ids.length} 个任务${where}，超出同时生成数量的将自动排队`)
  }
  if (createdGroupId) {
    expandedIds.value = new Set([...expandedIds.value, createdGroupId])
    // 新组卡置顶已由后端 createGroup 落库（新组=0、同层既有卡整体+1），无需前端再固化
  }
}

/* ---------- 简洁模式（设置→常规）：卡片操作按钮收进右键菜单，左键点卡直接打开 ---------- */
/** 最近一次拖动结束时间戳：松手后浏览器仍会在按下过的卡片上派发 click，350ms 窗口内忽略防误打开 */
let dragEndedAt = 0

/** 批量模式：点卡=勾选/取消（标题链接等残留交互元素除外）；简洁模式左键激活：笔记卡=打开笔记（失败卡=重试，与正常模式主操作位一致）；分组卡=进入分组。 */
/** 列表/图文视图整卡激活（2026-11-18 用户反馈：点分组卡进组、点任务行打开笔记）：
 *  与卡片视图不同——这两个视图行/卡上没有常驻操作按钮行，点击即主操作（简洁模式语义）；
 *  批量模式=勾选、拖动结束 350ms 内忽略（防拖动松手误触）、内部按钮/链接不接管 */
function onRowActivate(item: CardItem, e: MouseEvent) {
  if (e.target instanceof Element && e.target.closest('button, a, input, textarea, .el-dropdown, .el-checkbox')) return
  if (batchMode.value) {
    toggleBatchItem(item)
    return
  }
  if (Date.now() - dragEndedAt < 350) return
  if (item.type === 'group') {
    openGroup(item.id)
  } else if (item.task) {
    if (item.task.status === 'FAILED') onRetry(item.task.id)
    else open(item.task)
  }
}

function onCardActivate(item: CardItem, e: MouseEvent) {
  if (batchMode.value) {
    if (e.target instanceof Element && e.target.closest('button, a, input, textarea, .el-dropdown, .el-checkbox')) return
    toggleBatchItem(item)
    return
  }
  if (!uiPrefs.compact) return
  if (Date.now() - dragEndedAt < 350) return
  if (e.target instanceof Element && e.target.closest('button, a, input, textarea, .el-dropdown, .el-checkbox')) return
  if (item.type === 'group') {
    openGroup(item.id)
  } else if (item.task) {
    if (item.task.status === 'FAILED') onRetry(item.task.id)
    else open(item.task)
  }
}

/* ---------- 简洁模式右键菜单：自绘 fixed 浮层（Teleport 到 body），渲染后钳回视口 ---------- */
const ctxMenu = reactive({ visible: false, x: 0, y: 0, item: null as CardItem | null })
const ctxMenuEl = ref<HTMLElement | null>(null)

function closeCtxMenu() {
  ctxMenu.visible = false
  ctxMenu.item = null
  catSub.visible = false
  regenSub.visible = false
}

/** 打开卡片操作菜单（右键 / 触屏长按松手共用），渲染后由 watch 钳回视口 */
function openCtxMenuAt(item: CardItem, x: number, y: number) {
  cancelPress()
  disarm()
  dragEndedAt = Date.now() // 长按松手弹菜单后可能伴随 click，短暂窗口内抑制卡片打开
  ctxMenu.item = item
  ctxMenu.x = x
  ctxMenu.y = y
  ctxMenu.visible = true
}

function onCardContextMenu(e: MouseEvent, item: CardItem) {
  if (batchMode.value) return // 批量选择中不弹单卡菜单（操作走底部批量条）
  // 触屏长按流程中 Android 会在 ≈500ms（与长按阈值同拍）派发原生 contextmenu——
  // 此时开菜单会 cancelPress 打断拖动链（真机反馈「长按唤起菜单、无法拖动」）；
  // 菜单由松手（onPressEnd）统一弹出，这里只压掉原生菜单放行长按链路
  if (press || pressMenuPending.value || drag) {
    e.preventDefault()
    return
  }
  e.preventDefault()
  openCtxMenuAt(item, e.clientX, e.clientY)
}

/** 菜单打开/内容变化后按实际尺寸钳回视口内（右/下边缘翻转） */
watch(
  () => ctxMenu.visible,
  async (v) => {
    if (!v) return
    await nextTick()
    const el = ctxMenuEl.value
    if (!el) return
    const r = el.getBoundingClientRect()
    ctxMenu.x = Math.max(8, Math.min(ctxMenu.x, window.innerWidth - r.width - 8))
    ctxMenu.y = Math.max(8, Math.min(ctxMenu.y, window.innerHeight - r.height - 8))
  },
)

/** 执行菜单动作并收起菜单 */
function onCtxCmd(fn: (item: CardItem) => void) {
  const item = ctxMenu.item
  closeCtxMenu()
  if (item) fn(item)
}

/** 点击/右键/滚动/缩放时收起菜单（capture 先于卡片自身的 contextmenu 打开逻辑，换卡右键=关旧开新）；
 *  菜单本体内的点击不在此关闭（由动作执行后统一收起）。卡片菜单/其分类子菜单/空白工具栏共用同一套全局收起 */
function onCtxGlobalClose(e: Event) {
  if (ctxMenu.visible) {
    if (e.target instanceof Element && e.target.closest('.ctx-menu, .ctx-sub')) return
    closeCtxMenu()
  }
  if (blankMenu.visible) {
    if (e.target instanceof Element && e.target.closest('.blank-menu')) return
    closeBlankMenu()
  }
  // 回填行菜单（2026-12-08）：同一套全局收起（其本体也是 .ctx-menu，但独立实例单独判断更清晰）
  if (blCtx.visible) {
    if (e.target instanceof Element && e.target.closest('.ctx-menu')) return
    closeBlCtxMenu()
  }
}

/* ---------- 空白处右键工具栏（正常/简洁模式都有）：显示归档/显示分组开关 + 笔记/生词本入口 ---------- */
const blankMenu = reactive({ visible: false, x: 0, y: 0 })
/** #90：空白右键「总结开启/关闭」（=设置→大模型「生成总结」） */
const { summary, refreshSummary, toggleSummary } = useSummaryToggle()
const blankMenuEl = ref<HTMLElement | null>(null)

function closeBlankMenu() {
  blankMenu.visible = false
}

function onBlankContextMenu(e: MouseEvent) {
  // 卡片/菜单/交互控件上不走空白菜单（卡片右键=卡片菜单；其余保留浏览器默认）。
  // 2026-12-08：回填行 (.wb-backlog-row) 也有自己的右键菜单，必须排除，否则冒泡上来又开一份空白菜单
  const t = e.target as HTMLElement | null
  if (t?.closest('.task-card, .wb-backlog-row, .ctx-menu, .blank-menu, button, input, textarea, a, .el-dialog, .el-select, .el-dropdown, .el-checkbox')) return
  e.preventDefault()
  blankMenu.x = e.clientX
  blankMenu.y = e.clientY
  blankMenu.visible = true
  void refreshSummary()
}

async function onToggleSummaryFromMenu() {
  await toggleSummary()
  closeBlankMenu()
}

watch(
  () => blankMenu.visible,
  async (v) => {
    if (!v) return
    await nextTick()
    const el = blankMenuEl.value
    if (!el) return
    const r = el.getBoundingClientRect()
    blankMenu.x = Math.max(8, Math.min(blankMenu.x, window.innerWidth - r.width - 8))
    blankMenu.y = Math.max(8, Math.min(blankMenu.y, window.innerHeight - r.height - 8))
  },
)

function toggleArchived() {
  uiPrefs.showArchived = !uiPrefs.showArchived
  closeBlankMenu()
  // archived 是服务端查询参数（fetchTasksPage）：切换后必须重新拉取，列表才即时生效。
  // 搜索态的数据源由搜索专用拉取维护（watch searching），refresh 会用普通参数覆盖搜索结果集，跳过
  if (!searching.value && !drag) refresh()
}
function toggleGroups() {
  uiPrefs.showGroups = !uiPrefs.showGroups
  closeBlankMenu()
}
function goBlankPage(p: string) {
  closeBlankMenu()
  // 2026-12-08「从哪进回哪」：空白右键的「笔记页面/生词本页面」也要能返回本页（含频道模式与全部筛选）
  router.push(withBack(p, route.fullPath))
}

/* ---------- 批量管理（卡片/空白右键菜单进入）：多选卡片后批量移动/分组/解散/删除 ---------- */
const batchMode = ref(false)
const batchKeys = ref<string[]>([])
const batchBusy = ref(false)

const batchSelItems = computed<CardItem[]>(() => activeCards.value.filter((it) => batchKeys.value.includes(it.key)))
const batchSelGroups = computed(() => batchSelItems.value.filter((it) => it.type === 'group'))
/** 选中的笔记（批量分类只作用于笔记，分组项自动忽略） */
const batchSelNotes = computed(() => batchSelItems.value.filter((it) => it.type === 'task' && it.task))
/** 选中笔记的共同分类（全部一致才高亮对应项；undefined=混合或未选笔记） */
const batchCommonCat = computed<number | null | undefined>(() => {
  const ns = batchSelNotes.value
  if (!ns.length) return undefined
  const first = ns[0].task!.categoryId ?? null
  return ns.every((it) => (it.task!.categoryId ?? null) === first) ? first : undefined
})
const batchAllSelected = computed(() => visibleCards.value.length > 0 && batchKeys.value.length >= visibleCards.value.length)
const batchSomeSelected = computed(() => batchKeys.value.length > 0 && !batchAllSelected.value)

function enterBatch(preselect?: CardItem) {
  closeCtxMenu()
  closeBlankMenu()
  // 与回填批量互斥（2026-12-08）：两套批量勾选语义不同，同时开着点卡片会勾错对象
  if (blBatchMode.value) exitBlBatch()
  batchMode.value = true
  batchKeys.value = preselect ? [preselect.key] : [] // 右键哪张卡进入就预选它
}
function exitBatch() {
  batchMode.value = false
  batchKeys.value = []
}
function toggleBatchItem(item: CardItem) {
  const i = batchKeys.value.indexOf(item.key)
  if (i >= 0) batchKeys.value.splice(i, 1)
  else batchKeys.value.push(item.key)
}
function toggleBatchAll(checked: string | number | boolean) {
  // #13：分区视图（列表/图文）下全选=当前渲染序列（含分段内的笔记行），与卡片视图同用 activeCards 单点
  batchKeys.value = checked ? activeCards.value.map((it) => it.key) : []
}

/* ---------- 移动到…（单卡/批量共用）：分组树选目标层（工作台顶层或任一深度分组） ---------- */
const moveDlg = reactive({
  visible: false,
  targets: [] as CardItem[], // 待移动项（单卡 1 项 / 批量 N 项）
  target: null as number | null, // 选中的目标层；null=工作台顶层
  picked: false,
})
/** 目标树：深度优先、分支可折叠（与分组管理同一套展开交互）；排序与工作台一致 */
const moveExpandedIds = ref<Set<number>>(new Set())
let moveTreeInitDone = false

function toggleMoveExpand(id: number) {
  const s = new Set(moveExpandedIds.value)
  if (s.has(id)) s.delete(id)
  else s.add(id)
  moveExpandedIds.value = s
}

const moveTreeRows = computed(() => {
  const byParent = new Map<number | null, GroupVO[]>()
  for (const g of groups.value) {
    const key = g.parentId ?? null // 后端 NON_NULL 序列化省略 null
    const arr = byParent.get(key)
    if (arr) arr.push(g)
    else byParent.set(key, [g])
  }
  for (const arr of byParent.values()) {
    arr.sort((a, b) => (a.boardOrder ?? -1) - (b.boardOrder ?? -1) || b.id - a.id)
  }
  const rows: { g: GroupVO; depth: number }[] = []
  const walk = (parent: number | null, depth: number) => {
    for (const g of byParent.get(parent) ?? []) {
      rows.push({ g, depth })
      if (moveExpandedIds.value.has(g.id)) walk(g.id, depth + 1)
    }
  }
  walk(null, 0)
  return rows
})

/** 分组自身 + 全部后代组 id（防环：这些行不可选为目标） */
function selfAndDescIds(groupId: number): Set<number> {
  const g = groups.value.find((v) => v.id === groupId)
  return new Set(g ? doomedGroupIds(g) : [groupId])
}

/** 移动对话格里被禁用的分组行：任一待移分组自身/后代（移进去会成环） */
const moveDisabledIds = computed(() => {
  const s = new Set<number>()
  for (const it of moveDlg.targets) {
    if (it.type === 'group') for (const id of selfAndDescIds(it.id)) s.add(id)
  }
  return s
})

/** 单项移动时标注「当前」所在层（批量不标注：各项位置可能不同）；undefined=批量 */
const moveCurrentId = computed<number | null | undefined>(() => {
  if (moveDlg.targets.length !== 1) return undefined
  const t = moveDlg.targets[0]
  if (t.type === 'group') return groups.value.find((g) => g.id === t.id)?.parentId ?? null
  return t.task?.groupId ?? null
})

function isMoveRowDisabled(id: number | null): boolean {
  if (id != null && moveDisabledIds.value.has(id)) return true
  return moveCurrentId.value !== undefined && moveCurrentId.value === id // 已在目标层，移了等于没移
}

function openMoveDialog(items: CardItem[]) {
  if (!items.length) return
  moveDlg.targets = items
  moveDlg.target = null
  moveDlg.picked = false
  if (!moveTreeInitDone) {
    moveTreeInitDone = true
    moveExpandedIds.value = new Set(groups.value.map((g) => g.id)) // 首次默认全部展开（与分组管理一致），此后记住折叠选择
  }
  moveDlg.visible = true
}

function pickMoveTarget(id: number | null) {
  if (isMoveRowDisabled(id)) return
  moveDlg.target = id
  moveDlg.picked = true
}

async function confirmMove() {
  const target = moveDlg.target
  // 双保险（行禁用已拦截）：剔除会成环的分组项
  const items = moveDlg.targets.filter(
    (it) => !(it.type === 'group' && target != null && selfAndDescIds(it.id).has(target)),
  )
  moveDlg.visible = false
  if (!items.length) return
  const wasBatch = batchMode.value
  await execMove(items, target)
  if (wasBatch) exitBatch()
}

/** 逐项执行移动（笔记=移入分组/移出到顶层；分组=挂为目标子分组/升顶级），失败项聚合提示。
 *  移动=后端排目标层最前（层内最小-1），批量逐项后移即「最后移的排最前」——
 *  倒序遍历让最终顺序=勾选顺序且全部位于目标层最前 */
async function execMove(items: CardItem[], target: number | null) {
  if (batchBusy.value) return
  batchBusy.value = true
  const targetName = target == null ? '工作台' : groups.value.find((g) => g.id === target)?.name ?? '目标分组'
  const failed: string[] = []
  let ok = 0
  for (const it of [...items].reverse()) {
    try {
      if (it.type === 'task') await setTaskGroup(it.id, target)
      else await moveGroup(it.id, target)
      ok++
    } catch {
      failed.push(it.label)
    }
  }
  // 被移走的分组若正开着组页（或其祖先被移走导致本层失效）则回主页
  if (activeGroupId.value != null && items.some((it) => it.type === 'group' && selfAndDescIds(it.id).has(activeGroupId.value!))) {
    closeGroup()
  }
  await Promise.all([refresh(), loadGroups()])
  batchBusy.value = false
  if (failed.length) {
    ElMessage.warning(`已移动 ${ok} 项到「${targetName}」，${failed.length} 项失败：${failed.join('、')}`)
  } else if (items.length === 1) {
    ElMessage.success(target == null ? '已移出到工作台' : `已移动到「${targetName}」`)
  } else {
    ElMessage.success(`已移动 ${ok} 项到「${targetName}」`)
  }
}

/* ---------- 批量操作 ---------- */
function onBatchMove() {
  openMoveDialog(batchSelItems.value)
}

/** 批量归档按钮文案：选中笔记全部已归档→取消归档；混合或全未归档→归档（统一置为归档） */
const batchAllArchived = computed(
  () => batchSelNotes.value.length > 0 && batchSelNotes.value.every((it) => it.task?.archived),
)

/** 批量归档：选中笔记统一归档/取消归档（分组卡忽略，仅笔记生效） */
async function onBatchArchive() {
  const notes = batchSelNotes.value
  if (!notes.length || batchBusy.value) return
  const target = !batchAllArchived.value
  batchBusy.value = true
  const failed: string[] = []
  let ok = 0
  for (const it of notes) {
    try {
      await archiveTask(it.id, target)
      ok++
    } catch {
      failed.push(it.label)
    }
  }
  await refresh()
  exitBatch()
  batchBusy.value = false
  if (failed.length) {
    ElMessage.warning(`已${target ? '归档' : '取消归档'} ${ok} 篇笔记，${failed.length} 篇失败：${failed.join('、')}`)
  } else {
    ElMessage.success(
      target ? `已归档 ${ok} 篇笔记（「显示归档」开启后可见）` : `已取消归档 ${ok} 篇笔记`,
    )
  }
}

/** 批量分类：选中笔记统一移入某分类（-1/未分类=移出）；「新建分类…」创建后直接移入。分组项自动忽略 */
async function onBatchCategory(cmd: string | number | object) {
  const notes = batchSelNotes.value
  if (!notes.length || batchBusy.value) return
  let target: number | null
  if (cmd === '__new') {
    const box = await ElMessageBox.prompt('输入新分类名称', '新建分类', {
      inputPattern: /\S+/,
      inputErrorMessage: '名称不能为空',
      confirmButtonText: '创建',
      cancelButtonText: '取消',
    }).catch(() => null)
    if (!box) return
    try {
      const c = await createCategory(box.value.trim())
      ElMessage.success('分类已创建')
      await loadCategories()
      target = c.id
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : '创建失败')
      return
    }
  } else {
    const n = Number(cmd)
    target = n === -1 ? null : n
  }
  const catName = target == null ? '未分类' : categories.value.find((c) => c.id === target)?.name ?? '目标分类'
  batchBusy.value = true
  const failed: string[] = []
  let ok = 0
  for (const it of notes) {
    try {
      await setTaskCategory(it.id, target)
      ok++
    } catch {
      failed.push(it.label)
    }
  }
  await Promise.all([refresh(), loadCategories()])
  exitBatch()
  batchBusy.value = false
  if (failed.length) ElMessage.warning(`已移动 ${ok} 篇笔记到「${catName}」，${failed.length} 篇失败：${failed.join('、')}`)
  else if (target == null) ElMessage.success(`已将 ${ok} 篇笔记移出分类`)
  else ElMessage.success(`已将 ${ok} 篇笔记移入分类「${catName}」`)
}

/** 批量分组：选中的笔记+分组合并成一个新分组（建在当前层，选中分组挂为其子分组） */
async function onBatchGroup() {
  const items = batchSelItems.value
  if (!items.length) return
  const box = await ElMessageBox.prompt(
    `将选中的 ${items.length} 张卡片移入新分组（选中分组将成为其子分组）`,
    '批量分组',
    {
      inputValue: autoGroupName(),
      inputPattern: /\S+/,
      inputErrorMessage: '名称不能为空',
      confirmButtonText: '创建',
      cancelButtonText: '取消',
    },
  ).catch(() => null)
  if (!box) return
  const name = box.value.trim()
  batchBusy.value = true
  try {
    const created = await createGroup(name, items.filter((it) => it.type === 'task').map((it) => it.id), activeGroupId.value)
    const failed: string[] = []
    for (const it of items) {
      if (it.type === 'group') {
        try {
          await moveGroup(it.id, created.id)
        } catch {
          failed.push(it.label)
        }
      }
    }
    // 组内顺序由后端 createGroup 的 taskIds 循环落（0..n-1）
    if (failed.length) {
      ElMessage.warning(`分组「${name}」已创建，但 ${failed.length} 个子分组挂载失败：${failed.join('、')}`)
    } else {
      ElMessage.success(`已创建分组「${name}」，${items.length} 张卡片已移入`)
    }
    exitBatch()
    expandedIds.value = new Set([...expandedIds.value, created.id])
    await Promise.all([loadGroups(), refresh()])
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败')
  } finally {
    batchBusy.value = false
  }
}

/** 批量解散：选中分组及其子分组全部解散，笔记移出到各自上一层（笔记本身不受影响） */
async function onBatchDisband() {
  const gs = batchSelGroups.value
  if (!gs.length) return
  const doomed = new Set<number>()
  for (const it of gs) for (const id of selfAndDescIds(it.id)) doomed.add(id)
  const noteCount = tasks.value.filter((t) => t.groupId != null && doomed.has(t.groupId)).length
  try {
    await ElMessageBox.confirm(
      `解散选中的 ${gs.length} 个分组（含子分组共 ${doomed.size} 个）？其中 ${noteCount} 篇笔记将移出到上一层，笔记本身不受影响。`,
      '批量解散',
      { type: 'warning', confirmButtonText: '解散', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  batchBusy.value = true
  const failed: string[] = []
  for (const it of gs) {
    try {
      await deleteGroup(it.id, false)
    } catch {
      failed.push(it.label)
    }
  }
  if (activeGroupId.value != null && doomed.has(activeGroupId.value)) closeGroup()
  await Promise.all([refresh(), loadGroups()])
  exitBatch()
  batchBusy.value = false
  if (failed.length) ElMessage.warning(`已解散 ${gs.length - failed.length} 个分组，${failed.length} 个失败：${failed.join('、')}`)
  else ElMessage.success(`已解散 ${gs.length} 个分组，笔记已移出到上一层`)
}

/** 批量删除：选中笔记永久删除；选中分组连同全部子分组与组内笔记永久删除（不可恢复） */
async function onBatchDelete() {
  const items = batchSelItems.value
  if (!items.length) return
  const doomed = new Set<number>()
  for (const it of items) {
    if (it.type === 'group') for (const id of selfAndDescIds(it.id)) doomed.add(id)
  }
  const noteInGroups = tasks.value.filter((t) => t.groupId != null && doomed.has(t.groupId)).length
  const nT = items.filter((it) => it.type === 'task').length
  const nG = items.length - nT
  try {
    await ElMessageBox.confirm(
      `将永久删除选中的 ${nT} 篇笔记与 ${nG} 个分组（组内连同子分组共 ${noteInGroups} 篇笔记一并删除），删除后不可恢复！`,
      '批量删除',
      { type: 'error', confirmButtonText: '永久删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  batchBusy.value = true
  const failed: string[] = []
  for (const it of items) {
    try {
      if (it.type === 'task') {
        await deleteTask(it.id)
        closeStream(it.id)
      } else {
        await deleteGroup(it.id, true)
      }
    } catch {
      failed.push(it.label)
    }
  }
  if (activeGroupId.value != null && doomed.has(activeGroupId.value)) closeGroup()
  await Promise.all([refresh(), loadGroups()])
  exitBatch()
  batchBusy.value = false
  if (failed.length) ElMessage.warning(`已删除 ${items.length - failed.length} 项，${failed.length} 项失败：${failed.join('、')}`)
  else ElMessage.success(`已删除 ${items.length} 项`)
}

/* ---------- 批量下载（2026-12-05 抽成共享组件 components/BatchDownloadDialog.vue）----------
 * 弹窗本体（产物勾选 / 下载设置折叠面板 / 前端逐任务生成暂存 / ZIP 打包）已抽到组件里，
 * 与频道页（ChannelTasks）共用同一份实现，避免两套口径分叉。
 * 这里只保留工作台专属的「选中项 → 任务列表」展开口径。 */
const dlDlg = reactive({ visible: false })

/** 批量下载目标：选中任务卡 + 选中分组卡内的全部笔记（递归含子分组），按 id 去重 */
const dlTargets = computed<{ id: number; label: string }[]>(() => {
  const seen = new Set<number>()
  const out: { id: number; label: string }[] = []
  const pushTask = (t: TaskVO) => {
    if (seen.has(t.id)) return
    seen.add(t.id)
    out.push({ id: t.id, label: t.title || `任务-${t.id}` })
  }
  for (const it of batchSelItems.value) {
    if (it.type === 'task' && it.task) pushTask(it.task)
  }
  for (const g of batchSelGroups.value) {
    const layerIds = selfAndDescIds(g.id)
    for (const t of tasks.value) {
      if (t.groupId != null && layerIds.has(t.groupId)) pushTask(t)
    }
  }
  return out
})

/** 批量下载弹窗关闭后退出批量模式（组件 done 事件） */
function onBatchDownloadDone() {
  exitBatch()
}

/* ---------- 笔记分类悬浮子菜单（Windows 桌面式：hover「笔记分类」右侧展开，跨缝隙 220ms 延迟收起，点触屏可点击切换） ---------- */
const catSub = reactive({ visible: false, x: 0, y: 0, parentLeft: 0 })
const catSubEl = ref<HTMLElement | null>(null)
let catSubTimer = 0

/* ---------- 鼠标离开菜单自动收起（卡片菜单/空白工具栏；延迟 300ms 防误滑，滑向子菜单或滑回即取消） ---------- */
let ctxCloseTimer = 0
function scheduleCtxClose() {
  window.clearTimeout(ctxCloseTimer)
  ctxCloseTimer = window.setTimeout(() => closeCtxMenu(), 300)
}
function cancelCtxClose() {
  window.clearTimeout(ctxCloseTimer)
  window.clearTimeout(catSubTimer) // 滑回菜单/进入子菜单：连子菜单的延迟收起一并取消
}
let blankCloseTimer = 0
function scheduleBlankClose() {
  window.clearTimeout(blankCloseTimer)
  blankCloseTimer = window.setTimeout(() => closeBlankMenu(), 300)
}
function cancelBlankClose() {
  window.clearTimeout(blankCloseTimer)
}

function openCatSub(e: MouseEvent) {
  window.clearTimeout(catSubTimer)
  regenSub.visible = false // 两个悬浮子菜单互斥
  const r = (e.currentTarget as HTMLElement).getBoundingClientRect()
  catSub.parentLeft = r.left
  catSub.x = r.right - 4
  catSub.y = r.top
  catSub.visible = true
}
function scheduleCatSubClose() {
  window.clearTimeout(catSubTimer)
  catSubTimer = window.setTimeout(() => (catSub.visible = false), 220)
}
function cancelCatSubClose() {
  window.clearTimeout(catSubTimer)
}
/** 渲染后钳位：右侧放不下翻到父项左侧（Windows 同款翻转），上下贴边收回 */
watch(
  () => catSub.visible,
  async (v) => {
    if (!v) return
    await nextTick()
    const el = catSubEl.value
    if (!el) return
    const r = el.getBoundingClientRect()
    if (catSub.x + r.width > window.innerWidth - 8) {
      catSub.x = Math.max(8, catSub.parentLeft - r.width + 4)
    }
    catSub.y = Math.max(8, Math.min(catSub.y, window.innerHeight - r.height - 8))
  },
)

type WorkbenchRegenTarget = 'transcript' | 'summary' | 'mindmap'

/* ---------- 重构子菜单（与笔记分类同款悬浮模式）：文稿（重新转写）/ 总结 / 导图 三目标 ---------- */
const regenSub = reactive({ visible: false, x: 0, y: 0, parentLeft: 0 })
const regenSubEl = ref<HTMLElement | null>(null)
function openRegenSub(e: MouseEvent) {
  window.clearTimeout(catSubTimer)
  catSub.visible = false // 两个悬浮子菜单互斥
  const r = (e.currentTarget as HTMLElement).getBoundingClientRect()
  regenSub.parentLeft = r.left
  regenSub.x = r.right - 4
  regenSub.y = r.top
  regenSub.visible = true
}
function scheduleRegenSubClose() {
  window.clearTimeout(catSubTimer)
  catSubTimer = window.setTimeout(() => (regenSub.visible = false), 220)
}
watch(
  () => regenSub.visible,
  async (v) => {
    if (!v) return
    await nextTick()
    const el = regenSubEl.value
    if (!el) return
    const r = el.getBoundingClientRect()
    if (regenSub.x + r.width > window.innerWidth - 8) {
      regenSub.x = Math.max(8, regenSub.parentLeft - r.width + 4)
    }
    regenSub.y = Math.max(8, Math.min(regenSub.y, window.innerHeight - r.height - 8))
  },
)

/** 右键菜单「重构」（2026-11-28 用户需求）：按目标重新生成，语义与播放器重构一致（确认文案同源）；
 *  工作台只发任务+本地刷新，进度在任务卡实时徽标/SSE 跟随。仅 DONE 任务显示（处理中/失败卡有重试与实时状态） */
const REGEN_CONFIRM_MSG: Record<WorkbenchRegenTarget, string> = {
  transcript: '将按当前「语音识别」设置重新转写（不使用平台字幕），并基于新文稿重新生成内容总结与思维导图，现有内容会被替换。',
  summary: '将按当前「大模型」设置重新生成内容总结，思维导图同步更新，现有内容会被替换。',
  mindmap: '将根据当前内容总结重新生成思维导图。',
}
async function onCtxRegen(task: TaskVO, target: WorkbenchRegenTarget) {
  try {
    await ElMessageBox.confirm(REGEN_CONFIRM_MSG[target], '重新生成', {
      confirmButtonText: '重新生成',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return // 用户取消
  }
  try {
    await regenTask(task.id, [target])
    ElMessage.success('已加入重新生成队列，进度可在任务卡查看')
    refresh()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '重新生成请求失败')
  }
}

async function onRetry(id: number) {
  try {
    await retryTask(id)
    ElMessage.success('已重新提交')
    refresh()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '重试失败')
  }
}

async function onDelete(task: TaskVO) {
  try {
    await ElMessageBox.confirm(`删除任务「${task.title || '未命名'}」？其视频、字幕等文件将一并清理。`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  try {
    await deleteTask(task.id)
    closeStream(task.id)
    tasks.value = tasks.value.filter((t) => t.id !== task.id) // 总数=shownTasks 派生，随删自动减
    ElMessage.success('已删除')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

function open(task: TaskVO) {
  // 透传当前视图状态(分组/筛选),播放器返回时完整恢复
  // ★2026-12-08「从哪进回哪」：back=当前页完整 fullPath（频道模式含 channel/uid/name/platform + 全部筛选），
  //   播放器优先按 back 原样返回；旧的 from/subId 参数保留，兜「老链接/直接打开播放器」场景。
  const back = route.fullPath
  if (channelMode.value) {
    // 频道模式（2026-12-05-18）：按播放器既有的「频道来源」口径传参，
    // 让顶部返回按钮显示创作者名、点击回本频道页
    router.push({
      path: `/player/${task.id}`,
      query: {
        back,
        from: 'channel',
        subId: String(channelSubId.value),
        name: channelName.value,
        platform: channelPlatform.value,
        uid: channelUid.value,
        // 视图状态仍透传（返回时 Workbench 按 query 恢复），但 channel 参数由 from/subId 重建。
        // ★2026-12-08 修复（用户反馈「从创作者视频页进播放器，返回却去了订阅页」）：
        //   必须把 back 也排除掉——频道页自己的 URL 里就带着 back=/following?tab=channels
        //   （来自身订阅页），不排除的话展开时会覆盖上面刚设好的「回本频道页」的 back，
        //   播放器就按订阅页的 back 返回了。
        ...Object.fromEntries(
          Object.entries(route.query).filter(
            ([k]) => !['channel', 'uid', 'name', 'platform', 'back'].includes(k),
          ),
        ),
      },
    })
    return
  }
  router.push({ path: `/player/${task.id}`, query: { ...route.query, back } })
}

/* ---------- #31 列表/图文视图处理中状态（2026-11-23 用户截图反馈：处理中任务在两视图零显示像已完成）----------
 * 与卡片视图同口径：处理中（PROCESSING_STATUSES）/失败徽标恒显，不受设置「任务状态提示」statusTag 开关限制；
 * statusTag 只管「已完成」等静态状态。处理中文案带百分比，hover title=步骤详情/失败原因 */
const isLiveStatus = (t: TaskVO) => t.status === 'FAILED' || PROCESSING_STATUSES.includes(t.status)
const liveLabel = (t: TaskVO) =>
  t.status === 'FAILED' ? STATUS_LABELS.FAILED : `${STATUS_LABELS[t.status] || t.status} ${Math.round(t.progress || 0)}%`
const liveTitle = (t: TaskVO) => (t.status === 'FAILED' ? t.errorMsg || '处理失败' : t.stepDetail || liveLabel(t))

function statusType(status: string): 'success' | 'warning' | 'danger' | 'info' | 'primary' {
  if (status === 'DONE') return 'success'
  if (status === 'FAILED') return 'danger'
  if (PROCESSING_STATUSES.includes(status as TaskVO['status'])) return 'primary'
  return 'info'
}

/** 账号下拉命令：笔记 / 生词 / 设置 */
function onAccountCmd(c: string) {
  // 2026-12-08「从哪进回哪」：全部入口带上 back=本页完整路径（频道模式下即在哪个创作者页进就回到哪）
  const back = route.fullPath
  if (c === 'notes') return router.push(withBack('/notes', back))
  if (c === 'vocab') return router.push(withBack('/vocab', back))
  router.push(withBack('/settings?tab=general', back))
}

/* ---- 全局 AI 助手：工作台上下文注册（2026-11-21 用户需求「聊天能检索工作台显示的信息」）----
 * 注入=当前显示的卡片序列摘要（visibleCards 即用户眼前内容：状态/平台/标题/分组/分类/难度/时长/更新日期
 * 白名单字段 + 状态/平台计数 + 当前筛选；不含 sourceUrl/错误详情等冗余字段）。
 * 行数按 ctxBudget 自适应（普通 16k≈200 行 / 豁免 96k 封顶 500 行），超出在 note 注明仅列前 N 条。 */
const WB_STATUS_LABEL: Record<string, string> = {
  PENDING: '待处理', DOWNLOADING: '下载中', TRANSCRIBING: '转写中', SUMMARIZING: '总结中',
  MINDMAPPING: '导图中', DONE: '已完成', FAILED: '失败', DELETED: '已删除',
}
const wbCtxProvider = (): ChatPageContext | null => {
  if (!visibleCards.value.length) return null
  const catMap = new Map(categories.value.map((c) => [c.id, c.name]))
  const grpMap = new Map(groups.value.map((g) => [g.id, g.name]))
  const limit = Math.min(500, Math.max(50, Math.floor(chatCtxBudget.value / 80)))
  const lines: string[] = []
  const byStatus: Record<string, number> = {}
  const byPlatform: Record<string, number> = {}
  // ★2026-12-11 用户反馈「AI 回答的任务数和工作台右上角不一致」：
  // 右上角「共 N 个任务」= shownTasks.length（当前筛选后的全部任务，含分组内）；
  // 而主页只展示「未分组任务卡 + 分组卡」，分组内任务要进组页才看见。
  // 旧实现只统计主页卡片上的任务（19 条）→ AI 说 145，页面却显示 313。现在两套数字分开给：
  //   displayTotal（=右上角口径，权威）、grouped/ungrouped、groupCards、listedTasks（items 实际列出的）。
  const shown = shownTasks.value
  const displayTotal = shown.length
  const groupedTotal = shown.filter((t) => t.groupId != null).length
  const ungroupedTotal = displayTotal - groupedTotal
  for (const t of shown) {
    byStatus[t.status] = (byStatus[t.status] ?? 0) + 1
    byPlatform[t.platform] = (byPlatform[t.platform] ?? 0) + 1
  }
  let listedTasks = 0
  let groupCards = 0
  for (const c of visibleCards.value) {
    if (lines.length >= limit) break
    if (c.type === 'group') {
      groupCards++
      // 分组卡计数含所有后代子分组（与工作台渲染口径一致；旧实现用后端 noteCount，只算直属任务，易少算）
      lines.push(`[分组卡] ${c.label}（含子分组 ${visibleCountOf(c.id)} 条）`)
      continue
    }
    const t = c.task
    if (!t) continue
    listedTasks++
    const cat = t.categoryId ? (catMap.get(t.categoryId) ?? '') : ''
    const grp = t.groupId ? (grpMap.get(t.groupId) ?? '') : ''
    const loc = [grp, cat].filter(Boolean).join('/') || '未分组'
    lines.push(
      `${WB_STATUS_LABEL[t.status] ?? t.status}｜${t.platform}｜${(t.title ?? '未命名').slice(0, 40)}｜${loc}`
        + `｜${t.langLevel ?? '难度未评'}｜${t.duration ? shortTime(t.duration) : '-'}｜更新${(t.updatedAt ?? '').slice(5, 10)}`,
    )
  }
  const scope = channelMode.value
    ? {
        mode: 'channel',
        channelUid: channelUid.value,
        channelName: channelName.value,
        archivedView: !!uiPrefs.showArchived,
      }
    : {
        mode: 'workbench',
        archivedView: !!uiPrefs.showArchived,
        showGroups: uiPrefs.showGroups,
        hideSubscribedCreators: !uiPrefs.showSubscribedTasks,
      }
  const filter = {
    status: statusFilter.value,
    category: catFilter.value === 'all' ? null : catFilter.value === 'none' ? '未分类' : (catMap.get(catFilter.value as number) ?? String(catFilter.value)),
    platforms: platformFilter.value,
    level: levelFilter.value,
    lang: langFilter.value,
    duration: durFilter.value,
    search: searchQuery.value || '',
    group: activeGroupId.value,
  }
  const scopeNote = channelMode.value
    ? `统计口径：当前是创作者「${channelName.value || channelUid.value}」的频道页，只统计该创作者的任务；归档=${scope.archivedView ? '仅归档' : '未归档'}。`
    : `统计口径（与页面右上角「共 ${displayTotal} 个任务」一致）：当前筛选下共 ${displayTotal} 个任务`
      + `（未分组 ${ungroupedTotal} + 分组内 ${groupedTotal}）；主页只展示 ${groupCards} 张分组卡 + 未分组任务卡，`
      + `分组内任务需进入分组页查看。归档任务=${scope.archivedView ? '当前查看中（仅归档视图）' : '默认不计入'}；`
      + `订阅创作者任务=${scope.hideSubscribedCreators ? '默认不计入（设置「工作台显示订阅创作者的任务」关闭）' : '已计入'}。`
  return {
    page: 'workbench',
    data: {
      // 兼容旧字段：tasks 现在=右上角口径的任务总数（不再只是主页卡片上的条数）
      tasks: displayTotal,
      displayTotal,
      grouped: groupedTotal,
      ungrouped: ungroupedTotal,
      groupCards,
      listedTasks,
      counts: { total: displayTotal, grouped: groupedTotal, ungrouped: ungroupedTotal, byStatus, byPlatform },
      scope,
      filter,
      items: lines,
      note:
        (lines.length < visibleCards.value.length
          ? `仅列前 ${lines.length} 条（按工作台显示顺序，共 ${visibleCards.value.length} 项卡片），counts 仍为全量口径。`
            + '**超出部分请用 query_tasks 工具检索**（可加状态/平台/分类/难度/关键词/时长过滤，count_only=true 只取统计）。'
          : `已列全部 ${lines.length} 项卡片。需要更细的筛选或某任务的具体内容，可用 query_tasks / get_task_note 工具。`)
        + ' '
        + scopeNote,
    },
  }
}
onMounted(() => registerChatContext(wbCtxProvider))
onBeforeUnmount(() => unregisterChatContext(wbCtxProvider))

onMounted(() => {
  refresh().then(() => restoreWbScroll()) // 2026-11-18 #1：数据到位后贴回上次滚动位置
  loadGroups()
  loadCategories()
  // 频道模式：拉该订阅的回填历史（显示在任务网格下方）
  loadChannelBacklog()
  // URL 带 ?group=N 时直接恢复到该分组页(播放器返回/刷新场景)；URL 缺项回落会话快照（设置返回场景）；「显示分组」已关则平铺视图不恢复。
  // ★频道模式没有分组，也不读工作台通用快照（2026-12-13 用户反馈「创作者视频页面不是没有分组吗，为什么这里
  //   可以看到分组」）：从订阅页点进创作者页、在创作者页刷新，都是「全新挂载且一开始就是频道模式」——原先这里
  //   没判频道模式，会把工作台快照里「上次停在某个分组内」的状态带进创作者页（出现「返回全部 / 某分组」条、
  //   搜索框变成「在「某分组」内搜笔记」、列表按那个分组过滤成空）。同一实例内 工作台→频道 的切换另有 watch
  //   清掉（见下方 channelMode watch），只有全新挂载这条路漏。
  if (!channelMode.value && uiPrefs.showGroups) {
    const qg = Number(route.query.group)
    const sg = Number(wbSnap.group)
    if (Number.isFinite(qg) && qg > 0) activeGroupId.value = qg
    else if (Number.isFinite(sg) && sg > 0) activeGroupId.value = sg
  }
  syncQuery() // 清理/规范化 URL 上的非法参数
  pageScrollEl.value?.addEventListener('scroll', onWbScroll, { passive: true })
  window.addEventListener('keydown', onKeydown)
  // 简洁模式右键菜单：任意点击/右键/滚动/缩放即收起（capture 阶段，先于卡片换卡打开逻辑）
  window.addEventListener('click', onCtxGlobalClose, true)
  window.addEventListener('contextmenu', onCtxGlobalClose, true)
  window.addEventListener('scroll', onCtxGlobalClose, true)
  window.addEventListener('resize', onCtxGlobalClose)
  document.addEventListener('touchmove', onTouchMove, { passive: false })
  // SSE 断线兜底轮询
  pollTimer = window.setInterval(() => {
    if (drag) return // 拖动中不动 tasks，防止轮询刷新把网格重排、打断占位
    if (searching.value) return // 搜索中不做全量轮询（处理中任务进度仍由 SSE 实时推送），退出搜索时 refresh 兜底
    if (watching.size === 0 || !aggEs || aggEs.readyState !== 1) refresh()
  }, 8000)
})

// 分组加载后校验 URL 里的分组仍存在（被删除等情况），否则回主页
watch(groups, (gs) => {
  if (activeGroupId.value != null && !gs.some((g) => g.id === activeGroupId.value)) closeGroup()
})

/** 频道模式切换（2026-12-05-18）：`/channel/:id`（频道模式）与 `/workbench`（完整工作台）
 *  复用同一个 Workbench 组件实例，同路由不同 query 不会重挂 → 必须显式重拉数据，
 *  否则从频道页点回工作台会残留「只有该创作者任务」的数据 / 顶栏不还原。
 *
 *  ★2026-12-08 筛选独立（用户需求「各创作者页筛选各一份」）：watch 也从「只看模式」扩成
 *  「模式或频道身份变化」——工作台↔频道、频道 A↔频道 B 都要换一套筛选状态：
 *   1) 先把当前筛选存回它所属的桶（频道桶 / 工作台通用快照）；
 *   2) 再载入目标桶的筛选（频道 A 的不会串到频道 B，频道也不会污染工作台）；
 *   3) 最后重新拉数据。 */
function applyWbFilters(s: WbSnapshot | ReturnType<typeof loadChannelSnapshot>) {
  statusFilter.value = ['ALL', 'PROCESSING', 'DONE', 'FAILED'].includes(String(s.status)) ? String(s.status) : 'ALL'
  catFilter.value = s.cat === 'none'
    ? 'none'
    : typeof s.cat === 'string' && s.cat !== '' && Number.isFinite(Number(s.cat))
      ? Number(s.cat)
      : 'all'
  levelFilter.value = uiPrefs.showLevel && s.level ? s.level : ''
  langFilter.value = s.lang && LANG_FILTER_KEYS.includes(s.lang) ? s.lang : ''
  searchQuery.value = String(s.q || '')
  // 平台筛选：普通模式按快照恢复（缺省=全勾）；频道模式固定全勾（该行已隐藏）
  platformFilter.value = !channelMode.value && typeof s.platforms === 'string'
    ? normalizePlatformFilter(s.platforms.split(','))
    : [...PLATFORM_KEYS]
}

watch(
  () => [channelMode.value, channelSubId.value] as const,
  ([isCh, subId], [wasCh, wasSubId]) => {
    if (isCh === wasCh && subId === wasSubId) return
    // 1) 离开前的筛选存回**原桶**：此刻 route 已是新值，所以必须用 ownedChannelSubId
    //    （= 本实例原来的归属）来落盘，而不是 saveWbState() 现算——现算会把旧筛选写进目标桶。
    saveWbState()
    // 2) 载入目标桶，并把本实例归属改到新桶
    ownedChannelSubId = isCh ? subId : 0
    applyWbFilters(isCh ? loadChannelSnapshot(subId) : loadWbSnapshot())
    pendingScrollY = 0 // 跨频道/跨模式不恢复上一个列表的滚动位置
    lastScrollY = 0
    activeGroupId.value = null // 频道模式没有分组；回工作台也回到顶层
    batchMode.value = false
    batchKeys.value = []
    // 回填批量也要退出：切频道后原勾选的条目属于上一个频道，残留会变成「勾了但看不见」
    blBatchMode.value = false
    blBatchKeys.value = []
    blBatchMsg.value = ''
    closeBlCtxMenu()
    channelBacklog.value = []
    // 3) 重拉数据 + 同步 URL（清掉上一模式的筛选参数）
    refresh()
    loadGroups()
    loadChannelBacklog()
    syncQuery()
  },
)

onBeforeUnmount(() => {
  closeAgg()
  watching.clear()
  cancelPress()
  drag = null
  window.removeEventListener('keydown', onWbFilterKeyCapture, true) // 展开态卸载兜底
  if (wbScrollTimer) {
    window.clearTimeout(wbScrollTimer)
    wbScrollTimer = undefined
  }
  if (pageScrollEl.value) {
    pageScrollEl.value.removeEventListener('scroll', onWbScroll)
    lastScrollY = Math.round(pageScrollEl.value.scrollTop)
  }
  // 2026-11-18 #1/#2：离开前把滚动位置落快照；2026-12-08 按「本实例归属的桶」落盘
  // （频道筛选不会写进工作台通用快照——卸载时 route 已变，故用 ownedChannelSubId 而非现算）
  if (ownedChannelSubId) {
    saveChannelSnapshot(ownedChannelSubId, {
      status: statusFilter.value !== 'ALL' ? statusFilter.value : undefined,
      cat: catFilter.value !== 'all' ? String(catFilter.value) : undefined,
      level: levelFilter.value || undefined,
      lang: langFilter.value || undefined,
      q: searchQuery.value.trim() || undefined,
      scrollY: lastScrollY > 0 ? lastScrollY : undefined,
    })
  } else {
    saveWbState()
  }
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('click', onCtxGlobalClose, true)
  window.removeEventListener('contextmenu', onCtxGlobalClose, true)
  window.removeEventListener('scroll', onCtxGlobalClose, true)
  window.removeEventListener('resize', onCtxGlobalClose)
  document.removeEventListener('touchmove', onTouchMove)
  if (pollTimer) window.clearInterval(pollTimer)
})
</script>

<template>
  <div class="view-root v2n-no-select" @contextmenu="onBlankContextMenu">
    <FirstRunGuide />
    <div class="topbar" :class="{ 'topbar-channel': channelMode }">
      <!-- 频道模式（2026-12-05-18）：顶栏换成「返回订阅 + 创作者名 + 平台标签」，
           其余按钮保留（历史/订阅/账号下拉对频道页同样有用） -->
      <template v-if="channelMode">
        <el-button text :icon="Back" class="chan-back" @click="goChanBack">订阅</el-button>
        <!-- ★2026-12-08 手机端溢出修复：品牌名必须单行省略——原来没有 nowrap/min-width:0，
             中文长名（如「疯狂赚钱实验室」）在 56px 顶栏里被逐字拆成竖排单列（实测 brandH=69 > 57），
             并把右侧图标挤出视口。title 保留完整名供悬停/长按查看。 -->
        <span class="brand chan-brand" style="cursor: default" :title="channelName || '频道任务'">{{ channelName || '频道任务' }}</span>
        <el-tag v-if="channelPlatform" size="small" type="info" class="chan-plat">{{ PLATFORM_LABELS[channelPlatform] || channelPlatform }}</el-tag>
        <span class="muted">已生成的任务</span>
      </template>
      <template v-else>
            <span class="brand" @click="router.push('/workbench')"><BrandLogo :size="20" /> Vid2Note</span>
      <span class="muted">视频笔记工作台</span>
      </template>
      <div style="flex: 1" />
      <!-- 观看历史入口（2026-11-13）：账号名称左侧历史图标按钮。
           ★2026-12-08 频道模式隐藏：顶栏已有「← 订阅」（返回订阅页）+ 创作者名 + 平台标签，
           再放「历史/订阅」两个图标会把 390px 顶栏挤满（实测各占 44px），
           创作者名被压到只剩 2 字。频道页的核心信息是「我现在看的是谁的频道」。 -->
      <div v-if="!channelMode" class="topbar-actions">
        <el-button text :icon="Clock" class="hist-btn" title="历史记录" @click="router.push(withBack('/history', route.fullPath))">历史</el-button>
        <el-badge
          :value="followBadgeCount"
          :hidden="!uiPrefs.showFollowBadge || followBadgeCount <= 0"
          :max="99"
          :offset="[-4, 2]"
          class="follow-badge-wrap"
        >
          <el-button text :icon="Star" class="hist-btn" title="订阅" @click="router.push(withBack('/following', route.fullPath))">订阅</el-button>
        </el-badge>
        <el-button text :icon="Folder" class="hist-btn" title="网盘" @click="router.push(withBack('/drive', route.fullPath))">网盘</el-button>
      </div>
      <!-- 设置入口收进账号下拉（跳常规板块），顶栏不再放（2026-11-04 真机反馈全端去掉） -->
      <!-- 触屏无 hover：账号菜单（笔记/生词入口）用点击触发，桌面保留 hover 展开 -->
      <el-dropdown :trigger="isTouch ? 'click' : 'hover'" @command="onAccountCmd">
        <span class="acct-trigger" style="cursor: pointer; color: var(--v2n-text)">
          <el-icon style="vertical-align: -2px"><User /></el-icon>
          <!-- ★2026-12-08：账号名单独包一层，才能做「省略号」而不是硬裁切
               （裸文本节点上的 overflow:hidden 只会切断文字、不出省略号）。
               手机端频道模式下整段隐藏，只留用户图标——见 main.css。 -->
          <span class="acct-name">{{ auth.user?.nickname || auth.user?.accountId || auth.user?.email }}</span>
        </span>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="notes" :icon="Notebook">笔记</el-dropdown-item>
            <el-dropdown-item command="vocab" :icon="Collection">生词</el-dropdown-item>
            <el-dropdown-item command="settings" :icon="Setting" divided>设置</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>

    <div ref="pageScrollEl" class="page-scroll hide-scrollbar">
      <div class="page">
      <!-- 创建入口（频道模式隐藏：任务是订阅流程产出，不在频道页建） -->
      <div v-if="!channelMode" class="panel" style="margin-bottom: 18px">
        <div class="create-row">
          <el-input
            v-model="urlInput"
            size="large"
            :placeholder="urlPlaceholder"
            :prefix-icon="Link"
            clearable
            @click="onUrlInputClick"
            @paste="onUrlInputPaste"
            @keyup.enter="onCreate"
          />
          <TemplateSelect v-model="templateId" />
          <el-button type="primary" size="large" :loading="creating" @click="onCreate">创建任务</el-button>
          <el-button size="large" :icon="Upload" @click="uploadVisible = true">上传本地视频</el-button>
        </div>
      </div>

      <!-- 状态筛选（单选下拉；平台多选 2026-12-14 迁入「筛选」弹层）+ 分类/排序 + 分组/分类管理居左；搜索框+计数居右 -->
      <div class="filter-bar" style="display: flex; align-items: center; gap: 8px; margin-bottom: 14px; flex-wrap: wrap">
        <!-- #13 三视图切换（最左）：列表/卡片/图文，uiPrefs.workbenchView 持久化 -->
        <div class="view-switch" role="group" aria-label="工作台视图">
          <button type="button" :class="{ on: uiPrefs.workbenchView === 'list' }" title="列表视图" @click="uiPrefs.workbenchView = 'list'">
            <el-icon :size="14"><List /></el-icon>
          </button>
          <button type="button" :class="{ on: uiPrefs.workbenchView === 'card' }" title="卡片视图" @click="uiPrefs.workbenchView = 'card'">
            <el-icon :size="14"><Grid /></el-icon>
          </button>
          <button type="button" :class="{ on: uiPrefs.workbenchView === 'gallery' }" title="图文视图" @click="uiPrefs.workbenchView = 'gallery'">
            <el-icon :size="14"><Postcard /></el-icon>
          </button>
        </div>
        <el-dropdown v-if="uiPrefs.showFilters" ref="statusDd" trigger="click" :hide-on-click="false" placement="bottom-start" popper-class="wb-filter-dd" @visible-change="(v: boolean) => { statusDdOpen = v; if (v) nextTick(initWbKbd); else wbKbdIdx = -1 }">
          <!-- 触发器复用 el-select 的 DOM 结构与类名（2026-11-19 用户反馈：button≠div 观感有别）——
               el-select__wrapper/selection/selected-item/caret 全套 EP 类=样式天然同源随主题走；
               展开态用 EP 的 is-focused=聚焦环同款；键盘导航见 onWbFilterKeydown（关闭态 Enter/Space 开、展开态全键位导航） -->
          <div
            class="el-select__wrapper wb-filter-trigger"
            :class="{ 'is-focused': statusDdOpen }"
            role="button"
            tabindex="0"
            :title="filterLabel"
            aria-label="按状态筛选"
            @keydown="onWbTriggerKeydown"
          >
            <span class="el-select__selection">
              <span class="el-select__selected-item el-select__placeholder wb-filter-text">{{ filterLabel }}</span>
            </span>
            <el-icon class="el-select__caret wb-filter-arrow" :class="{ open: statusDdOpen }"><ArrowDown /></el-icon>
          </div>
          <template #dropdown>
            <div class="wb-filter-menu">
              <button
                v-for="f in filters"
                :key="f.key"
                class="wb-filter-item"
                :class="{ active: statusFilter === f.key }"
                @click="pickStatus(f.key)"
              >{{ f.label }}</button>
              <!-- 2026-12-14：平台多选已迁入搜索框左侧「筛选」弹层（LevelFilterPop 平台列 + 全选/取消全选），
                   状态下拉回归纯状态单选（频道模式无需任何特殊处理） -->
            </div>
          </template>
        </el-dropdown>
        <el-select v-if="uiPrefs.showFilters" v-model="catFilter" class="wb-cat-select" style="width: 116px" placeholder="全部分类" @change="refresh">
          <!-- 需求 2026-12-05：数量显示受设置→常规「分类显示卡片数量」开关控制（默认关=只显示分类名） -->
          <el-option label="全部分类" value="all" />
          <el-option :label="uiPrefs.catCounts ? `未分类 (${catCountNone})` : '未分类'" value="none" />
          <el-option v-for="c in categories" :key="c.id" :label="uiPrefs.catCounts ? `${c.name} (${catCounts[c.id] ?? 0})` : c.name" :value="c.id" />
        </el-select>
        <!-- 2026-12-07 用户拍板：频道模式整个排序控件隐藏，任务卡固定按创建时间倒序（见 effectiveSortBy）
             2026-12-08：设置「显示筛选器」关时排序控件同样隐藏（属于筛选项） -->
        <el-select v-if="uiPrefs.showFilters && !channelMode" v-model="sortBy" style="width: 116px" class="wb-sort-select" placeholder="排序方式">
          <el-option label="自定义排序" value="custom" />
          <!-- 2026-12-08：排序键跟随「卡片时间」设置（发布时间/创建时间），选项文案随之变化，避免「按创建时间」却按发布时间排 -->
          <el-option :label="effectiveCardTimeMode === 'published' ? '按视频发布时间' : '按创建时间'" value="time" />
        </el-select>
        <!-- 简洁模式：分组/分类管理收进分组卡/笔记卡右键菜单，工具行不再放按钮；
             频道模式隐藏「分组管理」（分组无创作者维度）但保留「分类管理」（分类是有用的） -->
        <el-button v-if="!uiPrefs.compact && !channelMode" :icon="Folder" @click="groupDialogVisible = true">分组管理</el-button>
        <el-button v-if="!uiPrefs.compact" :icon="Collection" :style="channelMode ? 'margin-left: 0' : ''" @click="catDialogVisible = true">分类管理</el-button>
        <div class="bar-spacer" style="flex: 1" />
        <!-- 筛选弹层（2026-11-17 用户需求：移到搜索框左侧；2026-12-14 加平台列与全选/取消全选，去掉可商用行；
             语言/难度/时长基数=状态+平台过滤后，平台列基数=仅状态过滤后）
             2026-12-08：设置「显示筛选器」关时整个筛选入口隐藏（属筛选项） -->
        <LevelFilterPop
          v-if="uiPrefs.showFilters"
          v-model:level="levelFilter"
          v-model:dur="durFilter"
          v-model:lang="langFilter"
          v-model:platforms="platformFilter"
          show-lang
          :show-platform="!channelMode"
          :counts="levelCounts"
        />
        <el-input
          v-model="searchQuery"
          style="width: 220px"
          :placeholder="activeGroup ? `在「${activeGroup.name}」内搜笔记` : '搜索笔记'"
          :prefix-icon="Search"
          clearable
        />
        <span v-if="searching" class="muted">
          匹配 {{ searchMatchNotes }} 篇笔记
          <template v-if="listTruncated">（仅前 {{ TASK_MAX_PAGES * TASK_PAGE_SIZE }} 条）</template>
        </span>
        <span v-else class="muted">
          <!-- 2026-11-21 用户需求：总数跟随筛选（状态/平台/难度/语言/时长全部过滤后的命中数，与卡片实际显示一致；搜索态另有「匹配 N 篇」分支） -->
          共 {{ shownTasks.length }} 个任务
          <template v-if="listTruncated">（仅加载前 {{ TASK_MAX_PAGES * TASK_PAGE_SIZE }} 条）</template>
        </span>
      </div>

      <!-- 组页返回条（也是"移出分组"的拖放区） -->
      <div v-if="activeGroup" class="group-back-bar" :class="{ 'drop-over': overGroupBar }">
        <el-button :icon="Back" @click="closeGroup">返回全部</el-button>
        <el-icon :size="20" color="var(--v2n-accent)"><Folder /></el-icon>
        <span class="group-back-title">{{ activeGroup.name }}</span>
        <span class="muted">{{ groupTasks.length }} 篇笔记 · 拖动卡片到这行可移出到上一层</span>
        <div style="flex: 1" />
      </div>

      <!-- 拖动模式提示（手机端用短文案，避免长文案在窄屏糊成大块） -->
      <!-- 拖动提示（设置→常规「拖动提示」可关，2026-11-18 用户需求） -->
      <div v-if="armedKey && uiPrefs.dragHint" class="drag-hint">
        <!-- 显示落点胶囊时不再叠静态文案（2026-11-19 用户反馈手机端提示爆大：两段内容换行+系统字体缩放
             会把胶囊撑成大方块；单内容单行小胶囊，宽高双钳制，字体放大/页面缩放下也稳） -->
        <b v-if="dragGroupHint" class="drag-hint-drop">{{ dragGroupHint }}</b>
        <span v-else class="drag-hint-text">
          <template v-if="pressMenuPending">拖动=排序 · 松手=菜单</template>
          <template v-else-if="sortBy === 'time'">拖动分组卡调整顺序</template>
          <template v-else-if="activeGroupId == null">卡中部=分组 · 边缘=排序</template>
          <template v-else>卡中部=入组 · 边缘=排序 · 顶栏=移出</template>
        </span>
      </div>

      <!-- 卡片网格：主页混排（分组卡+未分组笔记卡）/ 组页（组内笔记） -->
      <div
        ref="gridEl"
        class="task-grid"
        :class="{ 'grid-compact': uiPrefs.compact, 'batch-space': batchMode, 'is-list': uiPrefs.workbenchView === 'list', 'is-gallery': uiPrefs.workbenchView === 'gallery', 'drag-src-gone': dragSrcGone }"
        @pointerdown.self="disarm"
      >
        <!-- #13 列表/图文视图：让位式排序（2026-11-18 桌面图标式）——拖动中被拖行/卡移出序列（克隆跟随指针），
             其他卡片按实时插入位让位腾出 ghost 虚框，松手即插入该位；拖到任何行/卡上都=排序（不再误触建组/入组，走右键菜单）。
             ghost=null 占位项；分组卡两形态（行/图卡）与任务卡同尺寸 -->
        <template v-if="isSectionedView && !searching">
          <template v-for="(it, gi) in dragSeq.slice(0, gridLimit)" :key="it ? it.key : '__ghost__' + gi">
            <!-- 让位空位占位（插入点虚框） -->
            <div
              v-if="!it"
              class="task-card drag-ghost"
              :class="uiPrefs.workbenchView === 'list' ? 'drag-ghost-row' : 'drag-ghost-card'"
              :style="dragGhostSize ? { width: dragGhostSize.w + 'px', height: dragGhostSize.h + 'px' } : undefined"
              aria-hidden="true"
            />
            <!-- 分组卡（行形态，与任务行同尺寸，底色区分） -->
            <div
              v-else-if="it.type === 'group' && uiPrefs.workbenchView === 'list'"
              class="task-card list-row sec-head-list"
              :data-key="it.key"
              :class="{ 'drag-armed': armedKey === it.key, dragging: draggingKey === it.key, 'drop-target': dropTargetKey === it.key, 'batch-on': batchMode && batchKeys.includes(it.key) }"
              @pointerdown="onCardPointerDown($event, it)"
              @click="onRowActivate(it, $event)"
              @contextmenu="onCardContextMenu($event, it)"
            >
              <span class="lr-title"><el-icon :size="15" style="vertical-align: -2px; margin-right: 5px; color: var(--v2n-accent)"><Folder /></el-icon>{{ groups.find((g) => g.id === it.id)?.name }}</span>
              <!-- 右侧计数与任务行的元信息列共用 .lr-meta 定宽列，右缘对齐（2026-11-18 #5） -->
              <span class="muted lr-meta lr-gcount">
                <template v-if="subGroupCountOf(it.id)">{{ subGroupCountOf(it.id) }} 分组 · </template>{{ visibleCountOf(it.id) }} 篇
              </span>
            </div>
            <!-- 分组卡（图卡形态，与图卡同尺寸：文件夹封面占位+信息行） -->
            <div
              v-else-if="it.type === 'group'"
              class="task-card gal-card sec-head-gal"
              :data-key="it.key"
              :class="{ 'drag-armed': armedKey === it.key, dragging: draggingKey === it.key, 'drop-target': dropTargetKey === it.key, 'batch-on': batchMode && batchKeys.includes(it.key) }"
              @pointerdown="onCardPointerDown($event, it)"
              @click="onRowActivate(it, $event)"
              @contextmenu="onCardContextMenu($event, it)"
            >
              <div class="gal-cover sec-cover-folder">
                <el-icon :size="34"><Folder /></el-icon>
              </div>
              <div class="gal-info">
                <div class="task-title gal-title" :title="groups.find((g) => g.id === it.id)?.name">{{ groups.find((g) => g.id === it.id)?.name }}</div>
                <div class="muted gal-meta">
                  <template v-if="subGroupCountOf(it.id)">{{ subGroupCountOf(it.id) }} 分组 · </template>{{ visibleCountOf(it.id) }} 篇
                </div>
              </div>
            </div>
            <!-- 任务行 -->
            <div
              v-else-if="uiPrefs.workbenchView === 'list'"
              class="task-card list-row"
              :class="{ 'drag-armed': armedKey === it.key, dragging: draggingKey === it.key, 'drop-target': dropTargetKey === it.key, 'batch-on': batchMode && batchKeys.includes(it.key) }"
              :data-key="it.key"
              :title="it.task?.title || ''"
              @pointerdown="onCardPointerDown($event, it)"
              @click="onRowActivate(it, $event)"
              @contextmenu="onCardContextMenu($event, it)"
            >
              <span v-if="batchMode" class="batch-check" :class="{ on: batchKeys.includes(it.key) }" @click.stop="toggleBatchItem(it)">
                <el-icon v-if="batchKeys.includes(it.key)"><Check /></el-icon>
              </span>
              <span class="lr-title">{{ it.task?.title || '未命名笔记' }}</span>
              <span class="lr-badges">
                <span v-if="it.task?.langLevel && uiPrefs.showLevel && uiPrefs.levelDisplay !== 'off'" class="lv-badge" :title="levelTitle(it.task)">{{ levelBadge(it.task.langLevel, uiPrefs.levelDisplay) }}</span>
                <el-tag v-if="it.task && isLiveStatus(it.task)" :type="statusType(it.task.status)" size="small" class="live-status" :title="liveTitle(it.task)">{{ liveLabel(it.task) }}</el-tag>
                <el-tag v-else-if="uiPrefs.statusTag && it.task" :type="statusType(it.task.status)" size="small">{{ STATUS_LABELS[it.task.status] || it.task.status }}</el-tag>
                <span v-if="it.task && catNameOf(it.task)" class="muted lr-cat">{{ catNameOf(it.task) }}</span>
                <span v-if="searching && it.task && groupNameOf(it.task)" class="muted lr-cat">📁 {{ groupNameOf(it.task) }}</span>
              </span>
              <span class="muted lr-meta">
                <span class="lrm-plat">{{ it.task ? PLATFORM_LABELS[it.task.platform] || it.task.platform : '' }}</span>
                <!-- 2026-12-04 #50：去掉时长/时间左侧分隔点与本地任务的「本地文件」冗余标签（平台列已示「本地上传」） -->
                <span class="lrm-mid">
                  <template v-if="it.task?.duration">{{ shortTime(it.task.duration) }}</template>
                </span>
                <span class="lrm-time" :title="it.task ? cardTimeTitle(it.task) : undefined">{{ it.task ? cardTimeFull(it.task) : '' }}</span>
              </span>
              <span v-if="it.task && PROCESSING_STATUSES.includes(it.task.status)" class="lr-progress" :style="{ width: Math.max(2, Math.round(it.task.progress || 0)) + '%' }" />
            </div>
            <!-- 图文卡 -->
            <div
              v-else
              class="task-card gal-card"
              :class="{ 'drag-armed': armedKey === it.key, dragging: draggingKey === it.key, 'drop-target': dropTargetKey === it.key, 'batch-on': batchMode && batchKeys.includes(it.key) }"
              :data-key="it.key"
              :title="it.task?.title || ''"
              @pointerdown="onCardPointerDown($event, it)"
              @click="onRowActivate(it, $event)"
              @contextmenu="onCardContextMenu($event, it)"
            >
              <div v-if="batchMode" class="batch-check gal-check" :class="{ on: batchKeys.includes(it.key) }" @click.stop="toggleBatchItem(it)">
                <el-icon v-if="batchKeys.includes(it.key)"><Check /></el-icon>
              </div>
              <div class="gal-cover">
                <img
                  v-if="it.task && coverSrcOf(it.task)"
                  :src="coverSrcOf(it.task)!"
                  referrerpolicy="no-referrer"
                  loading="lazy"
                  decoding="async"
                  alt=""
                  :class="{ 'gal-img-failed': coverFailed[it.task!.id] }"
                  @error="onCoverError(it.task!.id)"
                />
                <el-icon v-else :size="30"><VideoPlay /></el-icon>
                <!-- #51：加载失败渲染占位图标（原内联 display:none 会永久锁死重试） -->
                <span v-if="it.task && coverSrcOf(it.task) && coverFailed[it.task.id]" class="gal-cover-fb"><el-icon :size="30"><VideoPlay /></el-icon></span>
                <!-- 2026-12-05 用户要求：任务状态标签移到封面右上角 -->
                <span v-if="it.task && (isLiveStatus(it.task) || uiPrefs.statusTag)" class="gal-cover-status">
                  <el-tag v-if="isLiveStatus(it.task)" :type="statusType(it.task.status)" size="small" class="live-status" :title="liveTitle(it.task)">{{ liveLabel(it.task) }}</el-tag>
                  <el-tag v-else :type="statusType(it.task.status)" size="small">{{ STATUS_LABELS[it.task.status] || it.task.status }}</el-tag>
                </span>
                <div v-if="it.task && PROCESSING_STATUSES.includes(it.task.status)" class="gal-processing" :title="liveTitle(it.task)">
                  <div class="galp-row">
                    <span class="galp-label">{{ liveLabel(it.task) }}</span>
                    <span v-if="it.task.stepDetail" class="galp-detail">{{ it.task.stepDetail }}</span>
                  </div>
                  <div class="galp-bar"><span class="galp-fill" :style="{ width: Math.max(2, Math.round(it.task.progress || 0)) + '%' }" /></div>
                </div>
                <!-- 2026-12-05-2 用户要求：难度徽标盖在封面左下角、分类标签盖在封面右下角
                     （两者各自受设置开关控制：showLevel 控制难度、showCatTag 控制分类） -->
                <span v-if="it.task?.langLevel && uiPrefs.showLevel && uiPrefs.levelDisplay !== 'off'" class="gal-cover-lv lv-badge" :title="levelTitle(it.task)">{{ levelBadge(it.task.langLevel, uiPrefs.levelDisplay) }}</span>
                <span v-if="uiPrefs.showCatTag && it.task && catNameOf(it.task)" class="muted gal-cover-cat">{{ catNameOf(it.task) }}</span>
                <span v-else-if="uiPrefs.showCatTag && searching && it.task && groupNameOf(it.task)" class="muted gal-cover-cat">📁 {{ groupNameOf(it.task) }}</span>
              </div>
              <div class="gal-info">
                <div class="task-title gal-title" :title="it.task?.title || ''">{{ it.task?.title || '未命名笔记' }}</div>
                <!-- 底部一行：平台·时长·时间（恒贴卡片底部，不随标题行数上移） -->
                <div class="gal-foot">
                  <span class="muted gal-meta">{{ it.task ? PLATFORM_LABELS[it.task.platform] || it.task.platform : '' }}<template v-if="it.task?.duration"> · {{ shortTime(it.task.duration) }}</template> · {{ it.task ? cardTimeShort(it.task) : '' }}</span>
                </div>
              </div>
            </div>
          </template>
        </template>
        <!-- 搜索态在列表/图文视图下：结果为扁平笔记序列，行/图卡呈现（不分区） -->
        <template v-else-if="searching && uiPrefs.workbenchView !== 'card'">
          <template v-if="uiPrefs.workbenchView === 'list'">
                <div
                  v-for="it in visibleCards.slice(0, gridLimit)"
                  :key="it.key"
                  class="task-card list-row search-row"
                  :class="{ 'drag-armed': armedKey === it.key || draggingKey === it.key, dragging: draggingKey === it.key, 'drop-target': dropTargetKey === it.key, 'batch-on': batchMode && batchKeys.includes(it.key) }"
                  :data-key="it.key"
                  :title="it.task?.title || ''"
                  @pointerdown="onCardPointerDown($event, it)"
                  @click="onRowActivate(it, $event)"
                  @contextmenu="onCardContextMenu($event, it)"
                >
                  <span v-if="batchMode" class="batch-check" :class="{ on: batchKeys.includes(it.key) }" @click.stop="toggleBatchItem(it)">
                    <el-icon v-if="batchKeys.includes(it.key)"><Check /></el-icon>
                  </span>
                  <span class="lr-title">{{ it.task?.title || '未命名笔记' }}</span>
                  <span class="lr-badges">
                  <span v-if="it.task?.langLevel && uiPrefs.showLevel && uiPrefs.levelDisplay !== 'off'" class="lv-badge" :title="levelTitle(it.task)">{{ levelBadge(it.task.langLevel, uiPrefs.levelDisplay) }}</span>
                  <el-tag v-if="it.task && isLiveStatus(it.task)" :type="statusType(it.task.status)" size="small" class="live-status" :title="liveTitle(it.task)">{{ liveLabel(it.task) }}</el-tag>
                  <el-tag v-else-if="uiPrefs.statusTag && it.task" :type="statusType(it.task.status)" size="small">{{ STATUS_LABELS[it.task.status] || it.task.status }}</el-tag>
                  <span v-if="it.task && catNameOf(it.task)" class="muted lr-cat">{{ catNameOf(it.task) }}</span>
                  <span v-if="searching && it.task && groupNameOf(it.task)" class="muted lr-cat">📁 {{ groupNameOf(it.task) }}</span>
                </span>
                <span class="muted lr-meta">
                  <span class="lrm-plat">{{ it.task ? PLATFORM_LABELS[it.task.platform] || it.task.platform : '' }}</span>
                  <span class="lrm-mid">
                    <template v-if="it.task?.duration">{{ shortTime(it.task.duration) }}</template>
                  </span>
                  <span class="lrm-time" :title="it.task ? cardTimeTitle(it.task) : undefined">{{ it.task ? cardTimeFull(it.task) : '' }}</span>
                </span>
                <span v-if="it.task && PROCESSING_STATUSES.includes(it.task.status)" class="lr-progress" :style="{ width: Math.max(2, Math.round(it.task.progress || 0)) + '%' }" />
              </div>
          </template>
          <template v-else>
                <div
                  v-for="it in visibleCards.slice(0, gridLimit)"
                  :key="it.key"
                  class="task-card gal-card"
                  :class="{ 'drag-armed': armedKey === it.key || draggingKey === it.key, dragging: draggingKey === it.key, 'drop-target': dropTargetKey === it.key, 'batch-on': batchMode && batchKeys.includes(it.key) }"
                  :data-key="it.key"
                  :title="it.task?.title || ''"
                  @pointerdown="onCardPointerDown($event, it)"
                  @click="onRowActivate(it, $event)"
                  @contextmenu="onCardContextMenu($event, it)"
                >
                  <div v-if="batchMode" class="batch-check gal-check" :class="{ on: batchKeys.includes(it.key) }" @click.stop="toggleBatchItem(it)">
                    <el-icon v-if="batchKeys.includes(it.key)"><Check /></el-icon>
                  </div>
                  <div class="gal-cover">
                    <img
                      v-if="it.task && coverSrcOf(it.task)"
                      :src="coverSrcOf(it.task)!"
                      referrerpolicy="no-referrer"
                      loading="lazy"
                      decoding="async"
                      alt=""
                      :class="{ 'gal-img-failed': coverFailed[it.task!.id] }"
                      @error="onCoverError(it.task!.id)"
                    />
                    <el-icon v-else :size="30"><VideoPlay /></el-icon>
                    <span v-if="it.task && coverSrcOf(it.task) && coverFailed[it.task.id]" class="gal-cover-fb"><el-icon :size="30"><VideoPlay /></el-icon></span>
                    <!-- 2026-12-05 用户要求：任务状态标签移到封面右上角 -->
                    <span v-if="it.task && (isLiveStatus(it.task) || uiPrefs.statusTag)" class="gal-cover-status">
                      <el-tag v-if="isLiveStatus(it.task)" :type="statusType(it.task.status)" size="small" class="live-status" :title="liveTitle(it.task)">{{ liveLabel(it.task) }}</el-tag>
                      <el-tag v-else :type="statusType(it.task.status)" size="small">{{ STATUS_LABELS[it.task.status] || it.task.status }}</el-tag>
                    </span>
                    <div v-if="it.task && PROCESSING_STATUSES.includes(it.task.status)" class="gal-processing" :title="liveTitle(it.task)">
                      <div class="galp-row">
                        <span class="galp-label">{{ liveLabel(it.task) }}</span>
                        <span v-if="it.task.stepDetail" class="galp-detail">{{ it.task.stepDetail }}</span>
                      </div>
                      <div class="galp-bar"><span class="galp-fill" :style="{ width: Math.max(2, Math.round(it.task.progress || 0)) + '%' }" /></div>
                    </div>
                    <!-- 2026-12-05-2 用户要求：难度徽标盖在封面左下角、分类标签盖在封面右下角 -->
                    <span v-if="it.task?.langLevel && uiPrefs.showLevel && uiPrefs.levelDisplay !== 'off'" class="gal-cover-lv lv-badge" :title="levelTitle(it.task)">{{ levelBadge(it.task.langLevel, uiPrefs.levelDisplay) }}</span>
                    <span v-if="uiPrefs.showCatTag && it.task && catNameOf(it.task)" class="muted gal-cover-cat">{{ catNameOf(it.task) }}</span>
                    <span v-else-if="uiPrefs.showCatTag && searching && it.task && groupNameOf(it.task)" class="muted gal-cover-cat">📁 {{ groupNameOf(it.task) }}</span>
                  </div>
                  <div class="gal-info">
                    <div class="task-title gal-title" :title="it.task?.title || ''">{{ it.task?.title || '未命名笔记' }}</div>
                    <!-- 底部一行：平台·时长·时间（恒贴卡片底部，不随标题行数上移） -->
                    <div class="gal-foot">
                      <span class="muted gal-meta">{{ it.task ? PLATFORM_LABELS[it.task.platform] || it.task.platform : '' }}<template v-if="it.task?.duration"> · {{ shortTime(it.task.duration) }}</template> · {{ it.task ? cardTimeShort(it.task) : '' }}</span>
                    </div>
                  </div>
                </div>
          </template>
        </template>
        <template v-else>
          <template v-for="(item, gi) in dragSeq.slice(0, gridLimit)" :key="item ? item.key : '__ghost__' + gi">
          <!-- 让位空位占位（2026-11-18 三视图统一：卡片视图同样让位式，ghost 精确尺寸） -->
          <div
            v-if="!item"
            class="task-card drag-ghost drag-ghost-card"
            :style="dragGhostSize ? { width: dragGhostSize.w + 'px', height: dragGhostSize.h + 'px' } : undefined"
            aria-hidden="true"
          />
          <!-- 分组卡片（与笔记卡片同尺寸）；简洁模式：操作按钮收进右键菜单，左键点卡进入分组 -->
          <div
            v-else-if="item.type === 'group'"
            class="task-card group-card"
            :class="{ 'drag-armed': armedKey === item.key || draggingKey === item.key, dragging: draggingKey === item.key, 'drop-target': dropTargetKey === item.key, 'batch-on': batchMode && batchKeys.includes(item.key) }"
            :data-key="item.key"
            :title="searching ? item.label : ''"
            @pointerdown="onCardPointerDown($event, item)"
            @click="onCardActivate(item, $event)"
            @contextmenu="onCardContextMenu($event, item)"
          >
            <div style="display: flex; gap: 10px; align-items: center">
              <span v-if="batchMode" class="batch-check" :class="{ on: batchKeys.includes(item.key) }" @click.stop="toggleBatchItem(item)">
                <el-icon v-if="batchKeys.includes(item.key)"><Check /></el-icon>
              </span>
              <el-icon :size="26" color="var(--v2n-accent)"><Folder /></el-icon>
              <div style="flex: 1; min-width: 0">
                <div class="task-title" :title="groups.find((g) => g.id === item.id)?.name">
                  {{ groups.find((g) => g.id === item.id)?.name }}
                </div>
                <div class="muted" style="margin-top: 2px">
                  <template v-if="subGroupCountOf(item.id)">{{ subGroupCountOf(item.id) }} 个分组 · </template>{{ visibleCountOf(item.id) }} 篇笔记
                </div>
              </div>
            </div>
            <!-- 2026-12-05-5 用户口径：分组卡底部加一行空白占位，把高度补齐到与笔记卡一致。
                 笔记卡是「标题两行 + meta 行 + 操作行」，分组卡只有「标题一行 + 篇数行 + 操作行」，
                 差的就是这一行的高度（.note-card-meta 的 16px + 卡片 gap 8px）。 -->
            <div class="note-card-meta group-meta-spacer" aria-hidden="true">&nbsp;</div>
            <div v-if="!uiPrefs.compact && !batchMode" class="card-actions" style="align-items: center; margin-top: auto">
              <el-button size="small" type="primary" plain @click="openGroup(item.id)">
                <el-icon style="margin-right: 2px"><FolderOpened /></el-icon>打开分组
              </el-button>
              <el-button size="small" plain @click="onDisbandGroup(groups.find((g) => g.id === item.id)!)">
                <el-icon style="margin-right: 2px"><FolderRemove /></el-icon>解散分组
              </el-button>
              <div style="flex: 1" />
              <el-button size="small" text @click="onRenameGroup(groups.find((g) => g.id === item.id)!)">重命名</el-button>
              <el-button size="small" type="danger" text :icon="Delete" @click="onDeleteGroup(groups.find((g) => g.id === item.id)!)" />
            </div>
          </div>

          <!-- 笔记卡片；简洁模式：操作按钮收进右键菜单，左键点卡打开笔记（失败卡=重试） -->
          <div
            v-else-if="item.task"
            class="task-card note-card"
            :class="{ 'drag-armed': armedKey === item.key || draggingKey === item.key, dragging: draggingKey === item.key, 'drop-target': dropTargetKey === item.key, 'batch-on': batchMode && batchKeys.includes(item.key) }"
            :data-key="item.key"
            :title="searching ? item.task.title || '' : ''"
            @pointerdown="onCardPointerDown($event, item)"
            @click="onCardActivate(item, $event)"
            @contextmenu="onCardContextMenu($event, item)"
          >
            <div style="display: flex; gap: 10px; align-items: flex-start">
              <span v-if="batchMode" class="batch-check" :class="{ on: batchKeys.includes(item.key) }" @click.stop="toggleBatchItem(item)">
                <el-icon v-if="batchKeys.includes(item.key)"><Check /></el-icon>
              </span>
              <div style="flex: 1; min-width: 0">
                <a
                  v-if="item.task.sourceUrl"
                  class="task-title"
                  :href="item.task.sourceUrl"
                  target="_blank"
                  rel="noopener"
                  :title="`${item.task.title || ''}（点击打开原视频）`"
                  @click.stop
                >{{ item.task.title || '解析标题中…' }}</a>
                <div v-else class="task-title" :title="item.task.title || ''">{{ item.task.title || '解析标题中…' }}</div>
              </div>
              <el-tag v-if="uiPrefs.statusTag" :type="statusType(item.task.status)" size="small">{{ STATUS_LABELS[item.task.status] || item.task.status }}</el-tag>
            </div>

            <!-- 2026-12-06 用户反馈「创建进度条和创建内容提示会把卡片撑大，有没有办法优化一下」：
                 原来进度条（6px）与步骤文案（16.5px）各占一行，加上两个 gap 共 +38.5px，
                 而网格是 align-items:stretch → 一行里只要有一张在处理，整行卡片全被拉高。
                 改法（零高度占用，与列表视图 .lr-progress 同口径）：
                 ① 进度条改 absolute 贴卡片底边（2px），完全不参与布局；
                 ② 步骤文案并入下方 meta 行（单行省略，不会长高），百分比已在右上角状态标签里。
                 这样处理中与已完成卡片的元素结构完全一致，高度天然相等。 -->
            <span
              v-if="item.task.status !== 'DONE' && item.task.status !== 'FAILED'"
              class="note-progress"
              :style="{ width: Math.max(2, Math.round(item.task.progress || 0)) + '%' }"
            />
            <div
              v-if="item.task.status === 'FAILED'"
              class="task-error"
              :title="item.task.errorMsg || '处理失败'"
            >{{ item.task.errorMsg || '处理失败' }}</div>

            <!-- ★2026-12-05-4 用户要求：平台·时长·分类·难度·创建时间移到卡片底部（与图文视图一致），
                 不再是紧跟标题的第二行；margin-top:auto 由 .note-card-meta 承担吸收空闲高度 -->
            <div class="muted note-card-meta">
              <!-- 2026-12-06：处理中的步骤文案并入本行最前（主色突出），不再单独占行 -->
              <template v-if="item.task.stepDetail && item.task.status !== 'DONE' && item.task.status !== 'FAILED'">
                <span class="note-step" :title="item.task.stepDetail">{{ item.task.stepDetail }}</span> ·
              </template>
              {{ PLATFORM_LABELS[item.task.platform] || item.task.platform }}
              <template v-if="item.task.duration"> · {{ shortTime(item.task.duration) }}</template>
              <template v-if="catNameOf(item.task)"> · {{ catNameOf(item.task) }}</template>
              <!-- 卡片难度徽标跟随设置→常规（2026-11-17 三态 off/star/plain；2026-11-30 加「卡片显示难度」总开关拦截，默认关不渲染） -->
              <template v-if="item.task.langLevel && uiPrefs.showLevel && uiPrefs.levelDisplay !== 'off'"> · <span class="lv-badge" :title="levelTitle(item.task)">{{ levelBadge(item.task.langLevel, uiPrefs.levelDisplay) }}</span></template>
              <template v-if="searching && groupNameOf(item.task)"> · 📁 {{ groupNameOf(item.task) }}</template>
              · <span :title="cardTimeTitle(item.task)">{{ cardTimeFull(item.task) }}</span>
            </div>

            <div v-if="!uiPrefs.compact && !batchMode" class="card-actions" style="margin-top: 2px">
              <!-- 失败卡片：主操作位直接放「重试」（替代打开笔记），按钮数与其他卡一致保持单行；
                   处理中的卡片按钮不禁用：重新生成期间可进笔记页看旧内容回显（首次生成则看进度，完成后自动刷新） -->
              <el-button
                v-if="item.task.status === 'FAILED'"
                size="small"
                type="primary"
                :icon="RefreshRight"
                @click="onRetry(item.task.id)"
              >
                重试
              </el-button>
              <el-button v-else size="small" type="primary" @click="open(item.task)">
                <el-icon style="margin-right: 2px"><FolderOpened /></el-icon>打开笔记
              </el-button>
              <div style="flex: 1" />
              <!-- persistent=false：关闭态销毁 teleport 菜单——平铺视图 165 张卡若每卡常驻一份全分类菜单，
                   body 里会同时存在 160+ 个下拉菜单（首屏挂载卡顿主因之一），点开时才创建 -->
              <el-dropdown trigger="click" :persistent="false" @command="(cmd: string | number) => onCatCommand(item.task!, cmd)">
                <el-button size="small" :icon="Collection">
                  分类<el-icon style="margin-left: 2px"><ArrowDown /></el-icon>
                </el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item :command="-1" :class="{ 'is-active-cat': !item.task!.categoryId }">未分类</el-dropdown-item>
                    <el-dropdown-item
                      v-for="c in categories"
                      :key="c.id"
                      :command="c.id"
                      :class="{ 'is-active-cat': item.task!.categoryId === c.id }"
                      divided
                    >
                      {{ c.name }}
                    </el-dropdown-item>
                    <el-dropdown-item command="__new" divided :icon="FolderAdd">新建分类…</el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
              <el-button size="small" :icon="Box" @click="onArchive(item.task)">
                {{ item.task.archived ? '取消归档' : '归档' }}
              </el-button>
              <el-button size="small" type="danger" text :icon="Delete" @click="onDelete(item.task)">删除</el-button>
            </div>
          </div>
        </template>
        </template>

        <el-empty v-if="!visibleCards.length && searching" description="没有匹配的笔记" />
        <el-empty
          v-else-if="!visibleCards.length && activeGroup"
          description="该分组还没有笔记：在主页把笔记卡片拖到本分组卡上即可移入"
        />
        <el-empty
          v-else-if="!visibleCards.length && channelMode && !channelBacklog.length"
          description="这个频道还没有任务：去「订阅」页的「动态」板块，点视频的「生成」创建"
        />
        <el-empty v-else-if="!visibleCards.length && !channelMode" description="还没有任务：粘贴一个视频链接开始吧" />
      </div>

      <!-- 频道模式的「回填的历史视频」（2026-12-05-18 从原 /channel/:id 页迁入）：
           订阅时通过「回填」拉取的历史投稿，不是任务；点「生成」才创建任务。
           2026-12-08：行可右键（打开原视频/生成/忽略/批量管理），标题旁「批量管理」按钮兜手机端。 -->
      <section v-if="channelMode && channelBacklog.length" class="wb-backlog" :class="{ 'bl-batch-space': blBatchMode }">
        <div class="wb-backlog-head">
          <span class="wb-backlog-title">回填的历史视频（{{ channelBacklog.length }}）</span>
          <span class="muted wb-backlog-hint">这些是订阅该频道后通过「回填」拉取的历史投稿，点「生成」才会创建任务</span>
          <div style="flex: 1" />
          <!-- 触屏没有右键：入口按钮常显（桌面也可用，比右键更好发现）；批量中换成「退出批量」 -->
          <el-button
            size="small"
            :type="blBatchMode ? 'default' : 'primary'"
            plain
            :icon="Operation"
            :disabled="blBatchBusy"
            @click="blBatchMode ? exitBlBatch() : enterBlBatch()"
          >{{ blBatchMode ? '退出批量' : '批量管理' }}</el-button>
        </div>
        <div class="wb-backlog-list">
          <div
            v-for="v in channelBacklog"
            :key="v.id"
            class="wb-backlog-row"
            :class="{ 'batch-on': blBatchMode && blBatchKeys.includes(v.id) }"
            @contextmenu="onBlRowContextMenu($event, v)"
            @click="onBlRowClick($event, v)"
          >
            <!-- 批量勾选圈（与任务卡 .batch-check 同款；仅批量态显示，点击交由整行处理） -->
            <span v-if="blBatchMode" class="batch-check" :class="{ on: blBatchKeys.includes(v.id) }">
              <el-icon v-if="blBatchKeys.includes(v.id)"><Check /></el-icon>
            </span>
            <div class="wb-bl-cover">
              <!-- 2026-12-06：失败态改用占位图标，不再内联 display:none
                   （内联隐藏会让该节点永久空着，滚动复用/重新加载时也不恢复——#51 同类坑）。
                   封面来源=回填时 flat 列表自带的缩略图（YouTube）或 B站详情接口。 -->
              <img v-if="v.cover && !blCoverFailed.has(v.id)" :src="coverDirect(v)" referrerpolicy="no-referrer" alt=""
                @error="(e: Event) => { if (!onFollowCoverError(e, v)) blCoverFailed.add(v.id) }" />
              <el-icon v-else :size="20"><VideoPlay /></el-icon>
            </div>
            <div class="wb-bl-main">
              <!-- 2026-12-06 用户需求「频道页面回填的历史视频也要能点击视频标题跳转到原视频」：
                   与订阅页动态卡片同一口径——外链新窗口打开平台原页，不打断在频道页挑视频的流程；
                   缺 videoUrl 的条目退回纯文本（不做点了没反应的假链接）。 -->
              <a
                v-if="v.videoUrl"
                class="wb-bl-name wb-bl-name-link"
                :href="v.videoUrl"
                target="_blank"
                rel="noopener"
                :title="`打开原视频：${v.title || ''}`"
              >{{ v.title || '(暂无标题)' }}</a>
              <div v-else class="wb-bl-name" :title="v.title || ''">{{ v.title || '(暂无标题)' }}</div>
              <div class="wb-bl-meta">
                <span v-if="v.duration">{{ blFmtDur(v.duration) }}</span>
                <span v-if="blFmtTime(v)">· {{ blFmtTime(v) }}</span>
              </div>
            </div>
            <div class="wb-bl-actions">
              <el-button size="small" type="primary" :loading="backlogCreatingId === v.id" :disabled="blBatchMode || blBatchBusy" @click.stop="genFromBacklog(v)">生成</el-button>
              <el-button size="small" text :disabled="blBatchMode || blBatchBusy" @click.stop="skipBacklog(v)">忽略</el-button>
            </div>
          </div>
        </div>
      </section>

      <!-- 回填历史视频的批量操作条（2026-12-08）：独立于任务卡批量条（只有 生成/忽略 两个动作）。
           手机端两行排布（复用 .batch-bar 的媒体查询），操作按钮居中 -->
      <div v-if="blBatchMode" class="batch-bar bl-batch-bar">
        <div class="batch-head">
          <el-checkbox
            style="margin-right: 0"
            :model-value="blBatchAllSelected"
            :indeterminate="blBatchSomeSelected"
            :disabled="blBatchBusy"
            @change="toggleBlBatchAll"
          >全选</el-checkbox>
          <span class="batch-count">
            <template v-if="blBatchBusy">{{ blBatchMsg || '处理中…' }}</template>
            <template v-else>已选 {{ blBatchKeys.length }} / {{ channelBacklog.length }} 条历史视频</template>
          </span>
        </div>
        <div class="batch-actions">
          <el-button size="small" type="primary" :icon="VideoPlay" :disabled="!blBatchKeys.length || blBatchBusy" :loading="blBatchBusy" @click="blBatchGenerate">批量生成</el-button>
          <el-button size="small" :disabled="!blBatchKeys.length || blBatchBusy" @click="blBatchSkip">批量忽略</el-button>
          <el-button size="small" text :disabled="blBatchBusy" @click="exitBlBatch">完成</el-button>
        </div>
      </div>

      <!-- 回填历史视频行右键菜单（2026-12-08 用户需求，条目与任务卡/空白菜单不同）：
           打开原视频 / 生成 / 忽略 / 批量管理。Teleport 到 body，点击/滚动/Esc 收起 -->
      <Teleport to="body">
        <div
          v-if="blCtx.visible && blCtx.item"
          ref="blCtxEl"
          class="ctx-menu"
          :style="{ left: blCtx.x + 'px', top: blCtx.y + 'px' }"
          @contextmenu.prevent.stop
          @click.stop
        >
          <a
            v-if="blCtx.item.videoUrl"
            class="ctx-item"
            :href="blCtx.item.videoUrl"
            target="_blank"
            rel="noopener"
            @click="closeBlCtxMenu"
          >
            <el-icon><Link /></el-icon>打开原视频
          </a>
          <div class="ctx-sep" />
          <button class="ctx-item primary" @click="onBlCtxCmd((v) => genFromBacklog(v))">
            <el-icon><VideoPlay /></el-icon>生成
          </button>
          <button class="ctx-item" @click="onBlCtxCmd((v) => skipBacklog(v))">
            <el-icon><Box /></el-icon>忽略
          </button>
          <div class="ctx-sep" />
          <button class="ctx-item" @click="onBlCtxCmd((v) => enterBlBatch(v))">
            <el-icon><Operation /></el-icon>批量管理
          </button>
        </div>
      </Teleport>

      <!-- 批量管理浮动操作条（右键菜单「批量管理」进入，Esc/「完成」退出）：点卡片勾选，解散仅选中分组时出现。
           head=全选+计数 / actions=操作按钮组；手机端两行排布（操作按钮居中一行），桌面单行右对齐 -->
      <div v-if="batchMode" class="batch-bar">
        <div class="batch-head">
          <el-checkbox
            style="margin-right: 0"
            :model-value="batchAllSelected"
            :indeterminate="batchSomeSelected"
            @change="toggleBatchAll"
          >全选</el-checkbox>
          <span class="batch-count">已选 {{ batchKeys.length }} 项</span>
        </div>
        <div class="batch-actions">
          <!-- 频道模式无分组体系：移动 / 分组 / 解散 都不出现 -->
          <el-button v-if="!channelMode" size="small" type="primary" :disabled="!batchKeys.length || batchBusy" @click="onBatchMove">
            <el-icon style="margin-right: 2px"><Position /></el-icon>移动
          </el-button>
          <el-button v-if="!channelMode" size="small" :disabled="!batchKeys.length || batchBusy" @click="onBatchGroup">分组</el-button>
          <!-- 批量分类：只作用于选中的笔记（分组项忽略）；全部选中笔记同分类时高亮对应项 -->
          <el-dropdown trigger="click" :persistent="false" @command="onBatchCategory">
            <el-button size="small" :disabled="!batchSelNotes.length || batchBusy">
              <el-icon style="margin-right: 2px"><Collection /></el-icon>分类
              <el-icon style="margin-left: 2px"><ArrowDown /></el-icon>
            </el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item :command="-1" :class="{ 'is-active-cat': batchCommonCat === null }">未分类</el-dropdown-item>
                <el-dropdown-item
                  v-for="c in categories"
                  :key="c.id"
                  :command="c.id"
                  :class="{ 'is-active-cat': batchCommonCat === c.id }"
                  divided
                >
                  {{ c.name }}
                </el-dropdown-item>
                <el-dropdown-item command="__new" divided :icon="FolderAdd">新建分类…</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-button
            size="small"
            :disabled="!batchSelNotes.length || batchBusy"
            @click="onBatchArchive"
          >{{ batchAllArchived ? '取消归档' : '归档' }}</el-button>
          <el-button v-if="batchSelGroups.length" size="small" :disabled="batchBusy" @click="onBatchDisband">解散</el-button>
          <el-button
            size="small"
            :disabled="!batchKeys.length || batchBusy"
            @click="dlDlg.visible = true"
          >
            <el-icon style="margin-right: 2px"><Download /></el-icon>下载
          </el-button>
          <el-button size="small" type="danger" plain :disabled="!batchKeys.length || batchBusy" @click="onBatchDelete">删除</el-button>
          <el-button size="small" text :disabled="batchBusy" @click="exitBatch">完成</el-button>
        </div>
      </div>

      <!-- 简洁模式右键菜单（Teleport 到 body；点击/右键/滚动/Esc 收起，动作执行后统一收起） -->
      <Teleport to="body">
        <div
          v-if="ctxMenu.visible && ctxMenu.item"
          ref="ctxMenuEl"
          class="ctx-menu"
          :style="{ left: ctxMenu.x + 'px', top: ctxMenu.y + 'px' }"
          @contextmenu.prevent.stop
          @mouseenter="cancelCtxClose"
          @mouseleave="scheduleCtxClose"
        >
          <template v-if="ctxMenu.item.type === 'group'">
            <button class="ctx-item primary" @click="onCtxCmd((it) => openGroup(it.id))">
              <el-icon><FolderOpened /></el-icon>打开分组
            </button>
            <button class="ctx-item" @click="onCtxCmd((it) => onRenameGroup(groups.find((g) => g.id === it.id)!))">
              <el-icon><EditPen /></el-icon>重命名
            </button>
            <button class="ctx-item" @click="onCtxCmd((it) => openMoveDialog([it]))">
              <el-icon><Position /></el-icon>移动到…
            </button>
            <button class="ctx-item" @click="onCtxCmd((it) => onDisbandGroup(groups.find((g) => g.id === it.id)!))">
              <el-icon><FolderRemove /></el-icon>解散分组
            </button>
            <button class="ctx-item" @click="onCtxCmd(() => (groupDialogVisible = true))">
              <el-icon><Folder /></el-icon>分组管理
            </button>
            <div class="ctx-sep" />
            <button class="ctx-item" @click="onCtxCmd((it) => enterBatch(it))">
              <el-icon><Operation /></el-icon>批量管理
            </button>
            <button class="ctx-item danger" @click="onCtxCmd((it) => onDeleteGroup(groups.find((g) => g.id === it.id)!))">
              <el-icon><Delete /></el-icon>删除分组
            </button>
          </template>
          <template v-else-if="ctxMenu.item.task">
            <button
              v-if="ctxMenu.item.task.status === 'FAILED'"
              class="ctx-item primary"
              @click="onCtxCmd((it) => onRetry(it.task!.id))"
            >
              <el-icon><RefreshRight /></el-icon>重试
            </button>
            <button v-else class="ctx-item primary" @click="onCtxCmd((it) => open(it.task!))">
              <el-icon><FolderOpened /></el-icon>打开笔记
            </button>
            <div class="ctx-sep" />
            <!-- 重构（2026-11-28 用户需求）：悬浮展开三目标子菜单（与笔记分类同款），仅已完成任务显示；排在移动到… 前面（用户二轮指令） -->
            <div
              v-if="ctxMenu.item.task.status === 'DONE'"
              class="ctx-item has-sub"
              @mouseenter="openRegenSub"
              @mouseleave="scheduleRegenSubClose"
              @click.stop="openRegenSub($event)"
            >
              <el-icon><RefreshRight /></el-icon>重构
              <span class="ctx-arrow">▶</span>
            </div>
            <button v-if="!channelMode" class="ctx-item" @click="onCtxCmd((it) => openMoveDialog([it]))">
              <el-icon><Position /></el-icon>移动到…
            </button>
            <!-- 笔记分类：悬浮展开全部分类子菜单（Windows 桌面式），当前分类高亮 -->
            <div
              class="ctx-item has-sub"
              @mouseenter="openCatSub"
              @mouseleave="scheduleCatSubClose"
              @click.stop="catSub.visible = !catSub.visible"
            >
              <el-icon><Notebook /></el-icon>笔记分类
              <span class="ctx-arrow">▶</span>
            </div>
            <button class="ctx-item" @click="onCtxCmd(() => (catDialogVisible = true))">
              <el-icon><Collection /></el-icon>分类管理
            </button>
            <div class="ctx-sep" />
            <button class="ctx-item" @click="onCtxCmd((it) => enterBatch(it))">
              <el-icon><Operation /></el-icon>批量管理
            </button>
            <button class="ctx-item" @click="onCtxCmd((it) => onArchive(it.task!))">
              <el-icon><Box /></el-icon>{{ ctxMenu.item.task.archived ? '取消归档' : '归档' }}
            </button>
            <button class="ctx-item danger" @click="onCtxCmd((it) => onDelete(it.task!))">
              <el-icon><Delete /></el-icon>删除
            </button>
          </template>
        </div>

        <!-- 笔记分类子菜单（悬浮「笔记分类」右侧展开，Windows 桌面式；当前分类高亮） -->
        <div
          v-if="catSub.visible"
          ref="catSubEl"
          class="ctx-sub"
          :style="{ left: catSub.x + 'px', top: catSub.y + 'px' }"
          @mouseenter="cancelCtxClose"
          @mouseleave="scheduleCtxClose"
          @contextmenu.prevent.stop
        >
          <button
            class="ctx-item"
            :class="{ 'is-active': !ctxMenu.item?.task?.categoryId }"
            @click="onCtxCmd((it) => onCatCommand(it.task!, -1))"
          >未分类</button>
          <button
            v-for="c in categories"
            :key="c.id"
            class="ctx-item"
            :class="{ 'is-active': ctxMenu.item?.task?.categoryId === c.id }"
            @click="onCtxCmd((it) => onCatCommand(it.task!, c.id))"
          >{{ c.name }}</button>
          <div class="ctx-sep" />
          <button class="ctx-item" @click="onCtxCmd((it) => onCatCommand(it.task!, '__new'))">
            <el-icon><FolderAdd /></el-icon>新建分类…
          </button>
        </div>
      </Teleport>

      <!-- 重构子菜单（悬浮「重构」右侧展开，与笔记分类子菜单同款）：三目标确认后走 regenTask -->
      <Teleport to="body">
        <div
          v-if="regenSub.visible"
          ref="regenSubEl"
          class="ctx-sub"
          :style="{ left: regenSub.x + 'px', top: regenSub.y + 'px' }"
          @mouseenter="cancelCtxClose"
          @mouseleave="scheduleCtxClose"
          @contextmenu.prevent.stop
        >
          <button class="ctx-item" @click="onCtxCmd((it) => onCtxRegen(it.task!, 'transcript'))">
            <el-icon><RefreshRight /></el-icon>重构文稿
          </button>
          <button class="ctx-item" @click="onCtxCmd((it) => onCtxRegen(it.task!, 'summary'))">
            <el-icon><RefreshRight /></el-icon>重构总结
          </button>
          <button class="ctx-item" @click="onCtxCmd((it) => onCtxRegen(it.task!, 'mindmap'))">
            <el-icon><RefreshRight /></el-icon>重构导图
          </button>
        </div>
      </Teleport>

      <!-- 空白处右键工具栏（正常/简洁模式都有；Teleport 到 body，动作执行后统一收起） -->
      <Teleport to="body">
        <div
          v-if="blankMenu.visible"
          ref="blankMenuEl"
          class="ctx-menu blank-menu"
          :style="{ left: blankMenu.x + 'px', top: blankMenu.y + 'px' }"
          @contextmenu.prevent.stop
          @mouseenter="cancelBlankClose"
          @mouseleave="scheduleBlankClose"
        >
          <button class="ctx-item" @click="toggleArchived">
            <el-icon><Box /></el-icon>{{ uiPrefs.showArchived ? '隐藏归档' : '显示归档' }}
          </button>
          <!-- 频道模式无分组体系：分组开关与分组管理都隐藏 -->
          <button v-if="!channelMode" class="ctx-item" @click="toggleGroups">
            <el-icon><Folder /></el-icon>{{ uiPrefs.showGroups ? '取消分组' : '开启分组' }}
          </button>
          <div class="ctx-sep" />
          <button v-if="!batchMode && !channelMode" class="ctx-item" @click="closeBlankMenu(); groupDialogVisible = true">
            <el-icon><Folder /></el-icon>分组管理
          </button>
          <button v-if="!batchMode" class="ctx-item" @click="closeBlankMenu(); catDialogVisible = true">
            <el-icon><Collection /></el-icon>分类管理
          </button>
          <button v-if="!batchMode" class="ctx-item" @click="enterBatch()">
            <el-icon><Operation /></el-icon>批量管理
          </button>
          <div v-if="!batchMode" class="ctx-sep" />
          <button class="ctx-item" @click="goBlankPage('/notes')">
            <el-icon><Notebook /></el-icon>笔记页面
          </button>
          <button class="ctx-item" @click="goBlankPage('/vocab')">
            <el-icon><Collection /></el-icon>生词本页面
          </button>
          <div class="ctx-sep" />
          <button class="ctx-item" :disabled="summary.loading" @click="onToggleSummaryFromMenu">
            <el-icon v-if="summary.on"><Check /></el-icon>
            <span v-else style="width: 1em" />
            {{ summary.on ? '总结开启' : '总结关闭' }}
          </button>
        </div>
      </Teleport>

      <UploadDialog v-model="uploadVisible" :group-id="activeGroupId" @created="() => refresh()" />

      <!-- 批量下载弹窗（2026-12-05 抽成共享组件，与频道页共用同一份实现） -->
      <!-- 回填区生成前选总结模板（2026-12-08）：设置→常规「生成时选择总结模板」开时才弹 -->
      <FollowTemplatePickDialog v-model:visible="blTplPickVisible" :count="blTplPickCount" @confirm="onBlTplPickConfirm" @cancel="blTplPickAction = null" />
      <BatchDownloadDialog
        v-model="dlDlg.visible"
        :tasks="dlTargets"
        :root-group="activeGroupId ?? 0"
        @done="onBatchDownloadDone"
      />


      <!-- 分类管理 -->
      <el-dialog
        :persistent="false"
        ref="catDlgEl"
        v-model="catDialogVisible"
        title="分类管理"
        :width="catDlgFull ? '100%' : '460px'"
        :fullscreen="catDlgFull"
        class="wb-cat-dialog"
      >
        <template #header>
          <span class="el-dialog__title" role="heading" aria-level="2">分类管理</span>
          <DialogMaxBtn :full="catDlgFull" @toggle="catDlgFull = !catDlgFull" />
        </template>
        <DialogResizeHandles v-if="catDialogVisible && !catDlgFull" @start="catRz.start" />
        <div style="display: flex; gap: 8px; margin-bottom: 14px">
          <el-input v-model="newCatName" placeholder="新分类名称" maxlength="32" @keyup.enter="onCreateCategoryInline" />
          <el-button type="primary" :disabled="!newCatName.trim()" @click="onCreateCategoryInline">新建</el-button>
        </div>
        <el-empty v-if="!categories.length" description="还没有分类" :image-size="60" />
        <div v-for="c in categories" :key="c.id" class="cat-row">
          <span class="cat-name">{{ c.name }}</span>
          <span class="muted">{{ c.taskCount }} 个任务</span>
          <div style="flex: 1" />
          <el-button size="small" text @click="onRenameCategory(c)">重命名</el-button>
          <el-button size="small" type="danger" text @click="onDeleteCategory(c)">删除</el-button>
        </div>
      </el-dialog>

      <!-- 分组管理 -->
      <el-dialog
        :persistent="false"
        ref="groupDlgEl"
        v-model="groupDialogVisible"
        title="分组管理"
        :width="groupDlgFull ? '100%' : '560px'"
        :fullscreen="groupDlgFull"
        class="wb-group-dialog"
      >
        <template #header>
          <span class="el-dialog__title" role="heading" aria-level="2">分组管理</span>
          <DialogMaxBtn :full="groupDlgFull" @toggle="groupDlgFull = !groupDlgFull" />
        </template>
        <DialogResizeHandles v-if="groupDialogVisible && !groupDlgFull" @start="groupRz.start" />
        <div style="display: flex; gap: 8px; margin-bottom: 14px">
          <el-input v-model="newGroupName" :placeholder="newGroupPlaceholder" maxlength="32" @keyup.enter="onCreateGroupInline" />
          <el-button type="primary" :disabled="!newGroupName.trim()" @click="onCreateGroupInline">新建</el-button>
        </div>
        <div class="muted" style="margin-bottom: 12px">
          点分组行选中它（再点一次取消），新建的分组会成为它的子分组；不选中则建为顶级分组。
          创建时需从对应层勾选至少一张卡片（分组或笔记）移入，不会产生空分组；分组顺序与工作台一致。
        </div>
        <el-empty v-if="!groups.length" description="还没有分组" :image-size="60" />
        <div v-else class="gm-tree">
          <div
            v-for="row in groupRows"
            :key="row.g.id"
            class="gm-row"
            :class="{ 'is-selected': selectedManageGroupId === row.g.id }"
            :style="{ paddingLeft: row.depth * 18 + 4 + 'px' }"
            @click="onSelectManageRow(row.g)"
          >
            <span
              class="gm-arrow"
              :class="{ 'is-collapsed': !expandedIds.has(row.g.id), 'is-leaf': subGroupCountOf(row.g.id) === 0 }"
              @click.stop="toggleExpand(row.g.id)"
            >
              <el-icon><ArrowDown /></el-icon>
            </span>
            <span class="gm-icon">📁</span>
            <span class="gm-name" :title="row.g.name">{{ row.g.name }}</span>
            <span class="gm-count">{{ groupCountLabel(row.g) }}</span>
            <div class="gm-actions" @click.stop>
              <el-button size="small" text type="primary" @click="openGroup(row.g.id); groupDialogVisible = false">打开</el-button>
              <el-button size="small" text @click="onDisbandGroup(row.g)">解散</el-button>
              <el-button size="small" text @click="onRenameGroup(row.g)">重命名</el-button>
              <el-button size="small" type="danger" text @click="onDeleteGroup(row.g)">删除</el-button>
            </div>
          </div>
        </div>
      </el-dialog>

      <!-- 订阅创作者确认（#47 2026-12-05-7 改名）：粘贴 space.bilibili.com/{uid} 或 YouTube 频道链接时弹出。
           这里把「纯主页 URL 走建任务逐集覆盖」的静默坑堵住，同时给用户订阅入口。 -->
      <el-dialog v-model="followDlg.visible" title="检测到创作者主页" width="440px" append-to-body :persistent="false">
        <div style="line-height: 1.75; font-size: 13px">
          这个链接是<b>{{ followDlg.platform === 'bilibili' ? 'B站' : 'YouTube' }} 创作者主页</b>，不是单个视频。
          <br />
          要把它当作「订阅」来源吗？订阅后只<b>探测新视频并提醒</b>，不会自动建任务——
          每个视频都要你自己点「生成」。
          <div style="margin-top: 12px; display: flex; align-items: center; gap: 8px">
            <span style="color: var(--v2n-text-dim)">回填：</span>
            <el-select v-model="followDlg.backfill" size="small" style="width: 170px">
              <el-option :value="0" label="不回填" />
              <el-option :value="10" label="最近 10 条" />
              <el-option :value="20" label="最近 20 条" />
              <el-option :value="50" label="最近 50 条" />
            </el-select>
          </div>
          <div style="margin-top: 10px; font-size: 12px; color: var(--v2n-text-dim)">
            创作者 ID：{{ followDlg.uid }}
            <template v-if="followDlg.platform === 'bilibili'">
              <br />B站检查需要登录 Cookie（Cookie 管理里扫码登录）。
            </template>
          </div>
        </div>
        <template #footer>
          <el-button @click="followDlg.visible = false">取消</el-button>
          <el-button :loading="followSubmitting" @click="confirmFollow('only')">仅订阅</el-button>
          <el-button type="primary" :loading="followSubmitting" @click="confirmFollow('backfill')">
            订阅并回填 {{ followDlg.backfill }} 条
          </el-button>
        </template>
      </el-dialog>

      <!-- 移动到…（单卡菜单/批量条共用）：目标=工作台顶层或任一深度分组；分组自身/后代不可选（防成环），单项标注当前层 -->
      <el-dialog v-model="moveDlg.visible" title="移动到…" width="440px" append-to-body :persistent="false">
        <div class="muted" style="margin-bottom: 10px">
          <template v-if="moveDlg.targets.length === 1">
            移动{{ moveDlg.targets[0].type === 'group' ? '分组' : '笔记' }}「{{ moveDlg.targets[0].label }}」到：
          </template>
          <template v-else>移动选中的 {{ moveDlg.targets.length }} 项（笔记/分组）到：</template>
        </div>
        <div class="mv-tree">
          <div
            class="mv-row"
            :class="{ 'is-selected': moveDlg.picked && moveDlg.target === null, 'is-disabled': isMoveRowDisabled(null) }"
            @click="pickMoveTarget(null)"
          >
            <span class="mv-icon">🏠</span>
            <span class="mv-name">工作台（顶层）</span>
            <span v-if="moveCurrentId === null" class="mv-cur">当前</span>
          </div>
          <div
            v-for="row in moveTreeRows"
            :key="row.g.id"
            class="mv-row"
            :class="{ 'is-selected': moveDlg.picked && moveDlg.target === row.g.id, 'is-disabled': isMoveRowDisabled(row.g.id) }"
            :style="{ paddingLeft: row.depth * 18 + 4 + 'px' }"
            @click="pickMoveTarget(row.g.id)"
          >
            <!-- 展开箭头（样式复用分组管理的 gm-arrow）：有子分组才显示，点箭头只折叠不选中 -->
            <span
              class="gm-arrow"
              :class="{ 'is-collapsed': !moveExpandedIds.has(row.g.id), 'is-leaf': subGroupCountOf(row.g.id) === 0 }"
              @click.stop="toggleMoveExpand(row.g.id)"
            >
              <el-icon><ArrowDown /></el-icon>
            </span>
            <span class="mv-icon">📁</span>
            <span class="mv-name" :title="row.g.name">{{ row.g.name }}</span>
            <span class="mv-count">{{ groupCountLabel(row.g) }}</span>
            <span v-if="moveCurrentId === row.g.id" class="mv-cur">当前</span>
          </div>
        </div>
        <template #footer>
          <el-button @click="moveDlg.visible = false">取消</el-button>
          <el-button type="primary" :disabled="!moveDlg.picked || batchBusy" @click="confirmMove">移动</el-button>
        </template>
      </el-dialog>

      <!-- 新建分组第二步：勾选移入的卡片（至少一张，避免空分组） -->
      <el-dialog v-model="managePickerVisible" :title="`选择移入「${newGroupName.trim() || '新分组'}」的卡片`" width="480px" append-to-body :persistent="false">
        <div class="muted" style="margin-bottom: 10px">
          从「{{ pickerSourceLabel }}」的 {{ pickerCandidates.length }} 张卡片中勾选（按工作台当前顺序排列），
          创建后按勾选顺序移入{{ selectedManageGroup ? `「${selectedManageGroup.name}」的子分组` : '新顶级分组' }}。
        </div>
        <div class="gm-pick-list">
          <el-checkbox-group v-model="pickerChecked">
            <div v-for="c in pickerCandidates" :key="c.key" class="gm-pick-row">
              <el-checkbox :value="c.key">
                <span class="gm-pick-label">{{ c.type === 'group' ? '📁' : '📄' }} {{ c.label }}</span>
              </el-checkbox>
            </div>
          </el-checkbox-group>
        </div>
        <template #footer>
          <span class="muted" style="float: left; line-height: 32px">至少勾选一张卡片</span>
          <el-button @click="managePickerVisible = false">取消</el-button>
          <el-button type="primary" :disabled="!pickerChecked.length" @click="confirmManageCreate">创建</el-button>
        </template>
      </el-dialog>

      </div>
    </div>
  </div>
</template>
