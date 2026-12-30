import { computed, onMounted, provide, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getNote, getTask, takePrefetchedNote } from '@/api/tasks'
import { useAuthStore } from '@/stores/auth'
import { loadDefaultLayout } from '@/stores/playerLayout'
import { getSettings } from '@/api/settings'
import { type IpaLine } from '@/api/learn'
import { type ChunkItem, type Cue, type NoteVO, type RegenTarget, type SummaryTemplateVO, type TaskVO } from '@/api/types'
import { backLabelOf, readBack } from '@/utils/nav'
import { coverSrcFor } from '@/utils/mediaUrl'
import { isLandscapePhone, isNarrow } from '@/composables/useDevice'
import { PIP_SUBS_PROVIDER } from '@/composables/pipKeepalive'
import { aiPanelOpen } from '@/stores/aiPanel'
import { uiPrefs } from '@/stores/uiPrefs'
import { detectVideoLang, langCapsOf, type SubLang, type VideoLang, type LangCaps } from '@/utils/lang'
import { subPrefs, applyNativeSecDefault } from '@/stores/subPrefs'
import VideoPane from '@/components/player/VideoPane.vue'
import { type PanelKey, type SlotKey } from '@/composables/playerTypes'
import { usePlayerMobileLayout } from '@/composables/usePlayerMobileLayout'
import { usePlayerDownloads, PLAYER_DOWNLOADS_KEY } from '@/composables/usePlayerDownloads'
import { playerDownloadMenu } from '@/components/player/playerDownloadMenu'
import { QUICK_NOTE_KEY, useQuickNote } from '@/composables/useQuickNote'
import { learnPrefs, loadLearnPrefs } from '@/stores/learnPrefs'
import type { LookupRect } from './PlayerTypes'
import { cueSentenceMap, groupSentences, type Sentence } from '@/utils/transcript'
import type { PlayerCtx } from './PlayerTypes'
import { t as tr } from '@/i18n'

export function init0(ctx: PlayerCtx) {
ctx.coverSrcFor = coverSrcFor;
ctx.route = useRoute();
ctx.router = useRouter();
ctx.taskId = Number(ctx.route.params.id);
ctx.layoutEditMode = ref(ctx.route.query.layoutEdit === '1');
ctx.layoutEditSnapshot = null;
ctx.auth = useAuthStore();
ctx.backLabel = computed(() => {
  // 2026-12-08：有 back 时按来源页命名（频道来源自动取创作者名，见 nav.backLabelOf）
  const bl = backLabelOf(readBack(ctx.route.query))
  if (bl) return bl
  // 布局编辑（从设置进来）时返回目标是设置页，文案随之变化
  if (ctx.route.query.from === 'settings') return tr('player.57e797cc')
  // 从频道页进来时显示创作者名（用户口径「顶部的工作台应该改成创作者名称」）
  if (ctx.route.query.from === 'channel') {
    const n = typeof ctx.route.query.name === 'string' ? ctx.route.query.name.trim() : ''
    return n || tr('player.0064644e')
  }
  // 从订阅页进来（2026-12-06）：返回目标是订阅页，文案直接写「订阅」
  if (ctx.route.query.from === 'following') return tr('player.6a76845d')
  return tr('player.d3609ac1')
});
ctx.canEdit = computed(() => true);
ctx.note = ref<NoteVO | null>(null);
ctx.taskMeta = ref<TaskVO | null>(null);
ctx.quickNote = useQuickNote(() => ctx.note.value?.taskId || ctx.taskId);
provide(QUICK_NOTE_KEY, ctx.quickNote)
ctx.loading = ref(true);
ctx.loadError = ref('');
ctx.activeIdx = ref(-1);
ctx.syncScroll = ref(true);
ctx.mapPane = ref<{ resetView: () => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean } | null>(null);
ctx.tab = ref<'info' | 'summary' | 'map' | 'quick'>('info');
ctx.mapActivated = ref(false);
ctx.TRANSCRIPT_MODE_KEY = 'v2n-transcript-mode';
ctx.transcriptMode = ref<'subtitle' | 'article'>(
  localStorage.getItem(ctx.TRANSCRIPT_MODE_KEY) === 'article' ? 'article' : 'subtitle',
);
watch(ctx.transcriptMode, (m) => {
  try {
    localStorage.setItem(ctx.TRANSCRIPT_MODE_KEY, m)
  } catch {
    /* ignore */
  }
})
}

