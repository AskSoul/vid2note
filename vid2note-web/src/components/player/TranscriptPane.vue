<script setup lang="ts">
import { computed, nextTick, onMounted, provide, ref, toRef, watch } from 'vue'; import { t as tr } from '@/i18n'
import { RefreshRight } from '@element-plus/icons-vue'
import type { Cue, VocabWord } from '@/api/types'
import type { SubLang, VideoLang } from '@/utils/lang'
import { shortTime } from '@/utils/format'
import { cueSentenceMap, groupParagraphs, groupSentences, groupTurns, type Sentence } from '@/utils/transcript'
import { isLookupable, splitWords, type WordToken } from '@/utils/words'
import { hasMultipleSpeakers, speakerColor, speakerLabel } from '@/utils/speaker'
import { uiPrefs, speakerHintsOn } from '@/stores/uiPrefs'
import SentRow, { SENT_PICK_MODE_KEY } from './SentRow.vue'
import DictationCard from './DictationCard.vue'
import type { ChunkItem } from '@/api/types'
import VocabView from './VocabView.vue'
import { useProgressiveList } from '@/composables/useProgressiveList'
import { createScrollFollower } from '@/composables/useScrollFollower'
import { useDevice } from '@/composables/useDevice'

/**
 * 文稿面板，两种显示模式（均以「完整句子」为单元——cue 流按句末标点重组，见 utils/transcript）：
 * - 字幕模式（默认）：时间戳行 + 句级高亮 + 点击 seek + 自动滚动居中；
 *   非学习模式虚拟滚动（长视频性能保障，F8）；学习模式渲染 SentRow（竖三点菜单/句号/笔记气泡，可编辑）；
 * - 文章模式：无时间戳的连续文章排版，按句间停顿分段；句子仍逐句高亮、点击跳转、跟随滚动。
 * 双语字幕（跟随播放器「双语字幕」开关，学习/非学习一致）：字幕模式句下副行（虚拟滚动行高随之切换）、
 * 文章模式句后内联译文；主行可被 mainTexts 整句替换（主字幕语言≠视频语言）。
 * 语言学习模式（learnMode）：全部句子的英文单词可点击 → lookup 事件弹出查词悬浮窗。
 * 编辑模式（editMode）：字幕模式行内改句、文章模式弹窗改句 → emit editSentence（父级合并 cue 并落库）。
 */
const props = withDefaults(
  defineProps<{
    cues: Cue[]
    /** 句列表（2026-12-05-14）：父级已算好的话直接复用，避免长视频重复做 O(n) 句子重组
     *  （2236 条 cue 在弱机上单次可达 200ms+，原先 Player 与这里各算一遍）。不传则自行计算保持兼容。 */
    sentences?: Sentence[]
    activeIdx: number
    syncScroll: boolean
    mode?: 'subtitle' | 'article'
    learnMode?: boolean
    favs?: Set<number>
    notes?: Map<number, string>
    editMode?: boolean
    /** 学习模式视图：subs=字幕列表 / favs=已收藏句 / vocab=词汇（学习功能栏切换） */
    view?: 'subs' | 'favs' | 'vocab' | 'dict'
    /** 预生成词汇（vocab 视图用；null=未生成） */
    vocabWords?: VocabWord[] | null
    /** 双语字幕同步：句行副字幕文本（sentIdx → 译文，null=不显示；跟随播放器「双语字幕」开关） */
    secTexts?: Map<number, string> | null
    /** 主行译文覆盖（主字幕语言≠视频语言时整句替换；空=原文） */
    mainTexts?: Map<number, string> | null
    /** 整句 IPA（P1）：句卡下方音标行（sent.startIdx → 音标串；null/空=不显示） */
    ipaTexts?: Map<number, string> | null
    /** 挖空模式（P1）：主行强制原文按词遮蔽（点击揭示） */
    cloze?: boolean
    /** 视频词频（挖空加权） */
    vocabFreq?: Map<string, number> | null
    /** 词块高亮（P1）：句内短语（sent.startIdx → items；null=关闭/未生成） */
    chunkItems?: Map<number, ChunkItem[] | null> | null
    /** 讲解选句模式：句行点击切换选中勾而非跳转 */
    pickMode?: boolean
    /** 已选中句 startIdx 集合 */
    picked?: Set<number> | null
    /** 语言判定（编辑模式按行定位编辑目标：译文行编辑写 i18n 缓存、原文行编辑走 cue 改写；#38 四向） */
    videoLang?: VideoLang | null
    /** 主行语言（字幕菜单主字幕语言） */
    mainLang?: VideoLang | null
    /** 文稿副行语言（「文稿双语」驱动；null=无双语行） */
    secLang?: SubLang | null
    /** 来源任务 id（词汇视图 ⭐ 收藏记录来源，#12②） */
    taskId?: number
  }>(),
  { mode: 'subtitle', learnMode: false, editMode: false, view: 'subs', vocabWords: null, secTexts: null, mainTexts: null, ipaTexts: null, cloze: false, vocabFreq: null, chunkItems: null, pickMode: false, picked: null, videoLang: null, mainLang: undefined, secLang: null, taskId: undefined },
)
const emit = defineEmits<{
  (e: 'select', cue: Cue, idx: number): void
  (e: 'lookup', word: string, ev: MouseEvent, context?: string): void
  (e: 'action', name: 'explain' | 'fav' | 'note' | 'copy', sentIdx: number): void
  (e: 'editSentence', sentIdx: number, text: string): void
  /** 编辑译文行（主行/副行是译文时）：sentIdx 定位句子、lang 是该行语言、text 为整句译文（空=撤销人工译文） */
  (e: 'editTranslation', sentIdx: number, lang: SubLang, text: string): void
  (e: 'genVocab'): void
  /** 讲解选句模式下点击句行（父级切换选中态） */
  (e: 'pick', sentIdx: number): void
  /** 句菜单开合上报（父级登记暂停租约：打开暂停视频/关闭恢复） */
  (e: 'mediapause', v: boolean, id: string): void
  /** 听写（P1）：播放指定句（父级 seek 句首+登记句尾自动暂停） */
  (e: 'dictPlay', sent: Sentence): void
}>()

