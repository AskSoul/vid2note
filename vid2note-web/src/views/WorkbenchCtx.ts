import type { ComponentPublicInstance, ComputedRef, Ref } from 'vue'
import type { NavigationFailure, RouteLocationNormalizedLoaded, Router } from 'vue-router'
import type { CategoryVO, GroupVO, PageVO, SummaryTemplateVO, TaskVO } from '@/api/types'
import type { FollowSub, FollowVideo } from '@/api/follow'
import type { CardItem } from '@/composables/workbenchTypes'
import type { ChatPageContext } from '@/composables/chatContext'
import type { WbChannelSnapshot, WbSnapshot, WbTaskQueryFields } from '@/composables/wbSession'
import type { PendingTitleRefresh } from '@/composables/usePendingTitleRefresh'
import type { RegenDialogTarget } from '@/utils/regenOptions'
import type { QuickAction } from '@/utils/taskQuickActions'
import type { useAuthStore } from '@/stores/auth'
import type { useDialogResize } from '@/composables/useDialogResize'
import type { useBatchRetry } from '@/composables/useBatchRetry'
import type { useTaskDrag } from '@/composables/useTaskDrag'
import type { useTaskSelection } from '@/composables/useTaskSelection'
import type { useWorkbenchMenu } from '@/composables/useWorkbenchMenu'
import type { useTaskRegenDialog } from '@/composables/useTaskRegenDialog'