export function init1(ctx: PlayerCtx) {
ctx.videoPane = ref<InstanceType<typeof VideoPane>>();
ctx.cues = ref<Cue[]>([]);
ctx.sentences = computed(() => {
  const list = groupSentences(ctx.cues.value)
  const spks = new Set<number>()
  for (const s of list) if (s.spk !== undefined) spks.add(s.spk)
  if (spks.size <= 1) return list.map((s) => (s.spk === undefined ? s : { ...s, spk: undefined }))
  return list
});
ctx.mediaUrl = computed(() => ctx.note.value?.mediaUrl ?? null);
ctx.videoLang = computed<VideoLang>(() => detectVideoLang(ctx.cues.value));
ctx.langCaps = computed<LangCaps>(() => langCapsOf(ctx.videoLang.value));
ctx.mainLang = computed<VideoLang>(() =>
  subPrefs.sel === 'zh' || subPrefs.sel === 'en' ? subPrefs.sel : ctx.videoLang.value,
);
ctx.clozeOn = computed(() => subPrefs.cloze && ctx.langCaps.value.cloze);
ctx.secLang = computed<SubLang | null>(() =>
  subPrefs.dual && subPrefs.sel !== 'off' && subPrefs.sec !== ctx.mainLang.value ? subPrefs.sec : null,
);
ctx.transcriptSecLang = computed<SubLang | null>(() =>
  subPrefs.transcriptDual && subPrefs.sec !== ctx.mainLang.value ? subPrefs.sec : null,
);
watch(ctx.cues, (list) => {
  if (!list.length || subPrefs.sel === 'off') return
  const v = detectVideoLang(list)
  if (v === 'zh' || v === 'en') subPrefs.sel = v
})
ctx.i18nState = reactive({ zh: null as Cue[] | null, en: null as Cue[] | null });
ctx.i18nBusy = reactive({ zh: false, en: false });
ctx.subTranslating = computed(() => ({ zh: ctx.i18nBusy.zh, en: ctx.i18nBusy.en }));
ctx.i18nPollTimer = undefined;
ctx.prevI18nBusy = { zh: false, en: false };
watch([ctx.mainLang, ctx.secLang, ctx.transcriptSecLang], () => ctx.ensureNeededLangs())
ctx.i18nMaps = computed(() => ({
  zh: new Map((ctx.i18nState.zh ?? []).map((c: Cue) => [c.s, c.t])),
  en: new Map((ctx.i18nState.en ?? []).map((c: Cue) => [c.s, c.t])),
}));
provide(PIP_SUBS_PROVIDER, ctx.buildPipSubs)
ctx.activeCueIdx = computed(() => (ctx.activeIdx.value >= 0 && ctx.activeIdx.value < ctx.cues.value.length ? ctx.activeIdx.value : -1));
ctx.subMainText = computed(() => (ctx.activeCueIdx.value < 0 ? '' : ctx.subTextOf(ctx.mainLang.value, ctx.activeCueIdx.value)));
ctx.subSecText = computed(() => (ctx.secLang.value && ctx.activeCueIdx.value >= 0 ? ctx.subTextOf(ctx.secLang.value, ctx.activeCueIdx.value) : ''));
}

