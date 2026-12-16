<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  Back, Notebook, Search, Collection, Folder, FolderAdd, ArrowDown, FolderOpened, FolderRemove,
  EditPen, Delete, Position, Operation, Check,
} from '@element-plus/icons-vue'
import { listNoteSummaries, type NoteSummaryVO } from '@/api/learn'
import { compareIssueNo } from '@/utils/issueSort'
import {
  listGroups, createGroup, renameGroup, deleteGroup, moveGroup, setTaskGroup,
  listCategories, createCategory, renameCategory, deleteCategory, setTaskCategory, deleteTask,
  listTasks, moveBoardCard,
} from '@/api/tasks'
import type { CategoryVO, GroupVO, TaskVO } from '@/api/types'
import { uiPrefs } from '@/stores/uiPrefs'
import { isNarrow, isTouch } from '@/composables/useDevice'
import { fuzzyScore } from '@/utils/fuzzy'
import { backLabelOf, readBack, withBack } from '@/utils/nav'
import DialogMaxBtn from '@/components/player/DialogMaxBtn.vue'
import DialogResizeHandles from '@/components/player/DialogResizeHandles.vue'
import { useDialogResize } from '@/composables/useDialogResize'

/**
 * 首页「笔记」入口（以视频为单位聚合笔记+句收藏）：
 * - 仅收藏无笔记的视频也进本页；封面显示「N 条笔记 · M 收藏」；
 * - 员工场景复用工作台同套管理（数据就是任务，接口全复用）：卡片分类/移动到…/分组导航与分组管理/
 *   分类管理/批量管理（移动/分组/分类/解散/删除）/分类筛选/排序/模糊搜索/右键菜单；
 * - 自定义排序下与工作台同款拖拽：长按进入拖动（触屏悬而未决=松手弹菜单/移动转拖动）、
 *   拖到视频卡上合并建组、拖到分组卡上入组、组卡互拖挂子分组、组页拖到返回条移出、空白处调整顺序——
 *   本页是任务子集视图，可见卡落点下标经 toLayerIndex 换算成全层规范序列下标后再落库；
 * - 简洁模式（设置→常规，全角色）：卡片操作行隐藏、点卡片直接打开、菜单走右键/长按；
 * - 买家场景纯浏览（搜索+排序+双计数，无管理件——分类/移动对平台内容会 403）。
 * - 样式复用 main.css 全局工作台类（task-card、batch-、ctx-、mv-、gm- 前缀类），手机端媒体查询自动生效。
 */
const router = useRouter()
const route = useRoute()
/** 开源单用户版：本机即管理者，笔记管理套件始终可用 */
const manage = computed(() => true)

const rows = ref<NoteSummaryVO[]>([])
const groups = ref<GroupVO[]>([])
const categories = ref<CategoryVO[]>([])
const loading = ref(true)
const loadError = ref('')

/** 2026-12-08「从哪进回哪」：有 ?back= 就回来源页（如频道页），否则回工作台/素材库 */
const backTo = readBack(route.query)
const backLabel = computed(() => backLabelOf(backTo) || '工作台')
function goBack() {
  router.push(backTo || '/workbench')
}

async function loadRows() {
  rows.value = await listNoteSummaries()
}
async function loadGroups() {
  // 2026-12-06 分组隔离：笔记页拉自己的分组树（scope=notes），与工作台完全独立
  groups.value = await listGroups('notes')
  if (!groupTreeInitDone) {
    groupTreeInitDone = true
    expandedIds.value = new Set(groups.value.map((g) => g.id)) // 首次默认全部展开
  }
}
async function loadCategories() {
  categories.value = await listCategories()
}

/* ---------- 全量任务（拖拽落位换算用，员工） ---------- */
/** 该用户全部任务（archived=null=全部含归档，归档卡在规范序列层尾段落）：笔记页网格是「有笔记/收藏」的
 *  子集视图，而拖拽落库的 index 是全层规范序列下标——落点必须经 toLayerIndex 换算，不能直接用子集下标 */
const allTasks = ref<TaskVO[]>([])
const TASK_PAGE_SIZE = 100
const TASK_MAX_PAGES = 20

async function loadAllTasks() {
  try {
    const first = await listTasks({ status: 'ALL', page: 1, size: TASK_PAGE_SIZE })
    const records = [...first.records]
    const pages = Math.min(Math.ceil(first.total / TASK_PAGE_SIZE), TASK_MAX_PAGES)
    const rest = await Promise.all(
      Array.from({ length: pages - 1 }, (_, i) => listTasks({ status: 'ALL', page: i + 2, size: TASK_PAGE_SIZE })),
    )
    for (const p of rest) records.push(...p.records)
    allTasks.value = records
  } catch {
    /* 换算数据缺失时拖拽落位退化为末尾插入，不阻断页面 */
  }
}

/** 管理（员工）操作后的统一刷新：聚合行 + 分组 + 全量任务三者同步拉全，避免换算用旧数据 */
async function reloadBoard() {
  await Promise.all([loadRows(), loadGroups(), loadAllTasks()])
}

async function loadAll() {
  await Promise.all([loadRows(), loadGroups(), loadCategories()])
  if (manage.value) loadAllTasks() // 不阻塞首屏；拖拽前就绪即可
}