/* ---------- 听写视图（P1）：当前句本地推进（与全屏板块各自独立） ---------- */
const dictIdx = ref(0)
const dictSent = computed(() => sentences.value[dictIdx.value] ?? null)
function dictNext() {
  if (dictIdx.value < sentences.value.length - 1) dictIdx.value++
}
/** #18②（2026-11-17）听写导航 ⬅️➡️：切句后自动播放目标句（重听语义；提交/跳过的 done 推进保持不自动播） */
function playDictCur() {
  const s = dictSent.value
  if (s) emit('dictPlay', s)
}
function dictNav(delta: number) {
  const n = dictIdx.value + delta
  if (n >= 0 && n < sentences.value.length) {
    dictIdx.value = n
    playDictCur()
  }
}
/** #18③ 选句听写：跳指定句（0 基）并自动播放 */
function setDictIdx(n: number) {
  if (n >= 0 && n < sentences.value.length && n !== dictIdx.value) {
    dictIdx.value = n
    playDictCur()
  }
}

// 句行 inject 读取选句模式（仅点击处理器读取，模式切换零行重渲）
provide(SENT_PICK_MODE_KEY, toRef(props, 'pickMode'))

/** 单词 token 是否可查词（点击才弹窗，标点/空白不响应）；#38 日语按内容词规则 */
function canLookup(t: string, lang?: VideoLang | null): boolean {
  return isLookupable(t, lang)
}

/** 文章模式 token 点击（2026-12-04 #40）：对齐 SentRow 口径——可查词→lookup，否则→跳转。
 *  原来无条件 @click.stop 会把空白/标点 token 的点击也吞掉（中文视频学习模式下整句不可跳转）。 */
function onArticleTokenClick(text: string, ev: MouseEvent, sent: Sentence) {
  if (canLookup(text, rowLang(sent))) {
    emit('lookup', text, ev, sent.text)
  } else if (!props.editMode) {
    emit('select', props.cues[sent.startIdx], sent.startIdx)
  }
}

/** 分词结果缓存：学习模式下全文句子都渲染词 span，避免滚动/重渲反复切分（#38 日语按语言分键） */
const tokenCache = new Map<string, WordToken[]>()
function tokensOf(text: string, lang?: VideoLang | null): WordToken[] {
  const key = (lang ?? '') + '|' + text
  let toks = tokenCache.get(key)
  if (!toks) {
    toks = splitWords(text, lang)
    if (tokenCache.size > 5000) tokenCache.clear()
    tokenCache.set(key, toks)
  }
  return toks
}

/** 非学习字幕列表（2026-12-11 二次改版）：**自然行高**（与学习模式 SentRow 同思路）。
 *  历史：原虚拟滚动要求「等高行」，长句只能钳到 2 行、短句固定占 36px；第一次改大行距后短句又空出一大截。
 *  现在不再使用等高虚拟滚动——每行按内容自然撑高（短句紧凑、2/3 行长句自动变高），
 *  靠「渐进挂载 + 桌面 content-visibility」控制长视频性能；行内不再做 2 行钳制，长句完整显示。
 *  行定位/滚动跟随全部改为按 DOM 实际位置计算（scrollSubsTo，同文章模式/学习模式）。 */

/** 行显示主文本：主字幕语言≠视频语言时为该语言整句译文覆盖（SentRow displayText 同语义） */
function rowMain(sent: Sentence): string {
  const m = props.mainTexts?.get(sent.startIdx)
  return m && m.trim() ? m : sent.text
}
/** 行主文本语言（#38 日语分词依据）：有译文覆盖取主字幕语言，否则视频语言 */
function rowLang(sent: Sentence): VideoLang | null {
  const m = props.mainTexts?.get(sent.startIdx)
  return (m && m.trim() ? props.mainLang : props.videoLang) ?? null
}
/** 行副字幕文本（Player 的 sentSecMap 已做主副去重，空=本行不显示副行） */
function rowSec(sent: Sentence): string {
  return props.secTexts?.get(sent.startIdx) ?? ''
}

const sentences = computed(() => props.sentences ?? groupSentences(props.cues))
/** 说话人提示总开关：设置→常规「字幕显示说话人提示」且视频确实有多个说话人（单人不显示徽标） */
const spkActive = computed(() => speakerHintsOn() && hasMultipleSpeakers(props.cues))
/** 文章模式分段：多说话人=对话式（连续同说话人句子为一轮，轮首带徽标，不再把不同人堆进一段）；
 *  单说话人=按句间停顿分段的普通文章排版 */
const paragraphs = computed(() =>
  spkActive.value ? groupTurns(sentences.value) : groupParagraphs(props.cues, sentences.value),
)
const sentOfCue = computed(() => cueSentenceMap(sentences.value, props.cues.length))

/** #15（2026-11-17）文章模式渐进渲染：8605 句全量挂载（3552 段 span/613 段落，实测 DOM 731→4827、
 *  桌面切换 218ms、手机放数倍且 WebView 全量 DOM 有崩溃嫌疑）改为首 40 段 + 每 120ms 补 60 段分块挂载；
 *  定位跳转目标段未挂载时先扩容到目标段再滚（scrollArticleTo 内处理）。 */