export function init2(ctx: PlayerCtx) {
ctx.joinSentTexts = (lang: VideoLang): Map<number, string> => {
  const map = new Map<number, string>()
  for (const sent of ctx.sentences.value) {
    let t = ''
    for (let i = sent.startIdx; i <= sent.endIdx; i++) {
      const p = ctx.subTextOf(lang, i).trim()
      if (!p) continue
      if (t) {
        const last = t.charCodeAt(t.length - 1)
        const first = p.charCodeAt(0)
        const needSpace =
          Number.isFinite(last) && last < 128 && last !== 32 &&
          Number.isFinite(first) && first >= 48 && first < 128
        t += (needSpace ? ' ' : '') + p
      } else {
        t = p
      }
    }
    if (t) map.set(sent.startIdx, t)
  }
  return map
};
ctx.sentMainMap = computed<Map<number, string> | null>(() => {
  // sel=off/auto 时 mainLang 已回落视频语言 → 相等即显示原文，仅显式选了另一语言才替换
  if (ctx.mainLang.value === ctx.videoLang.value) return null
  return ctx.joinSentTexts(ctx.mainLang.value)
});
ctx.sentSecMap = computed<Map<number, string> | null>(() => {
  if (!ctx.transcriptSecLang.value) return null
  const sec = ctx.joinSentTexts(ctx.transcriptSecLang.value)
  if (!sec.size) return null
  const main = ctx.sentMainMap.value ?? ctx.joinSentTexts(ctx.videoLang.value)
  const filtered = new Map<number, string>()
  for (const [k, v] of sec) if (v !== main.get(k)) filtered.set(k, v)
  return filtered.size ? filtered : null
});
ctx.dictSent = ref<{ s: number; e: number } | null>(null);
ctx.ipaLines = ref<IpaLine[] | null>(null);
watch(() => learnPrefs.sentIpa, (v) => {
  if (v && ctx.ipaLines.value === null) void ctx.loadIpa()
  if (!v) ctx.ipaLines.value = null // 关：立即收起音标行（此前只处理开，关闭需刷新才生效）
})
}

export function init3(ctx: PlayerCtx) {
ctx.sentIpaMap = computed<Map<number, string> | null>(() => {
  const lines = ctx.ipaLines.value
  if (!lines || !lines.length || !ctx.cues.value.length) return null
  const byCueIdx = new Map<number, string>()
  let j = 0
  for (let i = 0; i < ctx.cues.value.length; i++) {
    while (j < lines.length && lines[j].s < ctx.cues.value[i].s - 0.05) j++
    if (j < lines.length && Math.abs(lines[j].s - ctx.cues.value[i].s) < 0.05) {
      byCueIdx.set(i, lines[j].text)
      j++
    }
  }
  if (!byCueIdx.size) return null
  const m = new Map<number, string>()
  for (const sent of ctx.sentences.value) {
    const parts: string[] = []
    for (let i = sent.startIdx; i <= sent.endIdx; i++) {
      const t = byCueIdx.get(i)
      if (t) parts.push(t)
    }
    if (parts.length) m.set(sent.startIdx, parts.join(' '))
  }
  return m.size ? m : null
});
ctx.vocabFreqMap = computed<Map<string, number> | null>(() => {
  const words = ctx.note.value?.vocab?.words
  if (!words || !words.length) return null
  const m = new Map<string, number>()
  for (const w of words) m.set(w.word.toLowerCase(), w.count)
  return m.size ? m : null
});
}

function buildCueChunkMap(cues: Cue[], lines: Array<{ s: number; items?: ChunkItem[] }>): Map<number, ChunkItem[]> {
  const byCueIdx = new Map<number, ChunkItem[]>()
  let j = 0
  for (let i = 0; i < cues.length; i++) {
    while (j < lines.length && lines[j].s < cues[i].s - 0.05) j++
    if (j < lines.length && Math.abs(lines[j].s - cues[i].s) < 0.05) {
      byCueIdx.set(i, lines[j].items ?? [])
      j++
    }
  }
  return byCueIdx
}