onMounted(async () => {
  try {
    await loadAll()
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
})

/* ---------- 筛选 / 排序 / 搜索 ---------- */
const catFilter = ref<'all' | 'none' | number>('all')
/** recent=最近动态（笔记/收藏最后时间）；created=视频创建时间；custom=自定义（棋盘序号，可拖拽调整顺序/建组/入组） */
const sortBy = ref<'recent' | 'created' | 'custom'>('recent')
const searchQuery = ref(typeof route.query.q === 'string' ? route.query.q : '')
const searching = computed(() => searchQuery.value.trim().length > 0)

/** 分类筛选本地过滤（聚合行自带 categoryId，无需回服务端） */
const shownRows = computed(() => {
  if (catFilter.value === 'all') return rows.value
  if (catFilter.value === 'none') return rows.value.filter((r) => !r.categoryId)
  return rows.value.filter((r) => r.categoryId === catFilter.value)
})
const catNameOf = (r: NoteSummaryVO) => categories.value.find((c) => c.id === r.categoryId)?.name

/**
 * 分类下拉计数（2026-12-14 用户 bug 修复）：必须与**笔记页列表**同口径。
 * 本页 rows = 「有笔记或收藏」的视频（后端 noteSummaries 聚合）；原下拉 label 用的是
 * categories() 的 `taskCount`（该分类下**全部任务数**，含从没写过笔记的视频）——
 * 用户实测「提升 (27)」但笔记里只有几个视频，数字对不上。改为按 rows 本地计数（与 shownRows 的过滤完全一致）。
 */
const catCount = (id: number) => rows.value.filter((r) => r.categoryId === id).length
/** 未分类计数（同一口径：本页可见集合里没有分类的视频数） */
const catCountNone = computed(() => rows.value.filter((r) => !r.categoryId).length)

/** 设置「显示筛选器」关（默认，2026-12-08 用户需求）→ 分类筛选与排序回落默认，
 *  避免「控件看不见、列表却仍被旧筛选过滤」的隐身状态（搜索词不动，搜索框仍显示可用）。 */
watch(
  () => uiPrefs.showFilters,
  (on) => {
    if (on) return
    catFilter.value = 'all'
    sortBy.value = 'recent'
  },
  { immediate: true },
)

/* ---------- 分组导航（与工作台同模型：分组卡混排 + 组页 + 子分组；无拖拽） ---------- */
const activeGroupId = ref<number | null>(null)
const activeGroup = computed(() => groups.value.find((g) => g.id === activeGroupId.value) ?? null)
const groupDialogVisible = ref(false)

watch(
  () => uiPrefs.showGroups,
  (v) => {
    if (!v) closeGroup() // 不显示分组时退出组内视图
  },
)

function openGroup(id: number) {
  activeGroupId.value = id
}
function closeGroup() {
  // 嵌套分组：从子分组返回上一层（父分组）；顶级分组的上一层是顶层
  const parent = groups.value.find((g) => g.id === activeGroupId.value)?.parentId ?? null
  activeGroupId.value = parent
}

/** 当前筛选下每个分组的可见视频（分类/搜索过滤后） */
const visibleNotesByGroup = computed(() => {
  const map = new Map<number, NoteSummaryVO[]>()
  for (const r of shownRows.value) {
    // 2026-12-06 分组隔离：笔记页读自己的归属列（notesGroupId），不碰工作台 groupId
    const gid = r.notesGroupId
    if (gid == null) continue
    const arr = map.get(gid)
    if (arr) arr.push(r)
    else map.set(gid, [r])
  }
  return map
})

/** 分组内可见视频数（递归含所有后代子分组）；只数直属会导致中间层组被误判为空而整层隐藏 */
function visibleCountOf(groupId: number): number {
  let n = visibleNotesByGroup.value.get(groupId)?.length ?? 0
  for (const g of groups.value) {
    if (g.parentId === groupId) n += visibleCountOf(g.id)
  }
  return n
}
function subGroupCountOf(groupId: number): number {
  return groups.value.filter((g) => g.parentId === groupId).length
}

/* ---------- 卡片序列 ---------- */
type CardItem = {
  key: string
  type: 'group' | 'note'
  id: number
  boardOrder: number | null
  label: string
  row?: NoteSummaryVO
}

const toGroupItem = (g: GroupVO): CardItem => ({
  key: `g${g.id}`, type: 'group', id: g.id, boardOrder: g.boardOrder, label: g.name,
})
const toNoteItem = (r: NoteSummaryVO): CardItem => ({
  // 2026-12-06 分组隔离：笔记页用自己的顺序列（notesBoardOrder）
  key: `t${r.taskId}`, type: 'note', id: r.taskId, boardOrder: r.notesBoardOrder, label: r.title || '未命名视频', row: r,
})

/** 买家「按期号排序」选项守卫：列表中至少一条带 issueNo 才显示 */
const hasIssuedRows = computed(() => rows.value.some((r) => !!r.issueNo))

/** 排序键：字符串时间（yyyy-MM-dd HH:mm:ss）字典序即时间序 */
function sortTimeOf(r: NoteSummaryVO): string {
  return sortBy.value === 'created' ? r.createdAt || '' : r.lastNoteAt || ''
}
/** 非自定义排序：分组卡恒排最前（棋盘序），视频按所选时间键新在前 */
function cmpCard(a: CardItem, b: CardItem): number {
  if (sortBy.value !== 'custom') {
    if (a.type !== b.type) return a.type === 'group' ? -1 : 1
    if (a.type === 'group') {
      const oa = a.boardOrder ?? -1
      const ob = b.boardOrder ?? -1
      if (oa !== ob) return oa - ob
      return b.id - a.id
    }
    const ta = sortTimeOf(a.row!)
    const tb = sortTimeOf(b.row!)
    if (ta !== tb) return ta < tb ? 1 : -1 // 新在前
    return b.id - a.id
  }
  // 自定义排序：员工=棋盘序号（与服务端规范序列同口径，拖拽可调）；
  // 买家=按期号自然升序（2026-11-16：名不副实的「自定义排序」对买家改为真期号口径，买家无拖拽）
  if (!manage.value) {
    return compareIssueNo(a.row ?? {}, b.row ?? {})
  }
  const oa = a.boardOrder ?? -1
  const ob = b.boardOrder ?? -1
  if (oa !== ob) return oa - ob
  if (a.type !== b.type) return a.type === 'group' ? -1 : 1
  return b.id - a.id
}

/** 显示分组（员工）且筛选后仍有内容的分组才出组卡；不显示分组时组内视频与未分组一样平铺 */
const groupCardsVisible = computed(() =>
  manage.value && uiPrefs.showGroups
    ? groups.value.filter((g) => (g.parentId ?? null) == null && visibleCountOf(g.id) > 0)
    : [],
)
const flatRows = computed(() => {
  if (!(manage.value && uiPrefs.showGroups)) return shownRows.value
  return shownRows.value.filter((r) => !r.notesGroupId)
})

/** 顶层混排序列（分组卡 + 未分组视频卡） */
const mainSequence = computed<CardItem[]>(() => {
  const items: CardItem[] = groupCardsVisible.value.map(toGroupItem)
  for (const r of flatRows.value) items.push(toNoteItem(r))
  return items.sort(cmpCard)
})
/** 组页：子分组卡 + 组内视频 */
const groupNotes = computed(() =>
  activeGroupId.value == null ? [] : shownRows.value.filter((r) => r.notesGroupId === activeGroupId.value),
)
const subGroupCards = computed<CardItem[]>(() =>
  activeGroupId.value == null
    ? []
    : groups.value
        .filter((g) => g.parentId === activeGroupId.value && visibleCountOf(g.id) > 0)
        .map(toGroupItem)
        .sort(cmpCard),
)

/** 分组及所有后代分组的 id 集合（组页内搜索递归找组内视频用） */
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

/** 搜索结果：只搜视频标题（与工作台同款模糊打分）。顶层=全局搜；组页=当前分组及其后代内搜 */
const searchResultCards = computed<CardItem[]>(() => {
  const q = searchQuery.value
  const gid = activeGroupId.value
  const scopeIds = gid == null ? null : groupWithDescendantIds(gid)
  const pool =
    gid == null ? shownRows.value : shownRows.value.filter((r) => r.notesGroupId != null && scopeIds!.has(r.notesGroupId))
  return pool
    .map((r) => ({ it: toNoteItem(r), score: fuzzyScore(r.title || '未命名视频', q) }))
    .filter((c) => c.score > 0)
    .sort((a, b) => b.score - a.score || cmpCard(a.it, b.it))
    .map((c) => c.it)
})

/** 当前视图卡片（搜索中=搜索结果；顶层=混排；组页=子分组卡+组内视频） */
const visibleCards = computed<CardItem[]>(() => {
  if (searching.value) return searchResultCards.value
  if (activeGroupId.value == null) return mainSequence.value
  return [...subGroupCards.value, ...groupNotes.value.map(toNoteItem)].sort(cmpCard)
})

/* ---------- 拖拽体系（移植工作台同款：长按进入拖动 / 触屏悬而未决松手弹菜单 / 拖到卡片上建组入组 / 空白处排序） ---------- */
/** 本页网格是「有笔记/收藏」子集视图，而拖拽落库的 index 是全层规范序列下标——落点必须经 toLayerIndex
 *  换算（否则会插进隐藏卡中间）。仅自定义排序 + 显示分组时可拖拽；时间序/搜索/平铺视图顺序固定。 */
const LONG_PRESS_MS = 500
const armedKey = ref<string | null>(null)
const armedLabel = ref('')
const draggingKey = ref<string | null>(null)
const dropTargetKey = ref<string | null>(null)
const overGroupBar = ref(false)
const gridEl = ref<HTMLElement | null>(null)
const pageScrollEl = ref<HTMLElement | null>(null)
/** 拖动/长按菜单结束后的 350ms 内忽略卡片 click（浏览器松手仍会派发 click，防误打开） */
let dragEndedAt = 0

interface DragState {
  key: string
  type: 'group' | 'note'
  id: number
  el: HTMLElement
  clone: HTMLElement
  startX: number
  startY: number
  lastX: number
  lastY: number
  view: 'main' | 'group'
  touch: boolean
}
let drag: DragState | null = null
const EDGE_ZONE = 64
const EDGE_MAX_SPEED = 16
let autoScrollTimer: number | undefined
let press: { item: CardItem; el: HTMLElement; x: number; y: number; touch: boolean } | null = null
let pressTimer: number | null = null
/** 长按到点后的「悬而未决」态（触屏）：松手=打开操作菜单，移动=转入拖动排序（自定义排序时） */
const pressMenuPending = ref(false)

/** 当前是否允许拖拽：员工 + 自定义排序 + 显示分组 + 非搜索（买家永不进入拖拽 UI 态） */
const dragAllowed = computed(
  () => manage.value && sortBy.value === 'custom' && uiPrefs.showGroups && !searching.value,
)

function disarm() {
  armedKey.value = null
}

/** Esc 取消进行中的拖拽：清理克隆与监听但不落库 */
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
  overGroupBar.value = false
  armedKey.value = null
}

function isInteractive(t: EventTarget | null): boolean {
  return !!(t instanceof Element && t.closest('button, a, input, textarea, .el-dropdown, .el-checkbox'))
}

/** 按下卡片：批量模式不进入拖动/长按（点击=勾选）；触屏长按=悬而未决（松手菜单/移动转拖动），
 *  桌面长按=直接进入拖动（仅自定义排序；其它排序顺序固定不可拖，桌面菜单走右键） */