export interface WorkbenchCtx {
  activeCards: ComputedRef<CardItem[]>
  activeGroup: ComputedRef<GroupVO | null>
  activeGroupId: Ref<number | null>
  aggEs: EventSource | null
  aiDataRefreshTimer: number | undefined
  armedKey: Ref<string | null>
  auth: ReturnType<typeof useAuthStore>
  backlogCreatingId: Ref<number | null>
  backlogTitleRefresh: PendingTitleRefresh
  baseTasks: ComputedRef<TaskVO[]>
  batchAllArchived: ComputedRef<boolean>
  batchAllSelected: ComputedRef<boolean>
  batchBusy: Ref<boolean>
  batchCommonCat: ComputedRef<number | null | undefined>
  batchKeys: Ref<string[]>
  batchMode: Ref<boolean>
  batchRetryableNotes: ReturnType<typeof useBatchRetry>['batchRetryableNotes']
  batchSelGroups: ComputedRef<CardItem[]>
  batchSelNotes: ComputedRef<CardItem[]>
  batchSomeSelected: ComputedRef<boolean>
  blankMenu: ReturnType<typeof useWorkbenchMenu>['blankMenu']
  blankMenuEl: ReturnType<typeof useWorkbenchMenu>['blankMenuEl']
  blBatchAllSelected: ComputedRef<boolean>
  blBatchBusy: Ref<boolean>
  blBatchKeys: Ref<number[]>
  blBatchMode: Ref<boolean>
  blBatchMsg: Ref<string>
  blBatchSomeSelected: ComputedRef<boolean>
  blCoverFailed: Set<number>
  blCtx: { visible: boolean; x: number; y: number; item: FollowVideo | null }
  blCtxEl: Ref<HTMLElement | null>
  blTplPickAction: Ref<((templateId: number | null) => Promise<void>) | null>
  blTplPickCount: Ref<number>
  blTplPickVisible: Ref<boolean>
  cancelBlankClose: ReturnType<typeof useWorkbenchMenu>['cancelBlankClose']
  cancelCtxClose: ReturnType<typeof useWorkbenchMenu>['cancelCtxClose']
  cancelDrag: ReturnType<typeof useTaskDrag>['cancelDrag']
  canDragSort: ComputedRef<boolean>
  canRegenTask: (task: Pick<TaskVO, 'status' | 'hasCues'>) => boolean
  cardTime: (t: TaskVO) => string
  catCountNone: Ref<number>
  catCounts: Ref<Record<number, number>>
  catDialogVisible: Ref<boolean>
  catDlgEl: Ref<ComponentPublicInstance | null | undefined>
  catDlgFull: Ref<boolean>
  categories: Ref<CategoryVO[]>
  catFilter: Ref<'all' | 'none' | number>
  catRz: ReturnType<typeof useDialogResize>
  catSub: ReturnType<typeof useWorkbenchMenu>['catSub']
  catSubEl: ReturnType<typeof useWorkbenchMenu>['catSubEl']
  channelBacklog: Ref<FollowVideo[]>
  channelBacklogLoaded: Ref<boolean>
  channelMode: ComputedRef<boolean>
  channelName: ComputedRef<string>
  channelPlatform: ComputedRef<string>
  channelSubId: ComputedRef<number>
  channelUid: ComputedRef<string>
  chanSnap: WbSnapshot
  closeBlankMenu: ReturnType<typeof useWorkbenchMenu>['closeBlankMenu']
  closeCtxMenu: ReturnType<typeof useWorkbenchMenu>['closeCtxMenu']
  confirmMove: ReturnType<typeof useTaskSelection>['confirmMove']
  coverFailed: Ref<Record<number, boolean>>
  createSourceGroupId: ComputedRef<number | null>
  creating: Ref<boolean>
  ctxMenu: ReturnType<typeof useWorkbenchMenu>['ctxMenu']
  ctxMenuEl: ReturnType<typeof useWorkbenchMenu>['ctxMenuEl']
  disarm: ReturnType<typeof useTaskDrag>['disarm']
  dlDlg: ReturnType<typeof useTaskSelection>['dlDlg']
  dlTargets: ReturnType<typeof useTaskSelection>['dlTargets']
  dragApi: ReturnType<typeof useTaskDrag>
  dragGhostSize: ReturnType<typeof useTaskDrag>['dragGhostSize']
  draggingKey: ReturnType<typeof useTaskDrag>['draggingKey']
  dragGroupHint: ReturnType<typeof useTaskDrag>['dragGroupHint']
  dragSeq: ReturnType<typeof useTaskDrag>['dragSeq']
  dragSrcGone: ReturnType<typeof useTaskDrag>['dragSrcGone']
  dropTargetKey: ReturnType<typeof useTaskDrag>['dropTargetKey']
  durFilter: Ref<string>
  effectiveCardTimeMode: ComputedRef<'published' | 'created'>
  effectiveSortBy: ComputedRef<'custom' | 'time'>
  enterBatch: ReturnType<typeof useTaskSelection>['enterBatch']
  exitBatch: ReturnType<typeof useTaskSelection>['exitBatch']
  expandedIds: Ref<Set<number>>
  filterLabel: ComputedRef<string>
  filters: { key: string; label: string }[]
  flatTasks: ComputedRef<TaskVO[]>
  followBadgeCount: Ref<number>
  followChecking: Ref<boolean>
  followDlg: { visible: boolean; platform: string; uid: string; backfill: number }
  followSubmitting: Ref<boolean>
  goBlankPage: ReturnType<typeof useWorkbenchMenu>['goBlankPage']
  gridEl: ReturnType<typeof useTaskDrag>['gridEl']
  gridLimit: ComputedRef<number>
  gridLimitProgressive: Ref<number>
  groupCardsVisible: ComputedRef<GroupVO[]>
  groupDialogVisible: Ref<boolean>
  groupDlgEl: Ref<ComponentPublicInstance | null | undefined>
  groupDlgFull: Ref<boolean>
  groupRows: ComputedRef<{ g: GroupVO; depth: number }[]>
  groupRz: ReturnType<typeof useDialogResize>
  groups: Ref<GroupVO[]>
  groupSequence: ComputedRef<CardItem[]>
  groupTasks: ComputedRef<TaskVO[]>
  groupTreeInitDone: boolean
  isMoveRowDisabled: ReturnType<typeof useTaskSelection>['isMoveRowDisabled']
  isSectionedView: ComputedRef<boolean>
  LANG_FILTER_KEYS: string[]
  langFilter: Ref<string>
  lastScrollY: number
  lastSelfQueryState: string
  levelCounts: ComputedRef<Record<string, number>>
  levelFilter: Ref<string>
  listTruncated: Ref<boolean>
  mainSequence: ComputedRef<CardItem[]>
  managePickerVisible: Ref<boolean>
  menuApi: ReturnType<typeof useWorkbenchMenu>
  moveCurrentId: ReturnType<typeof useTaskSelection>['moveCurrentId']
  moveDlg: ReturnType<typeof useTaskSelection>['moveDlg']
  moveExpandedIds: ReturnType<typeof useTaskSelection>['moveExpandedIds']
  moveTreeRows: ReturnType<typeof useTaskSelection>['moveTreeRows']
  newCatName: Ref<string>
  newGroupName: Ref<string>
  newGroupPlaceholder: ComputedRef<string>
  onBatchArchive: ReturnType<typeof useTaskSelection>['onBatchArchive']
  onBatchCategory: ReturnType<typeof useTaskSelection>['onBatchCategory']
  onBatchDelete: ReturnType<typeof useTaskSelection>['onBatchDelete']
  onBatchDisband: ReturnType<typeof useTaskSelection>['onBatchDisband']
  onBatchDownloadDone: ReturnType<typeof useTaskSelection>['onBatchDownloadDone']
  onBatchGroup: ReturnType<typeof useTaskSelection>['onBatchGroup']
  onBatchMove: ReturnType<typeof useTaskSelection>['onBatchMove']
  onBatchRetry: ReturnType<typeof useBatchRetry>['onBatchRetry']
  onBlankContextMenu: ReturnType<typeof useWorkbenchMenu>['onBlankContextMenu']
  onCardContextMenu: ReturnType<typeof useWorkbenchMenu>['onCardContextMenu']
  onCardPointerDown: ReturnType<typeof useTaskDrag>['onCardPointerDown']
  onCtxCmd: ReturnType<typeof useWorkbenchMenu>['onCtxCmd']
  onCtxGlobalClose: ReturnType<typeof useWorkbenchMenu>['onCtxGlobalClose']
  onCtxRegen: (task: TaskVO, target: RegenDialogTarget) => Promise<void>
  onRegenOptionsConfirm: ReturnType<typeof useTaskRegenDialog>['confirmRegenDialog']
  onToggleSummaryFromMenu: ReturnType<typeof useWorkbenchMenu>['onToggleSummaryFromMenu']
  onTouchMove: ReturnType<typeof useTaskDrag>['onTouchMove']
  openCatSub: ReturnType<typeof useWorkbenchMenu>['openCatSub']
  openMoveDialog: ReturnType<typeof useTaskSelection>['openMoveDialog']
  openRegenSub: ReturnType<typeof useWorkbenchMenu>['openRegenSub']
  overGroupBar: ReturnType<typeof useTaskDrag>['overGroupBar']
  ownedChannelSubId: number
  pageScrollEl: Ref<HTMLElement | null>
  pendingOrder: Ref<string[] | null>
  pendingScrollY: number
  pickerCandidates: Ref<CardItem[]>
  pickerChecked: Ref<string[]>
  pickerSourceLabel: ComputedRef<string>
  pickMoveTarget: ReturnType<typeof useTaskSelection>['pickMoveTarget']
  PLATFORM_KEYS: string[]
  platformFilter: Ref<string[]>
  pollTimer: number | undefined
  pressMenuPending: ReturnType<typeof useTaskDrag>['pressMenuPending']
  QUERY_STATE_KEYS: string[]
  refreshSeq: number
  regenDialog: ReturnType<typeof useTaskRegenDialog>['regenDialog']
  regenDialogMessage: ComputedRef<string>
  regenSub: ReturnType<typeof useWorkbenchMenu>['regenSub']
  regenSubEl: ReturnType<typeof useWorkbenchMenu>['regenSubEl']
  regenTemplateId: Ref<number>
  regenTemplates: Ref<SummaryTemplateVO[]>
  route: RouteLocationNormalizedLoaded
  router: Router
  scheduleBlankClose: ReturnType<typeof useWorkbenchMenu>['scheduleBlankClose']
  scheduleCatSubClose: ReturnType<typeof useWorkbenchMenu>['scheduleCatSubClose']
  scheduleCtxClose: ReturnType<typeof useWorkbenchMenu>['scheduleCtxClose']
  scheduleRegenSubClose: ReturnType<typeof useWorkbenchMenu>['scheduleRegenSubClose']
  searching: ComputedRef<boolean>
  searchMatchNotes: ComputedRef<number>
  searchQuery: Ref<string>
  searchResultCards: ComputedRef<CardItem[]>
  selectedManageGroup: ComputedRef<GroupVO | null>
  selectedManageGroupId: Ref<number | null>
  selectionApi: ReturnType<typeof useTaskSelection>
  shownTasks: ComputedRef<TaskVO[]>
  snap: ComputedRef<WbSnapshot>
  sortBy: Ref<'custom' | 'time'>
  statusDd: Ref<ComponentPublicInstance | null | undefined>
  statusDdOpen: Ref<boolean>
  statusFilter: Ref<string>
  statusTasks: ComputedRef<TaskVO[]>
  subGroupCards: ComputedRef<CardItem[]>
  summary: ReturnType<typeof useWorkbenchMenu>['summary']
  TASK_MAX_PAGES: number
  TASK_PAGE_SIZE: number
  taskQueryFields: () => WbTaskQueryFields
  tasks: Ref<TaskVO[]>
  tasksCacheFp: string
  tasksLoaded: Ref<boolean>
  tasksLoadError: Ref<boolean>
  templateId: Ref<number>
  toggleArchived: ReturnType<typeof useWorkbenchMenu>['toggleArchived']
  toggleBatchAll: ReturnType<typeof useTaskSelection>['toggleBatchAll']
  toggleBatchItem: ReturnType<typeof useTaskSelection>['toggleBatchItem']
  toggleGroups: ReturnType<typeof useWorkbenchMenu>['toggleGroups']
  toggleMoveExpand: ReturnType<typeof useTaskSelection>['toggleMoveExpand']
  toGroupItem: (g: GroupVO) => CardItem
  toTaskItem: (t: TaskVO) => CardItem
  ungroupedTasks: ComputedRef<TaskVO[]>
  uploadVisible: Ref<boolean>
  urlInput: Ref<string>
  urlPlaceholder: ComputedRef<string>
  visibleCards: ComputedRef<CardItem[]>
  visibleNotesByGroup: ComputedRef<Map<number, TaskVO[]>>
  watching: Set<number>
  WB_STATUS_LABEL: Record<string, string>
  wbCtxProvider: () => ChatPageContext | null
  wbKbdIdx: Ref<number>
  wbScrollTimer: number | undefined
  wbSnap: WbSnapshot
autoCheckFollowInBackground: () => Promise<void>
  goChanBack: () => void
  loadChannelBacklog: () => Promise<void>
  onBlTplPickConfirm: (templateId: number) => Promise<void>
  genFromBacklog: (v: FollowVideo) => Promise<void>
  skipBacklog: (v: FollowVideo) => Promise<void>
  blFmtTime: (v: FollowVideo) => string
  enterBlBatch: (preselect?: FollowVideo | undefined) => void
  exitBlBatch: () => void
  toggleBlItem: (v: FollowVideo) => void
  toggleBlBatchAll: (checked: boolean) => void
  blBatchGenerate: () => Promise<void>
  blBatchGenerateWith: (templateId: number | null) => Promise<void>
  blBatchSkip: () => Promise<void>
  onBlRowClick: (e: MouseEvent, v: FollowVideo) => void
  closeBlCtxMenu: () => void
  onBlRowContextMenu: (e: MouseEvent, v: FollowVideo) => void
  onBlCtxCmd: (fn: (v: FollowVideo) => void) => void
  normalizePlatformFilter: (keys: string[]) => string[]
  refocusTrigger: () => void
  initWbKbd: () => void
  onWbFilterKeyCapture: (e: KeyboardEvent) => void
  onWbTriggerKeydown: (e: KeyboardEvent) => void
  closeStatusDd: () => void
  pickStatus: (key: string) => void
  onCoverError: (taskId: number) => void
  loadCategories: () => Promise<void>
  onArchive: (t: TaskVO) => Promise<void>
  onMoveCategory: (t: TaskVO, categoryId: number | null) => Promise<void>
  onCatCommand: (t: TaskVO, cmd: string | number | object) => Promise<void>
  onCreateCategoryInline: () => Promise<void>
  onRenameCategory: (c: CategoryVO) => Promise<void>
  onDeleteCategory: (c: CategoryVO) => Promise<void>
  loadCategoryCounts: () => Promise<void>
  queryStateOf: (src: Record<string, unknown>) => string
  syncQuery: () => void
  saveWbState: () => void
  applyQueryFiltersFromUrl: () => boolean
  restoreWbScroll: () => void
  onWbScroll: () => void
  openGroup: (id: number) => void
  closeGroup: () => void
  loadGroups: () => Promise<void>
  onSelectManageRow: (g: GroupVO) => void
  cardsOfLayer: (layerGroupId: number | null) => CardItem[]
  onCreateGroupInline: () => void
  confirmManageCreate: () => Promise<void>
  onRenameGroup: (g: GroupVO) => Promise<void>
  doomedGroupIds: (g: GroupVO) => number[]
  noteCountWithin: (g: GroupVO) => number
  execGroupRemoval: (g: GroupVO, deleteTasks: boolean) => Promise<void>
  onDisbandGroup: (g: GroupVO) => Promise<void>
  onDeleteGroup: (g: GroupVO) => Promise<void>
  autoGroupName: () => string
  toggleExpand: (id: number) => void
  groupCountLabel: (g: GroupVO) => string
  visibleCountOf: (groupId: number) => number
  subGroupCountOf: (groupId: number) => number
  cmpCard: (a: CardItem, b: CardItem) => number
  groupWithDescendantIds: (rootId: number) => Set<number>
  openCardMenuFromDrag: (item: CardItem, x: number, y: number) => void
  onKeydown: (e: KeyboardEvent) => void
  subscribe: (task: TaskVO) => void
  openAgg: () => void
  onAggProgress: (taskId: number, status: string, progress: number, stepDetail: string | null) => void
  closeAgg: () => void
  closeStream: (id: number) => void
  fetchTasksPage: (pageNo: number, size: number) => Promise<PageVO<TaskVO>>
  fetchAllTasks: () => Promise<{ records: TaskVO[]; truncated: boolean; }>
  refresh: () => Promise<void>
  onUrlInputClick: () => Promise<void>
  onUrlInputPaste: (e: ClipboardEvent) => void
  onCreate: () => Promise<void>
  confirmFollow: (mode: "only" | "backfill") => Promise<FollowSub | undefined>
  createMany: (urls: string[]) => Promise<void>
  onRowActivate: (item: CardItem, e: MouseEvent) => void
  onCardActivate: (item: CardItem, e: MouseEvent) => void
  copySummary: (task: TaskVO) => void
  onContinueTask: (task: TaskVO) => Promise<void>
  ctxQuickActions: () => QuickAction[]
  closeCardMenuForSelection: () => void
  closeBlankMenuForSelection: () => void
  refreshAfterMenuToggle: () => void
  closeBacklogMenuOnGlobal: (e: Event) => void
  onRetry: (id: number) => Promise<void>
  onDelete: (task: TaskVO) => Promise<void>
  open: (task: TaskVO) => void
  onAccountCmd: (c: string) => Promise<void | NavigationFailure | undefined> | undefined
  onAiDataChanged: (ev: Event) => void
  applyWbFilters: (s: WbSnapshot | WbChannelSnapshot) => void
}
