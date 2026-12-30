import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { cardTimeOf } from '@/components/workbench/cardHelpers'
import { type CardItem } from '@/composables/workbenchTypes'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { uiPrefs } from '@/stores/uiPrefs'
import { isNarrow } from '@/composables/useDevice'
import { PLATFORM_LABELS, PROCESSING_STATUSES, type CategoryVO, type GroupVO, type TaskVO } from '@/api/types'
import { fuzzyScore } from '@/utils/fuzzy'
import { durFilterMatch, levelStar } from '@/utils/level'
import { useProgressiveList } from '@/composables/useProgressiveList'
import { loadWbSnapshot, loadChannelSnapshot, loadWbTasksCache, wbTaskQuerySig, wbTasksFingerprint } from '@/composables/wbSession'
import { useDialogResize } from '@/composables/useDialogResize'
import { usePendingTitleRefresh } from '@/composables/usePendingTitleRefresh'
import { useTaskDrag } from '@/composables/useTaskDrag'
import { useTaskSelection } from '@/composables/useTaskSelection'
import { useBatchRetry } from '@/composables/useBatchRetry'
import { useWorkbenchMenu } from '@/composables/useWorkbenchMenu'
import { useTaskRegenDialog } from '@/composables/useTaskRegenDialog'
import { followBadge, listFollowBacklog, type FollowVideo } from '@/api/follow'
import type { RegenDialogTarget } from '@/utils/regenOptions'
import type { WorkbenchCtx } from './WorkbenchCtx'
import { t as tr } from '@/i18n'

export function init0(ctx: WorkbenchCtx) {
ctx.router = useRouter();
ctx.route = useRoute();
ctx.auth = useAuthStore();
ctx.followBadgeCount = ref(0);
ctx.followChecking = ref(false);
onMounted(async () => {
  if (ctx.auth.isBuyer) return
  try {
    const r = await followBadge(uiPrefs.showCollectionInFollow)
    ctx.followBadgeCount.value = (r?.newCount || 0) + (r?.collectionNewCount || 0)
  } catch {
    /* 角标失败不影响工作台 */
  }
  // 不 await：后台跑，工作台列表照常渲染
  void ctx.autoCheckFollowInBackground()
})
ctx.urlInput = ref('');
ctx.urlPlaceholder = computed(() => {
  if (isNarrow.value) {
    return uiPrefs.autoPasteLink ? tr('workbench.3e8e18e3') : tr('workbench.0757fae9')
  }
  return (
    (uiPrefs.autoPasteLink ? tr('workbench.f23ff7d7') : tr('workbench.40949ce0'))
    + tr('workbench.6b7f8b83')
  )
});
ctx.channelMode = computed(() => typeof ctx.route.query.channel === 'string' && ctx.route.query.channel !== '');
ctx.channelSubId = computed(() => Number(ctx.route.query.channel || 0));
ctx.channelUid = computed(() => String(ctx.route.query.uid || ''));
ctx.channelName = computed(() => String(ctx.route.query.name || ''));
ctx.channelPlatform = computed(() => String(ctx.route.query.platform || ''));
ctx.canDragSort = computed(() => !ctx.channelMode.value);
ctx.channelBacklog = ref<FollowVideo[]>([]);
ctx.channelBacklogLoaded = ref(false);
ctx.backlogTitleRefresh = usePendingTitleRefresh({
  reload: async () => {
    if (ctx.channelMode.value && ctx.channelSubId.value) {
      ctx.channelBacklog.value = await listFollowBacklog(ctx.channelSubId.value, 200)
    }
  },
  hasPending: () => ctx.channelBacklog.value.some((v: FollowVideo) => v.titlePending),
});
ctx.blCoverFailed = reactive(new Set<number>());
ctx.backlogCreatingId = ref<number | null>(null);
ctx.blTplPickVisible = ref(false);
ctx.blTplPickCount = ref(1);
ctx.blTplPickAction = ref<((templateId: number | null) => Promise<void>) | null>(null);
ctx.blBatchMode = ref(false);
ctx.blBatchKeys = ref<number[]>([]);
ctx.blBatchBusy = ref(false);
ctx.blBatchMsg = ref('');
ctx.blBatchAllSelected = computed(
  () => ctx.channelBacklog.value.length > 0 && ctx.blBatchKeys.value.length >= ctx.channelBacklog.value.length,
);
ctx.blBatchSomeSelected = computed(() => ctx.blBatchKeys.value.length > 0 && !ctx.blBatchAllSelected.value);
ctx.blCtx = reactive({ visible: false, x: 0, y: 0, item: null as FollowVideo | null });
}