function onCardPointerDown(e: PointerEvent, item: CardItem) {
  if (batchMode.value || !manage.value) return
  if (e.button !== 0) return // 右键留给卡片菜单
  if (isInteractive(e.target) || press) return
  if (searching.value) return
  const touch = e.pointerType === 'touch'
  if (!touch && !dragAllowed.value) return
  if (armedKey.value === item.key) {
    beginDrag(e.currentTarget as HTMLElement, item, e.clientX, e.clientY, touch)
    e.preventDefault()
    return
  }
  press = { item, el: e.currentTarget as HTMLElement, x: e.clientX, y: e.clientY, touch }
  pressTimer = window.setTimeout(fireLongPress, LONG_PRESS_MS)
  document.addEventListener('pointermove', onPressMove)
  document.addEventListener('pointerup', onPressEnd)
  document.addEventListener('pointercancel', onPressPointerCancel)
  if (touch) {
    // 触摸流兜底：Android 长按被系统接管时会 pointercancel 掐断指针流，触摸事件流不受影响（真机坑）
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
  if (Math.hypot(dx, dy) > 12) {
    if (pressMenuPending.value && press && dragAllowed.value) {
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
  // 悬而未决态不校准原点：阈值按按下点累计位移（慢速拖动也能跨过阈值，真机坑）
  if (!pressMenuPending.value) {
    press.x = e.clientX
    press.y = e.clientY
  }
}

function onPressEnd(e: PointerEvent) {
  if (pressMenuPending.value && press) {
    // 触屏长按松手：打开卡片操作菜单（拖动排序见 onPressMove 分流）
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

/** 指针流被系统长按/滚动接管取消：绝不当松手处理（悬而未决态保留 press，由触摸流监听继续驱动） */
function onPressPointerCancel() {
  if (!press) return
  document.removeEventListener('pointermove', onPressMove)
  document.removeEventListener('pointerup', onPressEnd)
  document.removeEventListener('pointercancel', onPressPointerCancel)
  if (!pressMenuPending.value) cancelPress()
}

function onPressTouchMove(e: TouchEvent) {
  if (!press) return
  const t = e.touches[0]
  if (!t) return
  const dx = t.clientX - press.x
  const dy = t.clientY - press.y
  if (Math.hypot(dx, dy) > 12) {
    if (pressMenuPending.value && press && dragAllowed.value) {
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
  if (!pressMenuPending.value) {
    press.x = t.clientX
    press.y = t.clientY
  }
  if (e.cancelable && pressMenuPending.value) e.preventDefault() // 悬而未决期不吃滚动（移动=拖动意图）
}

function onPressTouchEnd(e: TouchEvent) {
  if (!press) return
  if (pressMenuPending.value && press) {
    const item = press.item
    const t = e.changedTouches[0]
    cancelPress()
    openCtxMenuAt(item, t?.clientX ?? 0, t?.clientY ?? 0)
    return
  }
  cancelPress()
}

function onPressTouchCancel() {
  cancelPress() // 系统级接管（来电等）：整体取消
}

/** 长按到点：触屏=悬而未决（松手弹菜单 / 移动转拖动）；桌面=直接进入拖动（仅自定义排序会走到这） */
function fireLongPress() {
  pressTimer = null
  if (!press) return
  const { item, el, x, y, touch } = press
  if (touch) {
    pressMenuPending.value = true
    armedKey.value = item.key
    armedLabel.value = item.label
    return
  }
  cancelPress()
  armedKey.value = item.key
  armedLabel.value = item.label
  beginDrag(el, item, x, y, false)
}

function beginDrag(el: HTMLElement, item: CardItem, x: number, y: number, fromTouch = false) {
  // 本体留在网格占位，用 fixed 克隆跟随指针（不产生滚动溢出，边缘自动滚动无需坐标补偿）
  const rect = el.getBoundingClientRect()
  const clone = el.cloneNode(true) as HTMLElement
  clone.classList.remove('drag-source', 'drag-armed')
  clone.classList.add('drag-clone')
  clone.style.width = `${rect.width}px`
  clone.style.left = `${rect.left}px`
  clone.style.top = `${rect.top}px`
  document.body.appendChild(clone)
  draggingKey.value = item.key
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
  if (drag) cancelDrag()
}

function onDragMove(ev: PointerEvent) {
  if (!drag) return
  drag.lastX = ev.clientX
  drag.lastY = ev.clientY
  drag.clone.style.transform = `translate(${ev.clientX - drag.startX}px, ${ev.clientY - drag.startY}px)`
  updateDropTarget(ev.clientX, ev.clientY)
  startAutoScroll()
}

function updateDropTarget(x: number, y: number) {
  const under = document.elementFromPoint(x, y)
  overGroupBar.value = !!(under && under.closest('.group-back-bar'))
  const hit = under && under.closest('.task-card:not(.drag-clone)')
  dropTargetKey.value = overGroupBar.value ? null : ((hit as HTMLElement | null)?.dataset.key ?? null)
}

/** 指针贴近视口上/下边缘时页面自动滚动 */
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

/** 计算落点对应的可见卡插入位置（遍历网格中其他卡片的几何位置） */
function dropIndexAt(cx: number, cy: number): number {
  if (!gridEl.value) return 0
  const cards = [...gridEl.value.querySelectorAll<HTMLElement>('.task-card:not(.dragging)')]
  for (let i = 0; i < cards.length; i++) {
    const cr = cards[i].getBoundingClientRect()
    if (cy < cr.top - 6) return i
    if (cy <= cr.bottom + 6 && cx < cr.left + cr.width / 2) return i
  }
  return cards.length
}

/** 全层规范序列（该层全部组卡+任务卡按棋盘序号并集排序；含不可见卡：空分组/无笔记任务/归档段） */
function cmpBoard(a: CardItem, b: CardItem): number {
  const oa = a.boardOrder ?? -1
  const ob = b.boardOrder ?? -1
  if (oa !== ob) return oa - ob
  if (a.type !== b.type) return a.type === 'group' ? -1 : 1
  return b.id - a.id
}

function fullLayerSeq(layerGroupId: number | null): CardItem[] {
  const items: CardItem[] = groups.value
    .filter((g) => (g.parentId ?? null) === layerGroupId)
    .map(toGroupItem)
  for (const t of allTasks.value) {
    if ((t.notesGroupId ?? null) === layerGroupId) {
      items.push({ key: `t${t.id}`, type: 'note', id: t.id, boardOrder: t.notesBoardOrder ?? null, label: t.title || '未命名视频' })
    }
  }
  return items.sort(cmpBoard)
}

/** 笔记视图（可见卡子集）落点下标 → 全层规范序列下标：插在第 i 张可见卡之前 / 最后一张可见卡之后 */
function toLayerIndex(layerGroupId: number | null, seqV: CardItem[], dropIdx: number, movedKey: string): number {
  const full = fullLayerSeq(layerGroupId).filter((it) => it.key !== movedKey)
  const vis = seqV.filter((it) => it.key !== movedKey)
  const anchor = dropIdx < vis.length ? vis[dropIdx] : null
  if (!anchor) {
    const last = vis[vis.length - 1]
    if (!last) return full.length
    const pos = full.findIndex((it) => it.key === last.key)
    return pos < 0 ? full.length : pos + 1
  }
  const pos = full.findIndex((it) => it.key === anchor.key)
  return pos < 0 ? full.length : Math.max(0, pos)
}

/** 拖拽落位（意图）：把卡片插到可见序列中相邻卡的旁边（锚点口径，2026-12-08 统一）。
 *
 * 为什么不发绝对下标：服务端规范序列包含「不可见卡」（空分组/无笔记任务/归档段），
 * 与本页可见子集的下标空间不同；toLayerIndex 的换算虽已尽力对齐，但只要任一边的
 * 可见性判定有出入（筛选、空分组判定、归档段落）就会整体错位。
 * 锚点只依赖「相邻卡片是谁」，与集合疏密无关。
 *
 * @param seqV  参与落点计算的可视序列（默认用 fullLayerSeq 的全层序列）
 * @param index 移除被拖卡后的插入位下标
 */
async function moveCardTo(
  layerGroupId: number | null,
  type: 'group' | 'note',
  id: number,
  index: number,
  seqV?: CardItem[],
) {
  const apiType = type === 'note' ? 'task' : 'group'
  const selfKey = `${type === 'group' ? 'g' : 't'}${id}`
  const seq = (seqV ?? fullLayerSeq(layerGroupId)).filter((it) => it.key !== selfKey)
  const i = Math.max(0, Math.min(index, seq.length))
  let anchor: { type: 'task' | 'group'; id: number } | null = null
  let side: 'before' | 'after' = 'after'
  if (i > 0) {
    const prev = seq[i - 1]
    anchor = { type: prev.type === 'group' ? 'group' : 'task', id: prev.id }
    side = 'after'
  } else if (seq.length > 0) {
    const next = seq[0]
    anchor = { type: next.type === 'group' ? 'group' : 'task', id: next.id }
    side = 'before'
  }
  try {
    await moveBoardCard(layerGroupId, apiType, id, anchor, side, 'notes')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存顺序失败')
  }
  await reloadBoard()
}

async function onDragUp() {
  document.removeEventListener('pointermove', onDragMove)
  document.removeEventListener('pointerup', onDragUp)
  document.removeEventListener('pointercancel', onDragPointerCancel)
  document.removeEventListener('touchmove', onDragTouchMove)
  document.removeEventListener('touchend', onDragTouchEnd)
  document.removeEventListener('touchcancel', onDragTouchCancel)
  stopAutoScroll()
  dragEndedAt = Date.now()
  const d = drag
  const targetKey = dropTargetKey.value
  const toBar = overGroupBar.value
  const dropX = d?.lastX ?? 0
  const dropY = d?.lastY ?? 0
  clearDragStyle()
  drag = null
  dropTargetKey.value = null
  overGroupBar.value = false
  disarm()
  if (!d) return
  if (!dragAllowed.value) return // 拖动中排序/分组偏好被切换：放弃落库

  const target = targetKey ? visibleCards.value.find((it) => it.key === targetKey) : undefined

  if (d.view === 'main') {
    if (!target) {
      // 空白处松开：按落点调整顺序（可见子集落点换算成全层下标后落库）
      const idx = toLayerIndex(null, visibleCards.value, dropIndexAt(dropX, dropY), d.key)
      await moveCardTo(null, d.type, d.id, idx)
      return
    }
    if (target.key === d.key) return
    if (target.type === 'note' && d.type === 'note' && d.id !== target.id) {
      await mergeIntoNewGroup(d.id, target.id) // 视频拖到视频上 → 合并建组
    } else if (target.type === 'group' && d.type === 'note') {
      await moveIntoGroup(d.id, target.id) // 视频拖到分组卡上 → 移入分组
    } else if (target.type === 'group' && d.type === 'group' && d.id !== target.id) {
      await moveGroupCard(d.id, target.id) // 分组卡拖到分组卡上 → 挂为它的子分组
    }
    return
  }

  // 组页视图
  if (toBar) {
    if (d.type === 'group') {
      // 子分组卡拖到顶部返回条 → 上移一层
      const to = activeGroup.value?.parentId ?? null
      await moveGroupCard(d.id, to)
      await placeBeforeGroupCard('group', d.id)
    } else {
      await moveOutOfGroup(d.id) // 视频拖到顶部返回条 → 移到上一层
    }
    return
  }
  if (d.type === 'note' && target && target.type === 'note' && d.id !== target.id) {
    await mergeIntoNewGroup(d.id, target.id) // 组内视频拖到视频上 → 当前分组内建子分组
    return
  }
  if (d.type === 'note' && target && target.type === 'group') {
    await moveIntoGroup(d.id, target.id) // 组内视频拖到子分组卡上 → 移入该子分组
    return
  }
  if (d.type === 'group' && target && target.type === 'group' && d.id !== target.id) {
    await moveGroupCard(d.id, target.id)
    return
  }
  if (!target) {
    const idx = toLayerIndex(activeGroupId.value, visibleCards.value, dropIndexAt(dropX, dropY), d.key)
    await moveCardTo(activeGroupId.value, d.type, d.id, idx)
    return
  }
}

async function mergeIntoNewGroup(taskA: number, taskB: number) {
  const name = autoGroupName()
  try {
    await createGroup(name, [taskA, taskB], activeGroupId.value, 'notes')
    ElMessage.success(activeGroupId.value == null ? `已创建分组「${name}」` : `已在分组内创建「${name}」`)
    await reloadBoard()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建分组失败')
  }
}

/** 移动分组：toParentId=null 移出到顶层；=某分组 id 则挂为它的子分组 */
async function moveGroupCard(groupId: number, toParentId: number | null) {
  try {
    const g = groups.value.find((v) => v.id === groupId)
    await moveGroup(groupId, toParentId)
    if (toParentId == null) {
      ElMessage.success(g ? `分组「${g.name}」已移出到顶层` : '已移出到顶层')
    } else {
      const t = groups.value.find((v) => v.id === toParentId)
      if (activeGroupId.value === groupId) closeGroup() // 分组被移入别的分组后，当前页不再显示它
      ElMessage.success(g && t ? `分组「${g.name}」已移入「${t.name}」` : '已移动分组')
    }
    await reloadBoard()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function moveIntoGroup(taskId: number, groupId: number) {
  try {
    const g = groups.value.find((v) => v.id === groupId)
    await setTaskGroup(taskId, groupId, 'notes')
    ElMessage.success(g ? `已移入分组「${g.name}」` : '已移入分组')
    await reloadBoard()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

/** 拖出分组后的落位：插到上一层规范序列中「当前分组卡」之前（全层序列下标直接可用） */
async function placeBeforeGroupCard(type: 'group' | 'note', id: number) {
  const fromGroupId = activeGroupId.value
  if (fromGroupId == null) return
  const parent = groups.value.find((g) => g.id === fromGroupId)?.parentId ?? null
  const seq = fullLayerSeq(parent).filter((it) => it.key !== (type === 'group' ? `g${id}` : `t${id}`))
  const xi = seq.findIndex((it) => it.key === `g${fromGroupId}`)
  await moveCardTo(parent, type, id, xi < 0 ? seq.length : xi)
}

/** 视频拖到顶部返回条 → 移到当前分组的上一层（父分组；顶级分组的上一层是顶层） */
async function moveOutOfGroup(taskId: number) {
  const parent = activeGroup.value?.parentId ?? null
  try {
    await setTaskGroup(taskId, parent, 'notes')
    const t = parent != null ? groups.value.find((v) => v.id === parent) : null
    ElMessage.success(t ? `已移到「${t.name}」` : '已移出到顶层')
    await reloadBoard()
    await placeBeforeGroupCard('note', taskId)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

/** 触屏拖动/悬而未决期阻止页面滚动（iOS Safari 必须非 passive touchmove preventDefault） */
function onTouchMove(e: TouchEvent) {
  if (drag || pressMenuPending.value) e.preventDefault()
}

/* ---------- 分类 ---------- */
async function reloadRowsCats() {
  await Promise.all([loadRows(), loadCategories()])
}

async function onMoveCategory(r: NoteSummaryVO, categoryId: number | null) {
  try {
    await setTaskCategory(r.taskId, categoryId)
    ElMessage.success(categoryId === null ? '已移出分类' : '已移动到分类')
    await reloadRowsCats()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function onCatCommand(r: NoteSummaryVO, cmd: string | number | object) {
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
      await onMoveCategory(r, c.id) // 创建后直接移入
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : '创建失败')
    }
    return
  }
  await onMoveCategory(r, Number(cmd) === -1 ? null : Number(cmd))
}

/* 分类管理（与工作台同款） */
const catDialogVisible = ref(false)
const newCatName = ref('')
const catDlgFull = ref(false)
const groupDlgFull = ref(false)
/** 拖边缘/四角调整宽高（#22②）：分类/分组管理两弹窗，与各自全屏态互斥 */
const catDlgEl = ref()
const catRz = useDialogResize('notes-cat')
const groupDlgEl = ref()
const groupRz = useDialogResize('notes-group')
watch(catDlgFull, (v) => (v ? catRz.clear() : catRz.apply()))
watch(groupDlgFull, (v) => (v ? groupRz.clear() : groupRz.apply()))
watch(catDialogVisible, (v) => v && nextTick(() => catRz.attach(catDlgEl.value)))
watch(groupDialogVisible, (v) => v && nextTick(() => groupRz.attach(groupDlgEl.value)))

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
    await reloadRowsCats()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

/* ---------- 分组操作（与工作台同款确认口径；计数=分组树求和） ---------- */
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

/** 分组内任务总数（含子分组，按服务端直属计数求和） */
function noteCountWithin(g: GroupVO): number {
  return doomedGroupIds(g).reduce((s, id) => s + (groups.value.find((v) => v.id === id)?.noteCount ?? 0), 0)
}

async function execGroupRemoval(g: GroupVO, deleteTasks: boolean) {
  try {
    const doomed = new Set(doomedGroupIds(g))
    await deleteGroup(g.id, deleteTasks || undefined)
    // 当前打开的组页若是被删组（或其后代）则回顶层
    if (activeGroupId.value != null && doomed.has(activeGroupId.value)) closeGroup()
    ElMessage.success(deleteTasks ? '分组已删除' : '分组已解散')
    await reloadBoard()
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

/** 自动命名：新建分组、新建分组2…（跳过已占用名） */
function autoGroupName(): string {
  const names = new Set(groups.value.map((g) => g.name))
  let name = '新建分组'
  for (let i = 2; names.has(name); i++) name = `新建分组${i}`
  return name
}

/* ---------- 分组管理（树 + 两步建组，与工作台同款） ---------- */
const expandedIds = ref<Set<number>>(new Set())
let groupTreeInitDone = false

function toggleExpand(id: number) {
  const s = new Set(expandedIds.value)
  if (s.has(id)) s.delete(id)
  else s.add(id)
  expandedIds.value = s
}

/** 树形行（深度优先）：父分组下缩进展示子分组，收起的分支不再下钻；同层按工作台组卡顺序排列 */
const groupRows = computed(() => {
  const byParent = new Map<number | null, GroupVO[]>()
  for (const g of groups.value) {
    const key = g.parentId ?? null // 后端 NON_NULL 序列化省略 null，顶级组 parentId 是 undefined
    const arr = byParent.get(key)
    if (arr) arr.push(g)
    else byParent.set(key, [g])
  }
  for (const arr of byParent.values()) {
    arr.sort((a, b) => (a.boardOrder ?? -1) - (b.boardOrder ?? -1) || b.id - a.id)
  }
  const rowsOut: { g: GroupVO; depth: number }[] = []
  const walk = (parent: number | null, depth: number) => {
    for (const g of byParent.get(parent) ?? []) {
      rowsOut.push({ g, depth })
      if (expandedIds.value.has(g.id)) walk(g.id, depth + 1)
    }
  }
  walk(null, 0)
  return rowsOut
})

/** 行内计数：直属子分组数 + 直属笔记数（服务端口径） */
function groupCountLabel(g: GroupVO): string {
  const subs = subGroupCountOf(g.id)
  return subs > 0 ? `${subs} 分组 · ${g.noteCount} 篇` : `${g.noteCount} 篇`
}

/* 新建分组（两步式）：选中树中分组作为父层 → 从对应层勾选至少一张卡片移入 */
const newGroupName = ref('')
const selectedManageGroupId = ref<number | null>(null)
const selectedManageGroup = computed(() => groups.value.find((g) => g.id === selectedManageGroupId.value) ?? null)
const newGroupPlaceholder = computed(() =>
  selectedManageGroup.value ? `新分组名称（建为「${selectedManageGroup.value.name}」的子分组）` : '新分组名称（建为顶级分组）',
)

function onSelectManageRow(g: GroupVO) {
  selectedManageGroupId.value = selectedManageGroupId.value === g.id ? null : g.id
}

/** 某一层可勾选的卡片（分组卡=筛选后仍有内容的分组；视频卡=该层直属，同当前视图顺序） */
function cardsOfLayer(layerGroupId: number | null): CardItem[] {
  const items: CardItem[] = groups.value
    .filter((g) => (g.parentId ?? null) === layerGroupId && visibleCountOf(g.id) > 0)
    .map(toGroupItem)
  for (const r of shownRows.value) {
    if ((r.notesGroupId ?? null) === layerGroupId) items.push(toNoteItem(r))
  }
  return items.sort(cmpCard)
}

/** 卡片来源层：选中的分组；未选中则为当前所在层（组页或顶层） */
const createSourceGroupId = computed(() => selectedManageGroupId.value ?? activeGroupId.value)

const managePickerVisible = ref(false)
const pickerCandidates = ref<CardItem[]>([])
const pickerChecked = ref<string[]>([])
const pickerSourceLabel = computed(() => {
  if (selectedManageGroup.value) return selectedManageGroup.value.name
  return activeGroup.value ? `分组「${activeGroup.value.name}」` : '笔记页顶层'
})

/** 第一步：校验名称与来源层卡片，有卡片可移入才进入勾选步骤 */
function onCreateGroupInline() {
  const name = newGroupName.value.trim()
  if (!name) return
  const source = cardsOfLayer(createSourceGroupId.value)
  if (!source.length) {
    ElMessage.warning(
      createSourceGroupId.value == null
        ? '当前没有可放入新分组的卡片'
        : `「${selectedManageGroup.value?.name}」内没有可放入新分组的卡片`,
    )
    return
  }
  pickerCandidates.value = source
  pickerChecked.value = []
  managePickerVisible.value = true
}

/** 第二步确认：建组（勾选的视频一次移入）→ 勾选的分组挂为子分组 */
async function confirmManageCreate() {
  const name = newGroupName.value.trim()
  const picks = pickerCandidates.value.filter((c) => pickerChecked.value.includes(c.key))
  if (!name || !picks.length) return
  const parentGid = selectedManageGroupId.value
  try {
    const created = await createGroup(name, picks.filter((c) => c.type === 'note').map((c) => c.id), parentGid, 'notes')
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
    if (failedGroups.length) {
      ElMessage.warning(`分组「${name}」已创建，但 ${failedGroups.length} 个子分组挂载失败：${failedGroups.join('、')}（可在工作台重新拖入）`)
    } else {
      ElMessage.success(`已创建分组「${name}」，${picks.length} 张卡片已移入`)
    }
    managePickerVisible.value = false
    newGroupName.value = ''
    const next = new Set(expandedIds.value)
    if (parentGid != null) next.add(parentGid)
    next.add(created.id)
    expandedIds.value = next
    await reloadBoard()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败')
  }
}

/* ---------- 移动到…（单卡菜单/批量条共用）：分组树选目标层（顶层=未分组） ---------- */
const moveDlg = reactive({
  visible: false,
  targets: [] as CardItem[], // 待移动项（单卡 1 项 / 批量 N 项）
  target: null as number | null, // 选中的目标层；null=顶层（未分组）
  picked: false,
})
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
    const key = g.parentId ?? null
    const arr = byParent.get(key)
    if (arr) arr.push(g)
    else byParent.set(key, [g])
  }
  for (const arr of byParent.values()) {
    arr.sort((a, b) => (a.boardOrder ?? -1) - (b.boardOrder ?? -1) || b.id - a.id)
  }
  const rowsOut: { g: GroupVO; depth: number }[] = []
  const walk = (parent: number | null, depth: number) => {
    for (const g of byParent.get(parent) ?? []) {
      rowsOut.push({ g, depth })
      if (moveExpandedIds.value.has(g.id)) walk(g.id, depth + 1)
    }
  }
  walk(null, 0)
  return rowsOut
})

/** 分组自身 + 全部后代组 id（防环：这些行不可选为目标） */
function selfAndDescIds(groupId: number): Set<number> {
  const g = groups.value.find((v) => v.id === groupId)
  return new Set(g ? doomedGroupIds(g) : [groupId])
}

/** 移动对话框里被禁用的分组行：任一待移分组自身/后代（移进去会成环） */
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
  return t.row?.notesGroupId ?? null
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
    moveExpandedIds.value = new Set(groups.value.map((g) => g.id)) // 首次默认全部展开，此后记住折叠选择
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

/** 逐项执行移动（视频=移入分组/移出到顶层；分组=挂为目标子分组/升顶级），失败项聚合提示。
 *  倒序遍历=最后移的排目标层最前，最终顺序=勾选顺序（与工作台同口径） */
async function execMove(items: CardItem[], target: number | null) {
  if (batchBusy.value) return
  batchBusy.value = true
  const targetName = target == null ? '顶层' : groups.value.find((g) => g.id === target)?.name ?? '目标分组'
  const failed: string[] = []
  let ok = 0
  for (const it of [...items].reverse()) {
    try {
      if (it.type === 'note') await setTaskGroup(it.id, target, 'notes')
      else await moveGroup(it.id, target)
      ok++
    } catch {
      failed.push(it.label)
    }
  }
  // 被移走的分组若正开着组页（或其祖先被移走导致本层失效）则回顶层
  if (activeGroupId.value != null && items.some((it) => it.type === 'group' && selfAndDescIds(it.id).has(activeGroupId.value!))) {
    closeGroup()
  }
  await reloadBoard()
  batchBusy.value = false
  if (failed.length) {
    ElMessage.warning(`已移动 ${ok} 项到「${targetName}」，${failed.length} 项失败：${failed.join('、')}`)
  } else if (items.length === 1) {
    ElMessage.success(target == null ? '已移出到顶层' : `已移动到「${targetName}」`)
  } else {
    ElMessage.success(`已移动 ${ok} 项到「${targetName}」`)
  }
}

/* ---------- 批量管理（卡片/空白右键菜单或工具栏进入）：移动/分组/分类/解散/删除 ---------- */
const batchMode = ref(false)
const batchKeys = ref<string[]>([])
const batchBusy = ref(false)

const batchSelItems = computed<CardItem[]>(() => visibleCards.value.filter((it) => batchKeys.value.includes(it.key)))
const batchSelGroups = computed(() => batchSelItems.value.filter((it) => it.type === 'group'))
/** 选中的视频（批量分类只作用于视频卡，分组项自动忽略） */
const batchSelNotes = computed(() => batchSelItems.value.filter((it) => it.type === 'note' && it.row))
/** 选中视频的共同分类（全部一致才高亮对应项；undefined=混合或未选视频） */
const batchCommonCat = computed<number | null | undefined>(() => {
  const ns = batchSelNotes.value
  if (!ns.length) return undefined
  const first = ns[0].row!.categoryId ?? null
  return ns.every((it) => (it.row!.categoryId ?? null) === first) ? first : undefined
})
const batchAllSelected = computed(() => visibleCards.value.length > 0 && batchKeys.value.length >= visibleCards.value.length)
const batchSomeSelected = computed(() => batchKeys.value.length > 0 && !batchAllSelected.value)

function enterBatch(preselect?: CardItem) {
  closeCtxMenu()
  closeBlankMenu()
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
  batchKeys.value = checked ? visibleCards.value.map((it) => it.key) : []
}

function onBatchMove() {
  openMoveDialog(batchSelItems.value)
}

/** 批量分组：选中的视频+分组合并成一个新分组（建在当前层，选中分组挂为其子分组） */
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
    const created = await createGroup(name, items.filter((it) => it.type === 'note').map((it) => it.id), activeGroupId.value, 'notes')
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
    if (failed.length) {
      ElMessage.warning(`分组「${name}」已创建，但 ${failed.length} 个子分组挂载失败：${failed.join('、')}`)
    } else {
      ElMessage.success(`已创建分组「${name}」，${items.length} 张卡片已移入`)
    }
    exitBatch()
    expandedIds.value = new Set([...expandedIds.value, created.id])
    await reloadBoard()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败')
  } finally {
    batchBusy.value = false
  }
}

/** 批量分类：选中视频统一移入某分类（-1/未分类=移出）；「新建分类…」创建后直接移入 */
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
  await reloadRowsCats()
  exitBatch()
  batchBusy.value = false
  if (failed.length) ElMessage.warning(`已移动 ${ok} 个视频到「${catName}」，${failed.length} 个失败：${failed.join('、')}`)
  else if (target == null) ElMessage.success(`已将 ${ok} 个视频移出分类`)
  else ElMessage.success(`已将 ${ok} 个视频移入分类「${catName}」`)
}

/** 批量解散：选中分组及其子分组全部解散，笔记移出到各自上一层（笔记本身不受影响） */
async function onBatchDisband() {
  const gs = batchSelGroups.value
  if (!gs.length) return
  const doomed = new Set<number>()
  for (const it of gs) for (const id of selfAndDescIds(it.id)) doomed.add(id)
  const noteCount = groups.value.filter((g) => doomed.has(g.id)).reduce((s, g) => s + g.noteCount, 0)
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
  await reloadBoard()
  exitBatch()
  batchBusy.value = false
  if (failed.length) ElMessage.warning(`已解散 ${gs.length - failed.length} 个分组，${failed.length} 个失败：${failed.join('、')}`)
  else ElMessage.success(`已解散 ${gs.length} 个分组，笔记已移出到上一层`)
}

/** 批量删除：选中视频永久删除；选中分组连同全部子分组与组内笔记永久删除（不可恢复） */
async function onBatchDelete() {
  const items = batchSelItems.value
  if (!items.length) return
  const doomed = new Set<number>()
  for (const it of items) {
    if (it.type === 'group') for (const id of selfAndDescIds(it.id)) doomed.add(id)
  }
  const noteInGroups = groups.value.filter((g) => doomed.has(g.id)).reduce((s, g) => s + g.noteCount, 0)
  const nT = items.filter((it) => it.type === 'note').length
  const nG = items.length - nT
  try {
    await ElMessageBox.confirm(
      `将永久删除选中的 ${nT} 个视频与 ${nG} 个分组（组内连同子分组共 ${noteInGroups} 篇笔记一并删除），删除后不可恢复！`,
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
      if (it.type === 'note') await deleteTask(it.id)
      else await deleteGroup(it.id, true)
    } catch {
      failed.push(it.label)
    }
  }
  if (activeGroupId.value != null && doomed.has(activeGroupId.value)) closeGroup()
  await reloadBoard()
  exitBatch()
  batchBusy.value = false
  if (failed.length) ElMessage.warning(`已删除 ${items.length - failed.length} 项，${failed.length} 项失败：${failed.join('、')}`)
  else ElMessage.success(`已删除 ${items.length} 项`)
}

/* ---------- 单卡删除（卡片菜单） ---------- */
async function onDeleteRow(r: NoteSummaryVO) {
  try {
    await ElMessageBox.confirm(`删除视频「${r.title || '未命名'}」？其视频、字幕、笔记等文件将一并清理。`, '删除确认', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  try {
    await deleteTask(r.taskId)
    ElMessage.success('已删除')
    await reloadBoard()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

/* ---------- 卡片右键/更多菜单（Teleport 到 body，渲染后钳回视口；买家不启用） ---------- */
const ctxMenu = reactive({ visible: false, x: 0, y: 0, item: null as CardItem | null })
const ctxMenuEl = ref<HTMLElement | null>(null)

function closeCtxMenu() {
  ctxMenu.visible = false
  ctxMenu.item = null
  catSub.visible = false
}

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
  if (!manage.value || batchMode.value) return
  // 触屏长按流程中 Android 会在 ≈500ms（与长按阈值同拍）派发原生 contextmenu——
  // 此时开菜单会 cancelPress 打断长按链（真机反馈「长按唤起菜单、无法拖动」）；
  // 菜单由松手（onPressEnd）统一弹出，这里只压掉原生菜单放行长按链路
  if (press || pressMenuPending.value || drag) {
    e.preventDefault()
    return
  }
  e.preventDefault()
  openCtxMenuAt(item, e.clientX, e.clientY)
}

/** 执行菜单动作并收起菜单（返回值不消费，unknown 收纳赋值/跳转表达式） */
function onCtxCmd(fn: (item: CardItem) => unknown) {
  const item = ctxMenu.item
  closeCtxMenu()
  if (item) void fn(item)
}

/** 点击/右键/滚动时收起菜单（capture 先于卡片打开逻辑，换卡右键=关旧开新）；
 *  触屏点按收起菜单时压掉同拍卡片 click（点卡片=只取消菜单不进入页面，桌面鼠标不受影响） */
function onCtxGlobalClose(e: Event) {
  if (ctxMenu.visible) {
    if (e.target instanceof Element && e.target.closest('.ctx-menu, .ctx-sub')) return
    if (e.type === 'click' && lastPointerType === 'touch') suppressCardClick = true
    closeCtxMenu()
  }
  if (blankMenu.visible) {
    if (e.target instanceof Element && e.target.closest('.blank-menu')) return
    if (e.type === 'click' && lastPointerType === 'touch') suppressCardClick = true
    closeBlankMenu()
  }
}

/** 触屏点按取消菜单：记录最后指针类型并在收起菜单的点击上压制卡片跳转；
 *  下一次按下即复位（取消后再点卡片正常进入页面） */
let lastPointerType = 'mouse'
let suppressCardClick = false
function onWindowPointerDown(e: PointerEvent) {
  suppressCardClick = false
  lastPointerType = e.pointerType || 'mouse'
}

/* 鼠标离开菜单自动收起（延迟 300ms 防误滑，滑向子菜单或滑回即取消） */
let ctxCloseTimer = 0
function scheduleCtxClose() {
  window.clearTimeout(ctxCloseTimer)
  ctxCloseTimer = window.setTimeout(() => closeCtxMenu(), 300)
}
function cancelCtxClose() {
  window.clearTimeout(ctxCloseTimer)
  window.clearTimeout(catSubTimer)
}
let blankCloseTimer = 0
function scheduleBlankClose() {
  window.clearTimeout(blankCloseTimer)
  blankCloseTimer = window.setTimeout(() => closeBlankMenu(), 300)
}
function cancelBlankClose() {
  window.clearTimeout(blankCloseTimer)
}

const catSub = reactive({ visible: false, x: 0, y: 0, parentLeft: 0 })
const catSubEl = ref<HTMLElement | null>(null)
let catSubTimer = 0

function openCatSub(e: MouseEvent) {
  window.clearTimeout(catSubTimer)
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

/* ---------- 空白处右键工具栏（员工） ---------- */
const blankMenu = reactive({ visible: false, x: 0, y: 0 })
const blankMenuEl = ref<HTMLElement | null>(null)

function closeBlankMenu() {
  blankMenu.visible = false
}

function onBlankContextMenu(e: MouseEvent) {
  if (!manage.value) return
  const t = e.target as HTMLElement | null
  if (t?.closest('.task-card, .ctx-menu, .blank-menu, button, input, textarea, a, .el-dialog, .el-select, .el-dropdown, .el-checkbox')) return
  e.preventDefault()
  blankMenu.x = e.clientX
  blankMenu.y = e.clientY
  blankMenu.visible = true
}

function toggleGroups() {
  uiPrefs.showGroups = !uiPrefs.showGroups
  closeBlankMenu()
}

/* ---------- 菜单渲染后钳回视口 ---------- */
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
watch(
  () => catSub.visible,
  async (v) => {
    if (!v) return
    await nextTick()
    const el = catSubEl.value
    if (!el) return
    const r = el.getBoundingClientRect()
    if (catSub.x + r.width > window.innerWidth - 8) {
      catSub.x = Math.max(8, catSub.parentLeft - r.width + 4) // 右侧放不下翻到父项左侧
    }
    catSub.y = Math.max(8, Math.min(catSub.y, window.innerHeight - r.height - 8))
  },
)

/** 打开视频笔记详情（2026-12-08「从哪进回哪」）：带上本页完整路径，详情页返回时原样回到这里。
 *  卡片点击 / 卡上「打开笔记」按钮 / 右键菜单三处共用，避免各写一份 query 漏挂 back。 */
function openNote(taskId: number) {
  router.push(withBack(`/notes/${taskId}`, route.fullPath))
}

/* ---------- 卡片激活：菜单取消压制/拖动后误触过滤 → 批量勾选 → 组卡进组页 → 视频卡打开笔记详情 ---------- */
function onCardActivate(item: CardItem, e: MouseEvent) {
  if (suppressCardClick) {
    suppressCardClick = false
    return // 触屏：菜单开着时点卡片=只收起菜单，不进入页面
  }
  if (Date.now() - dragEndedAt < 350) return // 拖动/长按菜单结束后的误触 click
  if (batchMode.value) {
    if (isInteractive(e.target)) return
    toggleBatchItem(item)
    return
  }
  if (isInteractive(e.target)) return
  if (item.type === 'group') openGroup(item.id)
  else openNote(item.id)
}

/* ---------- Esc：先关菜单，再退批量，最后取消拖拽 ---------- */
function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    if (ctxMenu.visible || blankMenu.visible || catSub.visible) {
      closeCtxMenu()
      closeBlankMenu()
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

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('click', onCtxGlobalClose, true)
  window.addEventListener('contextmenu', onCtxGlobalClose, true)
  window.addEventListener('scroll', onCtxGlobalClose, true)
  window.addEventListener('resize', onCtxGlobalClose)
  window.addEventListener('pointerdown', onWindowPointerDown)
  document.addEventListener('touchmove', onTouchMove, { passive: false })
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('click', onCtxGlobalClose, true)
  window.removeEventListener('contextmenu', onCtxGlobalClose, true)
  window.removeEventListener('scroll', onCtxGlobalClose, true)
  window.removeEventListener('resize', onCtxGlobalClose)
  window.removeEventListener('pointerdown', onWindowPointerDown)
  document.removeEventListener('touchmove', onTouchMove)
  cancelPress()
  drag = null
})

/** 分组加载后校验当前组页仍存在（被删除等情况），否则回顶层 */
watch(groups, (gs) => {
  if (activeGroupId.value != null && !gs.some((g) => g.id === activeGroupId.value)) closeGroup()
})
</script>

<template>
  <div class="view-root" @contextmenu="onBlankContextMenu">
    <div class="topbar">
      <el-button text :icon="Back" @click="goBack">{{ backLabel }}</el-button>
      <span class="page-title">笔记</span>
      <div style="flex: 1" />
    </div>

    <div ref="pageScrollEl" class="page-scroll">
      <div class="page">
        <div v-if="loading" class="state-box">
          <el-skeleton style="width: 100%" :rows="6" animated />
        </div>
        <div v-else-if="loadError" class="state-box">
          <el-empty :description="loadError" />
        </div>
        <el-empty
          v-else-if="!rows.length"
          description="还没有笔记——打开视频进入学习模式，点句子左侧竖三点写笔记或收藏句子"
        >
          <el-button type="primary" :icon="Notebook" @click="goBack">去{{ backLabel }}选视频</el-button>
        </el-empty>

        <template v-else>
          <!-- 筛选栏：分类/排序 + 批量/分组/分类管理（员工）居左；搜索框+计数居右。
               全局 .filter-bar 手机端媒体查询自动重排（下拉等分/搜索独占一行） -->
          <div class="filter-bar" style="display: flex; align-items: center; gap: 8px; margin-bottom: 14px; flex-wrap: wrap">
            <!-- 2026-12-08 设置「显示筛选器」关（默认）：分类/排序下拉不渲染（管理按钮与搜索框保留） -->
            <el-select v-if="manage && uiPrefs.showFilters" v-model="catFilter" style="width: 116px" placeholder="全部分类">
              <el-option label="全部分类" value="all" />
              <el-option :label="`未分类 (${catCountNone})`" value="none" />
              <el-option v-for="c in categories" :key="c.id" :label="`${c.name} (${catCount(c.id)})`" :value="c.id" />
            </el-select>
            <el-select v-if="uiPrefs.showFilters" v-model="sortBy" style="width: 116px" placeholder="排序方式">
              <el-option label="最近动态" value="recent" />
              <el-option label="按创建时间" value="created" />
              <!-- 买家侧名不副实的「自定义排序」改为真「按期号排序」（期号自然升序；无拖拽），
                   全列表无期号时隐藏（避免空排序选项）；员工侧棋盘序+拖拽零改动 -->
              <el-option v-if="manage || hasIssuedRows" :label="manage ? '自定义排序' : '按期号排序'" value="custom" />
            </el-select>
            <!-- 简洁模式：管理入口收进右键/长按菜单（与工作台同口径） -->
            <el-button v-if="manage && !uiPrefs.compact && !batchMode" :icon="Operation" @click="enterBatch()">批量管理</el-button>
            <el-button v-if="manage && !uiPrefs.compact" :icon="Folder" @click="groupDialogVisible = true">分组管理</el-button>
            <el-button v-if="manage && !uiPrefs.compact" :icon="Collection" style="margin-left: 0" @click="catDialogVisible = true">分类管理</el-button>
            <div style="flex: 1" />
            <el-input
              v-model="searchQuery"
              style="width: 220px"
              :placeholder="activeGroup ? `在「${activeGroup.name}」内搜索` : '搜索笔记'"
              :prefix-icon="Search"
              clearable
            />
            <span v-if="searching" class="muted">匹配 {{ visibleCards.length }} 个视频</span>
            <span v-else class="muted">共 {{ rows.length }} 个视频</span>
          </div>

          <!-- 拖动模式提示（手机端用短文案；触屏悬而未决=松手弹菜单，自定义排序下移动即转入拖动） -->
          <div v-if="armedKey" class="drag-hint">
            <template v-if="pressMenuPending">{{ dragAllowed ? '已进入拖动模式：直接拖动卡片调整位置 · 松手打开菜单' : '松手打开菜单' }}</template>
            <template v-else-if="isNarrow">拖到卡片上建组/入组 · 空白处排序 · 松开完成</template>
            <template v-else-if="activeGroupId == null">拖动模式：移动「{{ armedLabel }}」——放到其他视频卡上合并建组，放到分组卡上移入分组，分组卡放到分组卡上成为其子分组，放到空白处调整顺序；松开完成</template>
            <template v-else>拖动模式：移动「{{ armedLabel }}」——视频放到视频上建子分组、放到分组卡上移入该分组；分组卡放到分组卡上成为其子分组；放到空白处调整顺序，拖到顶部标题栏移到上一层；松开完成</template>
          </div>

          <!-- 组页返回条（也是"移出分组"的拖放区） -->
          <div v-if="activeGroup" class="group-back-bar" :class="{ 'drop-over': overGroupBar }">
            <el-button :icon="Back" @click="closeGroup">返回全部</el-button>
            <el-icon :size="20" color="var(--v2n-accent)"><Folder /></el-icon>
            <span class="group-back-title">{{ activeGroup.name }}</span>
            <span class="muted">{{ groupNotes.length }} 个有笔记/收藏的视频 · 拖动卡片到这行可移出到上一层</span>
            <div style="flex: 1" />
          </div>

          <!-- 卡片网格：顶层混排（分组卡+未分组视频卡）/ 组页（子分组卡+组内视频） -->
          <div
            ref="gridEl"
            class="task-grid"
            :class="{ 'grid-compact': uiPrefs.compact, 'batch-space': batchMode }"
            @pointerdown.self="disarm"
          >
            <template v-for="item in visibleCards" :key="item.key">
              <!-- 分组卡（与视频卡同宽；封面位放文件夹图标位） -->
              <div
                v-if="item.type === 'group'"
                class="task-card group-card"
                :class="{ 'drag-armed': armedKey === item.key || draggingKey === item.key, dragging: draggingKey === item.key, 'drop-target': dropTargetKey === item.key, 'batch-on': batchMode && batchKeys.includes(item.key) }"
                :data-key="item.key"
                @pointerdown="onCardPointerDown($event, item)"
                @click="onCardActivate(item, $event)"
                @contextmenu="onCardContextMenu($event, item)"
              >
                <div style="display: flex; gap: 10px; align-items: flex-start">
                  <span v-if="batchMode" class="batch-check" :class="{ on: batchKeys.includes(item.key) }" @click.stop="toggleBatchItem(item)">
                    <el-icon v-if="batchKeys.includes(item.key)"><Check /></el-icon>
                  </span>
                  <div class="group-cover">
                    <el-icon :size="30" color="var(--v2n-accent)"><Folder /></el-icon>
                  </div>
                  <div style="flex: 1; min-width: 0">
                    <div class="task-title" :title="groups.find((g) => g.id === item.id)?.name">
                      {{ groups.find((g) => g.id === item.id)?.name }}
                    </div>
                    <div class="muted" style="margin-top: 4px">
                      <template v-if="subGroupCountOf(item.id)">{{ subGroupCountOf(item.id) }} 个分组 · </template>{{ visibleCountOf(item.id) }} 篇笔记
                    </div>
                  </div>
                </div>
                <div v-if="manage && !uiPrefs.compact && !batchMode" class="card-actions" style="margin-top: auto">
                  <el-button size="small" type="primary" plain @click.stop="openGroup(item.id)">
                    <el-icon style="margin-right: 2px"><FolderOpened /></el-icon>打开分组
                  </el-button>
                  <el-button size="small" plain @click.stop="onDisbandGroup(groups.find((g) => g.id === item.id)!)">
                    <el-icon style="margin-right: 2px"><FolderRemove /></el-icon>解散分组
                  </el-button>
                  <div style="flex: 1" />
                  <el-button size="small" text @click.stop="onRenameGroup(groups.find((g) => g.id === item.id)!)">重命名</el-button>
                  <el-button size="small" type="danger" text :icon="Delete" @click.stop="onDeleteGroup(groups.find((g) => g.id === item.id)!)" />
                </div>
              </div>

              <!-- 视频卡：封面 + 双计数（笔记/收藏）+ 操作行；拖拽/长按与工作台同款 -->
              <div
                v-else-if="item.row"
                class="task-card note-card"
                :class="{ 'drag-armed': armedKey === item.key || draggingKey === item.key, dragging: draggingKey === item.key, 'drop-target': dropTargetKey === item.key, 'batch-on': batchMode && batchKeys.includes(item.key) }"
                :data-key="item.key"
                :title="searching ? item.row.title || '' : ''"
                @pointerdown="onCardPointerDown($event, item)"
                @click="onCardActivate(item, $event)"
                @contextmenu="onCardContextMenu($event, item)"
              >
                <div style="display: flex; gap: 10px; align-items: flex-start">
                  <span v-if="batchMode" class="batch-check" :class="{ on: batchKeys.includes(item.key) }" @click.stop="toggleBatchItem(item)">
                    <el-icon v-if="batchKeys.includes(item.key)"><Check /></el-icon>
                  </span>
                  <div class="cover">
                    <img
                      v-if="item.row.coverUrl"
                      :src="item.row.coverUrl"
                      referrerpolicy="no-referrer"
                      loading="lazy"
                      alt=""
                      @error="(e: Event) => ((e.target as HTMLImageElement).style.display = 'none')"
                    />
                    <span v-else class="cover-ph">无封面</span>
                  </div>
                  <div style="flex: 1; min-width: 0">
                    <div class="task-title" :title="item.row.title || ''">{{ item.row.title || '未命名视频' }}</div>
                    <div class="counts">
                      <span v-if="item.row.noteCount" class="cnt">{{ item.row.noteCount }} 条笔记</span>
                      <span v-if="item.row.noteCount && item.row.favCount" class="dot">·</span>
                      <span v-if="item.row.favCount" class="cnt fav-cnt">{{ item.row.favCount }} 收藏</span>
                      <span v-if="(item.row.noteCount || item.row.favCount) && item.row.hasQuickNote" class="dot">·</span>
                      <span v-if="item.row.hasQuickNote" class="cnt qn-cnt">随记</span>
                    </div>
                    <div class="muted time-line">
                      最近 {{ item.row.lastNoteAt }}
                      <template v-if="catNameOf(item.row)"> · {{ catNameOf(item.row) }}</template>
                    </div>
                  </div>
                </div>
                <div v-if="manage && !uiPrefs.compact && !batchMode" class="card-actions" style="margin-top: auto">
                  <el-button size="small" type="primary" @click.stop="openNote(item.row.taskId)">
                    <el-icon style="margin-right: 2px"><Notebook /></el-icon>打开笔记
                  </el-button>
                  <div style="flex: 1" />
                  <el-dropdown trigger="click" :persistent="false" @command="(cmd: string | number | object) => onCatCommand(item.row!, cmd)">
                    <el-button size="small" :icon="Collection">
                      分类<el-icon style="margin-left: 2px"><ArrowDown /></el-icon>
                    </el-button>
                    <template #dropdown>
                      <el-dropdown-menu>
                        <el-dropdown-item :command="-1" :class="{ 'is-active-cat': !item.row!.categoryId }">未分类</el-dropdown-item>
                        <el-dropdown-item
                          v-for="c in categories"
                          :key="c.id"
                          :command="c.id"
                          :class="{ 'is-active-cat': item.row!.categoryId === c.id }"
                          divided
                        >
                          {{ c.name }}
                        </el-dropdown-item>
                        <el-dropdown-item command="__new" divided :icon="FolderAdd">新建分类…</el-dropdown-item>
                      </el-dropdown-menu>
                    </template>
                  </el-dropdown>
                </div>
              </div>
            </template>

            <el-empty v-if="!visibleCards.length && searching" description="没有匹配的笔记" />
            <el-empty
              v-else-if="!visibleCards.length && activeGroup"
              description="该分组还没有带笔记/收藏的视频：用卡片菜单「移动到…」把视频移入"
            />
            <el-empty v-else-if="!visibleCards.length" description="当前筛选下没有笔记" />
          </div>

          <!-- 批量管理浮动操作条（Esc/「完成」退出）：点卡片勾选，解散仅选中分组时出现 -->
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
              <el-button size="small" type="primary" :disabled="!batchKeys.length || batchBusy" @click="onBatchMove">
                <el-icon style="margin-right: 2px"><Position /></el-icon>移动
              </el-button>
              <el-button size="small" :disabled="!batchKeys.length || batchBusy" @click="onBatchGroup">分组</el-button>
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
              <el-button v-if="batchSelGroups.length" size="small" :disabled="batchBusy" @click="onBatchDisband">解散</el-button>
              <el-button size="small" type="danger" plain :disabled="!batchKeys.length || batchBusy" @click="onBatchDelete">删除</el-button>
              <el-button size="small" text :disabled="batchBusy" @click="exitBatch">完成</el-button>
            </div>
          </div>
        </template>
      </div>
    </div>

    <!-- 卡片右键/更多菜单（员工） -->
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
          <button class="ctx-item" @click="onCtxCmd((it) => openMoveDialog([it]))">
            <el-icon><Position /></el-icon>移动到…
          </button>
          <button class="ctx-item" @click="onCtxCmd((it) => onDisbandGroup(groups.find((g) => g.id === it.id)!))">
            <el-icon><FolderRemove /></el-icon>解散分组
          </button>
          <button class="ctx-item" @click="onCtxCmd((it) => onRenameGroup(groups.find((g) => g.id === it.id)!))">
            <el-icon><EditPen /></el-icon>重命名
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
        <template v-else-if="ctxMenu.item.row">
          <button class="ctx-item primary" @click="onCtxCmd((it) => openNote(it.id))">
            <el-icon><Notebook /></el-icon>打开笔记
          </button>
          <div class="ctx-sep" />
          <button class="ctx-item" @click="onCtxCmd((it) => openMoveDialog([it]))">
            <el-icon><Position /></el-icon>移动到…
          </button>
          <!-- 笔记分类：悬浮展开全部分类子菜单，当前分类高亮 -->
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
          <button class="ctx-item danger" @click="onCtxCmd((it) => onDeleteRow(it.row!))">
            <el-icon><Delete /></el-icon>删除
          </button>
        </template>
      </div>

      <!-- 笔记分类子菜单 -->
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
          :class="{ 'is-active': !ctxMenu.item?.row?.categoryId }"
          @click="onCtxCmd((it) => onCatCommand(it.row!, -1))"
        >未分类</button>
        <button
          v-for="c in categories"
          :key="c.id"
          class="ctx-item"
          :class="{ 'is-active': ctxMenu.item?.row?.categoryId === c.id }"
          @click="onCtxCmd((it) => onCatCommand(it.row!, c.id))"
        >{{ c.name }}</button>
        <div class="ctx-sep" />
        <button class="ctx-item" @click="onCtxCmd((it) => onCatCommand(it.row!, '__new'))">
          <el-icon><FolderAdd /></el-icon>新建分类…
        </button>
      </div>

      <!-- 空白处右键工具栏（员工） -->
      <div
        v-if="blankMenu.visible"
        ref="blankMenuEl"
        class="ctx-menu blank-menu"
        :style="{ left: blankMenu.x + 'px', top: blankMenu.y + 'px' }"
        @contextmenu.prevent.stop
        @mouseenter="cancelBlankClose"
        @mouseleave="scheduleBlankClose"
      >
        <button class="ctx-item" @click="toggleGroups">
          <el-icon><Folder /></el-icon>{{ uiPrefs.showGroups ? '取消分组' : '开启分组' }}
        </button>
        <div class="ctx-sep" />
        <button v-if="!batchMode" class="ctx-item" @click="enterBatch()">
          <el-icon><Operation /></el-icon>批量管理
        </button>
        <button v-if="!batchMode" class="ctx-item" @click="closeBlankMenu(); groupDialogVisible = true">
          <el-icon><Folder /></el-icon>分组管理
        </button>
        <button v-if="!batchMode" class="ctx-item" @click="closeBlankMenu(); catDialogVisible = true">
          <el-icon><Collection /></el-icon>分类管理
        </button>
      </div>
    </Teleport>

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
        <span class="muted" title="该分类在全库的任务总数（含从没写过笔记的视频）；笔记页下拉里的数字只算本页可见的视频">全库 {{ c.taskCount }} 个任务</span>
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
        点分组行选中它（再点一次取消），新建的分组会成为它的子分组；
        创建时需从对应层勾选至少一张卡片移入；分组与工作台共用同一套数据。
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

    <!-- 新建分组第二步：勾选移入的卡片（至少一张，避免空分组） -->
    <el-dialog v-model="managePickerVisible" :title="`选择移入「${newGroupName.trim() || '新分组'}」的卡片`" width="480px" append-to-body :persistent="false">
      <div class="muted" style="margin-bottom: 10px">
        从「{{ pickerSourceLabel }}」的 {{ pickerCandidates.length }} 张卡片中勾选（按当前排序排列），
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

    <!-- 移动到…（单卡菜单/批量条共用）：目标=顶层（未分组）或任一深度分组；分组自身/后代不可选（防成环） -->
    <el-dialog v-model="moveDlg.visible" title="移动到…" width="440px" append-to-body :persistent="false">
      <div class="muted" style="margin-bottom: 10px">
        <template v-if="moveDlg.targets.length === 1">
          移动{{ moveDlg.targets[0].type === 'group' ? '分组' : '视频' }}「{{ moveDlg.targets[0].label }}」到：
        </template>
        <template v-else>移动选中的 {{ moveDlg.targets.length }} 项（视频/分组）到：</template>
      </div>
      <div class="mv-tree">
        <div
          class="mv-row"
          :class="{ 'is-selected': moveDlg.picked && moveDlg.target === null, 'is-disabled': isMoveRowDisabled(null) }"
          @click="pickMoveTarget(null)"
        >
          <span class="mv-icon">🏠</span>
          <span class="mv-name">顶层（未分组）</span>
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
  </div>
</template>

<style scoped>
.view-root {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.topbar {
  height: 52px;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 0 18px;
  background: var(--v2n-panel);
  border-bottom: 1px solid var(--v2n-border);
}
.page-title {
  font-weight: 600;
  color: var(--v2n-heading);
}
.page-scroll {
  flex: 1;
  overflow-y: auto;
}
.page {
  max-width: 1080px;
  margin: 0 auto;
  padding: 18px;
}
.state-box {
  padding: 20px 0;
}
/* ---------- 封面（视频卡） ---------- */
.cover {
  width: 128px;
  height: 76px;
  flex-shrink: 0;
  border-radius: 8px;
  overflow: hidden;
  background: var(--v2n-panel-2);
  display: flex;
  align-items: center;
  justify-content: center;
}
.cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.cover-ph {
  font-size: 12px;
  color: var(--v2n-text-dim);
}
/* 分组卡封面位：文件夹图标占同样 128×76 封面框，与视频卡视觉等高对齐 */
.group-cover {
  width: 128px;
  height: 76px;
  flex-shrink: 0;
  border: 1px dashed var(--v2n-accent);
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, rgba(58, 111, 240, 0.09), rgba(58, 111, 240, 0.02));
}
/* ---------- 计数（笔记/收藏） ---------- */
.counts {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 4px;
  font-size: 12px;
}
.cnt {
  color: var(--v2n-accent);
  font-weight: 600;
}
.fav-cnt {
  color: #f59e0b;
}
.dot {
  color: var(--v2n-text-dim);
}
.time-line {
  margin-top: 2px;
  font-size: 12px;
}

/* ---------- 手机端：scoped 的 .page padding 需在此覆盖（全局 main.css 的 12px 被 scoped 18px 压住） ---------- */
@media (max-width: 768px) {
  .page {
    padding: 12px;
  }
  /* 封面 128px 在 360px 内挤占标题空间，缩一档 */
  .cover,
  .group-cover {
    width: 108px;
    height: 64px;
  }
}
</style>