function collectSentenceChunks(sentences: Sentence[], byCueIdx: Map<number, ChunkItem[]>): Map<number, ChunkItem[]> {
  const m = new Map<number, ChunkItem[]>()
  for (const sent of sentences) {
    const items: ChunkItem[] = []
    for (let i = sent.startIdx; i <= sent.endIdx; i++) {
      const it = byCueIdx.get(i)
      if (it) items.push(...it)
    }
    if (items.length) m.set(sent.startIdx, items)
  }
  return m
}

function computeSentChunkMap(ctx: PlayerCtx): Map<number, ChunkItem[]> | null {
  if (!learnPrefs.chunkHints || !ctx.langCaps.value.chunkHints) return null
  const lines = ctx.note.value?.chunks?.chunks
  if (!lines || !lines.length || !ctx.cues.value.length) return null
  const byCueIdx = buildCueChunkMap(ctx.cues.value, lines)
  if (!byCueIdx.size) return null
  const m = collectSentenceChunks(ctx.sentences.value, byCueIdx)
  return m.size ? m : null
}

export function init4(ctx: PlayerCtx) {
ctx.sentChunkMap = computed<Map<number, ChunkItem[]> | null>(() => computeSentChunkMap(ctx));
ctx.LEARN_MODE_KEY = 'v2n-learn-mode';
ctx.learnMode = ref(localStorage.getItem(ctx.LEARN_MODE_KEY) === '1');
watch(ctx.learnMode, (v) => {
  try {
    localStorage.setItem(ctx.LEARN_MODE_KEY, v ? '1' : '0')
  } catch {
    /* ignore */
  }
  if (!v) {
    // 退出学习模式：逐句复读/AB 复读/遮挡板/查词弹窗/选取弹层/句弹窗全部立即失效
    ctx.sentenceRepeat.value = false
    ctx.repeatSentIdx.value = -1
    ctx.clearRepeatPause()
    ctx.ab.active = false
    ctx.ab.a = null
    ctx.ab.b = null
    ctx.maskOn.value = false
    ctx.abPanelVisible.value = false
    ctx.noteDialogVisible.value = false
    ctx.explainVisible.value = false
    ctx.transView.value = 'subs'
    ctx.editMode.value = false
    ctx.exitTransPick()
    ctx.resetPauseLeases() // 面板卸载不回放关闭事件，租约直接清空（不触发恢复）
    if (ctx.lookup.value) ctx.closeLookup()
  } else {
    ctx.loadLearnData()
  }
})
ctx.sentFavs = ref<Set<number>>(new Set());
}

export function init5(ctx: PlayerCtx) {
ctx.sentNotes = ref<Map<number, string>>(new Map());
ctx.noteDialogVisible = ref(false);
ctx.noteSentIdx = ref(-1);
ctx.explainVisible = ref(false);
ctx.explainInitial = ref<number[]>([]);
ctx.explainAutostart = ref(false);
ctx.editMode = ref(false);
ctx.transView = ref<'subs' | 'favs' | 'vocab' | 'dict'>('subs');
ctx.vocabWords = computed(() => ctx.note.value?.vocab?.words ?? null);
ctx.transPickMode = ref(false);
ctx.transPicked = ref<Set<number>>(new Set());
ctx.transPickWasArticle = false;
ctx.sentOrderMap = computed(() => {
  const m = new Map<number, number>()
  ctx.sentences.value.forEach((s: Sentence, i: number) => m.set(s.startIdx, i))
  return m
});
ctx.learnActiveInfo = computed(() => {
  if (ctx.activeIdx.value < 0) return null
  const si = ctx.sentOfCueMap.value[ctx.activeIdx.value]
  const sent = ctx.sentences.value[si]
  if (!sent) return null
  return {
    no: si + 1,
    note: ctx.sentNotes.value.get(sent.startIdx) ?? '',
    fav: ctx.sentFavs.value.has(sent.startIdx),
    startIdx: sent.startIdx,
  }
});
ctx.noteSentence = computed(() => ctx.sentences.value.find((s: Sentence) => s.startIdx === ctx.noteSentIdx.value));
ctx.noteSentenceNo = computed(() => ctx.sentences.value.findIndex((s: Sentence) => s.startIdx === ctx.noteSentIdx.value) + 1);
ctx.sentenceRepeat = ref(false);
ctx.repeatSentIdx = ref(-1);
ctx.repeatLoops = ref(0);
ctx.repeatPausing = ref(false);
ctx.repeatPauseTimer = undefined;
watch(ctx.repeatSentIdx, () => {
  ctx.repeatLoops.value = 0
  ctx.clearRepeatPause()
})
ctx.maskOn = ref(false);
ctx.ab = reactive({ a: null as number | null, b: null as number | null, active: false });
ctx.sentOfCueMap = computed(() => cueSentenceMap(ctx.sentences.value, ctx.cues.value.length));
ctx.abPanelVisible = ref(false);
ctx.abStartIdx = ref(0);
watch(ctx.abPanelVisible, (v) => {
  if (v) ctx.abStartIdx.value = Math.max(0, ctx.currentSentenceIdx(ctx.videoPane.value?.currentTime() ?? 0))
})
ctx.lookup = ref<{ word: string; x: number; y: number; context: string; token?: LookupRect } | null>(null);
ctx.lookupPinned = ref(false);
ctx.paneFullscreen = computed(() => !!ctx.videoPane.value?.fullscreen);
ctx.paneExpanded = computed(() => !!ctx.videoPane.value?.expanded);
ctx.dialogTeleport = computed<HTMLElement | null>(() =>
  ctx.paneFullscreen.value || ctx.paneExpanded.value ? (ctx.videoPane.value?.paneEl ?? null) : null,
);
}