export function init1(ctx: WorkbenchCtx) {
ctx.blCtxEl = ref<HTMLElement | null>(null);
watch(
  () => ctx.blCtx.visible,
  async (v) => {
    if (!v) return
    await nextTick()
    const el = ctx.blCtxEl.value
    if (!el) return
    const r = el.getBoundingClientRect()
    ctx.blCtx.x = Math.max(8, Math.min(ctx.blCtx.x, window.innerWidth - r.width - 8))
    ctx.blCtx.y = Math.max(8, Math.min(ctx.blCtx.y, window.innerHeight - r.height - 8))
  },
)
ctx.wbSnap = loadWbSnapshot();
ctx.chanSnap = ctx.channelMode.value ? loadChannelSnapshot(ctx.channelSubId.value) : {};
ctx.snap = computed(() => (ctx.channelMode.value ? ctx.chanSnap : ctx.wbSnap));
ctx.ownedChannelSubId = ctx.channelMode.value ? ctx.channelSubId.value : 0;
ctx.pendingScrollY = typeof ctx.snap.value.scrollY === 'number' ? ctx.snap.value.scrollY : 0;
ctx.lastScrollY = ctx.pendingScrollY;
ctx.templateId = ref(typeof ctx.wbSnap.tpl === 'number' ? ctx.wbSnap.tpl : 0);
ctx.creating = ref(false);
ctx.statusFilter = ref(
  typeof ctx.route.query.status === 'string' && ['ALL', 'PROCESSING', 'DONE', 'FAILED'].includes(ctx.route.query.status)
    ? ctx.route.query.status
    : ['ALL', 'PROCESSING', 'DONE', 'FAILED'].includes(String(ctx.snap.value.status))
      ? String(ctx.snap.value.status)
      : 'ALL',
);
ctx.sortBy = ref<'custom' | 'time'>(ctx.route.query.sort === 'time' ? 'time' : ctx.wbSnap.sort === 'time' ? 'time' : 'custom');
ctx.effectiveSortBy = computed<'custom' | 'time'>(() => (ctx.channelMode.value ? 'time' : ctx.sortBy.value));
ctx.catFilter = ref<'all' | 'none' | number>((() => {
  const c = ctx.route.query.cat ?? ctx.snap.value.cat
  if (c === 'none') return 'none'
  if (typeof c === 'string' && c !== '' && Number.isFinite(Number(c))) return Number(c)
  return 'all'
})());
ctx.levelFilter = ref<string>((() => {
  // 设置→常规「卡片显示难度」关（2026-11-30 默认）=难度筛选态不恢复（弹层难度列隐藏，防 URL/快照存量值隐身过滤+按钮假 active）
  if (!uiPrefs.showLevel) return ''
  const l = ctx.route.query.level ?? ctx.snap.value.level
  if (typeof l !== 'string' || !l || l === 'all') return ''
  if (['star1', 'star2', 'star3', 'star4', 'star5', 'none'].includes(l)) return l
  const s = levelStar(l)
  return s ? `star${s}` : ''
})());
ctx.durFilter = ref('');
ctx.LANG_FILTER_KEYS = ['zh', 'en', 'ja', 'ko', 'none'];
ctx.langFilter = ref<string>((() => {
  const l = ctx.route.query.lang ?? ctx.snap.value.lang
  return typeof l === 'string' && ctx.LANG_FILTER_KEYS.includes(l) ? l : ''
})());
ctx.tasks = ref<TaskVO[]>([]);
ctx.tasksLoaded = ref(false);
ctx.tasksLoadError = ref(false);
ctx.refreshSeq = 0;
ctx.tasksCacheFp = '';
ctx.taskQueryFields = () => ({
  archived: uiPrefs.showArchived,
  catFilter: ctx.catFilter.value,
  channelMode: ctx.channelMode.value,
  channelUid: ctx.channelUid.value,
});
ctx.uploadVisible = ref(false);
ctx.pageScrollEl = ref<HTMLElement | null>(null);
ctx.searchQuery = ref(typeof ctx.route.query.q === 'string' ? ctx.route.query.q : String(ctx.snap.value.q || ''));
}