const { limit: artLimit } = useProgressiveList(
  computed(() => (props.mode === 'article' ? paragraphs.value.length : 0)),
  60,
  40,
)
/** 句 startIdx → 段落下标（渐进扩容定位用） */
function paraIdxOfStart(startIdx: number): number {
  const arr = paragraphs.value
  for (let i = 0; i < arr.length; i++) {
    if (arr[i].some((s) => s.startIdx === startIdx)) return i
  }
  return -1
}

/** 学习模式 = SentRow 句列表（含菜单/气泡/编辑），与全屏面板一致 */
const learnList = computed(() => props.learnMode)

/** 学习模式句列表渐进渲染：首屏 120 行立即响应，其余分块补齐（避免 1700+ 组件一次性挂载卡顿） */
// SentRow 是重型组件（查词 token span + svg 菜单钮 ≈80 节点/行）：240 行/块 ≈20k 节点 ≈200ms+ 长任务
  // 造成学习模式开关卡顿（2026-11-28 用户反馈），换 60/60 小分块——首屏 60 行即时、余量 ~70ms/块摊薄
  const { limit: learnLimit } = useProgressiveList(computed(() => (learnList.value && (props.view ?? 'subs') === 'subs') ? sentences.value.length : 0), 60, 60)
  // 文章模式+学习模式：整篇一次性按词拆 span（数千 span+监听器单个同步 patch）是开关卡顿的真正元凶
  // （2026-11-28 用户反馈「非常卡顿」；learnLimit 修复只覆盖字幕模式不覆盖这条路径）——
  // 开关瞬间先渲染纯文本（廉价切换），token 按段落小块（6 段/120ms）渐进换装，关=整篇回纯文本一次（卸载较廉）
  const { limit: artTokenLimit } = useProgressiveList(
    computed(() => (learnList.value && props.mode === 'article' ? paragraphs.value.length : 0)),
    6,
    4,
  )

/* ---------- 手机端（≤768px）字幕平铺分支：虚拟滚动的等高行在窄屏会把长句钳到 2 行截断，
 * 改为自然行高平铺（不钳制、完整显示），40/80 分块渐进挂载 + content-visibility 裁剪保滚动性能 ---------- */
const { isNarrow, isLandscapeLow } = useDevice()
// 竖屏窄屏与手机横屏两列(右列宽 ~46%)都用平铺形态：自然行高+时间戳在字幕上方
const flatMode = computed(() => isNarrow.value || isLandscapeLow.value)
/** 非学习字幕列表渐进挂载（自然行高，2026-12-11）：桌面首屏 120 行、余量 60/块；手机 80/40。
 *  不再使用等高虚拟滚动；桌面用 content-visibility 裁剪屏外行，手机 WebView 不用（白闪已知坑）。 */
const { limit: subsLimit } = useProgressiveList(
  computed(() => sentences.value.length),
  isNarrow.value ? 40 : 60,
  isNarrow.value ? 80 : 120,
)

const container = ref<HTMLElement>()
/** #29（2026-11-20）同步滚动跟随器：rAF 指数趋近 + 长距离瞬时直达，三处滚动点（虚拟/文章/学习）收口共用；
 *  根治「先滚过头再回正」——smooth 逐句重启被先远后近的目标序列打断（见 composables/useScrollFollower） */
const follower = createScrollFollower(() => container.value ?? null)
/** 用户手动滚动时取消进行中的跟随，避免程序滚动与手势拉扯（下一次 activeIdx 变化会重新跟随） */
function onUserScrollCancel() {
  follower.cancel()
}

/** 当前播放 cue 对应的句子下标（-1 = 尚未开始播放） */
const activeSentIdx = computed(() => (props.activeIdx >= 0 ? sentOfCue.value[props.activeIdx] : -1))

onMounted(() => {
  // 切槽位重挂载 / 初始进入时，让当前播放句立即入画（自然行高下按 DOM 实际位置定位）
  if (props.activeIdx < 0) return
  if (props.mode === 'article') void scrollArticleTo(props.activeIdx, 'auto')
  else if (learnList.value) {
    if ((props.view ?? 'subs') === 'subs') scrollLearnTo(sentOfCue.value[props.activeIdx], 'auto')
  } else void scrollSubsTo(sentOfCue.value[props.activeIdx], 'auto')
})

/** 字幕列表滚动（自然行高）：按 DOM 实际位置把当前句滚到视口居中。
 *  渐进挂载下目标句可能尚未挂载 → 先把 limit 扩到「目标句 + 60」，等一帧渲染后再滚
 *  （键盘跳句/进度条远跳时不会出现「滚不动」）。 */
async function scrollSubsTo(sentIdx: number, behavior: ScrollBehavior) {
  const c = container.value
  const sent = sentences.value[sentIdx]
  if (!c || !sent) return
  const el = c.querySelector<HTMLElement>(`[data-idx="${sent.startIdx}"]`)
  if (!el) {
    if (sentIdx >= subsLimit.value) {
      subsLimit.value = Math.min(sentences.value.length, sentIdx + 60)
      await nextTick()
      return scrollSubsTo(sentIdx, behavior)
    }
    return
  }
  const delta = el.getBoundingClientRect().top - c.getBoundingClientRect().top
  const top = Math.max(0, c.scrollTop + delta - c.clientHeight / 2 + el.offsetHeight / 2)
  if (behavior === 'auto') follower.jumpTo(top)
  else follower.followTo(top)
}

/** 文章模式滚动：只滚容器自身（scrollIntoView 会连带外层布局滚动），将当前句滚到视口居中。
 *  渐进渲染下目标段可能未挂载：先扩容到目标段（+60 段缓冲）等一帧再滚。 */
