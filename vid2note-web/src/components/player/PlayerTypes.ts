import type { ComponentPublicInstance, ComputedRef, Ref } from 'vue'
import type { RouteLocationNormalizedLoaded, Router } from 'vue-router'
import type { CategoryVO, ChunkItem, Cue, GroupVO, MapNode, MapTranslationVersion, NoteVO, RegenTarget, SummaryTemplateVO, SummaryTranslationVersion, TaskVO, TranslateLang, VocabWord } from '@/api/types'
import type { IpaLine } from '@/api/learn'
import type { ChatPageContext } from '@/composables/chatContext'
import type { PipSubsSnapshot } from '@/composables/pipKeepalive'
import type { PanelKey, SlotKey } from '@/composables/playerTypes'
import type { OutlineHeading } from '@/utils/markdownOutline'
import type { RegenDialogTarget } from '@/utils/regenOptions'
import type { DisplayLang } from '@/utils/translationUi'
import type { Sentence } from '@/utils/transcript'
import type { SubLang, VideoLang, LangCaps } from '@/utils/lang'
import type { ContextMenuItem } from '@/components/contextMenuTypes'
import type { PlayerDownloadMenuItem } from '@/components/player/playerDownloadMenu'
import type VideoPane from '@/components/player/VideoPane.vue'
import type { useAuthStore } from '@/stores/auth'
import type { usePlayerDownloads } from '@/composables/usePlayerDownloads'
import type { useQuickNote } from '@/composables/useQuickNote'

export type LookupRect = { left: number; top: number; right: number; bottom: number }