export function init2(ctx: WorkbenchCtx) {
ctx.searching = computed(() => ctx.searchQuery.value.trim().length > 0);
ctx.filters = [
  { key: 'ALL', label: tr('workbench.c9d04e96') },
  { key: 'PROCESSING', label: tr('workbench.7e3fa15f') },
  { key: 'DONE', label: tr('workbench.65a48756') },
  { key: 'FAILED', label: tr('workbench.2a56e610') },
];
ctx.PLATFORM_KEYS = Object.keys(PLATFORM_LABELS);
ctx.platformFilter = ref<string[]>(
  ctx.channelMode.value
    ? [...ctx.PLATFORM_KEYS]
    : typeof ctx.route.query.platforms === 'string'
      ? ctx.normalizePlatformFilter(ctx.route.query.platforms.split(','))
      : typeof ctx.snap.value.platforms === 'string'
        ? ctx.normalizePlatformFilter(ctx.snap.value.platforms.split(','))
        : [...ctx.PLATFORM_KEYS],
);
ctx.statusDd = ref();
ctx.statusDdOpen = ref(false);
ctx.wbKbdIdx = ref(-1);
watch(ctx.statusDdOpen, (v) => {
  // 捕获级监听随展开挂/收（挂载期一次性 watch；卸载兜底见 onBeforeUnmount）
  if (v) window.addEventListener('keydown', ctx.onWbFilterKeyCapture, true)
  else window.removeEventListener('keydown', ctx.onWbFilterKeyCapture, true)
})
ctx.filterLabel = computed(() => ctx.filters.find((f: { key: string; label: string }) => f.key === ctx.statusFilter.value)?.label ?? tr('workbench.c9d04e96'));
ctx.categories = ref<CategoryVO[]>([]);
ctx.catDialogVisible = ref(false);
ctx.newCatName = ref('');
ctx.catDlgFull = ref(false);
ctx.groupDlgFull = ref(false);
ctx.catDlgEl = ref();
ctx.catRz = useDialogResize('wb-cat');
ctx.groupDlgEl = ref();
ctx.groupRz = useDialogResize('wb-group');
watch(ctx.catDlgFull, (v) => (v ? ctx.catRz.clear() : ctx.catRz.apply()))
watch(ctx.groupDlgFull, (v) => (v ? ctx.groupRz.clear() : ctx.groupRz.apply()))
watch(ctx.catDialogVisible, (v) => v && nextTick(() => ctx.catRz.attach(ctx.catDlgEl.value ?? null)))
ctx.effectiveCardTimeMode = computed<'published' | 'created'>(() => (ctx.channelMode.value ? uiPrefs.cardTimeModeFollow : uiPrefs.cardTimeMode));
ctx.cardTime = (t: TaskVO): string => cardTimeOf(t, ctx.effectiveCardTimeMode.value);
ctx.coverFailed = ref<Record<number, boolean>>({});
watch(
  () => ctx.auth.accessToken,
  () => { ctx.coverFailed.value = {} },
)
ctx.statusTasks = computed(() => {
  let list = ctx.tasks.value
  if (ctx.statusFilter.value === 'PROCESSING') {
    list = list.filter((t: TaskVO) => PROCESSING_STATUSES.includes(t.status))
  } else if (ctx.statusFilter.value !== 'ALL') {
    list = list.filter((t: TaskVO) => t.status === ctx.statusFilter.value)
  }
  return list
});
}