export function init6(ctx: PlayerCtx) {
ctx.resumeAfterLookup = false;
ctx.lookupToken = null;
ctx.lookupCloseTimer = undefined;
ctx.popupZoneHovered = false;
watch(ctx.paneFullscreen, () => {
  if (ctx.lookup.value) ctx.closeLookup()
})
ctx.pauseLeases = new Set<string>();
ctx.pauseLeaseWasPlaying = false;
ctx.pauseResumeTimer = undefined;
ctx.pendingPauseLease = false;
watch(ctx.explainVisible, (v) => ctx.onMediaPause(v, 'explain'))
watch(ctx.noteDialogVisible, (v) => ctx.onMediaPause(v, 'note'))
watch(
  [() => aiPanelOpen.value, () => uiPrefs.aiPauseVideo],
  ([open, pauseOn]) => ctx.onMediaPause(open && pauseOn, 'ai'),
  { immediate: true },
)
watch(ctx.videoPane, (v) => {
  if (!v) return
  let tries = 0
  const timer = window.setInterval(() => {
    tries++
    ctx.flushPendingPauseLease()
    if (!ctx.pendingPauseLease || tries > 40) window.clearInterval(timer)
  }, 500)
  window.setTimeout(() => window.clearInterval(timer), 25000)
})
ctx.LAYOUT_KEY = 'v2n-player-layout-v1';
ctx.panelLabels = { video: tr('player.95109e33'), summary: tr('player.5c65cbdf'), transcript: tr('player.4337700c') };
ctx.readDefaultSlots = (): Record<SlotKey, PanelKey> => loadDefaultLayout().slots;
ctx.slots = ref<Record<SlotKey, PanelKey>>({ ...ctx.readDefaultSlots() });
ctx.colRight = ref<number | null>(null);
ctx.rowTop = ref<number | null>(null);
ctx.dragFrom = ref<SlotKey | null>(null);
ctx.dropTarget = ref<SlotKey | null>(null);
ctx.layoutEl = ref<HTMLElement>();
ctx.loadLayout()
ctx.sheetFixedDevice = () => isNarrow.value || isLandscapePhone.value;
ctx.slotsOffDefault = () =>
  ctx.slots.value.top !== 'video' || ctx.slots.value.bottom !== 'transcript' || ctx.slots.value.right !== 'summary';
if (ctx.sheetFixedDevice() && ctx.slotsOffDefault()) {
  ctx.slots.value = { ...ctx.readDefaultSlots() }
}
watch([isNarrow, isLandscapePhone], () => {
  if (ctx.sheetFixedDevice() && ctx.slotsOffDefault()) {
    ctx.slots.value = { ...ctx.readDefaultSlots() }
  }
})
ctx.MIN_LEFT_COL = 560;
ctx.MIN_RIGHT_COL = 300;
ctx.MIN_TOP_ROW = 220;
ctx.viewportW = ref(window.innerWidth);
ctx.viewportH = ref(window.innerHeight);
}