async function scrollArticleTo(cueIdx: number, behavior: ScrollBehavior) {
  const c = container.value
  const sent = sentences.value[sentOfCue.value[cueIdx]]
  if (!c || !sent) return
  const pi = paraIdxOfStart(sent.startIdx)
  if (pi >= artLimit.value) {
    artLimit.value = Math.min(paragraphs.value.length, pi + 60)
    await nextTick()
  }
  const el = c.querySelector<HTMLElement>(`[data-idx="${sent.startIdx}"]`)
  if (!el) return
  const delta = el.getBoundingClientRect().top - c.getBoundingClientRect().top
  const top = Math.max(0, c.scrollTop + delta - c.clientHeight / 2 + el.offsetHeight / 2)
  // 'auto'=模式切换/重挂载入画立即定位；'smooth'=跟随播放走跟随器
  if (behavior === 'auto') follower.jumpTo(top)
  else follower.followTo(top)
}

/** 学习模式列表滚动：把当前句滚到视口居中 */
function scrollLearnTo(sentIdx: number, behavior: ScrollBehavior) {
  const c = container.value
  const sent = sentences.value[sentIdx]
  const el = c?.querySelector<HTMLElement>(`[data-idx="${sent.startIdx}"]`)
  if (!c || !el) return
  const delta = el.getBoundingClientRect().top - c.getBoundingClientRect().top
  const top = Math.max(0, c.scrollTop + delta - c.clientHeight / 2 + el.offsetHeight / 2)
  if (behavior === 'auto') follower.jumpTo(top)
  else follower.followTo(top)
}

/** 已收藏句视图 */
const favSents = computed(() => sentences.value.filter((s) => props.favs?.has(s.startIdx) ?? false))
function sentIndexOf(startIdx: number): number {
  return sentences.value.findIndex((s) => s.startIdx === startIdx)
}
/** 词汇视图点例句：跳到该句 */
function onVocabSent(sentIdx: number) {
  const s = sentences.value.find((x) => x.startIdx === sentIdx)
  if (s) emit('select', props.cues[s.startIdx], s.startIdx)
}

/* 同步滚动：高亮句滚动居中（F8.2，可关闭） */
watch(
  () => props.activeIdx,
  (idx) => {
    if (!props.syncScroll || idx < 0) return
    if (props.mode === 'article') return scrollArticleTo(idx, 'smooth')
    if (learnList.value) {
      // 已收藏句/词汇视图不跟随滚动
      if ((props.view ?? 'subs') !== 'subs') return
      return scrollLearnTo(sentOfCue.value[idx], 'smooth')
    }
    // 非学习字幕：自然行高，按 DOM 实际位置滚动居中（与学习模式/文章模式同法）
    return scrollSubsTo(sentOfCue.value[idx], 'smooth')
  },
)

/* 模式切换后让当前句立即入画（各分支 DOM 自然高度，无需等下一句播放） */
watch(
  () => [props.mode, learnList.value],
  async () => {
    // 分支切换共享同一个 container ref（组件实例不重建）：切换时先归零滚动位置，
    // 再把当前句滚入视口（自然行高下按 DOM 实际位置计算，不再有虚拟滚动空屏问题）
    const c = container.value
    if (c) c.scrollTop = 0
    await nextTick()
    if (props.activeIdx >= 0) {
      if (props.mode === 'article') scrollArticleTo(props.activeIdx, 'auto')
      else if (learnList.value && (props.view ?? 'subs') === 'subs') scrollLearnTo(sentOfCue.value[props.activeIdx], 'auto')
      else if (!learnList.value) scrollSubsTo(sentOfCue.value[props.activeIdx], 'auto')
    }
  },
)

/* ---------- 非学习字幕模式：行内单句编辑（textarea：Enter 换行=拆分多条字幕（原文行），Ctrl+Enter/失焦保存，清空保存=删除） ---------- */
const editingIdx = ref(-1)
/** 正在编辑的行：main=主行 / sec=副行（双语时两行各自可编辑，目标按语言判定：译文行写 i18n、原文行改 cue） */
const editingLine = ref<'main' | 'sec'>('main')
const editText = ref('')
const vFocus = { mounted: (el: HTMLElement) => el.focus() }

/** 某行的编辑目标：行语言=视频语言 → 原文（cue 改写）；否则 → 该语言译文（i18n 覆盖）。
 *  #38：ja/ko 是原文语言标记（必然 === videoLang 走 orig），译文目标档只有 zh/en，此处收窄 */
function lineTarget(which: 'main' | 'sec'): { kind: 'orig' } | { kind: 'i18n'; lang: SubLang } {
  const vl = props.videoLang
  if (which === 'main') {
    if (props.mainLang && vl && props.mainLang !== vl) {
      return { kind: 'i18n', lang: props.mainLang as SubLang }
    }
    return { kind: 'orig' }
  }
  return props.secLang && vl && props.secLang !== vl ? { kind: 'i18n', lang: props.secLang } : { kind: 'orig' }
}

function startRowEdit(sentIdx: number, which: 'main' | 'sec', text: string) {
  editingIdx.value = sentIdx
  editingLine.value = which
  editText.value = text
}
function saveRowEdit() {
  const idx = editingIdx.value
  const which = editingLine.value
  editingIdx.value = -1
  const target = sentences.value.find((s) => s.startIdx === idx)
  if (!target) return
  const shown = which === 'main' ? rowMain(target) : rowSec(target)
  const t = editText.value
  if (t.trim() === shown.trim()) return
  const tg = lineTarget(which)
  if (tg.kind === 'orig') emit('editSentence', idx, t)
  else emit('editTranslation', idx, tg.lang, t.replace(/\s*\n\s*/g, ' ').trim())
}
/** 编辑框随行数自动长高（上限内不出现内部滚动） */
function autoGrow(e: Event) {
  const el = e.target as HTMLTextAreaElement
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 120) + 'px'
}