export function init3(ctx: WorkbenchCtx) {
ctx.baseTasks = computed(() => {
  let list = ctx.statusTasks.value
  // 平台筛选：部分选中=只显示所选平台；全选/全不选=不限
  if (ctx.platformFilter.value.length > 0 && ctx.platformFilter.value.length < ctx.PLATFORM_KEYS.length) {
    list = list.filter((t: TaskVO) => !!t.platform && ctx.platformFilter.value.includes(t.platform))
  }
  return list
});
ctx.shownTasks = computed(() => {
  let list = ctx.baseTasks.value
  // 语言筛选（2026-12-06）：none=lang 为空（未检测，通常是老任务/无文稿）；其余严格等于 lang
  if (ctx.langFilter.value === 'none') {
    list = list.filter((t: TaskVO) => !t.lang)
  } else if (ctx.langFilter.value) {
    list = list.filter((t: TaskVO) => t.lang === ctx.langFilter.value)
  }
  // 难度筛选（2026-11-16 star 档口径）：★n=levelStar==n（★5 含 C1/C2）；未分级=langLevel 空（非英文/未定级）
  // 设置→常规「卡片显示难度」关（2026-11-30，默认）=难度档不参与过滤（弹层难度列一并隐藏，兜 URL/快照存量 level 值）
  if (uiPrefs.showLevel && ctx.levelFilter.value === 'none') {
    list = list.filter((t: TaskVO) => !t.langLevel)
  } else if (uiPrefs.showLevel && ctx.levelFilter.value) {
    const n = Number(ctx.levelFilter.value.replace('star', ''))
    list = list.filter((t: TaskVO) => levelStar(t.langLevel) === n)
  }
  // 可商用筛选已下线（2026-12-14）——不再有这一层过滤
  // #26b 时长档筛选（2026-11-20）：d1~d4（≤10/10~30/30~60/≥60min），与难度 AND
  if (ctx.durFilter.value) {
    list = list.filter((t: TaskVO) => durFilterMatch(ctx.durFilter.value, t.duration))
  }
  return list
});
ctx.levelCounts = computed<Record<string, number>>(() => {
  const out: Record<string, number> = {}
  for (let n = 1; n <= 5; n++) {
    out[`star${n}`] = ctx.baseTasks.value.filter((t: TaskVO) => levelStar(t.langLevel) === n).length
  }
  for (const key of ['d1', 'd2', 'd3', 'd4']) {
    out[key] = ctx.baseTasks.value.filter((t: TaskVO) => durFilterMatch(key, t.duration)).length
  }
  // 语言档计数（2026-12-06）：键名 lang_<key>，与弹层 LANG_OPTIONS 的 key 对应
  for (const key of ctx.LANG_FILTER_KEYS) {
    out[`lang_${key}`] = key === 'none'
      ? ctx.baseTasks.value.filter((t: TaskVO) => !t.lang).length
      : ctx.baseTasks.value.filter((t: TaskVO) => t.lang === key).length
  }
  // 平台档计数（2026-12-14）：键名 plat_<key>，与弹层平台列对应
  for (const key of ctx.PLATFORM_KEYS) {
    out[`plat_${key}`] = ctx.statusTasks.value.filter((t: TaskVO) => t.platform === key).length
  }
  return out
});
ctx.catCounts = ref<Record<number, number>>({});
ctx.catCountNone = ref(0);
ctx.groups = ref<GroupVO[]>([]);
ctx.activeGroupId = ref<number | null>(null);
// 刷新页面先渲染上次会话缓存（任务+分组，按查询签名命中），后台 refresh 再静默替换；未命中走骨架屏
const cachedTasks = loadWbTasksCache(wbTaskQuerySig(ctx.taskQueryFields()));
if (cachedTasks) {
  ctx.tasks.value = cachedTasks.tasks;
  ctx.groups.value = cachedTasks.groups;
  ctx.tasksLoaded.value = true;
  ctx.tasksCacheFp = wbTasksFingerprint(cachedTasks.tasks, cachedTasks.groups);
}
}