export function init7(ctx: PlayerCtx) {
ctx.colRightRender = computed<number | null>(() =>
  ctx.colRight.value == null ? null : Math.min(ctx.colRight.value, Math.max(ctx.MIN_RIGHT_COL, ctx.viewportW.value - 430)),
);
ctx.rowTopRender = computed<number | null>(() =>
  ctx.rowTop.value == null ? null : Math.min(ctx.rowTop.value, Math.max(ctx.MIN_TOP_ROW, ctx.viewportH.value - 200)),
);
ctx.layoutVars = computed(() => {
  const style: Record<string, string> = {}
  if (ctx.colRightRender.value != null) style['--col-right'] = `${ctx.colRightRender.value}px`
  if (ctx.rowTopRender.value != null) style['--row-top'] = `${ctx.rowTopRender.value}px`
  return style
});
ctx.isWideVideo = computed(() => {
  const a = ctx.videoPane.value?.videoAspect
  return a == null ? true : a >= 1
});
ctx.wideVideoRows = computed(
  () => ctx.slots.value.top === 'video' && ctx.isWideVideo.value && !ctx.wideMode.value,
);
ctx.topVideoMaxH = computed(() =>
  ctx.wideVideoRows.value || ctx.rowTopRender.value == null ? null : `${Math.max(ctx.rowTopRender.value - 30, 120)}px`,
);
ctx.sumPanelEl = ref<HTMLElement | null>(null);
ctx.sumHeadMode = ref<'full' | 'icon' | 'stack'>('full');
ctx.SUM_ICON_BP = 600;
ctx.SUM_STACK_BP = 460;
ctx.sumRo = null;
watch([isNarrow, isLandscapePhone], ctx.measureSumHead)
ctx.wideMode = ref(false);
}

export function init8(ctx: PlayerCtx) {
{
  const __v2nTmp2 = usePlayerMobileLayout({
  wideMode: ctx.wideMode, slots: ctx.slots, panelLabels: ctx.panelLabels, viewportH: ctx.viewportH, layoutVars: ctx.layoutVars, backToWorkbench: ctx.backToWorkbench,
});
  ctx.mSwipeEl = __v2nTmp2.mSwipeEl;
  ctx.mSlide = __v2nTmp2.mSlide;
  ctx.mTabLabel = __v2nTmp2.mTabLabel;
  ctx.setMSlide = __v2nTmp2.setMSlide;
  ctx.onMSwipeStart = __v2nTmp2.onMSwipeStart;
  ctx.onMSwipeMove = __v2nTmp2.onMSwipeMove;
  ctx.onMSwipeEnd = __v2nTmp2.onMSwipeEnd;
  ctx.videoFull = __v2nTmp2.videoFull;
  ctx.vfDragging = __v2nTmp2.vfDragging;
  ctx.panelVideoEl = __v2nTmp2.panelVideoEl;
  ctx.mobilePortrait = __v2nTmp2.mobilePortrait;
  ctx.videoHidden = __v2nTmp2.videoHidden;
  ctx.videoHintVisible = __v2nTmp2.videoHintVisible;
  ctx.mobileVideoHidden = __v2nTmp2.mobileVideoHidden;
  ctx.mobileVideoResized = __v2nTmp2.mobileVideoResized;
  ctx.onVcBack = __v2nTmp2.onVcBack;
  ctx.onVfDragStart = __v2nTmp2.onVfDragStart;
  ctx.onVfDragMove = __v2nTmp2.onVfDragMove;
  ctx.onVfDragEnd = __v2nTmp2.onVfDragEnd;
  ctx.showVideo = __v2nTmp2.showVideo;
  ctx.onVideoHandleClick = __v2nTmp2.onVideoHandleClick;
  ctx.onVideoHandleDblClick = __v2nTmp2.onVideoHandleDblClick;
  ctx.vfPaneStyle = __v2nTmp2.vfPaneStyle;
  ctx.onVfUpStart = __v2nTmp2.onVfUpStart;
  ctx.onVfUpMove = __v2nTmp2.onVfUpMove;
  ctx.onVfUpEnd = __v2nTmp2.onVfUpEnd;
  ctx.pipOn = __v2nTmp2.pipOn;
  ctx.layoutStyle = __v2nTmp2.layoutStyle;
}
ctx.downloads = usePlayerDownloads({ note: ctx.note, cues: ctx.cues, sentences: ctx.sentences, videoLang: ctx.videoLang, secLang: ctx.secLang, transcriptSecLang: ctx.transcriptSecLang, i18nState: ctx.i18nState, joinSentTexts: ctx.joinSentTexts, getDisplayLang: (kind) => { const lang = kind === 'summary' ? ctx.sumDisplayLang : ctx.mapDisplayLang; return lang ? lang.value : 'source' } });
ctx.downloadMenuItems = computed(() => playerDownloadMenu(ctx.note.value));
provide(PLAYER_DOWNLOADS_KEY, ctx.downloads)
}