/** 说话人徽标样式（说话人分离转写）：按编号确定性配色（utils/speaker 8 色循环） */
function spkStyle(spk: number) {
  const c = speakerColor(spk)
  return { background: c.bg, color: c.fg }
}

/* ---------- 文章模式：单句编辑弹窗（双语时主/副行两个输入框，各自保存到各自目标） ---------- */
const artEditOpen = ref(false)
const artEditIdx = ref(-1)
const artEditText = ref('')
const artSecText = ref('')
/** 弹窗行标签（主/副行按语言判定：原文 / 中文译文 / 英文译文）与副行显隐 */
const artMainLabel = ref(tr('player.ff8195a9'))
const artSecLabel = ref(tr('player.ff8195a9'))
const artSecShown = ref(false)
function lineLabel(which: 'main' | 'sec'): string {
  const tg = lineTarget(which)
  if (tg.kind === 'orig') return tr('player.ff8195a9')
  return tg.lang === 'zh' ? tr('player.9b3c28de') : tr('player.bcd782ba')
}
function startArtEdit(sentIdx: number, text: string) {
  artEditIdx.value = sentIdx
  const sent = sentences.value.find((s) => s.startIdx === sentIdx)
  artEditText.value = text
  const sec = sent ? rowSec(sent) : ''
  artSecText.value = sec
  artMainLabel.value = lineLabel('main')
  artSecLabel.value = lineLabel('sec')
  artSecShown.value = !!sec
  artEditOpen.value = true
}
function saveArtEdit() {
  artEditOpen.value = false
  const idx = artEditIdx.value
  const target = sentences.value.find((s) => s.startIdx === idx)
  if (!target) return
  const mainShown = rowMain(target)
  const secShown = rowSec(target)
  if (artEditText.value.trim() !== mainShown.trim()) {
    const tg = lineTarget('main')
    if (tg.kind === 'orig') emit('editSentence', idx, artEditText.value)
    else emit('editTranslation', idx, tg.lang, artEditText.value.replace(/\s*\n\s*/g, ' ').trim())
  }
  if (secShown && artSecText.value.trim() !== secShown.trim()) {
    const tg = lineTarget('sec')
    if (tg.kind === 'orig') emit('editSentence', idx, artSecText.value)
    else emit('editTranslation', idx, tg.lang, artSecText.value.replace(/\s*\n\s*/g, ' ').trim())
  }
}
</script>