export function init4(ctx: WorkbenchCtx) {
ctx.groupDialogVisible = ref(false);
ctx.newGroupName = ref('');
watch(ctx.groupDialogVisible, (v) => v && nextTick(() => ctx.groupRz.attach(ctx.groupDlgEl.value ?? null)))
ctx.activeGroup = computed(() => ctx.groups.value.find((g: GroupVO) => g.id === ctx.activeGroupId.value) ?? null);
watch(
  () => uiPrefs.showGroups,
  (v) => {
    if (!v) ctx.closeGroup() // 不显示分组时退出组内视图
  },
)
watch(
  () => uiPrefs.showLevel,
  (v) => {
    if (!v) ctx.levelFilter.value = ''
  },
)
ctx.QUERY_STATE_KEYS = ['q', 'status', 'cat', 'level', 'lang', 'platforms', 'group', 'sort', 'channel', 'uid', 'name', 'platform', 'back'];
ctx.lastSelfQueryState = '';
watch([ctx.sortBy, ctx.statusFilter, ctx.catFilter, ctx.levelFilter, ctx.langFilter, ctx.activeGroupId, ctx.searchQuery, () => ctx.platformFilter.value.join(','), ctx.templateId], ctx.syncQuery)
watch(
  () => ctx.route.query,
  (rq) => {
    if (ctx.route.path !== '/workbench' && ctx.route.path !== '/home') return
    const incoming = ctx.queryStateOf(rq as Record<string, unknown>)
    if (incoming === ctx.lastSelfQueryState) return
    const changed = ctx.applyQueryFiltersFromUrl()
    if (!changed) ctx.syncQuery() // 全是无效/默认参数时也把 URL 规范化（并更新 lastSelfQueryState）
  },
  { flush: 'post' },
)
watch([ctx.statusFilter, () => ctx.platformFilter.value.join(','), () => uiPrefs.showArchived], () => { void ctx.loadCategoryCounts() })
watch(
  () => uiPrefs.showFilters,
  (on) => {
    if (on) return
    ctx.statusFilter.value = 'ALL'
    ctx.catFilter.value = 'all'
    ctx.levelFilter.value = ''
    ctx.langFilter.value = ''
    ctx.durFilter.value = ''
    ctx.platformFilter.value = [...ctx.PLATFORM_KEYS]
  },
  { immediate: true },
)
ctx.wbScrollTimer = undefined;
ctx.selectedManageGroupId = ref<number | null>(null);
ctx.selectedManageGroup = computed(() => ctx.groups.value.find((g: GroupVO) => g.id === ctx.selectedManageGroupId.value) ?? null);
ctx.newGroupPlaceholder = computed(() =>
  ctx.selectedManageGroup.value ? tr('workbench.221ba77c', [ctx.selectedManageGroup.value.name]) : tr('workbench.f5ff522c'),
);
ctx.createSourceGroupId = computed(() => ctx.selectedManageGroupId.value ?? ctx.activeGroupId.value);
ctx.managePickerVisible = ref(false);
ctx.pickerCandidates = ref<CardItem[]>([]);
ctx.pickerChecked = ref<string[]>([]);
}

export function init5(ctx: WorkbenchCtx) {
ctx.pickerSourceLabel = computed(() => {
  if (ctx.selectedManageGroup.value) return ctx.selectedManageGroup.value.name
  return ctx.activeGroup.value ? tr('workbench.4d889eb7', [ctx.activeGroup.value.name]) : tr('workbench.8be21af6')
});
ctx.expandedIds = ref<Set<number>>(new Set());
ctx.groupTreeInitDone = false;
ctx.groupRows = computed(() => {
  const byParent = new Map<number | null, GroupVO[]>()
  for (const g of ctx.groups.value) {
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
      if (ctx.expandedIds.value.has(g.id)) walk(g.id, depth + 1)
    }
  }
  walk(null, 0)
  return rows
});
ctx.ungroupedTasks = computed(() => ctx.shownTasks.value.filter((t: TaskVO) => !t.groupId));
ctx.groupTasks = computed(() =>
  ctx.activeGroupId.value == null ? [] : ctx.shownTasks.value.filter((t: TaskVO) => t.groupId === ctx.activeGroupId.value),
);
ctx.visibleNotesByGroup = computed(() => {
  const map = new Map<number, TaskVO[]>()
  for (const t of ctx.shownTasks.value) {
    if (t.groupId == null) continue
    const arr = map.get(t.groupId)
    if (arr) arr.push(t)
    else map.set(t.groupId, [t])
  }
  return map
});
ctx.toGroupItem = (g: GroupVO): CardItem => ({
  key: `g${g.id}`, type: 'group', id: g.id, boardOrder: g.boardOrder, label: g.name,
});
ctx.toTaskItem = (t: TaskVO): CardItem => ({
  key: `t${t.id}`, type: 'task', id: t.id, boardOrder: t.boardOrder, label: t.title || tr('workbench.de3677e8'), task: t,
});
}

