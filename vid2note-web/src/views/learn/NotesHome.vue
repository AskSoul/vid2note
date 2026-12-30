<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'; import { t as tr } from '@/i18n'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  Back, Notebook, Search, CollectionTag, Folder, FolderAdd, ArrowDown, FolderOpened, FolderRemove, PriceTag,
  EditPen, Delete, Position, Operation, Check,
} from '@element-plus/icons-vue'
import { listNoteSummaries, type NoteSummaryVO } from '@/api/learn'
import { compareIssueNo } from '@/utils/issueSort'
import { coverSrcFor } from '@/utils/mediaUrl'
import {
  listGroups, createGroup, renameGroup, deleteGroup, moveGroup,
  listCategories, createCategory, renameCategory, deleteCategory, setTaskCategory, deleteTask,
  listTasks,
} from '@/api/tasks'
import type { CategoryVO, GroupVO, TaskVO } from '@/api/types'
import { uiPrefs } from '@/stores/uiPrefs'
import { isNarrow } from '@/composables/useDevice'
import { useTaskDrag } from '@/composables/useTaskDrag'
import { useTaskSelection } from '@/composables/useTaskSelection'
import type { CardItem } from '@/composables/workbenchTypes'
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
const backLabel = computed(() => backLabelOf(backTo) || tr('learn.19179fd4'))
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
    loadError.value = e instanceof Error ? e.message : tr('learn.d1eed79d')
  } finally {
    loading.value = false
  }
})