<template>
  <div class="transcript-wrap" data-select-scope :style="{ '--tx-text-scale': String(uiPrefs.textScaleTranscript) }">
    <!-- 学习模式：听写视图（P1）：播放整句 → 打字 → 校验 -->
    <div v-if="learnList && view === 'dict'" class="transcript learn-transcript">
      <DictationCard
        :sent="dictSent"
        :index="dictIdx + 1"
        :total="sentences.length"
        @play="dictSent && emit('dictPlay', dictSent)"
        @done="dictNext"
        @prev="dictNav(-1)"
        @next="dictNav(1)"
        @jump="(n) => setDictIdx(n)"
      />
    </div>

    <!-- 学习模式：已收藏句 / 词汇 视图（字幕/文章模式下均可切换，优先于文稿渲染）。
         #18①（2026-11-17）：此处必须 v-else-if 接上 dict 分支——旧版独立 v-if 使听写视图下字幕/文章列表仍在卡片下方同挂，
         「幻影滚动」（空白+全高滚动条）即数千行屏外不绘制行撑出；长视频听写视图白挂 8605 行的性能坑同根 -->
    <div v-else-if="learnList && view === 'favs'" class="transcript learn-transcript">
      <div class="learn-list" :class="{ 'edit-mode': editMode, 'pick-mode': pickMode }">
        <div v-if="!favSents.length" class="learn-empty">{{ $t('player.ae5b0b00') }}</div>
        <SentRow
          v-for="sent in favSents"
          :key="sent.startIdx"
          v-memo="[sent.text, sent.s, sent.e, sent.spk, spkActive, sentIndexOf(sent.startIdx) === activeSentIdx, notes?.get(sent.startIdx) ?? '', secTexts?.get(sent.startIdx) ?? '', mainTexts?.get(sent.startIdx) ?? '', picked?.has(sent.startIdx) ?? false, ipaTexts?.get(sent.startIdx) ?? '', cloze, chunkItems?.get(sent.startIdx) ?? null]"
          :sent="sent"
          :number="sentIndexOf(sent.startIdx) + 1"
          :active="sentIndexOf(sent.startIdx) === activeSentIdx"
          :fav="true"
          :note="notes?.get(sent.startIdx) ?? ''"
          :sec="secTexts?.get(sent.startIdx) ?? ''"
          :ipa="ipaTexts?.get(sent.startIdx) ?? ''"
          :cloze="cloze"
          :vocab-freq="vocabFreq"
          :chunk-items="chunkItems?.get(sent.startIdx) ?? null"
          :main="mainTexts?.get(sent.startIdx) ?? ''"
          :picked="picked?.has(sent.startIdx) ?? false"
          :spk-active="spkActive"
          :video-lang="videoLang"
          :main-lang="mainLang"
          :sec-lang="secLang"
          @select="(s) => emit('select', cues[s.startIdx], s.startIdx)"
          @lookup="(w, ev, ctx) => emit('lookup', w, ev, ctx)"
          @action="(name, idx) => emit('action', name, idx)"
          @edit-save="(idx, t) => emit('editSentence', idx, t)"
          @edit-translation="(idx, lang, t) => emit('editTranslation', idx, lang, t)"
          @pick="(s) => emit('pick', s.startIdx)"
          @menuopen="(v) => emit('mediapause', v, 'row-menu')"
        />
      </div>
    </div>

    <div v-else-if="learnList && view === 'vocab'" class="transcript learn-transcript">
      <div class="learn-vocab">
        <template v-if="vocabWords && vocabWords.length">
          <VocabView :words="vocabWords" :sentences="sentences" :task-id="taskId" @sent="onVocabSent" />
        </template>
        <div v-else class="learn-empty">
          <p>{{ $t('player.b8a7beac') }}</p>
          <el-button size="small" :icon="RefreshRight" @click="emit('genVocab')">{{ $t('player.7bbb37ff') }}</el-button>
        </div>
      </div>
    </div>

    <!-- 文章模式：连续段落排版，句子 span 可点击；编辑模式 hover 出现编辑笔，弹窗改句 -->
    <div v-else-if="mode === 'article'" ref="container" class="article" @wheel.capture="onUserScrollCancel" @touchstart.capture="onUserScrollCancel" @pointerdown.capture="onUserScrollCancel">
      <p v-for="(para, pi) in paragraphs.slice(0, artLimit)" :key="pi">
        <template v-for="(sent, fi) in para" :key="sent.startIdx">
          <span
            class="art-sent"
            :class="{ active: sent.startIdx <= activeIdx && activeIdx <= sent.endIdx }"
            :data-idx="sent.startIdx"
            @click="editMode ? startArtEdit(sent.startIdx, sent.text) : emit('select', cues[sent.startIdx], sent.startIdx)"
          ><span
            v-if="spkActive && sent.spk !== undefined && fi === 0"
            class="spk-badge"
            :style="spkStyle(sent.spk)"
            :title="$t('player.2279fd45') + speakerLabel(sent.spk)"
          >{{ speakerLabel(sent.spk) }}</span><template v-if="learnMode && pi < artTokenLimit"><span
              v-for="(tk, ti) in tokensOf(rowMain(sent), rowLang(sent))"
              :key="ti"
              :class="{ 'w-token': canLookup(tk.text, rowLang(sent)) }"
              @click.stop="onArticleTokenClick(tk.text, $event, sent)"
            >{{ tk.text }}</span></template><template v-else>{{ rowMain(sent) }}</template><span
            v-if="rowSec(sent)"
            class="art-sec"
          >{{ rowSec(sent) }}</span></span><button
            v-if="editMode"
            class="art-edit-btn"
            :title="$t('player.30042d62')"
            @click.stop="startArtEdit(sent.startIdx, rowMain(sent))"
          >✎</button>{{ editMode ? '' : ' ' }}
        </template>
      </p>
    </div>

    <!-- 学习模式字幕列表：SentRow（竖三点菜单 / 句号 / 笔记指示 / 行内编辑），DOM 全量 + content-visibility 裁剪 -->
    <div v-else-if="learnList" ref="container" class="transcript learn-transcript" @wheel.capture="onUserScrollCancel" @touchstart.capture="onUserScrollCancel" @pointerdown.capture="onUserScrollCancel">
      <!-- 字幕列表 -->
      <div class="learn-list" :class="{ 'edit-mode': editMode, 'pick-mode': pickMode }">
        <SentRow
          v-for="(sent, i) in sentences.slice(0, learnLimit)"
          :key="sent.startIdx"
          v-memo="[sent.text, sent.s, sent.e, sent.spk, spkActive, i === activeSentIdx, favs?.has(sent.startIdx) ?? false, notes?.get(sent.startIdx) ?? '', secTexts?.get(sent.startIdx) ?? '', mainTexts?.get(sent.startIdx) ?? '', picked?.has(sent.startIdx) ?? false, ipaTexts?.get(sent.startIdx) ?? '', cloze, chunkItems?.get(sent.startIdx) ?? null]"
          :sent="sent"
          :number="i + 1"
          :active="i === activeSentIdx"
          :fav="favs?.has(sent.startIdx) ?? false"
          :note="notes?.get(sent.startIdx) ?? ''"
          :sec="secTexts?.get(sent.startIdx) ?? ''"
          :ipa="ipaTexts?.get(sent.startIdx) ?? ''"
          :cloze="cloze"
          :vocab-freq="vocabFreq"
          :chunk-items="chunkItems?.get(sent.startIdx) ?? null"
          :main="mainTexts?.get(sent.startIdx) ?? ''"
          :picked="picked?.has(sent.startIdx) ?? false"
          :spk-active="spkActive"
          :video-lang="videoLang"
          :main-lang="mainLang"
          :sec-lang="secLang"
          @select="(s) => emit('select', cues[s.startIdx], s.startIdx)"
          @lookup="(w, ev, ctx) => emit('lookup', w, ev, ctx)"
          @action="(name, idx) => emit('action', name, idx)"
          @edit-save="(idx, t) => emit('editSentence', idx, t)"
          @edit-translation="(idx, lang, t) => emit('editTranslation', idx, lang, t)"
          @pick="(s) => emit('pick', s.startIdx)"
          @menuopen="(v) => emit('mediapause', v, 'row-menu')"
        />
      </div>
    </div>

    <!-- 字幕模式（默认，非学习）：自然行高逐句列表（2026-12-11 二次改版）。
         短句按内容紧凑、长句完整换行自动变高（不再等高行/2 行钳制）；桌面用 content-visibility 裁屏外行，
         手机 WebView 不用（白闪已知坑）；渐进挂载 subsLimit 控制长视频首屏成本。 -->
    <div
      v-else
      ref="container"
      class="transcript transcript-subs"
      :class="{ 'transcript-flat': flatMode }"
      @wheel.capture="onUserScrollCancel"
      @touchstart.capture="onUserScrollCancel"
      @pointerdown.capture="onUserScrollCancel"
    >
      <div
        v-for="(sent, idx) in sentences.slice(0, subsLimit)"
        :key="sent.startIdx"
        class="cue-row"
        :class="{ 'flat-row': flatMode, active: idx === activeSentIdx, editing: editingIdx === sent.startIdx }"
        :data-idx="sent.startIdx"
        @click="editMode ? startRowEdit(sent.startIdx, 'main', rowMain(sent)) : emit('select', cues[sent.startIdx], sent.startIdx)"
      >
        <span class="cue-time">{{ shortTime(sent.s) }}</span>
        <span
          v-if="spkActive && sent.spk !== undefined"
          class="spk-badge"
          :style="spkStyle(sent.spk)"
          :title="$t('player.2279fd45') + speakerLabel(sent.spk)"
        >{{ speakerLabel(sent.spk) }}</span>
        <template v-if="editMode && editingIdx === sent.startIdx">
          <textarea
            v-model="editText"
            v-focus
            class="cue-edit"
            rows="1"
            :title="editingLine === 'main' ? $t('player.7d571b03') : $t('player.80561d5c')"
            @click.stop
            @input="autoGrow"
            @keydown.enter.ctrl.prevent="saveRowEdit"
            @keydown.esc="editingIdx = -1"
            @blur="saveRowEdit"
          />
        </template>
        <div v-else class="cue-lines">
          <span class="cue-text">{{ rowMain(sent) }}<button
            v-if="editMode"
            class="row-edit-btn"
            :title="$t('player.cd23a287')"
            @click.stop="startRowEdit(sent.startIdx, 'main', rowMain(sent))"
          >✎</button></span>
          <span v-if="rowSec(sent)" class="cue-sec">{{ rowSec(sent) }}<button
            v-if="editMode"
            class="row-edit-btn"
            :title="$t('player.51298ba8')"
            @click.stop="startRowEdit(sent.startIdx, 'sec', rowSec(sent))"
          >✎</button></span>
        </div>
      </div>
    </div>

    <!-- 文章模式单句编辑弹窗（双语时主/副行各自编辑：原文行改 cue、译文行写 i18n 缓存） -->
    <el-dialog v-model="artEditOpen" :title="$t('player.a1d8e9c4')" width="520px" :append-to-body="true" :persistent="false">
      <div class="art-edit-label">{{ $t('player.2db2af90') }}{{ artMainLabel }}{{ $t('common.punct.rparen') }}</div>
      <el-input v-model="artEditText" type="textarea" :rows="3" maxlength="2000" :placeholder="$t('player.a1bd012f')" />
      <template v-if="artSecShown">
        <div class="art-edit-label">{{ $t('player.ed42a943') }}{{ artSecLabel }}{{ $t('common.punct.rparen') }}</div>
        <el-input v-model="artSecText" type="textarea" :rows="2" maxlength="2000" :placeholder="$t('player.83374a1c')" />
      </template>
      <div class="art-edit-hint">{{ $t('player.ccec5178') }}</div>
      <template #footer>
        <el-button @click="artEditOpen = false">{{ $t('player.e2700635') }}</el-button>
        <el-button type="primary" @click="saveArtEdit">{{ $t('player.4c092f5a') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.transcript-wrap {
  flex: 1;
  height: auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: transparent;
  border: none;
  border-radius: 0;
  overflow: hidden;
}
.transcript {
  flex: 1;
  overflow-y: auto;
  position: relative;
}
.cue-row {
  /* 2026-12-11 二次改版：自然行高（不再绝对定位/固定高）——短句紧凑、长句随内容变高 */
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 10px;
  cursor: pointer;
  border-left: 2px solid transparent;
  border-radius: 8px; /* #21：圆角卡片对齐学习模式（hover/active 背景随圆角、active 高亮样式同步对齐） */
  box-sizing: border-box;
}
/* 桌面（非手机平铺）：用 content-visibility 裁掉屏外行的布局/绘制，长视频仍流畅；
   手机 WebView 不用（整页白膜/频闪已知来源，见 docs/05）。行内编辑/展开态必须 visible，否则被裁。 */
.transcript-subs:not(.transcript-flat) .cue-row {
  content-visibility: auto;
  contain-intrinsic-size: auto 60px;
}
.transcript-subs .cue-row.editing {
  content-visibility: visible;
  position: relative;
  z-index: 30;
}
.cue-row:hover {
  background: var(--v2n-panel-2);
}
.cue-row.active {
  background: rgba(91, 140, 255, 0.14);
  border-left-color: var(--v2n-accent);
}
.cue-time {
  color: var(--v2n-text-dim);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
  /* 自适应宽度（原固定 44px 按 h:mm:ss 长格式定宽）：同一任务时间串格式全片统一（≥1h 整体切长格式）+
     tabular-nums 数字等宽 → 各行框宽一致、徽标/文本列对齐不破坏；短格式 m:ss 只占 ~26px，
     固定 44px 的 ~18px 死空档在插入说话人徽标后显形（时间↔徽标间距 ~30px），收紧后仅剩 flex gap */
  width: auto;
}
/* 说话人徽标（说话人分离转写）：字幕行时间戳后 / 文章句首的小色块，颜色按编号确定性映射（utils/speaker） */
.spk-badge {
  flex-shrink: 0;
  font-size: 10px;
  line-height: 1;
  padding: 2px 5px;
  border-radius: 6px;
  font-weight: 600;
  white-space: nowrap;
}
.art-sent .spk-badge {
  margin-right: 4px;
}
.cue-text {
  font-size: calc(13.5px * var(--tx-text-scale, 1));
  line-height: 1.55; /* 2026-12-11：对齐学习模式 SentRow 的行距 */
  color: var(--v2n-text);
  word-break: break-word;
  /* 自然行高：不再 -webkit-line-clamp 钳制，长句完整显示、行高随内容变高 */
}
/* 双语字幕：主行 + 副行纵向排列（自然行高，副行按内容撑高） */
.cue-lines {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
/* 副字幕行：主行下方，字号略小亮度略暗（与学习模式 SentRow 同款） */
.cue-sec {
  font-size: calc(12.5px * var(--tx-text-scale, 1));
  line-height: 1.45; /* 2026-12-11：对齐学习模式副字幕行距 */
  color: var(--v2n-text-dim);
  word-break: break-word;
}
.cue-row.active .cue-text {
  color: var(--v2n-accent);
  font-weight: 600;
}
.cue-row.active .cue-sec {
  color: var(--v2n-text-dim);
  font-weight: 400;
}
/* 手机端平铺（≤768 / 触屏横屏）：时间戳移到字幕上方、行自然高。
   不用 content-visibility：Android WebView 上它是整页白膜/频闪的已知合成来源（真机实测）。 */
.cue-row.flat-row {
  flex-direction: column;
  align-items: flex-start;
  gap: 1px;
  min-height: 38px; /* min-height 只约束单行短句，长句按内容完整撑高 */
  padding: 6px 10px;
}
.flat-row .cue-time {
  padding-top: 0;
  font-size: 10.5px;
  line-height: 1.2;
  opacity: 0.85;
}
/* 行内编辑 */
.cue-edit {
  flex: 1;
  font: inherit;
  font-size: 13px;
  padding: 3px 8px;
  border-radius: 5px;
  border: 1px solid var(--v2n-accent);
  background: var(--v2n-panel);
  color: var(--v2n-text);
  outline: none;
  min-width: 0;
  /* textarea：随内容长高（超出固定行高盖住后续行，编辑行置顶渲染） */
  resize: none;
  overflow: hidden;
  line-height: 1.5;
  position: relative;
  z-index: 3;
}
.cue-row.editing {
  z-index: 30;
}
.art-edit-hint {
  margin-top: 6px;
  font-size: 12px;
  color: var(--v2n-muted, #8b93a5);
}
.art-edit-label {
  font-size: 12px;
  color: var(--v2n-muted, #8b93a5);
  margin: 8px 0 4px;
}
.row-edit-btn,
.art-edit-btn {
  border: none;
  background: none;
  color: var(--v2n-text-dim);
  cursor: pointer;
  padding: 0 2px;
  font-size: 12px;
  display: none;
}
.cue-row:hover .row-edit-btn {
  display: inline;
}
/* 触屏无 hover：编辑笔常显（两处均 v-if="editMode" 只在编辑模式渲染，display 默认 none 仅 hover 出现） */
@media (hover: none), (pointer: coarse) {
  .row-edit-btn,
  .article .art-edit-btn {
    display: inline;
  }
}
.row-edit-btn:hover,
.art-edit-btn:hover {
  color: var(--v2n-accent);
}
/* ---------- 学习模式句列表 ---------- */
.learn-transcript {
  padding: 6px 4px;
}
.learn-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.learn-list > :deep(.sent-row) {
  content-visibility: auto;
  contain-intrinsic-size: auto 72px;
}
/* 菜单/编辑器展开的行去掉 paint 裁剪并置顶，否则弹出层被 containment 切掉（显式类，避免 :has() 全列表样式重算） */
.learn-list > :deep(.sent-row.menu-open),
.learn-list > :deep(.sent-row.editing) {
  content-visibility: visible;
  position: relative;
  z-index: 40;
}
.learn-empty {
  text-align: center;
  color: var(--v2n-text-dim);
  font-size: 13px;
  padding: 40px 16px;
  line-height: 1.8;
}
/* 词汇视图铺满面板并自滚动（不参与 learn-list 滚动容器） */
.learn-vocab {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  padding: 6px 10px 10px;
  background: var(--v2n-panel);
}
/* ---------- 文章模式 ---------- */
.article {
  flex: 1;
  overflow-y: auto;
  padding: 14px 18px 24px;
  font-size: calc(14px * var(--tx-text-scale, 1));
  line-height: 1.95;
  color: var(--v2n-text);
}
.article p {
  margin: 0 0 1em;
  /* 左对齐：justify 会把含英文的行两端对齐拉出大词距，观感差 */
  text-align: left;
}
.article p:last-child {
  margin-bottom: 0;
}
.art-sent {
  cursor: pointer;
  border-radius: 3px;
  box-decoration-break: clone;
  -webkit-box-decoration-break: clone;
  transition: background 0.15s ease, color 0.15s ease;
}
.art-sent:hover {
  background: var(--v2n-panel-2);
}
.art-sent.active {
  background: rgba(91, 140, 255, 0.16);
  color: var(--v2n-accent);
  font-weight: 500;
}
/* 文章模式副字幕：句后内联跟译文（略小略暗；句高亮时保持次级观感） */
.art-sec {
  font-size: calc(12.5px * var(--tx-text-scale, 1));
  color: var(--v2n-text-dim);
  margin-left: 6px;
}
.art-sent.active .art-sec {
  color: var(--v2n-text-dim);
  font-weight: 400;
}
.article .art-edit-btn {
  display: none;
}
/* 只在鼠标所在句后面显示编辑笔（悬停句 span 或笔自身），不再整段/整页铺开 */
.article .art-sent:hover + .art-edit-btn,
.article .art-edit-btn:hover {
  display: inline-block;
}

/* ---------- 语言学习模式：可查词单词 ---------- */
.w-token {
  cursor: pointer;
  border-radius: 2px;
  transition: background 0.12s;
}
.w-token:hover {
  background: rgba(91, 140, 255, 0.25);
  color: var(--v2n-accent);
}
</style>