export function init6(ctx: WorkbenchCtx) {
ctx.groupCardsVisible = computed(() =>
  // 频道模式不显示任何分组卡（分组是账号级的，没有创作者维度）
  ctx.channelMode.value
    ? []
    : uiPrefs.showGroups
      ? ctx.groups.value.filter((g: GroupVO) => g.parentId == null && ctx.visibleCountOf(g.id) > 0)
      : [],
);
ctx.flatTasks = computed(() => (uiPrefs.showGroups && !ctx.channelMode.value ? ctx.ungroupedTasks.value : ctx.shownTasks.value));
ctx.mainSequence = computed<CardItem[]>(() => {
  const items: CardItem[] = ctx.groupCardsVisible.value.map(ctx.toGroupItem)
  for (const t of ctx.flatTasks.value) items.push(ctx.toTaskItem(t))
  return items.sort(ctx.cmpCard)
});
ctx.groupSequence = computed<CardItem[]>(() => ctx.groupTasks.value.map(ctx.toTaskItem).sort(ctx.cmpCard));
ctx.subGroupCards = computed<CardItem[]>(() =>
  ctx.activeGroupId.value == null
    ? []
    : ctx.groups.value
        .filter((g: GroupVO) => g.parentId === ctx.activeGroupId.value && ctx.visibleCountOf(g.id) > 0)
        .map(ctx.toGroupItem)
        .sort((a: CardItem, b: CardItem) => ctx.cmpCard(a, b)),
);
ctx.searchResultCards = computed<CardItem[]>(() => {
  const q = ctx.searchQuery.value
  const gid = ctx.activeGroupId.value
  const scopeIds = gid == null ? null : ctx.groupWithDescendantIds(gid)
  const pool =
    gid == null
      ? ctx.shownTasks.value
      : ctx.shownTasks.value.filter((t: TaskVO) => t.groupId != null && scopeIds!.has(t.groupId))
  return pool
    .map((t: TaskVO) => ({ it: ctx.toTaskItem(t), score: fuzzyScore(t.title || tr('workbench.de3677e8'), q) }))
    .filter((c: { it: CardItem; score: number }) => c.score > 0)
    .sort((a: { it: CardItem; score: number }, b: { it: CardItem; score: number }) => b.score - a.score || ctx.cmpCard(a.it, b.it))
    .map((c: { it: CardItem; score: number }) => c.it)
});
ctx.isSectionedView = computed(() => uiPrefs.workbenchView !== 'card');
ctx.pendingOrder = ref<string[] | null>(null);
ctx.activeCards = computed<CardItem[]>(() => {
  const base: CardItem[] = ctx.visibleCards.value
  const po: string[] | null = ctx.pendingOrder.value
  if (!po) return base
  const map = new Map<string, CardItem>(base.map((c) => [c.key, c] as [string, CardItem]))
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
});
}

export function init7(ctx: WorkbenchCtx) {
ctx.visibleCards = computed(() => {
  if (ctx.searching.value) return ctx.searchResultCards.value
  if (ctx.activeGroupId.value == null) return ctx.mainSequence.value
  return [...ctx.subGroupCards.value, ...ctx.groupSequence.value].sort(ctx.cmpCard)
});
{
  const __v2nTmp1 = useProgressiveList(computed(() => ctx.visibleCards.value.length), 80, 40);
  ctx.gridLimitProgressive = __v2nTmp1.limit;
}
ctx.gridLimit = computed(() =>
  // 拖动中按 dragSeq 全长切片（2026-11-19）：让位序列比 visibleCards 多出 ghost+隐藏本体各一位，
  // 仍按 visibleCards.length 截会把序列尾的隐藏被拖卡截掉=元素再次被卸载、触摸流又断（手机端冻结复发）
  ctx.armedKey.value || ctx.draggingKey.value ? ctx.dragSeq.value.length : ctx.gridLimitProgressive.value,
);
ctx.searchMatchNotes = computed(() => ctx.visibleCards.value.length);
ctx.batchMode = ref(false);
ctx.batchKeys = ref<string[]>([]);
ctx.batchBusy = ref(false);
ctx.dragApi = useTaskDrag({
  state: {
    tasks: ctx.tasks, groups: ctx.groups, activeGroupId: ctx.activeGroupId, activeGroup: ctx.activeGroup, activeCards: ctx.activeCards, visibleCards: ctx.visibleCards, mainSequence: ctx.mainSequence,
    subGroupCards: ctx.subGroupCards, groupCardsVisible: ctx.groupCardsVisible, searching: ctx.searching, sortBy: ctx.sortBy, canDragSort: ctx.canDragSort, batchMode: ctx.batchMode,
    pageScrollEl: ctx.pageScrollEl, pendingOrder: ctx.pendingOrder,
  },
  actions: {
    refresh: ctx.refresh, loadGroups: ctx.loadGroups, closeGroup: ctx.closeGroup, autoGroupName: ctx.autoGroupName, cmpCard: ctx.cmpCard, toGroupItem: ctx.toGroupItem, openCtxMenuAt: ctx.openCardMenuFromDrag,
  },
});
{
  const __v2nTmp2 = ctx.dragApi;
  ctx.gridEl = __v2nTmp2.gridEl;
  ctx.armedKey = __v2nTmp2.armedKey;
  ctx.draggingKey = __v2nTmp2.draggingKey;
  ctx.dropTargetKey = __v2nTmp2.dropTargetKey;
  ctx.overGroupBar = __v2nTmp2.overGroupBar;
  ctx.pressMenuPending = __v2nTmp2.pressMenuPending;
  ctx.dragGhostSize = __v2nTmp2.dragGhostSize;
  ctx.dragGroupHint = __v2nTmp2.dragGroupHint;
  ctx.dragSeq = __v2nTmp2.dragSeq;
  ctx.dragSrcGone = __v2nTmp2.dragSrcGone;
  ctx.onCardPointerDown = __v2nTmp2.onCardPointerDown;
  ctx.disarm = __v2nTmp2.disarm;
  ctx.cancelDrag = __v2nTmp2.cancelDrag;
  ctx.onTouchMove = __v2nTmp2.onTouchMove;
}
ctx.watching = new Set<number>();
ctx.aggEs = null;
ctx.pollTimer = undefined;
ctx.TASK_PAGE_SIZE = 100;
ctx.TASK_MAX_PAGES = 20;
ctx.listTruncated = ref(false);
ctx.followDlg = reactive({ visible: false, platform: '', uid: '', backfill: 10 });
ctx.followSubmitting = ref(false);
}