export function init9(ctx: PlayerCtx) {
onMounted(async () => {
  loadLearnPrefs().then(() => applyNativeSecDefault(learnPrefs.nativeLang))
  // 提示条显隐 + 总结定位时间戳展示格式取自用户设置（设置→大模型），失败按默认（显示提示条 / 单点）处理
  getSettings()
    .then((s) => {
      ctx.regenHintOff.value = s.regenOldHintOff
      ctx.sumTsMode.value = s.summaryTsMode === 'range' ? 'range' : 'point'
      ctx.regenClearLearn.value = s.regenClearLearn
      ctx.regenClearPrompt.value = s.regenClearPrompt
      // 双语字幕关联（设置→大模型，默认开）：菜单里两个双语开关联动写透
      subPrefs.link = s.subBilingualLink !== false
    })
    .catch(() => {})
  try {
    // 素材库点卡片预取的 note 命中则直接消费（2026-11-13 起播提速：省进页后首请求等待）；未预取正常拉取
    const prefetched = takePrefetchedNote(ctx.taskId)
    ctx.note.value = prefetched ? await prefetched : await getNote(ctx.taskId)
    ctx.cues.value = ctx.note.value.cues
    document.title = `${ctx.note.value.title || tr('player.462c6304')} · Vid2Note`
    // ★2026-12-05-14 首屏提速（用户反馈「长视频页打开会卡」）：
    // 原实现把 fillFromHistory / getTask / loadSubtitleI18n / loadIpa 全部串行 await 完才置
    // loading=false —— 用户在这几秒里只能看骨架屏，然后才一次性挂载 505 个节点（实测 8x 降速下
    // 首屏 5.7s 才进 DOM）。改为：note 到手就先放行渲染，其余请求全部后台进行。
    // 依赖关系：fillFromHistory 会写 cues（重新生成期间的旧内容回显）★保持 await，否则会先闪空；
    // 其余（任务状态轮询、学习数据、译文状态、IPA）都不影响首屏内容正确性。
    await ctx.fillFromHistory()
    if (!ctx.cues.value.length) {
      ctx.loadError.value = tr('player.9e97e855')
    }
  } catch (e) {
    ctx.loadError.value = e instanceof Error ? e.message : tr('player.9c4c3aeb')
    ctx.loading.value = false
    return
  }
  // 首屏数据就绪 → 立即放行渲染（下面这些都不阻塞显示）
  ctx.loading.value = false

  // ---- 以下均为后台补充加载（不阻塞首屏） ----
  // 打开时任务仍在处理（重新生成/首次生成）→ 接管进度轮询，完成后自动刷新为新内容
  void (async () => {
    try {
      const t = await getTask(ctx.taskId)
      ctx.taskMeta.value = t
      if (t.status !== 'DONE' && t.status !== 'FAILED' && t.status !== 'DELETED' && !ctx.regenState.value) {
        ctx.regenState.value = { targets: [], status: t.status, progress: t.progress, detail: t.stepDetail || tr('player.e7fd759e') }
        ctx.pollRegen()
        ctx.regenTimer = window.setInterval(ctx.pollRegen, 3000)
      }
    } catch {
      // 状态查询失败不阻塞页面使用
    }
  })()
  void ctx.loadMenuCategories()
  ctx.loadLearnData()
  // 字幕译文缓存状态加载后，按当前主/副字幕选择自动补翻译
  void ctx.loadSubtitleI18n().then(() => ctx.ensureNeededLangs())
  // 整句 IPA（开关开启才请求；后端首访同步生成）
  void ctx.loadIpa()
})
}