/* 2026-12-22：AI 写操作（分组/分类/归档等）完成后立即刷新笔记页数据 */
let aiDataRefreshTimer: number | undefined
function onAiDataChanged(ev: Event) {
  const domain = (ev as CustomEvent<{ domain?: string }>).detail?.domain || 'all'
  if (domain !== 'tasks' && domain !== 'all') return
  if (aiDataRefreshTimer) window.clearTimeout(aiDataRefreshTimer)
  aiDataRefreshTimer = window.setTimeout(() => {
    aiDataRefreshTimer = undefined
    void loadAll()
  }, 150)
}
onMounted(() => window.addEventListener('v2n-ai-data-changed', onAiDataChanged))
onBeforeUnmount(() => {
  window.removeEventListener('v2n-ai-data-changed', onAiDataChanged)
  if (aiDataRefreshTimer) {
    window.clearTimeout(aiDataRefreshTimer)
    aiDataRefreshTimer = undefined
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
const toGroupItem = (g: GroupVO): CardItem => ({
  key: `g${g.id}`, type: 'group', id: g.id, boardOrder: g.boardOrder, label: g.name,
})
const toNoteItem = (r: NoteSummaryVO): CardItem => ({
  // 2026-12-06 分组隔离：笔记页用自己的顺序列（notesBoardOrder）
  key: `t${r.taskId}`, type: 'task', id: r.taskId, boardOrder: r.notesBoardOrder, label: r.title || tr('learn.0e3f3274'), row: r,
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
    .map((r) => ({ it: toNoteItem(r), score: fuzzyScore(r.title || tr('learn.0e3f3274'), q) }))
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

/* ---------- 卡片拖拽 / 批量选择（复用工作台 composable，差异通过 options 注入） ---------- */
/** 本页网格是「有笔记/收藏」子集视图，而拖拽落库的 index 是全层规范序列下标——落点必须经 toLayerIndex
 *  换算（否则会插进隐藏卡中间）。仅自定义排序 + 显示分组时可拖拽；时间序/搜索/平铺视图顺序固定。 */
const pageScrollEl = ref<HTMLElement | null>(null)
const batchMode = ref(false)
const batchKeys = ref<string[]>([])
const batchBusy = ref(false)
const expandedIds = ref<Set<number>>(new Set())
/** 当前是否允许拖拽：员工 + 自定义排序 + 显示分组 + 非搜索（买家永不进入拖拽 UI 态） */
const dragAllowed = computed(
  () => manage.value && sortBy.value === 'custom' && uiPrefs.showGroups && !searching.value,
)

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
      items.push({ key: `t${t.id}`, type: 'task', id: t.id, boardOrder: t.notesBoardOrder ?? null, label: t.title || tr('learn.0e3f3274') })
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

const dragApi = useTaskDrag({
  state: {
    tasks: allTasks,
    groups,
    activeGroupId,
    activeGroup,
    activeCards: visibleCards,
    visibleCards,
    mainSequence,
    subGroupCards,
    groupCardsVisible,
    searching,
    sortBy,
    canDragSort: computed(() => dragAllowed.value),
    batchMode,
    pageScrollEl,
    pendingOrder: ref<string[] | null>(null),
  },
  actions: { refresh: loadRows, loadGroups, closeGroup, autoGroupName, cmpCard, toGroupItem, openCtxMenuAt },
  options: {
    boardScope: 'notes',
    refreshAfterChange: reloadBoard,
    interactiveSelector: 'button, a, input, textarea, .el-dropdown, .el-checkbox',
    ignoreShowGroupsForTouchPress: true,
    blockTaskDragInTimeSort: false,
    touchLongPressPending: () => true,
    isDragAllowed: () => dragAllowed.value,
    pressMoveRequiresDragAllowed: true,
    preventTouchMoveOutsidePending: true,
    dragGroupPrompt: false,
    rootLayerLabel: tr('learn.823f36a5'),
    directDrop: true,
    fullSequence: fullLayerSeq,
    resolveDropIndex: toLayerIndex,
  },
})
const {
  gridEl, armedKey, armedLabel, draggingKey, dropTargetKey, overGroupBar, pressMenuPending,
  onCardPointerDown, disarm, cancelDrag, onTouchMove, isDragJustEnded, prepareOpenCardMenu,
  isDragFlowActive, isInteractive,
} = dragApi

const selectionApi = useTaskSelection({
  state: {
    activeCards: visibleCards,
    visibleCards,
    tasks: allTasks,
    groups,
    categories,
    activeGroupId,
    expandedIds,
    batchMode,
    batchKeys,
    batchBusy,
  },
  actions: {
    refresh: loadRows,
    loadGroups,
    loadCategories,
    closeGroup,
    autoGroupName,
    doomedGroupIds,
    closeCtxMenu,
    closeBlankMenu,
  },
  options: {
    boardScope: 'notes',
    refreshAfterBoardChange: reloadBoard,
    refreshAfterCategory: reloadRowsCats,
    groupNoteCount: (doomed) => groups.value.filter((g) => doomed.has(g.id)).reduce((s, g) => s + g.noteCount, 0),
    rootTargetLabel: tr('learn.823f36a5'),
    noteUnit: tr('learn.c0370db7'),
    noteFailUnit: tr('learn.5ced2760'),
  },
})
const {
  batchSelGroups, batchSelNotes, batchCommonCat, batchAllSelected, batchSomeSelected,
  enterBatch, exitBatch, toggleBatchItem, toggleBatchAll, moveDlg, moveExpandedIds, toggleMoveExpand,
  moveTreeRows, moveCurrentId, isMoveRowDisabled, openMoveDialog, pickMoveTarget, confirmMove,
  onBatchMove, onBatchGroup, onBatchCategory, onBatchDisband, onBatchDelete,
} = selectionApi
/* ---------- 分类 ---------- */
async function reloadRowsCats() {
  await Promise.all([loadRows(), loadCategories()])
}

async function onMoveCategory(r: NoteSummaryVO, categoryId: number | null) {
  try {
    await setTaskCategory(r.taskId, categoryId)
    ElMessage.success(categoryId === null ? tr('learn.d9d531e7') : tr('learn.a2d66597'))
    await reloadRowsCats()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.f62e5514'))
  }
}

async function onCatCommand(r: NoteSummaryVO, cmd: string | number | object) {
  if (cmd === '__new') {
    const box = await ElMessageBox.prompt(tr('learn.1b2dfcba'), tr('learn.13e2bfa4'), {
      inputPattern: /\S+/,
      inputErrorMessage: tr('learn.986768b4'),
      confirmButtonText: tr('learn.5bde7b24'),
      cancelButtonText: tr('learn.89b0e4bc'),
    }).catch(() => null)
    if (!box) return
    const { value } = box
    try {
      const c = await createCategory(value.trim())
      ElMessage.success(tr('learn.941db69b'))
      await loadCategories()
      await onMoveCategory(r, c.id) // 创建后直接移入
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('learn.2cfbb33f'))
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
    ElMessage.error(e instanceof Error ? e.message : tr('learn.2cfbb33f'))
  }
}

async function onRenameCategory(c: CategoryVO) {
  const box = await ElMessageBox.prompt(tr('learn.0a74434c'), tr('learn.93e80936'), {
    inputValue: c.name,
    inputPattern: /\S+/,
    inputErrorMessage: tr('learn.986768b4'),
    confirmButtonText: tr('learn.2f817fcd'),
    cancelButtonText: tr('learn.89b0e4bc'),
  }).catch(() => null)
  if (!box) return
  const { value } = box
  try {
    await renameCategory(c.id, value.trim())
    await loadCategories()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.1b8178ac'))
  }
}

async function onDeleteCategory(c: CategoryVO) {
  try {
    await ElMessageBox.confirm(
      tr('learn.c8544d48', [c.name]),
      tr('learn.db76666d'),
      { type: 'warning', confirmButtonText: tr('learn.c390ca0b'), cancelButtonText: tr('learn.89b0e4bc') },
    )
  } catch {
    return
  }
  try {
    await deleteCategory(c.id)
    if (catFilter.value === c.id) catFilter.value = 'all'
    ElMessage.success(tr('learn.0cf03420'))
    await reloadRowsCats()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.2f2b9e45'))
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
    ElMessage.success(deleteTasks ? tr('learn.d15efdb6') : tr('learn.3edfbe1f'))
    await reloadBoard()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : deleteTasks ? tr('learn.2f2b9e45') : tr('learn.7a24e032'))
  }
}

/** 解散分组：组与子组删除，全部笔记移出到上一层（笔记本身不受影响） */
async function onDisbandGroup(g: GroupVO) {
  if (uiPrefs.groupDisbandConfirm) {
    try {
      const subCount = doomedGroupIds(g).length - 1
      const noteCount = noteCountWithin(g)
      const tip = subCount > 0
        ? tr('learn.8f107d21', [g.name, subCount, noteCount])
        : tr('learn.df719df2', [g.name, noteCount])
      await ElMessageBox.confirm(tip, tr('learn.34b9128b'), {
        type: 'warning',
        confirmButtonText: tr('learn.a20c52ba'),
        cancelButtonText: tr('learn.89b0e4bc'),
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
        ? tr('learn.5858c6ef', [g.name, subCount, noteCount])
        : tr('learn.b69acebd', [g.name, noteCount])
      await ElMessageBox.confirm(tip, tr('learn.139c98a4'), {
        type: 'error',
        confirmButtonText: tr('learn.ad6f49c3'),
        cancelButtonText: tr('learn.89b0e4bc'),
      })
    } catch {
      return
    }
  }
  await execGroupRemoval(g, true)
}

async function onRenameGroup(g: GroupVO) {
  const box = await ElMessageBox.prompt(tr('learn.dd679707'), tr('learn.93e80936'), {
    inputValue: g.name,
    inputPattern: /\S+/,
    inputErrorMessage: tr('learn.986768b4'),
    confirmButtonText: tr('learn.2f817fcd'),
    cancelButtonText: tr('learn.89b0e4bc'),
  }).catch(() => null)
  if (!box) return
  const { value } = box
  try {
    await renameGroup(g.id, value.trim())
    await loadGroups()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.1b8178ac'))
  }
}

/** 自动命名：新建分组、新建分组2…（跳过已占用名） */
function autoGroupName(): string {
  const names = new Set(groups.value.map((g) => g.name))
  let name = tr('learn.8950ccfd')
  for (let i = 2; names.has(name); i++) name = tr('learn.79be6d2b', [i])
  return name
}

/* ---------- 分组管理（树 + 两步建组，与工作台同款） ---------- */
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
  return subs > 0 ? tr('learn.3be18a13', [subs, g.noteCount]) : tr('learn.a4bf968e', [g.noteCount])
}

/* 新建分组（两步式）：选中树中分组作为父层 → 从对应层勾选至少一张卡片移入 */
const newGroupName = ref('')
const selectedManageGroupId = ref<number | null>(null)
const selectedManageGroup = computed(() => groups.value.find((g) => g.id === selectedManageGroupId.value) ?? null)
const newGroupPlaceholder = computed(() =>
  selectedManageGroup.value ? tr('learn.d871d27a', [selectedManageGroup.value.name]) : tr('learn.791a9c71'),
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
  return activeGroup.value ? tr('learn.f6ea3389', [activeGroup.value.name]) : tr('learn.0185d554')
})

/** 第一步：校验名称与来源层卡片，有卡片可移入才进入勾选步骤 */
function onCreateGroupInline() {
  const name = newGroupName.value.trim()
  if (!name) return
  const source = cardsOfLayer(createSourceGroupId.value)
  if (!source.length) {
    ElMessage.warning(
      createSourceGroupId.value == null
        ? tr('learn.783ecfe2')
        : tr('learn.97413788', [selectedManageGroup.value?.name]),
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
    const created = await createGroup(name, picks.filter((c) => c.type === 'task').map((c) => c.id), parentGid, 'notes')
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
      ElMessage.warning(tr('learn.a6734b3a', [name, failedGroups.length, failedGroups.join(tr('common.listSep'))]))
    } else {
      ElMessage.success(tr('learn.376b2f03', [name, picks.length]))
    }
    managePickerVisible.value = false
    newGroupName.value = ''
    const next = new Set(expandedIds.value)
    if (parentGid != null) next.add(parentGid)
    next.add(created.id)
    expandedIds.value = next
    await reloadBoard()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.2cfbb33f'))
  }
}

/* ---------- 单卡删除（卡片菜单） ---------- */
async function onDeleteRow(r: NoteSummaryVO) {
  try {
    await ElMessageBox.confirm(tr('learn.a4467802', [r.title || tr('learn.23a9a307')]), tr('learn.b4635e99'), {
      type: 'warning',
      confirmButtonText: tr('learn.c390ca0b'),
      cancelButtonText: tr('learn.89b0e4bc'),
    })
  } catch {
    return
  }
  try {
    await deleteTask(r.taskId)
    ElMessage.success(tr('learn.7420b095'))
    await reloadBoard()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.2f2b9e45'))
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
  prepareOpenCardMenu() // 终止按压/武装并记录防误触时间戳
  ctxMenu.item = item
  ctxMenu.x = x
  ctxMenu.y = y
  ctxMenu.visible = true
}

function onCardContextMenu(e: MouseEvent, item: CardItem) {
  if (!manage.value || batchMode.value) return
  // 触屏长按流程中 Android 会在 ≈500ms（与长按阈值同拍）派发原生 contextmenu——
  // 此时开菜单会打断长按链（真机反馈「长按唤起菜单、无法拖动」）；
  // 菜单由松手（onPressEnd）统一弹出，这里只压掉原生菜单放行长按链路
  if (isDragFlowActive()) {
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
  if (isDragJustEnded()) return // 拖动/长按菜单结束后的误触 click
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
      <span class="page-title">{{ $t('learn.e27869b2') }}</span>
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
          :description="$t('learn.a8fa7f3d')"
        >
          <el-button type="primary" :icon="Notebook" @click="goBack">{{ $t('learn.1a27f103') }}{{ backLabel }}{{ $t('learn.4a7f09d7') }}</el-button>
        </el-empty>

        <template v-else>
          <!-- 筛选栏：分类/排序 + 批量/分组/分类管理（员工）居左；搜索框+计数居右。
               全局 .filter-bar 手机端媒体查询自动重排（下拉等分/搜索独占一行） -->
          <div class="filter-bar" style="display: flex; align-items: center; gap: 8px; margin-bottom: 14px; flex-wrap: wrap">
            <!-- 2026-12-08 设置「显示筛选器」关（默认）：分类/排序下拉不渲染（管理按钮与搜索框保留） -->
            <el-select v-if="manage && uiPrefs.showFilters" v-model="catFilter" style="width: 116px" :placeholder="$t('learn.30d6580e')">
              <el-option :label="$t('learn.30d6580e')" value="all" />
              <el-option :label="$t('learn.12a352ef', [catCountNone])" value="none" />
              <el-option v-for="c in categories" :key="c.id" :label="`${c.name} (${catCount(c.id)})`" :value="c.id" />
            </el-select>
            <el-select v-if="uiPrefs.showFilters" v-model="sortBy" style="width: 116px" :placeholder="$t('learn.35f6a308')">
              <el-option :label="$t('learn.e6c9c298')" value="recent" />
              <el-option :label="$t('learn.b26ce92a')" value="created" />
              <!-- 买家侧名不副实的「自定义排序」改为真「按期号排序」（期号自然升序；无拖拽），
                   全列表无期号时隐藏（避免空排序选项）；员工侧棋盘序+拖拽零改动 -->
              <el-option v-if="manage || hasIssuedRows" :label="manage ? $t('learn.2d1e49e9') : $t('learn.5ab987bc')" value="custom" />
            </el-select>
            <!-- 简洁模式：管理入口收进右键/长按菜单（与工作台同口径） -->
            <el-button v-if="manage && !uiPrefs.compact && !batchMode" :icon="Operation" @click="enterBatch()">{{ $t('learn.f61b81b8') }}</el-button>
            <el-button v-if="manage && !uiPrefs.compact" :icon="Folder" @click="groupDialogVisible = true">{{ $t('learn.876a6638') }}</el-button>
            <el-button v-if="manage && !uiPrefs.compact" :icon="CollectionTag" style="margin-left: 0" @click="catDialogVisible = true">{{ $t('learn.2905666c') }}</el-button>
            <div style="flex: 1" />
            <el-input
              v-model="searchQuery"
              style="width: 220px"
              :placeholder="activeGroup ? $t('learn.f8b0665c', [activeGroup.name]) : $t('learn.c624b460')"
              :prefix-icon="Search"
              clearable
            />
            <span v-if="searching" class="muted">{{ $t('learn.50a39269') }} {{ visibleCards.length }} {{ $t('learn.c0370db7') }}</span>
            <span v-else class="muted">{{ $t('learn.108e5d94') }} {{ rows.length }} {{ $t('learn.c0370db7') }}</span>
          </div>

          <!-- 拖动模式提示（手机端用短文案；触屏悬而未决=松手弹菜单，自定义排序下移动即转入拖动） -->
          <div v-if="armedKey" class="drag-hint">
            <template v-if="pressMenuPending">{{ dragAllowed ? $t('learn.ef4fb471') : $t('learn.986dc307') }}</template>
            <template v-else-if="isNarrow">{{ $t('learn.59ddeb6d') }}</template>
            <template v-else-if="activeGroupId == null">{{ $t('learn.5e74ed70') }}{{ armedLabel }}{{ $t('learn.c9b7850b') }}</template>
            <template v-else>{{ $t('learn.5e74ed70') }}{{ armedLabel }}{{ $t('learn.e1c98efb') }}</template>
          </div>

          <!-- 组页返回条（也是"移出分组"的拖放区） -->
          <div v-if="activeGroup" class="group-back-bar" :class="{ 'drop-over': overGroupBar }">
            <el-button :icon="Back" @click="closeGroup">{{ $t('learn.e0aa4df7') }}</el-button>
            <el-icon :size="20" color="var(--v2n-accent)"><Folder /></el-icon>
            <span class="group-back-title">{{ activeGroup.name }}</span>
            <span class="muted">{{ groupNotes.length }} {{ $t('learn.120bccfb') }}</span>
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
                      <template v-if="subGroupCountOf(item.id)">{{ subGroupCountOf(item.id) }} {{ $t('learn.40a87ed7') }} </template>{{ visibleCountOf(item.id) }} {{ $t('learn.982d3617') }}
                    </div>
                  </div>
                </div>
                <div v-if="manage && !uiPrefs.compact && !batchMode" class="card-actions" style="margin-top: auto">
                  <el-button size="small" type="primary" plain @click.stop="openGroup(item.id)">
                    <el-icon style="margin-right: 2px"><FolderOpened /></el-icon>{{ $t('learn.ebb59f45') }}
                  </el-button>
                  <el-button size="small" plain @click.stop="onDisbandGroup(groups.find((g) => g.id === item.id)!)">
                    <el-icon style="margin-right: 2px"><FolderRemove /></el-icon>{{ $t('learn.34b9128b') }}
                  </el-button>
                  <div style="flex: 1" />
                  <el-button size="small" text @click.stop="onRenameGroup(groups.find((g) => g.id === item.id)!)">{{ $t('learn.93e80936') }}</el-button>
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
                      :src="coverSrcFor(item.row.coverUrl, item.row.taskId)!"
                      referrerpolicy="no-referrer"
                      loading="lazy"
                      alt=""
                      @error="(e: Event) => ((e.target as HTMLImageElement).style.display = 'none')"
                    />
                    <span v-else class="cover-ph">{{ $t('learn.496377e3') }}</span>
                  </div>
                  <div style="flex: 1; min-width: 0">
                    <div class="task-title" :title="item.row.title || ''">{{ item.row.title || $t('learn.0e3f3274') }}</div>
                    <div class="counts">
                      <span v-if="item.row.noteCount" class="cnt">{{ item.row.noteCount }} {{ $t('learn.7d6738f5') }}</span>
                      <span v-if="item.row.noteCount && item.row.favCount" class="dot">·</span>
                      <span v-if="item.row.favCount" class="cnt fav-cnt">{{ item.row.favCount }} {{ $t('learn.e71740c6') }}</span>
                      <span v-if="(item.row.noteCount || item.row.favCount) && item.row.hasQuickNote" class="dot">·</span>
                      <span v-if="item.row.hasQuickNote" class="cnt qn-cnt">{{ $t('learn.fc621766') }}</span>
                    </div>
                    <div class="muted time-line">
                      {{ $t('learn.5b20a407') }} {{ item.row.lastNoteAt }}
                      <template v-if="catNameOf(item.row)"> · {{ catNameOf(item.row) }}</template>
                    </div>
                  </div>
                </div>
                <div v-if="manage && !uiPrefs.compact && !batchMode" class="card-actions" style="margin-top: auto">
                  <el-button size="small" type="primary" @click.stop="openNote(item.row.taskId)">
                    <el-icon style="margin-right: 2px"><Notebook /></el-icon>{{ $t('learn.7251dbd0') }}
                  </el-button>
                  <div style="flex: 1" />
                  <el-dropdown trigger="click" :persistent="false" @command="(cmd: string | number | object) => onCatCommand(item.row!, cmd)">
                    <el-button size="small" :icon="PriceTag">
                      {{ $t('learn.53f75366') }}<el-icon style="margin-left: 2px"><ArrowDown /></el-icon>
                    </el-button>
                    <template #dropdown>
                      <el-dropdown-menu>
                        <el-dropdown-item :command="-1" :class="{ 'is-active-cat': !item.row!.categoryId }">{{ $t('learn.0171eb83') }}</el-dropdown-item>
                        <el-dropdown-item
                          v-for="c in categories"
                          :key="c.id"
                          :command="c.id"
                          :class="{ 'is-active-cat': item.row!.categoryId === c.id }"
                          divided
                        >
                          {{ c.name }}
                        </el-dropdown-item>
                        <el-dropdown-item command="__new" divided :icon="FolderAdd">{{ $t('learn.8b40b3cf') }}</el-dropdown-item>
                      </el-dropdown-menu>
                    </template>
                  </el-dropdown>
                </div>
              </div>
            </template>

            <el-empty v-if="!visibleCards.length && searching" :description="$t('learn.c1e394f1')" />
            <el-empty
              v-else-if="!visibleCards.length && activeGroup"
              :description="$t('learn.62522d02')"
            />
            <el-empty v-else-if="!visibleCards.length" :description="$t('learn.3bde6b32')" />
          </div>

          <!-- 批量管理浮动操作条（Esc/「完成」退出）：点卡片勾选，解散仅选中分组时出现 -->
          <div v-if="batchMode" class="batch-bar">
            <div class="batch-head">
              <el-checkbox
                style="margin-right: 0"
                :model-value="batchAllSelected"
                :indeterminate="batchSomeSelected"
                @change="toggleBatchAll"
              >{{ $t('learn.0990dc3e') }}</el-checkbox>
              <span class="batch-count">{{ $t('learn.7f304bff') }} {{ batchKeys.length }} {{ $t('learn.5be26478') }}</span>
            </div>
            <div class="batch-actions">
              <el-button size="small" type="primary" :disabled="!batchKeys.length || batchBusy" @click="onBatchMove">
                <el-icon style="margin-right: 2px"><Position /></el-icon>{{ $t('learn.b0b6b7c6') }}
              </el-button>
              <el-button size="small" :disabled="!batchKeys.length || batchBusy" @click="onBatchGroup">{{ $t('learn.fa461c02') }}</el-button>
              <el-dropdown trigger="click" :persistent="false" @command="onBatchCategory">
                <el-button size="small" :disabled="!batchSelNotes.length || batchBusy">
                  <el-icon style="margin-right: 2px"><PriceTag /></el-icon>{{ $t('learn.53f75366') }}
                  <el-icon style="margin-left: 2px"><ArrowDown /></el-icon>
                </el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item :command="-1" :class="{ 'is-active-cat': batchCommonCat === null }">{{ $t('learn.0171eb83') }}</el-dropdown-item>
                    <el-dropdown-item
                      v-for="c in categories"
                      :key="c.id"
                      :command="c.id"
                      :class="{ 'is-active-cat': batchCommonCat === c.id }"
                      divided
                    >
                      {{ c.name }}
                    </el-dropdown-item>
                    <el-dropdown-item command="__new" divided :icon="FolderAdd">{{ $t('learn.8b40b3cf') }}</el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
              <el-button v-if="batchSelGroups.length" size="small" :disabled="batchBusy" @click="onBatchDisband">{{ $t('learn.a20c52ba') }}</el-button>
              <el-button size="small" type="danger" plain :disabled="!batchKeys.length || batchBusy" @click="onBatchDelete">{{ $t('learn.c390ca0b') }}</el-button>
              <el-button size="small" text :disabled="batchBusy" @click="exitBatch">{{ $t('learn.c01aa56f') }}</el-button>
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
            <el-icon><FolderOpened /></el-icon>{{ $t('learn.ebb59f45') }}
          </button>
          <button class="ctx-item" @click="onCtxCmd((it) => openMoveDialog([it]))">
            <el-icon><Position /></el-icon>{{ $t('learn.f78b79a0') }}
          </button>
          <button class="ctx-item" @click="onCtxCmd((it) => onDisbandGroup(groups.find((g) => g.id === it.id)!))">
            <el-icon><FolderRemove /></el-icon>{{ $t('learn.34b9128b') }}
          </button>
          <button class="ctx-item" @click="onCtxCmd((it) => onRenameGroup(groups.find((g) => g.id === it.id)!))">
            <el-icon><EditPen /></el-icon>{{ $t('learn.93e80936') }}
          </button>
          <button class="ctx-item" @click="onCtxCmd(() => (groupDialogVisible = true))">
            <el-icon><Folder /></el-icon>{{ $t('learn.876a6638') }}
          </button>
          <div class="ctx-sep" />
          <button class="ctx-item" @click="onCtxCmd((it) => enterBatch(it))">
            <el-icon><Operation /></el-icon>{{ $t('learn.f61b81b8') }}
          </button>
          <button class="ctx-item danger" @click="onCtxCmd((it) => onDeleteGroup(groups.find((g) => g.id === it.id)!))">
            <el-icon><Delete /></el-icon>{{ $t('learn.139c98a4') }}
          </button>
        </template>
        <template v-else-if="ctxMenu.item.row">
          <button class="ctx-item primary" @click="onCtxCmd((it) => openNote(it.id))">
            <el-icon><Notebook /></el-icon>{{ $t('learn.7251dbd0') }}
          </button>
          <div class="ctx-sep" />
          <button class="ctx-item" @click="onCtxCmd((it) => openMoveDialog([it]))">
            <el-icon><Position /></el-icon>{{ $t('learn.f78b79a0') }}
          </button>
          <!-- 笔记分类：悬浮展开全部分类子菜单，当前分类高亮 -->
          <div
            class="ctx-item has-sub"
            @mouseenter="openCatSub"
            @mouseleave="scheduleCatSubClose"
            @click.stop="catSub.visible = !catSub.visible"
          >
            <el-icon><PriceTag /></el-icon>{{ $t('learn.34a2adf9') }}
            <span class="ctx-arrow">▶</span>
          </div>
          <button class="ctx-item" @click="onCtxCmd(() => (catDialogVisible = true))">
            <el-icon><CollectionTag /></el-icon>{{ $t('learn.2905666c') }}
          </button>
          <div class="ctx-sep" />
          <button class="ctx-item" @click="onCtxCmd((it) => enterBatch(it))">
            <el-icon><Operation /></el-icon>{{ $t('learn.f61b81b8') }}
          </button>
          <button class="ctx-item danger" @click="onCtxCmd((it) => onDeleteRow(it.row!))">
            <el-icon><Delete /></el-icon>{{ $t('learn.c390ca0b') }}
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
        >{{ $t('learn.0171eb83') }}</button>
        <button
          v-for="c in categories"
          :key="c.id"
          class="ctx-item"
          :class="{ 'is-active': ctxMenu.item?.row?.categoryId === c.id }"
          @click="onCtxCmd((it) => onCatCommand(it.row!, c.id))"
        >{{ c.name }}</button>
        <div class="ctx-sep" />
        <button class="ctx-item" @click="onCtxCmd((it) => onCatCommand(it.row!, '__new'))">
          <el-icon><FolderAdd /></el-icon>{{ $t('learn.8b40b3cf') }}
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
          <el-icon><Folder /></el-icon>{{ uiPrefs.showGroups ? $t('learn.892cadef') : $t('learn.576eae5e') }}
        </button>
        <div class="ctx-sep" />
        <button v-if="!batchMode" class="ctx-item" @click="enterBatch()">
          <el-icon><Operation /></el-icon>{{ $t('learn.f61b81b8') }}
        </button>
        <button v-if="!batchMode" class="ctx-item" @click="closeBlankMenu(); groupDialogVisible = true">
          <el-icon><Folder /></el-icon>{{ $t('learn.876a6638') }}
        </button>
        <button v-if="!batchMode" class="ctx-item" @click="closeBlankMenu(); catDialogVisible = true">
          <el-icon><CollectionTag /></el-icon>{{ $t('learn.2905666c') }}
        </button>
      </div>
    </Teleport>

    <!-- 分类管理 -->
    <el-dialog
      :persistent="false"
      ref="catDlgEl"
      v-model="catDialogVisible"
      :title="$t('learn.2905666c')"
      :width="catDlgFull ? '100%' : '460px'"
      :fullscreen="catDlgFull"
      class="wb-cat-dialog"
    >
      <template #header>
        <span class="el-dialog__title" role="heading" aria-level="2">{{ $t('learn.2905666c') }}</span>
        <DialogMaxBtn :full="catDlgFull" @toggle="catDlgFull = !catDlgFull" />
      </template>
      <DialogResizeHandles v-if="catDialogVisible && !catDlgFull" @start="catRz.start" />
      <div style="display: flex; gap: 8px; margin-bottom: 14px">
        <el-input v-model="newCatName" :placeholder="$t('learn.c3b44a09')" maxlength="32" @keyup.enter="onCreateCategoryInline" />
        <el-button type="primary" :disabled="!newCatName.trim()" @click="onCreateCategoryInline">{{ $t('learn.ecde9212') }}</el-button>
      </div>
      <el-empty v-if="!categories.length" :description="$t('learn.41c25324')" :image-size="60" />
      <div v-for="c in categories" :key="c.id" class="cat-row">
        <span class="cat-name">{{ c.name }}</span>
        <span class="muted" :title="$t('learn.5908caa6')">{{ $t('learn.ef061d10') }} {{ c.taskCount }} {{ $t('learn.0041063b') }}</span>
        <div style="flex: 1" />
        <el-button size="small" text @click="onRenameCategory(c)">{{ $t('learn.93e80936') }}</el-button>
        <el-button size="small" type="danger" text @click="onDeleteCategory(c)">{{ $t('learn.c390ca0b') }}</el-button>
      </div>
    </el-dialog>

    <!-- 分组管理 -->
    <el-dialog
      :persistent="false"
      ref="groupDlgEl"
      v-model="groupDialogVisible"
      :title="$t('learn.876a6638')"
      :width="groupDlgFull ? '100%' : '560px'"
      :fullscreen="groupDlgFull"
      class="wb-group-dialog"
    >
      <template #header>
        <span class="el-dialog__title" role="heading" aria-level="2">{{ $t('learn.876a6638') }}</span>
        <DialogMaxBtn :full="groupDlgFull" @toggle="groupDlgFull = !groupDlgFull" />
      </template>
      <DialogResizeHandles v-if="groupDialogVisible && !groupDlgFull" @start="groupRz.start" />
      <div class="gm-create">
        <el-input v-model="newGroupName" :placeholder="newGroupPlaceholder" maxlength="32" @keyup.enter="onCreateGroupInline" />
        <el-button type="primary" :disabled="!newGroupName.trim()" @click="onCreateGroupInline">{{ $t('learn.ecde9212') }}</el-button>
      </div>
      <div class="muted gm-help">
        <span class="gm-help-long">
          {{ $t('learn.e0f878cb') }}
        </span>
        <span class="gm-help-short">{{ $t('learn.35196c77') }}</span>
      </div>
      <el-empty v-if="!groups.length" :description="$t('learn.c5ceb06d')" :image-size="60" />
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
            <el-button size="small" text type="primary" @click="openGroup(row.g.id); groupDialogVisible = false">{{ $t('learn.497d196c') }}</el-button>
            <el-button size="small" text @click="onDisbandGroup(row.g)">{{ $t('learn.a20c52ba') }}</el-button>
            <el-button size="small" text @click="onRenameGroup(row.g)">{{ $t('learn.93e80936') }}</el-button>
            <el-button size="small" type="danger" text @click="onDeleteGroup(row.g)">{{ $t('learn.c390ca0b') }}</el-button>
          </div>
        </div>
      </div>
    </el-dialog>

    <!-- 新建分组第二步：勾选移入的卡片（至少一张，避免空分组） -->
    <el-dialog v-model="managePickerVisible" :title="$t('learn.8be2279c', [newGroupName.trim() || $t('learn.fe6ef54c')])" width="480px" append-to-body :persistent="false">
      <div class="muted" style="margin-bottom: 10px">
        {{ $t('learn.7397f97a') }}{{ pickerSourceLabel }}{{ $t('learn.fe798452') }} {{ pickerCandidates.length }} {{ $t('learn.d448107e') }}{{ selectedManageGroup ? $t('learn.ded6c4fa', [selectedManageGroup.name]) : $t('learn.277b35ec') }}{{ $t('common.punct.period') }}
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
        <span class="muted" style="float: left; line-height: 32px">{{ $t('learn.eb8fb584') }}</span>
        <el-button @click="managePickerVisible = false">{{ $t('learn.89b0e4bc') }}</el-button>
        <el-button type="primary" :disabled="!pickerChecked.length" @click="confirmManageCreate">{{ $t('learn.5bde7b24') }}</el-button>
      </template>
    </el-dialog>

    <!-- 移动到…（单卡菜单/批量条共用）：目标=顶层（未分组）或任一深度分组；分组自身/后代不可选（防成环） -->
    <el-dialog v-model="moveDlg.visible" :title="$t('learn.f78b79a0')" width="440px" append-to-body :persistent="false">
      <div class="muted" style="margin-bottom: 10px">
        <template v-if="moveDlg.targets.length === 1">
          {{ $t('learn.b0b6b7c6') }}{{ moveDlg.targets[0].type === 'group' ? $t('learn.fa461c02') : $t('learn.f43cd9a9') }}{{ $t('common.punct.lquote') }}{{ moveDlg.targets[0].label }}{{ $t('learn.84a05caf') }}
        </template>
        <template v-else>{{ $t('learn.08471538') }} {{ moveDlg.targets.length }} {{ $t('learn.172105f0') }}</template>
      </div>
      <div class="mv-tree">
        <div
          class="mv-row"
          :class="{ 'is-selected': moveDlg.picked && moveDlg.target === null, 'is-disabled': isMoveRowDisabled(null) }"
          @click="pickMoveTarget(null)"
        >
          <span class="mv-icon">🏠</span>
          <span class="mv-name">{{ $t('learn.6f74fffb') }}</span>
          <span v-if="moveCurrentId === null" class="mv-cur">{{ $t('learn.c33d91de') }}</span>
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
          <span v-if="moveCurrentId === row.g.id" class="mv-cur">{{ $t('learn.c33d91de') }}</span>
        </div>
      </div>
      <template #footer>
        <el-button @click="moveDlg.visible = false">{{ $t('learn.89b0e4bc') }}</el-button>
        <el-button type="primary" :disabled="!moveDlg.picked || batchBusy" @click="confirmMove">{{ $t('learn.b0b6b7c6') }}</el-button>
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