export interface PlayerCtx {
  ab: { a: number | null; b: number | null; active: boolean }
  abPanelVisible: Ref<boolean, boolean>
  abStartIdx: Ref<number, number>
  activeCueIdx: ComputedRef<number>
  activeIdx: Ref<number, number>
  auth: ReturnType<typeof useAuthStore>
  backLabel: ComputedRef<string>
  canEdit: ComputedRef<boolean>
  catDialogVisible: Ref<boolean, boolean>
  catDlgEl: Ref<ComponentPublicInstance | null | undefined>
  catDlgFull: Ref<boolean, boolean>
  catRz: { attach: (c: ComponentPublicInstance | null) => void; apply: () => void; clear: () => void; start: (zone: string, ev: PointerEvent) => void; resizing: Ref<boolean, boolean>; }
  clozeOn: ComputedRef<boolean>
  colRight: Ref<number | null, number | null>
  colRightRender: ComputedRef<number | null>
  coverSrcFor: (raw: string | null | undefined, taskId: number | string | null | undefined) => string | null
  cues: Ref<Cue[]>
  cueStartOrder: ComputedRef<number[]>
  cycleSumEditMode: () => void
  dialogTeleport: ComputedRef<HTMLElement | null>
  dictSent: Ref<{ s: number; e: number; } | null, { s: number; e: number; } | { s: number; e: number; } | null>
  downloadMenuItems: ComputedRef<PlayerDownloadMenuItem[]>
  downloads: ReturnType<typeof usePlayerDownloads>
  dragFrom: Ref<SlotKey | null, SlotKey | null>
  dropTarget: Ref<SlotKey | null, SlotKey | null>
  editMode: Ref<boolean, boolean>
  explainAutostart: Ref<boolean, boolean>
  explainInitial: Ref<number[], number[]>
  explainVisible: Ref<boolean, boolean>
  freshSent: boolean
  hiddenPausedBySetting: boolean
  hiddenWasPlaying: boolean
  histLatest: (list: { id: number; type: string }[], type: string) => { id: number; type: string } | undefined
  histVisible: Ref<boolean, boolean>
  histWasPlaying: boolean
  i18nBusy: { zh: boolean; en: boolean }
  i18nMaps: ComputedRef<{ zh: Map<number, string>; en: Map<number, string> }>
  i18nPollTimer: number | undefined
  i18nState: { zh: Cue[] | null; en: Cue[] | null }
  ipaLines: Ref<IpaLine[] | null>
  isWideVideo: ComputedRef<boolean>
  joinSentTexts: (lang: VideoLang) => Map<number, string>
  langCaps: ComputedRef<LangCaps>
  lastHistAt: number
  lastPointerType: string
  LAYOUT_KEY: "v2n-player-layout-v1"
  layoutEditMode: Ref<boolean, boolean>
  layoutEditSnapshot: { slots: Record<SlotKey, PanelKey>; colRight: number | null; rowTop: number | null } | null
  layoutEl: Ref<HTMLElement | undefined, HTMLElement | undefined>
  layoutStyle: ComputedRef<{ [x: string]: string; }>
  layoutVars: ComputedRef<Record<string, string>>
  LEARN_MODE_KEY: "v2n-learn-mode"
  LEARN_ONLY_ACTIONS: Set<string>
  learnActiveInfo: ComputedRef<{ no: number; note: string; fav: boolean; startIdx: number } | null>
  learnMode: Ref<boolean, boolean>
  loadError: Ref<string, string>
  loading: Ref<boolean, boolean>
  lookup: Ref<{ word: string; x: number; y: number; context: string; token?: LookupRect } | null>
  lookupCloseTimer: number | undefined
  lookupPinned: Ref<boolean, boolean>
  lookupToken: HTMLElement | null
  mainLang: ComputedRef<VideoLang>
  mapActivated: Ref<boolean, boolean>
  mapPane: Ref<{ resetView: () => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean; } | null, { resetView: () => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean; } | { resetView: () => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean; } | null>
  maskOn: Ref<boolean, boolean>
  mediaUrl: ComputedRef<string | null>
  menuCategories: Ref<CategoryVO[]>
  menuGroups: Ref<GroupVO[]>
  MIN_LEFT_COL: 560
  MIN_RIGHT_COL: 300
  MIN_TOP_ROW: 220
  mobilePortrait: ComputedRef<boolean>
  mobileVideoHidden: ComputedRef<boolean>
  mobileVideoResized: ComputedRef<boolean>
  moveCurrentId: ComputedRef<number | null>
  moveDlg: { visible: boolean; target: number | null; picked: boolean; loading: boolean }
  moveExpandedIds: Ref<Set<number>>
  moveTreeRows: ComputedRef<{ g: GroupVO; depth: number; }[]>
  mSlide: Ref<number, number>
  mSwipeEl: Ref<HTMLElement | undefined, HTMLElement | undefined>
  mTabLabel: (i: number) => string
  newCatName: Ref<string, string>
  note: Ref<NoteVO | null>
  noteCtxProvider: () => ChatPageContext | null
  noteDialogVisible: Ref<boolean, boolean>
  noteSeekHandler: (t: number) => void
  noteSentence: ComputedRef<Sentence | undefined>
  noteSentenceNo: ComputedRef<number>
  noteSentIdx: Ref<number, number>
  oldBannerClosed: Ref<boolean, boolean>
  onMSwipeEnd: () => void
  onMSwipeMove: (e: TouchEvent) => void
  onMSwipeStart: (e: TouchEvent) => void
  onQuickOutlineSelect: (index: number) => void
  onSumEditDone: () => Promise<void>
  onSumEditOutline: (list: OutlineHeading[]) => void
  onSumOutlineOpen: (open: boolean) => void
  onSumOutlineSelect: (index: number) => void
  onVcBack: () => void
  onVfDragEnd: (e?: TouchEvent) => void
  onVfDragMove: (e: TouchEvent) => void
  onVfDragStart: (e: TouchEvent) => void
  onVfUpEnd: () => void
  onVfUpMove: (e: TouchEvent) => void
  onVfUpStart: (e: TouchEvent) => void
  onVideoHandleClick: () => void
  onVideoHandleDblClick: () => void
  pageFs: Ref<boolean, boolean>
  paneExpanded: ComputedRef<boolean>
  paneFullscreen: ComputedRef<boolean>
  panelLabels: { video: string; summary: string; transcript: string }
  panelVideoEl: Ref<HTMLElement | undefined, HTMLElement | undefined>
  pauseLeases: Set<string>
  pauseLeaseWasPlaying: boolean
  pauseResumeTimer: number | undefined
  pendingPauseLease: boolean
  pipOn: Ref<boolean, boolean>
  playerFromSubscription: ComputedRef<boolean>
  playerMenu: { visible: boolean; x: number; y: number }
  playerMenuItems: ComputedRef<ContextMenuItem[]>
  playerModalOpen: ComputedRef<boolean>
  playingSince: number | null
  popupZoneHovered: boolean
  prevI18nBusy: { zh: boolean; en: boolean }
  quickCycleMode: ReturnType<typeof useQuickNote>['cycleMode']
  quickHasContent: ReturnType<typeof useQuickNote>['hasContent']
  quickMode: ReturnType<typeof useQuickNote>['mode']
  quickNote: ReturnType<typeof useQuickNote>
  quickNoteApi: Ref<{ revealHeading: (index: number) => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean } | null>
  quickOutlineHeadings: ReturnType<typeof useQuickNote>['outline']
  quickOutlineOpen: ReturnType<typeof useQuickNote>['outlineOpen']
  quickToggleTools: () => void
  quickToolsOpen: ReturnType<typeof useQuickNote>['toolsOpen']
  readDefaultSlots: () => Record<SlotKey, PanelKey>
  regenAskMessage: Ref<string, string>
  regenAskTarget: Ref<RegenTarget>
  regenAskVisible: Ref<boolean, boolean>
  regenClearLearn: Ref<boolean, boolean>
  regenClearPrompt: Ref<boolean, boolean>
  regenHintOff: Ref<boolean, boolean>
  regenPresetLinkMindmap: Ref<boolean, boolean>
  regenState: Ref<{ targets: RegenTarget[]; status: string; progress: number; detail: string; } | null, { targets: RegenTarget[]; status: string; progress: number; detail: string; } | { targets: RegenTarget[]; status: string; progress: number; detail: string; } | null>
  regenTemplateId: Ref<number, number>
  regenTemplates: Ref<SummaryTemplateVO[]>
  regenTemplatesLoaded: boolean
  regenTimer: number | null
  repeatLoops: Ref<number, number>
  repeatPauseTimer: number | undefined
  repeatPausing: Ref<boolean, boolean>
  repeatSentIdx: Ref<number, number>
  resumeAfterLookup: boolean
  route: RouteLocationNormalizedLoaded
  router: Router
  rowTop: Ref<number | null, number | null>
  rowTopRender: ComputedRef<number | null>
  secLang: ComputedRef<SubLang | null>
  sentChunkMap: ComputedRef<Map<number, ChunkItem[]> | null>
  sentenceRepeat: Ref<boolean, boolean>
  sentences: ComputedRef<Sentence[]>
  sentFavs: Ref<Set<number>>
  sentIpaMap: ComputedRef<Map<number, string> | null>
  sentMainMap: ComputedRef<Map<number, string> | null>
  sentNotes: Ref<Map<number, string>>
  sentOfCueMap: ComputedRef<number[]>
  sentOrderMap: ComputedRef<Map<number, number>>
  sentSecMap: ComputedRef<Map<number, string> | null>
  setMSlide: (i: number, smooth?: boolean) => void
  setQuickNoteApi: (el: { revealHeading: (index: number) => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean } | null) => void
  setSumEditApi: (el: { finish: () => Promise<void>; revealHeading: (index: number) => void } | null) => void
  setSumReaderApi: (el: { revealHeading: (index: number) => void } | null) => void
  sheetFixedDevice: () => boolean
  showingOld: Ref<boolean, boolean>
  showVideo: () => void
  slots: Ref<Record<SlotKey, PanelKey>>
  slotsOffDefault: () => boolean
  subGroupCountOf: (groupId: number) => number
  subMainText: ComputedRef<string>
  subSecText: ComputedRef<string>
  subSelBeforeOff: 'off' | 'zh' | 'en' | 'auto' | null
  subTranslating: ComputedRef<{ zh: boolean; en: boolean }>
  SUM_ICON_BP: 600
  SUM_SEEK_KEY: "v2n-summary-seek"
  SUM_STACK_BP: 460
  sumDisplayMd: ComputedRef<string>
  sumEditApi: Ref<{ finish: () => Promise<void>; revealHeading: (index: number) => void } | null>
  sumEditing: Ref<boolean, boolean>
  sumEditMode: Ref<"source" | "live" | "read", "source" | "live" | "read">
  sumEditOutline: Ref<OutlineHeading[]>
  sumEditTarget: Ref<DisplayLang, DisplayLang>
  sumEditText: Ref<string, string>
  mapDisplayTree: ComputedRef<MapNode | null>
  sumDisplayLang: Ref<DisplayLang, DisplayLang>
  sumSourceLang: ComputedRef<string | null>
  sumVersions: ComputedRef<Record<string, SummaryTranslationVersion>>
  sumShownLang: ComputedRef<DisplayLang>
  sumShownVersion: ComputedRef<SummaryTranslationVersion | null>
  sumSyncVisible: ComputedRef<boolean>
  effectiveSecondLang: ComputedRef<TranslateLang>
  sumToggleBadge: ComputedRef<string>
  sumToggleTip: ComputedRef<string>
  mapToggleBadge: ComputedRef<string>
  mapToggleTip: ComputedRef<string>
  mapDisplayLang: Ref<DisplayLang, DisplayLang>
  mapSourceLang: ComputedRef<string | null>
  mapVersions: ComputedRef<Record<string, MapTranslationVersion>>
  mapShownLang: ComputedRef<DisplayLang>
  mapShownVersion: ComputedRef<MapTranslationVersion | null>
  mapTranslating: Ref<boolean, boolean>
  mapTranslatingLang: Ref<string | null, string | null>
  sumTranslating: Ref<boolean, boolean>
  sumTranslatingLang: Ref<string | null, string | null>
  sumSyncBusy: Ref<boolean, boolean>
  sumSyncConflictAuto: Ref<boolean, boolean>
  sumSyncConflictSide: Ref<"source" | "translation", "source" | "translation">
  sumSyncConflictVisible: Ref<boolean, boolean>
  sumSyncConflictLang: Ref<string | null, string | null>
  sumSyncConflictLangLabel: ComputedRef<string>
  onSyncConflictConfirm: (p: { side: "source" | "translation"; auto: boolean }) => Promise<void>
  syncSummaryTranslate: (side?: "source" | "translation", lang?: string | null) => Promise<void>
  onSummaryLangClick: () => Promise<void>
  onMapLangClick: () => Promise<void>
  sumHeadMode: Ref<"full" | "icon" | "stack", "full" | "icon" | "stack">
  sumOutlineHeadings: ComputedRef<OutlineHeading[]>
  sumOutlineOpen: Ref<boolean, boolean>
  sumPanelEl: Ref<HTMLElement | null, HTMLElement | null>
  sumReaderApi: Ref<{ revealHeading: (index: number) => void } | null>
  sumReadHasOutline: ComputedRef<boolean>
  sumReadOutline: ComputedRef<OutlineHeading[]>
  sumReadOutlineOpen: Ref<boolean, boolean>
  sumRo: ResizeObserver | null
  sumSeekOn: Ref<boolean, boolean>
  sumToolsOpen: Ref<boolean, boolean>
  sumTsMode: Ref<"point" | "range", "point" | "range">
  syncScroll: Ref<boolean, boolean>
  tab: Ref<"map" | "info" | "summary" | "quick", "map" | "info" | "summary" | "quick">
  taskId: number
  taskMeta: Ref<TaskVO | null>
  toggleSumTools: () => void
  topVideoMaxH: ComputedRef<string | null>
  TRANSCRIPT_MODE_KEY: "v2n-transcript-mode"
  transcriptMode: Ref<"subtitle" | "article", "subtitle" | "article">
  transcriptSecLang: ComputedRef<SubLang | null>
  transPicked: Ref<Set<number>>
  transPickMode: Ref<boolean, boolean>
  transPickWasArticle: boolean
  transView: Ref<"vocab" | "subs" | "favs" | "dict", "vocab" | "subs" | "favs" | "dict">
  uninstallScopedSelectAll: (() => void) | null
  vfDragging: Ref<boolean, boolean>
  vfPaneStyle: ComputedRef<{ height: string; } | undefined>
  videoFull: Ref<boolean, boolean>
  videoHidden: Ref<boolean, boolean>
  videoHintVisible: Ref<boolean, boolean>
  videoLang: ComputedRef<VideoLang>
  videoPane: Ref<InstanceType<typeof VideoPane> | undefined>
  viewportH: Ref<number, number>
  viewportW: Ref<number, number>
  vocabFreqMap: ComputedRef<Map<string, number> | null>
  vocabWords: ComputedRef<VocabWord[] | null>
  wideMode: Ref<boolean, boolean>
  wideVideoRows: ComputedRef<boolean>
backToWorkbench: () => void
  loadSubtitleI18n: () => Promise<void>
  armI18nPoll: () => void
  stopI18nPoll: () => void
  ensureSubLang: (lang: VideoLang) => Promise<void>
  ensureNeededLangs: () => void
  subTextOf: (lang: VideoLang, idx: number) => string
  buildPipSubs: () => PipSubsSnapshot | null
  onDictPlay: (sent: { s: number; e: number; }) => void
  loadIpa: () => Promise<void>
  loadLearnData: () => Promise<void>
  onSentAction: (name: "explain" | "fav" | "note" | "copy", sentIdx: number) => void
  doToggleFav: (sentIdx: number) => Promise<void>
  copySentence: (text: string) => Promise<void>
  onNoteSaved: (sentIdx: number, content: string) => void
  onFavToggled: (sentIdx: number, fav: boolean) => void
  onEditSentence: (sentIdx: number, text: string) => Promise<void>
  onEditTranslation: (sentIdx: number, lang: SubLang, text: string) => Promise<void>
  genVocab: () => Promise<void>
  onToolView: (v: "subs" | "favs" | "vocab" | "dict") => void
  onToolExplain: () => void
  exitTransPick: () => void
  onTransPick: (sentIdx: number) => void
  onToolEdit: () => void
  onOverlayAction: (name: "explain" | "fav" | "note" | "copy") => void
  clearRepeatPause: () => void
  currentSentenceIdx: (t: number) => number
  seekSentence: (i: number, quiet?: boolean) => void
  learnPrev: () => void
  learnNext: () => void
  toggleSentenceRepeat: () => void
  onDualToggleClick: (e: MouseEvent) => void
  toggleMask: () => void
  toggleAb: () => void
  openAbPanel: () => void
  clearAbRange: () => void
  onAbApplied: (a: number, b: number) => void
  popupPos: (ev: MouseEvent) => { x: number; y: number; }
  tokenRectOf: (target: EventTarget | null) => LookupRect | undefined
  detachLookupToken: () => void
  closeLookup: () => void
  onPopupZoneEnter: () => void
  onPopupZoneLeave: () => void
  armLookupClose: () => void
  cancelLookupClose: () => void
  onLookup: (word: string, ev: MouseEvent, context?: string | undefined) => void
  acquirePauseLease: (id: string) => void
  flushPendingPauseLease: () => void
  releasePauseLease: (id: string) => void
  resetPauseLeases: () => void
  onMediaPause: (v: boolean, id: string) => void
  loadLayout: () => void
  persistLayout: () => void
  saveLayoutAsDefault: () => void
  cancelLayoutEdit: () => void
  resetToDefaultInEdit: () => void
  resetLayout: () => void
  onDragStart: (s: SlotKey, e: DragEvent) => void
  onDragEnd: () => void
  isDropTarget: (s: SlotKey) => boolean
  onDropTo: (s: SlotKey) => void
  startV: (e: PointerEvent) => void
  startH: (e: PointerEvent) => void
  onViewportResize: () => void
  measureSumHead: () => void
  setSumPanelRef: (el: unknown) => void
  onWide: (v: boolean) => void
  toggleWideMode: () => void
  onSumSeek: (t: number) => void
  startSumEdit: () => void
  onSumEditSaved: (payload: { md: string; target?: "source" | "translation"; lang?: string | null; mapTree?: unknown; revision?: string | null; mapStale?: boolean; translation?: import('@/api/types').TranslationState | null; }) => void
  finishSumEdit: () => void
  onHistRestored: (what: "summary" | "cues", restoredCues?: { s: number; e: number; t: string; }[] | undefined) => void
  regenerating: (t: RegenTarget) => boolean
  askRegen: (target: RegenDialogTarget) => Promise<void>
  onRegenDialogConfirm: (payload: { targets: RegenTarget[]; templateId?: number; }) => Promise<void>
  startRegen: (targets: RegenTarget[], templateId?: number | undefined, clearLearn?: boolean | undefined) => Promise<void>
  pollRegen: () => Promise<void>
  stopRegenWatch: () => void
  isEnglishCues: () => boolean
  maybeGenChunks: () => Promise<void>
  fillFromHistory: () => Promise<void>
  refreshNote: () => Promise<void>
  activeCueIdxAt: (t: number) => number
  reportWatchNow: (extra?: { fresh?: boolean; } | undefined) => void
  onHistTick: () => void
  onWatchPause: () => void
  onWatchEnded: () => void
  onTimeUpdate: (t: number) => void
  onPanelSeek: (t: number) => void
  onSelect: (_cue: Cue, idx: number) => void
  onPrevCue: () => void
  onNextCue: () => void
  currentSentOrder: () => number
  dispatchShortcut: (action: string) => boolean
  onKeydown: (e: KeyboardEvent) => void
  fmtPublished: (v: string | null | undefined) => string
  switchTab: (name: "info" | "summary" | "map" | "quick") => void
  clampLayoutToViewport: () => void
  onVisChange: () => void
  onPageFsChange: () => void
  closePlayerMenu: () => void
  loadMenuCategories: () => Promise<void>
  refreshTaskMeta: () => Promise<void>
  onMenuArchive: () => Promise<void>
  onMenuSetCategory: (categoryId: number | null) => Promise<void>
  onMenuNewCategory: () => Promise<void>
  onCreateCategoryInline: () => Promise<void>
  onRenameCategory: (c: CategoryVO) => Promise<void>
  onDeleteCategory: (c: CategoryVO) => Promise<void>
  toggleMoveExpand: (id: number) => void
  openMoveDialog: () => Promise<void>
  pickMoveTarget: (id: number | null) => void
  confirmMove: () => Promise<void>
  onPlayerPointerDown: (e: PointerEvent) => void
  onPlayerMenuScroll: (e: Event) => void
  onPlayerCtxGlobalClose: (e: Event) => void
  onPlayerContextMenu: (e: MouseEvent) => void
}