export function init10(ctx: PlayerCtx) {
ctx.SUM_SEEK_KEY = 'v2n-summary-seek';
ctx.sumSeekOn = ref(localStorage.getItem(ctx.SUM_SEEK_KEY) === '1');
watch(ctx.sumSeekOn, (v) => {
  try {
    localStorage.setItem(ctx.SUM_SEEK_KEY, v ? '1' : '0')
  } catch {
    /* ignore */
  }
})
ctx.sumTsMode = ref<'point' | 'range'>('point');
ctx.sumEditing = ref(false);
ctx.sumEditText = ref('');
watch(ctx.editMode, (v) => ctx.onMediaPause(v, 'transcript-edit'))
watch(ctx.sumEditing, (v) => ctx.onMediaPause(v, 'summary-edit'))
ctx.histVisible = ref(false);
ctx.regenState = ref<{ targets: RegenTarget[]; status: string; progress: number; detail: string } | null>(null);
ctx.regenClearLearn = ref(true);
ctx.regenClearPrompt = ref(true);
ctx.regenTimer = null;
ctx.regenAskVisible = ref(false);
ctx.regenAskTarget = ref<RegenTarget>('summary');
ctx.regenAskMessage = ref('');
ctx.regenPresetLinkMindmap = ref(false);
ctx.regenTemplateId = ref(0);
ctx.regenTemplates = ref<SummaryTemplateVO[]>([]);
ctx.regenTemplatesLoaded = false;
watch(
  () => learnPrefs.chunkHints,
  (v) => {
    if (v) void ctx.maybeGenChunks()
  },
)
ctx.showingOld = ref(false);
ctx.regenHintOff = ref(false);
ctx.oldBannerClosed = ref(false);
ctx.histLatest = (list: { id: number; type: string }[], type: string) =>
  list.find((h) => h.type === type);
ctx.cueStartOrder = computed(() => {
  const list = ctx.cues.value
  return list.map((_item: unknown, i: number) => i).sort((a: number, b: number) => list[a].s - list[b].s || a - b)
});
ctx.lastHistAt = 0;
ctx.playingSince = null;
ctx.histWasPlaying = false;
ctx.freshSent = false;
ctx.LEARN_ONLY_ACTIONS = new Set(['sentPrev', 'sentNext', 'repeatOne', 'repeatAb', 'mask']);
ctx.subSelBeforeOff = null;
ctx.playerModalOpen = computed(
  () => ctx.noteDialogVisible.value || ctx.explainVisible.value || ctx.abPanelVisible.value
    || ctx.downloads.pdfVisible.value || ctx.histVisible.value || ctx.regenAskVisible.value,
);
ctx.hiddenWasPlaying = false;
ctx.hiddenPausedBySetting = false;
}