export function init8(ctx: WorkbenchCtx) {
ctx.selectionApi = useTaskSelection({
  state: {
    activeCards: ctx.activeCards, visibleCards: ctx.visibleCards, tasks: ctx.tasks, groups: ctx.groups, categories: ctx.categories, activeGroupId: ctx.activeGroupId, expandedIds: ctx.expandedIds, blBatchMode: ctx.blBatchMode,
    batchMode: ctx.batchMode, batchKeys: ctx.batchKeys, batchBusy: ctx.batchBusy,
  },
  actions: {
    refresh: ctx.refresh, loadGroups: ctx.loadGroups, loadCategories: ctx.loadCategories, closeGroup: ctx.closeGroup, autoGroupName: ctx.autoGroupName, doomedGroupIds: ctx.doomedGroupIds, closeStream: ctx.closeStream,
    exitBlBatch: ctx.exitBlBatch, closeCtxMenu: ctx.closeCardMenuForSelection, closeBlankMenu: ctx.closeBlankMenuForSelection,
  },
});
{
  const __v2nTmp3 = ctx.selectionApi;
  ctx.batchSelGroups = __v2nTmp3.batchSelGroups;
  ctx.batchSelNotes = __v2nTmp3.batchSelNotes;
  ctx.batchCommonCat = __v2nTmp3.batchCommonCat;
  ctx.batchAllSelected = __v2nTmp3.batchAllSelected;
  ctx.batchSomeSelected = __v2nTmp3.batchSomeSelected;
  ctx.enterBatch = __v2nTmp3.enterBatch;
  ctx.exitBatch = __v2nTmp3.exitBatch;
  ctx.toggleBatchItem = __v2nTmp3.toggleBatchItem;
  ctx.toggleBatchAll = __v2nTmp3.toggleBatchAll;
  ctx.moveDlg = __v2nTmp3.moveDlg;
  ctx.moveExpandedIds = __v2nTmp3.moveExpandedIds;
  ctx.toggleMoveExpand = __v2nTmp3.toggleMoveExpand;
  ctx.moveTreeRows = __v2nTmp3.moveTreeRows;
  ctx.moveCurrentId = __v2nTmp3.moveCurrentId;
  ctx.isMoveRowDisabled = __v2nTmp3.isMoveRowDisabled;
  ctx.openMoveDialog = __v2nTmp3.openMoveDialog;
  ctx.pickMoveTarget = __v2nTmp3.pickMoveTarget;
  ctx.confirmMove = __v2nTmp3.confirmMove;
  ctx.onBatchMove = __v2nTmp3.onBatchMove;
  ctx.batchAllArchived = __v2nTmp3.batchAllArchived;
  ctx.onBatchArchive = __v2nTmp3.onBatchArchive;
  ctx.onBatchCategory = __v2nTmp3.onBatchCategory;
  ctx.onBatchGroup = __v2nTmp3.onBatchGroup;
  ctx.onBatchDisband = __v2nTmp3.onBatchDisband;
  ctx.onBatchDelete = __v2nTmp3.onBatchDelete;
  const batchRetry = useBatchRetry({
    batchSelNotes: ctx.batchSelNotes, batchBusy: ctx.batchBusy, refresh: ctx.refresh, exitBatch: __v2nTmp3.exitBatch,
  });
  ctx.batchRetryableNotes = batchRetry.batchRetryableNotes;
  ctx.onBatchRetry = batchRetry.onBatchRetry;
  ctx.dlDlg = __v2nTmp3.dlDlg;
  ctx.dlTargets = __v2nTmp3.dlTargets;
  ctx.onBatchDownloadDone = __v2nTmp3.onBatchDownloadDone;
}
ctx.menuApi = useWorkbenchMenu({
  router: ctx.router, route: ctx.route, batchMode: ctx.batchMode, searching: ctx.searching,
  drag: { active: ctx.dragApi.isDragFlowActive, prepareOpen: ctx.dragApi.prepareOpenCardMenu },
  refresh: ctx.refresh, refreshIfNeeded: ctx.refreshAfterMenuToggle, closeBacklogCtxOnGlobal: ctx.closeBacklogMenuOnGlobal,
});
}

export function init9(ctx: WorkbenchCtx) {
{
  const __v2nTmp4 = ctx.menuApi;
  ctx.ctxMenu = __v2nTmp4.ctxMenu;
  ctx.ctxMenuEl = __v2nTmp4.ctxMenuEl;
  ctx.closeCtxMenu = __v2nTmp4.closeCtxMenu;
  ctx.onCardContextMenu = __v2nTmp4.onCardContextMenu;
  ctx.onCtxCmd = __v2nTmp4.onCtxCmd;
  ctx.onCtxGlobalClose = __v2nTmp4.onCtxGlobalClose;
  ctx.blankMenu = __v2nTmp4.blankMenu;
  ctx.blankMenuEl = __v2nTmp4.blankMenuEl;
  ctx.closeBlankMenu = __v2nTmp4.closeBlankMenu;
  ctx.onBlankContextMenu = __v2nTmp4.onBlankContextMenu;
  ctx.onToggleSummaryFromMenu = __v2nTmp4.onToggleSummaryFromMenu;
  ctx.toggleArchived = __v2nTmp4.toggleArchived;
  ctx.toggleGroups = __v2nTmp4.toggleGroups;
  ctx.goBlankPage = __v2nTmp4.goBlankPage;
  ctx.summary = __v2nTmp4.summary;
  ctx.catSub = __v2nTmp4.catSub;
  ctx.catSubEl = __v2nTmp4.catSubEl;
  ctx.scheduleCtxClose = __v2nTmp4.scheduleCtxClose;
  ctx.cancelCtxClose = __v2nTmp4.cancelCtxClose;
  ctx.scheduleBlankClose = __v2nTmp4.scheduleBlankClose;
  ctx.cancelBlankClose = __v2nTmp4.cancelBlankClose;
  ctx.openCatSub = __v2nTmp4.openCatSub;
  ctx.scheduleCatSubClose = __v2nTmp4.scheduleCatSubClose;
  ctx.regenSub = __v2nTmp4.regenSub;
  ctx.regenSubEl = __v2nTmp4.regenSubEl;
  ctx.openRegenSub = __v2nTmp4.openRegenSub;
  ctx.scheduleRegenSubClose = __v2nTmp4.scheduleRegenSubClose;
  // 2026-12-28 重构确认改为共用面板（不修改 useWorkbenchMenu 原函数体：复用 composable 直接覆写 ctx.onCtxRegen）
  const regenDlg = useTaskRegenDialog(() => ctx.refresh());
  ctx.regenDialog = regenDlg.regenDialog;
  ctx.regenDialogMessage = regenDlg.regenDialogMessage;
  ctx.regenTemplates = regenDlg.regenTemplates;
  ctx.regenTemplateId = regenDlg.regenTemplateId;
  ctx.onRegenOptionsConfirm = regenDlg.confirmRegenDialog;
  ctx.onCtxRegen = (task: TaskVO, target: RegenDialogTarget) => regenDlg.openRegenDialog(task, target);
}
ctx.WB_STATUS_LABEL = {
  PENDING: tr('workbench.35893089'), DOWNLOADING: tr('workbench.594d906a'), TRANSCRIBING: tr('workbench.ce07f88a'), SUMMARIZING: tr('workbench.9f532ca9'),
  MINDMAPPING: tr('workbench.3fc55c9a'), DONE: tr('workbench.65a48756'), FAILED: tr('workbench.2a56e610'), DELETED: tr('workbench.a43952f1'),
};
}
