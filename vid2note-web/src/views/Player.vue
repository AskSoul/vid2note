<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, provide, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Back, Check, Clock, Close, Download, ArrowDown, EditPen, RefreshRight, RefreshLeft, Monitor, FullScreen, Loading, View } from '@element-plus/icons-vue'
import { getNote, getTask, regenTask, getTaskHistory, getTaskHistoryContent, saveTaskSummary, takePrefetchedNote } from '@/api/tasks'
import { getQuickNote } from '@/api/quickNote'
import { useAuthStore } from '@/stores/auth'
import { loadDefaultLayout, saveDefaultLayout } from '@/stores/playerLayout'
import { getSettings } from '@/api/settings'
import { listTemplates } from '@/api/templates'
import {
  deleteAbHistory,
  listAbHistory,
  saveAbHistory,
  listSentFavs,
  listSentNotes,
  saveCues,
  toggleSentFav,
  getSubtitleI18n,
  translateSubtitle,
  saveSubtitleI18n,
  fetchIpa,
  type AbHistoryVO,
  type IpaLine,
} from '@/api/learn'
import type { ChunkItem, Cue, NoteVO, RegenTarget, SummaryTemplateVO } from '@/api/types'
import { PLATFORM_LABELS } from '@/api/types'
import { shortTime } from '@/utils/format'
import { backLabelOf, readBack } from '@/utils/nav'
import { renderMd } from '@/utils/markdown'
import { isLandscapeLow, isLandscapePhone, isNarrow, isTouch } from '@/composables/useDevice'
import { installScopedSelectAll } from '@/composables/useScopedSelectAll'
import { PIP_SUBS_PROVIDER, type PipSubsSnapshot } from '@/composables/pipKeepalive'
import { reportHistory } from '@/api/history'
import HistoryDialog from '@/components/player/HistoryDialog.vue'
import { applyPickRange, cueSentenceMap, groupSentences, mergeSentenceText } from '@/utils/transcript'
import { buildArticleTxt, buildBilingualSrt, buildNoteMarkdown, buildTranscriptTxt } from '@/utils/downloadContent'
import { markdownToDocxBlob, textLinesToDocxBlob } from '@/utils/downloadDocx'
import { dlPrefs } from '@/stores/dlPrefs'
import ExportPdfDialog from '@/components/player/ExportPdfDialog.vue'
import { hasMultipleSpeakers } from '@/utils/speaker'
import { aiPanelOpen } from '@/stores/aiPanel'
import { uiPrefs, speakerHintsOn } from '@/stores/uiPrefs'
import { detectVideoLang, langCapsOf, type SubLang, type VideoLang, type LangCaps } from '@/utils/lang'
import { subPrefs, applyNativeSecDefault, setTranscriptDual, setVideoDual } from '@/stores/subPrefs'
import { actionForBinding, eventBinding, isModifierKey } from '@/stores/shortcuts'
import VideoPane from '@/components/player/VideoPane.vue'
import CtlIcon from '@/components/player/CtlIcon.vue'
import {
  chatCtxBudget,
  chatHostEl,
  fmtChatTs,
  registerChatContext,
  registerChatSeek,
  unregisterChatContext,
  unregisterChatSeek,
  type ChatPageContext,
} from '@/composables/chatContext'
import TranscriptPane from '@/components/player/TranscriptPane.vue'
import SummaryPane from '@/components/player/SummaryPane.vue'
import QuickNotePane from '@/components/player/QuickNotePane.vue'
import { QUICK_NOTE_KEY, useQuickNote } from '@/composables/useQuickNote'
import VideoInfoPane from '@/components/player/VideoInfoPane.vue'
import MindmapPane from '@/components/player/MindmapPane.vue'
import WordPopup from '@/components/player/WordPopup.vue'
import SentNoteDialog from '@/components/player/SentNoteDialog.vue'
import ExplainDialog from '@/components/player/ExplainDialog.vue'
import LearnTools from '@/components/player/LearnTools.vue'
import ThemeToggle from '@/components/ThemeToggle.vue'
import { learnPrefs, loadLearnPrefs } from '@/stores/learnPrefs'
import { exportMindmap } from '@/utils/mindmapExport'

/**
 * 互动播放器页（F8，核心页面）：
 * 左列：视频 + [总结｜导图] 页签；右列：文稿（字幕模式=时间戳行，文章模式=无时间戳连续排版）。
 * 播放同步高亮、点击跳转（两段式 seek）、键盘操作、SRT 下载。
 */
const route = useRoute()
const router = useRouter()
const taskId = Number(route.params.id)
/** 2026-12-05-10 用户需求：设置页「修改页面布局」不再弹面板，而是**进入播放器页内编辑**。
 *  URL 带 ?layoutEdit=1 时进入「默认布局编辑模式」：拖动槽位/调宽高只在内存生效（不写本次布局），
 *  页面顶部出现「保存为默认 / 取消」条，保存才落 playerLayout 的默认值。 */
const layoutEditMode = ref(route.query.layoutEdit === '1')
/** 进入编辑模式时的快照（取消时还原） */
let layoutEditSnapshot: { slots: Record<SlotKey, PanelKey>; colRight: number | null; rowTop: number | null } | null = null
const auth = useAuthStore()

/** 返回来源页:买家→Vid2Note(产品名=买家主页),员工→工作台(透传来时的全部视图状态 ?group/?status/?cat,工作台完整恢复)；买家侧统一品牌词（2026-11-15，素材库=内部运营词不上 C 端） */
function backToWorkbench() {
  // ★2026-12-08「从哪进回哪」统一口径：优先回到 ?back= 声明的来源页（原样恢复其筛选/搜索/滚动）。
  //   back 由各入口 withBack() 写入；旧链接/直接打开没有 back，才走下面的兼容分支。
  const back = readBack(route.query)
  if (back) {
    router.push(back)
    return
  }
  // 2026-12-05-12 用户口径「从哪里进来就从哪里出去」：从设置页进布局编辑 → 返回设置；
  // 同时清掉 layoutEdit，避免把编辑态参数带回设置页再误带出去。
  if (route.query.from === 'settings') {
    router.push({ path: '/settings', query: { tab: 'general' } })
    return
  }
  // 2026-12-05-13：从频道专属页进来 → 返回那个频道页（用户口径「点击后返回创作者视频页面」）
  if (route.query.from === 'channel' && route.query.subId) {
    router.push({
      path: `/channel/${route.query.subId}`,
      query: {
        name: route.query.name ?? '',
        platform: route.query.platform ?? '',
        uid: route.query.uid ?? '',
        // 老链接（无 back）按频道页兜底口径补上：频道页「← 订阅」统一走 goChanBack
        back: '/following?tab=channels',
      },
    })
    return
  }
  // 2026-12-06 用户口径「从这里（订阅页已处理）打开视频播放器页面，返回也应该返回到这个页面」：
  // 回订阅页，并把当时所在的板块（动态/频道）带回去。订阅页的板块选择本身也落 localStorage，
  // 两处一致，刷新/回退都不会跳错。
  if (route.query.from === 'following') {
    const t = route.query.tab === 'channels' ? 'channels' : 'dynamics'
    router.push({ path: '/following', query: { tab: t } })
    return
  }
  router.push({ path: '/workbench', query: route.query })
}

/** 顶栏返回按钮文案随角色变化 */
const backLabel = computed(() => {
  // 2026-12-08：有 back 时按来源页命名（频道来源自动取创作者名，见 nav.backLabelOf）
  const bl = backLabelOf(readBack(route.query))
  if (bl) return bl
  // 布局编辑（从设置进来）时返回目标是设置页，文案随之变化
  if (route.query.from === 'settings') return '设置'
  // 从频道页进来时显示创作者名（用户口径「顶部的工作台应该改成创作者名称」）
  if (route.query.from === 'channel') {
    const n = typeof route.query.name === 'string' ? route.query.name.trim() : ''
    return n || '频道'
  }
  // 从订阅页进来（2026-12-06）：返回目标是订阅页，文案直接写「订阅」
  if (route.query.from === 'following') return '订阅'
  return '工作台'
})
/** 买家（含用户场景 imp 会话）只读：编辑/重构/历史等写操作走员工专属接口（40301），工具行按钮隐藏 */
const canEdit = computed(() => true)

const note = ref<NoteVO | null>(null)
/** 随记状态：页签头工具行（编辑/预览/取消/保存）与 QuickNotePane 共用（2026-12-16） */
const quickNote = useQuickNote(() => note.value?.taskId || taskId)
provide(QUICK_NOTE_KEY, quickNote)
const {
  loading: quickLoading,
  saving: quickSaving,
  editing: quickEditing,
  view: quickView,
  setView: quickSetView,
  startEdit: quickStartEdit,
  cancelEdit: quickCancelEdit,
  save: quickSave,
} = quickNote
const loading = ref(true)
const loadError = ref('')
const activeIdx = ref(-1)
const syncScroll = ref(true)
const mapPane = ref<{ resetView: () => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean } | null>(null)
// 2026-12-05 用户要求：总结板块默认先展示「简介」页签
const tab = ref<'info' | 'summary' | 'map' | 'quick'>('info')
const mapActivated = ref(false) // 导图懒加载：首次激活才渲染

/* 文稿显示模式：字幕（时间戳行，默认）/ 文章（无时间戳连续排版，同步高亮与点击跳转不变），偏好全局持久化 */
const TRANSCRIPT_MODE_KEY = 'v2n-transcript-mode'
const transcriptMode = ref<'subtitle' | 'article'>(
  localStorage.getItem(TRANSCRIPT_MODE_KEY) === 'article' ? 'article' : 'subtitle',
)
watch(transcriptMode, (m) => {
  try {
    localStorage.setItem(TRANSCRIPT_MODE_KEY, m)
  } catch {
    /* ignore */
  }
})

const videoPane = ref<InstanceType<typeof VideoPane>>()

/** 本地 cue 整表（可变：字幕编辑后整表替换；NoteVO.cues 初始化） */
const cues = ref<Cue[]>([])
/** 显示句（句末标点重组，utils/transcript）：上一句/下一句跳转与 TXT 下载都以句为单位。
 *  全片只有一个说话人编号时不显示徽标（2026-11-04 真机反馈：单人视频满屏「说话人1」没有信息量）——
 *  把 spk 统一清掉，显示层与总结文稿前缀（后端同规则单独处理）一致 */
const sentences = computed(() => {
  const list = groupSentences(cues.value)
  const spks = new Set<number>()
  for (const s of list) if (s.spk !== undefined) spks.add(s.spk)
  if (spks.size <= 1) return list.map((s) => (s.spk === undefined ? s : { ...s, spk: undefined }))
  return list
})
const mediaUrl = computed(() => note.value?.mediaUrl ?? null)

/* ================= 双语字幕（分组联动） =================
 * 双语分两组（学习模式开启与否不影响分组）：
 * - 视频画面字幕：字幕菜单「双语字幕」（subPrefs.dual）；
 * - 文稿 + 全屏字幕板块：字幕菜单「文稿双语」（subPrefs.transcriptDual），两处始终共用此状态。
 * 设置→大模型「双语字幕关联」（subPrefs.link，默认开）开启时菜单里任一开关写透同步另一组。
 * 主字幕语言 sel / 副字幕语言 sec 不分组、全局共享；译文由后端 LLM 整表翻译并缓存（cues-i18n.json），
 * 任一组需要而缺失时自动发起翻译并轮询。 */

/** 视频源语言（#38 四向 zh/en/ja/ko，阈值同后端 detectLang）；sel/sec 是翻译目标档位（zh/en），ja/ko 不落 sel */
const videoLang = computed<VideoLang>(() => detectVideoLang(cues.value))
/** 语言能力矩阵（#38）：英语特化学习件（词块/音标/挖空/听写/词汇）按语种支持面，非英文隐藏 */
const langCaps = computed<LangCaps>(() => langCapsOf(videoLang.value))
/** 主字幕语言：auto 或关闭时回落视频语言（关闭时字幕整体隐藏，仅作兜底） */
const mainLang = computed<VideoLang>(() =>
  subPrefs.sel === 'zh' || subPrefs.sel === 'en' ? subPrefs.sel : videoLang.value,
)
/** 挖空模式生效态（#38）：偏好开 且 当前视频语言支持（非英文视频隐藏按钮，偏好残留也不生效） */
const clozeOn = computed(() => subPrefs.cloze && langCaps.value.cloze)
/** 视频画面叠加副字幕语言：双语开启、字幕非关闭且与主字幕语言不同才显示第二行 */
const secLang = computed<SubLang | null>(() =>
  subPrefs.dual && subPrefs.sel !== 'off' && subPrefs.sec !== mainLang.value ? subPrefs.sec : null,
)
/** 文稿/全屏字幕板块副字幕语言：由「文稿双语」驱动（与视频画面分开）。
 *  不受 sel=off 限制——文稿主行此时显示原文，关掉视频画面字幕也能文稿双语对照 */
const transcriptSecLang = computed<SubLang | null>(() =>
  subPrefs.transcriptDual && subPrefs.sec !== mainLang.value ? subPrefs.sec : null,
)

/** 进入播放器/切换视频：主字幕语言同步为视频主语言（2026-11-14，用户需求「文稿字幕主语言跟随视频」）——
 *  文稿加载后按内容检测落定 sel（与 mainLang 的 auto 解析同源，阈值同后端 SubtitleI18nService.detectLang），
 *  菜单内手动改主/副仍即时生效（仅下次进页/换视频重新同步）；sel=off（显式关闭字幕）不参与同步——
 *  off 本就经 mainLang 兜底显示视频语言文稿，翻回具体语言反而会误开画面叠字。
 *  侦听 cues 而非 videoLang——空文稿与英文视频都返回 'en'，值不变时 watch 不触发。
 *  #38：sel 只落 zh/en 具体档，ja/ko 保持 auto（mainLang 回落 videoLang 显示原文，sec 走翻译目标） */
watch(cues, (list) => {
  if (!list.length || subPrefs.sel === 'off') return
  const v = detectVideoLang(list)
  if (v === 'zh' || v === 'en') subPrefs.sel = v
})

/** 译文缓存（zh/en 整表，与 cues 按 cue 起始时间对齐） */
const i18nState = reactive({ zh: null as Cue[] | null, en: null as Cue[] | null })
const i18nBusy = reactive({ zh: false, en: false })
/** 菜单行「翻译中…」提示用 */
const subTranslating = computed(() => ({ zh: i18nBusy.zh, en: i18nBusy.en }))
let i18nPollTimer: number | undefined
/** 上轮轮询的翻译中标志：翻译完成/失败时只 toast 一次 */
let prevI18nBusy = { zh: false, en: false }

async function loadSubtitleI18n() {
  try {
    const s = await getSubtitleI18n(taskId)
    // 后端 NON_NULL 序列化：null 字段整键缺失，统一归一为 null
    i18nState.zh = s.zh ?? null
    i18nState.en = s.en ?? null
    i18nBusy.zh = !!s.translatingZh
    i18nBusy.en = !!s.translatingEn
    const busyZh = !!s.translatingZh
    const busyEn = !!s.translatingEn
    if (busyZh || busyEn) armI18nPoll()
    else stopI18nPoll()
    if (prevI18nBusy.en && !busyEn) {
      if (s.en) ElMessage.success('英文字幕翻译完成')
      else if (s.error) ElMessage.error(`英文字幕翻译失败：${s.error}`)
    }
    if (prevI18nBusy.zh && !busyZh) {
      if (s.zh) ElMessage.success('中文字幕翻译完成')
      else if (s.error) ElMessage.error(`中文字幕翻译失败：${s.error}`)
    }
    prevI18nBusy = { zh: busyZh, en: busyEn }
  } catch {
    /* 状态加载失败不阻塞播放 */
  }
}

function armI18nPoll() {
  if (i18nPollTimer != null) return
  i18nPollTimer = window.setInterval(loadSubtitleI18n, 3000)
}

function stopI18nPoll() {
  if (i18nPollTimer != null) {
    window.clearInterval(i18nPollTimer)
    i18nPollTimer = undefined
  }
}

/** 需要某语言译文而没有时发起翻译（已是视频语言/已翻译/翻译中则跳过）。
 *  买家不触发（2026-11-16 用户产品口径）：上架内容的双语由服务端在发布时预生成（PlatformI18nListener），
 *  买家播放只读 cues-i18n.json 缓存、不消耗 AI；译文缺失时副行回退原文（与主行相同整行隐藏）。
 *  买家侧 AI 仅保留 AI 讲解与 AI 查词（各自日限） */
async function ensureSubLang(lang: VideoLang) {
  if (lang === videoLang.value) return
  // #38：译文目标档只有 zh/en——ja/ko 是原文语言标记（上方已按原文语言提前返回），此处收窄
  if (lang !== 'zh' && lang !== 'en') return
  if (i18nState[lang] || i18nBusy[lang]) return
  i18nBusy[lang] = true
  try {
    await translateSubtitle(taskId, lang)
    armI18nPoll()
  } catch (e) {
    i18nBusy[lang] = false
    ElMessage.error(e instanceof Error ? e.message : '字幕翻译请求失败')
  }
}

function ensureNeededLangs() {
  // 主字幕译文：字幕关闭（sel=off）时不需要；副字幕译文：任一组开着双语就都要（译文共享）
  if (subPrefs.sel !== 'off') ensureSubLang(mainLang.value)
  if (secLang.value || transcriptSecLang.value) ensureSubLang(subPrefs.sec)
}

// 用户切换主/副字幕语言 → 缺译文时自动翻译
watch([mainLang, secLang, transcriptSecLang], () => ensureNeededLangs())

/** 译文按 cue 起始时间对齐（字幕编辑合并 cue 后索引会移位，时间戳键稳定；未命中的句回退原文） */
const i18nMaps = computed(() => ({
  zh: new Map((i18nState.zh ?? []).map((c) => [c.s, c.t])),
  en: new Map((i18nState.en ?? []).map((c) => [c.s, c.t])),
}))

function subTextOf(lang: VideoLang, idx: number): string {
  const cue = cues.value[idx]
  if (!cue) return ''
  if (lang === videoLang.value) return cue.t
  // #38：ja/ko 是原文语言标记（译文目标档只有 zh/en），按原文兜底
  if (lang !== 'zh' && lang !== 'en') return cue.t
  return i18nMaps.value[lang].get(cue.s) ?? cue.t
}

/** #33 画中画保活会话的字幕快照构建器（provide 给 VideoPane）：离开页面移交时按当前语言配置逐 cue
 *  取文本（主行=sel 语言、副行=双语副语言），保活侧按 source.currentTime 二分自查烧帧——组件卸载后
 *  响应式链已死，必须换保活侧数据源 */
function buildPipSubs(): PipSubsSnapshot | null {
  const cs = cues.value
  if (!cs.length) return null
  const sec = secLang.value
  return {
    subOn: subPrefs.sel !== 'off',
    cues: cs.map((c, i) => ({ start: c.s, end: c.e, main: subTextOf(mainLang.value, i), sec: sec ? subTextOf(sec, i) : '' })),
  }
}
provide(PIP_SUBS_PROVIDER, buildPipSubs)

/** 视频叠加主/副字幕当前句文本（译文未就绪时主行回退原文显示） */
const activeCueIdx = computed(() => (activeIdx.value >= 0 && activeIdx.value < cues.value.length ? activeIdx.value : -1))
const subMainText = computed(() => (activeCueIdx.value < 0 ? '' : subTextOf(mainLang.value, activeCueIdx.value)))
const subSecText = computed(() => (secLang.value && activeCueIdx.value >= 0 ? subTextOf(secLang.value, activeCueIdx.value) : ''))

/** 按语言把每句的逐 cue 文本拼成整句（sentSecMap/sentMainMap 共用）。
 *  句子跨多 cue 时逐 junction 拼接：前段 ASCII 结尾且后段 ASCII 字母数字开头补空格（英文/回退原文不糊成
 *  "andophthalmology"），其余（中文等）直接相连；译文缺失回退原文也能正确拼 */
const joinSentTexts = (lang: VideoLang): Map<number, string> => {
  const map = new Map<number, string>()
  for (const sent of sentences.value) {
    let t = ''
    for (let i = sent.startIdx; i <= sent.endIdx; i++) {
      const p = subTextOf(lang, i).trim()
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
}

/** 文稿/全屏字幕板块主行跟随主字幕语言（与视频叠加字幕同语义）：
 *  主字幕≠视频语言时整句替换为该语言译文（译文未就绪回退原文，就绪后自动刷新）；
 *  主字幕=视频语言/auto/off 时不替换（显示原文）；编辑模式始终编辑原文（SentRow 内处理） */
const sentMainMap = computed<Map<number, string> | null>(() => {
  // sel=off/auto 时 mainLang 已回落视频语言 → 相等即显示原文，仅显式选了另一语言才替换
  if (mainLang.value === videoLang.value) return null
  return joinSentTexts(mainLang.value)
})

/** 文稿/全屏字幕板块副行（「文稿双语」开关驱动，学习/非学习一致，与视频画面字幕分开）：
 *  译文未就绪时按语义回退原文 → 与主行完全重复的副行没有信息量，整行去掉（翻译完成后响应式出现） */
const sentSecMap = computed<Map<number, string> | null>(() => {
  if (!transcriptSecLang.value) return null
  const sec = joinSentTexts(transcriptSecLang.value)
  if (!sec.size) return null
  const main = sentMainMap.value ?? joinSentTexts(videoLang.value)
  const filtered = new Map<number, string>()
  for (const [k, v] of sec) if (v !== main.get(k)) filtered.set(k, v)
  return filtered.size ? filtered : null
})

/* ================= 听写模式（P1）：播句句尾自动暂停 ================= */

/** 听写正在播的句区间（null=无）：onTimeUpdate 越过句尾自动暂停（复用复读句尾判定链路） */
const dictSent = ref<{ s: number; e: number } | null>(null)

function onDictPlay(sent: { s: number; e: number }) {
  videoPane.value?.seekTo(sent.s, true, { quiet: true })
  dictSent.value = sent
}

/* ================= 整句 IPA（P1：句卡下方音标行，设置→学习模式开关） ================= */

const ipaLines = ref<IpaLine[] | null>(null)

async function loadIpa() {
  // #38：音标是英语特化件，非英文视频不请求（后端 Latin 词提取空返回 null，前端省一次调用）
  if (!learnPrefs.sentIpa || !langCaps.value.sentIpa) {
    ipaLines.value = null
    return
  }
  try {
    const vo = await fetchIpa(taskId)
    ipaLines.value = vo?.ipa ?? null
  } catch {
    ipaLines.value = null
  }
}

watch(() => learnPrefs.sentIpa, (v) => {
  if (v && ipaLines.value === null) void loadIpa()
  if (!v) ipaLines.value = null // 关：立即收起音标行（此前只处理开，关闭需刷新才生效）
})

/** IPA 按句合并：生成端逐 cue 一行（与 cue.s 精确对齐），句卡=Sentence 跨多 cue → 收集句内各行拼接（key=sent.startIdx） */
const sentIpaMap = computed<Map<number, string> | null>(() => {
  const lines = ipaLines.value
  if (!lines || !lines.length || !cues.value.length) return null
  const byCueIdx = new Map<number, string>()
  let j = 0
  for (let i = 0; i < cues.value.length; i++) {
    while (j < lines.length && lines[j].s < cues.value[i].s - 0.05) j++
    if (j < lines.length && Math.abs(lines[j].s - cues.value[i].s) < 0.05) {
      byCueIdx.set(i, lines[j].text)
      j++
    }
  }
  if (!byCueIdx.size) return null
  const m = new Map<number, string>()
  for (const sent of sentences.value) {
    const parts: string[] = []
    for (let i = sent.startIdx; i <= sent.endIdx; i++) {
      const t = byCueIdx.get(i)
      if (t) parts.push(t)
    }
    if (parts.length) m.set(sent.startIdx, parts.join(' '))
  }
  return m.size ? m : null
})

/** 视频词频（挖空加权：vocab.json count；word 小写 → count） */
const vocabFreqMap = computed<Map<string, number> | null>(() => {
  const words = note.value?.vocab?.words
  if (!words || !words.length) return null
  const m = new Map<string, number>()
  for (const w of words) m.set(w.word.toLowerCase(), w.count)
  return m.size ? m : null
})

/** 词块高亮（P1）：chunks.json 按 cue.s 对齐 → 按 Sentence 合并句内短语（key=sent.startIdx）；开关关闭=不渲染；
 *  #38：非英文视频矩阵不支持（按钮/开关已隐藏），数据层同样不渲染兜底 */
const sentChunkMap = computed<Map<number, ChunkItem[]> | null>(() => {
  if (!learnPrefs.chunkHints || !langCaps.value.chunkHints) return null
  const lines = note.value?.chunks?.chunks
  if (!lines || !lines.length || !cues.value.length) return null
  const byCueIdx = new Map<number, ChunkItem[]>()
  let j = 0
  for (let i = 0; i < cues.value.length; i++) {
    while (j < lines.length && lines[j].s < cues.value[i].s - 0.05) j++
    if (j < lines.length && Math.abs(lines[j].s - cues.value[i].s) < 0.05) {
      byCueIdx.set(i, lines[j].items ?? [])
      j++
    }
  }
  if (!byCueIdx.size) return null
  const m = new Map<number, ChunkItem[]>()
  for (const sent of sentences.value) {
    const items: ChunkItem[] = []
    for (let i = sent.startIdx; i <= sent.endIdx; i++) {
      const it = byCueIdx.get(i)
      if (it) items.push(...it)
    }
    if (items.length) m.set(sent.startIdx, items)
  }
  return m.size ? m : null
})

/* ================= 语言学习模式 =================
 * 逐句复读（Q）/ AB 复读（E，区间三选法：按句子/按时间/历史）/ 遮挡板（S），
 * 键盘 A=上一句、B=下一句；文稿/字幕中的单词点击弹查词悬浮窗（来源走 设置→查词/翻译）。 */

const LEARN_MODE_KEY = 'v2n-learn-mode'
const learnMode = ref(localStorage.getItem(LEARN_MODE_KEY) === '1')
watch(learnMode, (v) => {
  try {
    localStorage.setItem(LEARN_MODE_KEY, v ? '1' : '0')
  } catch {
    /* ignore */
  }
  if (!v) {
    // 退出学习模式：逐句复读/AB 复读/遮挡板/查词弹窗/选取弹层/句弹窗全部立即失效
    sentenceRepeat.value = false
    repeatSentIdx.value = -1
    clearRepeatPause()
    ab.active = false
    ab.a = null
    ab.b = null
    maskOn.value = false
    abPanelVisible.value = false
    noteDialogVisible.value = false
    explainVisible.value = false
    transView.value = 'subs'
    editMode.value = false
    exitTransPick()
    resetPauseLeases() // 面板卸载不回放关闭事件，租约直接清空（不触发恢复）
    if (lookup.value) closeLookup()
  } else {
    loadLearnData()
  }
})

/* ---------- 学习模式：句子收藏 / 句子笔记 / AI 讲解 / 字幕编辑 ---------- */
const sentFavs = ref<Set<number>>(new Set())
const sentNotes = ref<Map<number, string>>(new Map())

async function loadLearnData() {
  try {
    const [favRows, noteRows] = await Promise.all([listSentFavs(taskId), listSentNotes(taskId)])
    sentFavs.value = new Set(favRows.map((f) => f.sentIdx))
    sentNotes.value = new Map(noteRows.map((n) => [n.sentIdx, n.content]))
  } catch {
    /* 学习数据加载失败不阻塞播放 */
  }
}

/** 句子功能（竖三点菜单）统一入口 */
const noteDialogVisible = ref(false)
const noteSentIdx = ref(-1)
const explainVisible = ref(false)
/** 讲解初始选中句（句菜单进入=预选触发句并自动开讲；功能栏进入=空选手动挑句） */
const explainInitial = ref<number[]>([])
const explainAutostart = ref(false)

function onSentAction(name: 'explain' | 'fav' | 'note' | 'copy', sentIdx: number) {
  const sent = sentences.value.find((s) => s.startIdx === sentIdx)
  if (!sent) return
  if (name === 'explain') {
    exitTransPick() // 句菜单讲解与选句模式互斥：预选触发句直接开讲
    explainInitial.value = [sentIdx]
    explainAutostart.value = true
    explainVisible.value = true
  } else if (name === 'note') {
    noteSentIdx.value = sentIdx
    noteDialogVisible.value = true
  } else if (name === 'fav') {
    void doToggleFav(sentIdx)
  } else if (name === 'copy') {
    void copySentence(sent.text)
  }
}

async function doToggleFav(sentIdx: number) {
  try {
    const fav = await toggleSentFav(taskId, sentIdx)
    const next = new Set(sentFavs.value)
    if (fav) next.add(sentIdx)
    else next.delete(sentIdx)
    sentFavs.value = next
    ElMessage.success(fav ? '已收藏该句子' : '已取消收藏')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败')
  }
}

async function copySentence(text: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('句子已复制')
  } catch {
    ElMessage.error('复制失败（浏览器未授权剪贴板）')
  }
}

function onNoteSaved(sentIdx: number, content: string) {
  const next = new Map(sentNotes.value)
  if (content) next.set(sentIdx, content)
  else next.delete(sentIdx)
  sentNotes.value = next
}

function onFavToggled(sentIdx: number, fav: boolean) {
  const next = new Set(sentFavs.value)
  if (fav) next.add(sentIdx)
  else next.delete(sentIdx)
  sentFavs.value = next
}

/** 字幕编辑保存：整句替换合并为单 cue（startIdx 不变）→ 落库 → 本地整表替换 */
async function onEditSentence(sentIdx: number, text: string) {
  const sent = sentences.value.find((s) => s.startIdx === sentIdx)
  if (!sent) return
  const nextCues = mergeSentenceText(cues.value, sent, text)
  try {
    await saveCues(taskId, nextCues)
    cues.value = nextCues
    ElMessage.success('字幕已保存')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '字幕保存失败')
  }
}

/**
 * 编辑译文行（主行/副行是译文时）：整句人工译文按字符占比摊回句内各 cue（保持叠加字幕逐段节奏），
 * 以 cue.s 为键替换该语言译文表并整表保存（后端 mergeWrite 原子写回 cues-i18n.json）。
 * 清空保存=撤销这句的人工译文（回退机翻/原文）。
 */
async function onEditTranslation(sentIdx: number, lang: SubLang, text: string) {
  const sent = sentences.value.find((s) => s.startIdx === sentIdx)
  if (!sent) return
  const keys: number[] = []
  for (let i = sent.startIdx; i <= sent.endIdx; i++) keys.push(cues.value[i].s)
  const prev = i18nState[lang] ?? []
  const kept = prev.filter((c) => !keys.includes(c.s))
  let next: Cue[]
  const t = text.trim()
  if (!t) {
    next = [...kept].sort((a, b) => a.s - b.s)
  } else {
    // 整句译文按句内各 cue 原文字符占比切成片段（保持叠加字幕逐段节奏），以 cue.s 为键写回
    const weights = keys.map((_, i) => Math.max((cues.value[sent.startIdx + i].t || '').length, 1))
    const total = weights.reduce((a, b) => a + b, 0)
    const cutPoints: number[] = []
    let acc = 0
    for (let i = 0; i < weights.length - 1; i++) {
      acc += weights[i]
      cutPoints.push(Math.round((t.length * acc) / total))
    }
    let pos = 0
    const span = Math.max(cues.value[sent.endIdx].e - sent.s, 0.2)
    let time = sent.s
    const slices: Cue[] = keys.map((k, i) => {
      const end = i === keys.length - 1 ? t.length : cutPoints[i]
      const sliceText = t.slice(pos, end).trim() || t.slice(pos, pos + 1)
      pos = end
      const dur = i === keys.length - 1 ? cues.value[sent.endIdx].e - time : (span * weights[i]) / total
      const cue = { s: k, e: Math.round((time + dur) * 100) / 100, t: sliceText }
      time += dur
      return cue
    })
    next = [...kept, ...slices].sort((a, b) => a.s - b.s)
  }
  try {
    await saveSubtitleI18n(taskId, lang, next)
    i18nState[lang] = next
    ElMessage.success('译文已保存')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '译文保存失败')
  }
}

/** 字幕编辑模式（学习/非学习模式字幕与文章均可编辑） */
const editMode = ref(false)

/** 学习功能栏（文稿区，与全屏面板同款）：已收藏句/词汇视图切换 */
const transView = ref<'subs' | 'favs' | 'vocab' | 'dict'>('subs')
const vocabWords = computed(() => note.value?.vocab?.words ?? null)

async function genVocab() {
  try {
    await regenTask(taskId, ['vocab'])
    ElMessage.success('词汇表生成已加入队列，完成后自动出现')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '请求失败')
  }
}

function onToolView(v: 'subs' | 'favs' | 'vocab' | 'dict') {
  transView.value = transView.value === v ? 'subs' : v
}
function onToolExplain() {
  // 选句式讲解：首点进入选句模式（句行点击打勾，功能区替换为选句条），「完成」确认开讲；← / Esc 取消。
  // 进入时词汇视图切回字幕、编辑模式自动取消（已收藏句视图保留，可正常选句）；
  // 文章模式临时切到字幕态选句，退出选句自动还原文章态
  if (!transPickMode.value) {
    transPickWasArticle = transcriptMode.value === 'article'
    if (transPickWasArticle) transcriptMode.value = 'subtitle'
    if (transView.value === 'vocab') transView.value = 'subs'
    editMode.value = false
    transPickMode.value = true
    transPicked.value = new Set()
    return
  }
  if (!transPicked.value.size) return
  // 完成校验：所选句必须连续（中间取消会留下空洞）
  const orders = [...transPicked.value].map((s) => sentOrderMap.value.get(s) ?? -1).sort((a, b) => a - b)
  if (orders[0] < 0 || orders[orders.length - 1] - orders[0] + 1 !== orders.length) {
    ElMessage.warning('选择的字幕句子必须相邻')
    return
  }
  explainInitial.value = [...transPicked.value]
  explainAutostart.value = true
  explainVisible.value = true
  exitTransPick()
}

/** 主文稿讲解选句状态与切换 */
const transPickMode = ref(false)
const transPicked = ref<Set<number>>(new Set())
/** 进入选句时文稿是否处于文章态（退出选句还原用） */
let transPickWasArticle = false
/** 句 startIdx → 列表顺序（相邻判定用） */
const sentOrderMap = computed(() => {
  const m = new Map<number, number>()
  sentences.value.forEach((s, i) => m.set(s.startIdx, i))
  return m
})
function exitTransPick() {
  transPickMode.value = false
  transPicked.value = new Set()
  if (transPickWasArticle) {
    transPickWasArticle = false
    transcriptMode.value = 'article' // 选句前的文章态还原
  }
}
function onTransPick(sentIdx: number) {
  // 连续区间模型：点远处句自动补齐中间句；点已选句取消它及其后（详见 utils/transcript applyPickRange）
  const r = applyPickRange(transPicked.value, sentences.value, sentIdx)
  if (!r.ok) {
    if (r.msg) ElMessage.warning(r.msg)
    return
  }
  transPicked.value = r.next!
}
function onToolEdit() {
  editMode.value = !editMode.value
}

/** 视频字幕叠加的当前句信息（句号/笔记/收藏态/句下标），null=尚未进入句子 */
const learnActiveInfo = computed(() => {
  if (activeIdx.value < 0) return null
  const si = sentOfCueMap.value[activeIdx.value]
  const sent = sentences.value[si]
  if (!sent) return null
  return {
    no: si + 1,
    note: sentNotes.value.get(sent.startIdx) ?? '',
    fav: sentFavs.value.has(sent.startIdx),
    startIdx: sent.startIdx,
  }
})
/** 字幕叠加菜单/笔记动作：作用于当前播放句 */
function onOverlayAction(name: 'explain' | 'fav' | 'note' | 'copy') {
  const info = learnActiveInfo.value
  if (info) onSentAction(name, info.startIdx)
}

/** 弹窗目标句（下标失效时对话框自动消失） */
const noteSentence = computed(() => sentences.value.find((s) => s.startIdx === noteSentIdx.value))
const noteSentenceNo = computed(() => sentences.value.findIndex((s) => s.startIdx === noteSentIdx.value) + 1)

/** 单句复读：播放越过当前句尾自动回到句首（与 AB 复读互斥，开启一个关闭另一个） */
const sentenceRepeat = ref(false)
/** 正在复读的句子下标：不能靠播放位置推导（cue 连续无缝时越过句尾的瞬间高亮已切到下一句），显式跟踪 */
const repeatSentIdx = ref(-1)
/** 当前句已复读遍数（设置里「复读 N 遍后自动下一句」用；0=手动模式不计数） */
const repeatLoops = ref(0)
/** 复读停顿中标记与计时器（设置里「复读完后的停顿」：越过句尾暂停 N 秒再重听/下一句） */
const repeatPausing = ref(false)
let repeatPauseTimer: number | undefined

function clearRepeatPause() {
  if (repeatPauseTimer != null) {
    window.clearTimeout(repeatPauseTimer)
    repeatPauseTimer = undefined
  }
  repeatPausing.value = false
}

watch(repeatSentIdx, () => {
  repeatLoops.value = 0
  clearRepeatPause()
})
/** 遮挡板：VideoPane 内渲染，几何由 VideoPane 自持久化 */
const maskOn = ref(false)
/** AB 复读区间与开关 */
const ab = reactive({ a: null as number | null, b: null as number | null, active: false })

/** cue 下标 → 句下标（单句复读定位当前句用） */
const sentOfCueMap = computed(() => cueSentenceMap(sentences.value, cues.value.length))

/** 时间 → 句下标（-1 = 尚未进入第一句） */
function currentSentenceIdx(t: number): number {
  const list = sentences.value
  let idx = -1
  for (let i = 0; i < list.length; i++) {
    if (list[i].s <= t + 0.001) idx = i
    else break
  }
  return idx
}

/** 句跳转（复读锁定/自动下一句传 quiet：程序化 seek 不唤醒控制条；A/D 键保持响亮反馈） */
function seekSentence(i: number, quiet = false) {
  const list = sentences.value
  if (!list.length) return
  const clamped = Math.min(Math.max(i, 0), list.length - 1)
  repeatSentIdx.value = clamped
  activeIdx.value = list[clamped].startIdx
  videoPane.value?.seekTo(list[clamped].s, true, quiet ? { quiet: true } : undefined)
}

/** 学习模式上一句（A）：无条件到前一句开头 */
function learnPrev() {
  if (!sentences.value.length) return
  seekSentence(currentSentenceIdx(videoPane.value?.currentTime() ?? 0) - 1)
}
/** 学习模式下一句（B） */
function learnNext() {
  if (!sentences.value.length) return
  const i = currentSentenceIdx(videoPane.value?.currentTime() ?? 0)
  seekSentence(i < 0 ? 0 : i + 1)
}

function toggleSentenceRepeat() {
  sentenceRepeat.value = !sentenceRepeat.value
  if (!sentenceRepeat.value) clearRepeatPause()
  if (sentenceRepeat.value) {
    ab.active = false
    // 开启即回到当前句开头重听，并锁定该句为复读目标（按 Q 属程序化跳转，不唤醒控制条）
    repeatSentIdx.value = currentSentenceIdx(videoPane.value?.currentTime() ?? 0)
    if (repeatSentIdx.value >= 0) seekSentence(repeatSentIdx.value, true)
  }
}

/** 文稿双语开关容器点击：点「双语」文字转发一次 switch 的 input click（单次 change）；
 *  不能用 <label> 包裹——label 转发 click 到 input + 原生 click 冒泡到 el-switch 根 div，
 *  EP switch 两条路径各 emit 一次 change，v-model 被切两次抵消 = 触屏/点滑块本体看似无响应 */
function onDualToggleClick(e: MouseEvent) {
  const t = e.target as Element
  if (t.closest('.el-switch')) return // 点 switch 本体：交给 EP 自己处理
  const box = e.currentTarget as Element
  box.querySelector<HTMLInputElement>('.el-switch input')?.click()
}

function toggleMask() {
  maskOn.value = !maskOn.value
}

function toggleAb() {
  if (ab.a == null || ab.b == null) {
    ElMessage.warning('请先选取 AB 复读区间')
    abPanelVisible.value = true
    return
  }
  ab.active = !ab.active
  if (ab.active) {
    sentenceRepeat.value = false
    videoPane.value?.seekTo(ab.a, true, { quiet: true }) // 程序化跳到 A 点（按 E 属键盘操作，不唤醒控制条）
  }
}

/** 控制条 AB 按钮菜单：打开选取对话框 / 清除当前区间 */
function openAbPanel() {
  abPanelVisible.value = true
}
function clearAbRange() {
  ab.active = false
  ab.a = null
  ab.b = null
}

/* ---------- AB 区间选取：按句子 / 按时间 / 历史 ---------- */
const abPanelVisible = ref(false)
const abTab = ref<'sent' | 'time' | 'history'>('sent')
const abSentA = ref(0)
const abSentB = ref(0)
const abTimeA = ref('')
const abTimeB = ref('')
const abHistory = ref<AbHistoryVO[]>([])

watch(abPanelVisible, (v) => {
  if (!v) return
  // 默认选中当前句及其后一句
  if (sentences.value.length) {
    const i = Math.max(0, currentSentenceIdx(videoPane.value?.currentTime() ?? 0))
    abSentA.value = i
    abSentB.value = Math.min(sentences.value.length - 1, i + 1)
  }
  loadAbHistory()
})

async function loadAbHistory() {
  try {
    abHistory.value = await listAbHistory(taskId)
  } catch {
    /* 历史加载失败不阻塞选取 */
  }
}

/** 时间文本解析：支持 秒 / mm:ss / h:mm:ss（可带 .x 小数秒） */
function parseTimeInput(s: string): number | null {
  const t = s.trim()
  if (!t) return null
  if (/^\d+(\.\d+)?$/.test(t)) return Number(t)
  const m = t.match(/^(?:(\d+):)?(\d{1,2}):(\d{1,2})(?:\.(\d+))?$/)
  if (!m) return null
  return (m[1] ? Number(m[1]) * 3600 : 0) + Number(m[2]) * 60 + Number(m[3]) + (m[4] ? Number(`0.${m[4]}`) : 0)
}

function sentLabel(i: number): string {
  const s = sentences.value[i]
  if (!s) return ''
  return `${i + 1}. [${shortTime(s.s)}] ${s.text.length > 46 ? s.text.slice(0, 46) + '…' : s.text}`
}

/** 应用 AB 区间并开始复读（记入历史，跨会话可从「历史」页签重新选取） */
async function applyAb(a: number, b: number) {
  if (!Number.isFinite(a) || !Number.isFinite(b) || a < 0 || b <= 0) {
    ElMessage.warning('请填写有效的 A / B 点')
    return
  }
  if (b <= a) [a, b] = [b, a] // A/B 反填自动交换
  ab.a = Math.round(a * 10) / 10
  ab.b = Math.round(b * 10) / 10
  ab.active = true
  sentenceRepeat.value = false
  abPanelVisible.value = false
  videoPane.value?.seekTo(ab.a, true, { quiet: true }) // 程序化跳到 A 点（面板应用区间，不唤醒控制条）
  try {
    await saveAbHistory(taskId, ab.a, ab.b)
    loadAbHistory()
  } catch {
    /* 历史保存失败不影响复读 */
  }
}

async function removeAb(h: AbHistoryVO) {
  try {
    await deleteAbHistory(h.id)
    abHistory.value = abHistory.value.filter((x) => x.id !== h.id)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

/* ---------- 查词悬浮窗（点当前句单词，TranscriptPane/VideoPane/LearnPanel 均可触发） ---------- */
/** 触发词矩形（弹窗坐标空间）：悬浮窗上下/左右翻转定位的参照 */
type LookupRect = { left: number; top: number; right: number; bottom: number }
const lookup = ref<{ word: string; x: number; y: number; context: string; token?: LookupRect } | null>(null)
/** 悬浮窗固定态：固定后点外部/移出不关闭、点其他单词原位换词 */
const lookupPinned = ref(false)
/** 视频面板真全屏中：弹窗内嵌进面板（body 下的 fixed 元素在全屏 top layer 外不可见） */
const paneFullscreen = computed(() => !!videoPane.value?.fullscreen)
/** 网页全屏中：面板 z-index 高于 body 弹窗，同样内嵌 */
const paneExpanded = computed(() => !!videoPane.value?.expanded)
/** 全屏/网页全屏时句笔记与讲解弹窗挂进视频面板根节点（面板外不可见/被盖住），否则挂 body */
const dialogTeleport = computed<HTMLElement | null>(() =>
  paneFullscreen.value || paneExpanded.value ? (videoPane.value?.paneEl ?? null) : null,
)
/** 查词前的播放状态：弹窗消失时据此恢复播放 */
let resumeAfterLookup = false
/** 触发查词的单词元素：鼠标离开词（未进弹窗）也关闭 */
let lookupToken: HTMLElement | null = null
let lookupCloseTimer: number | undefined

/** 视口坐标 → 弹窗坐标：真全屏时转为面板局部坐标（弹窗内嵌在面板内），否则用视口坐标 */
function popupPos(ev: MouseEvent): { x: number; y: number } {
  if (!paneFullscreen.value) return { x: ev.clientX, y: ev.clientY }
  const el = videoPane.value?.paneEl
  if (!el) return { x: ev.clientX, y: ev.clientY }
  const r = el.getBoundingClientRect()
  return { x: ev.clientX - r.left, y: ev.clientY - r.top }
}

/** 触发词元素矩形 → 弹窗坐标空间（与 popupPos 同一换算），供悬浮窗贴边翻转定位 */
function tokenRectOf(target: EventTarget | null): LookupRect | undefined {
  if (!(target instanceof Element)) return undefined
  const r = target.getBoundingClientRect()
  if (!paneFullscreen.value) return { left: r.left, top: r.top, right: r.right, bottom: r.bottom }
  const pr = videoPane.value?.paneEl?.getBoundingClientRect()
  if (!pr) return { left: r.left, top: r.top, right: r.right, bottom: r.bottom }
  return { left: r.left - pr.left, top: r.top - pr.top, right: r.right - pr.left, bottom: r.bottom - pr.top }
}

function detachLookupToken() {
  if (lookupToken) {
    lookupToken.removeEventListener('mouseenter', cancelLookupClose)
    lookupToken.removeEventListener('mouseleave', armLookupClose)
    lookupToken = null
  }
}

/** 悬浮窗关闭（✕/Esc/点外部/同词再点/词或弹窗移出）：恢复查词前的播放状态 */
function closeLookup() {
  window.clearTimeout(lookupCloseTimer)
  popupZoneHovered = false
  detachLookupToken()
  lookup.value = null
  lookupPinned.value = false
  if (resumeAfterLookup) {
    resumeAfterLookup = false
    videoPane.value?.playAll()
  }
}

/** 弹窗悬停态：头部向上展开会盖住触发词（词 mouseleave），指针在弹窗内时必须抑制关闭计时 */
let popupZoneHovered = false

function onPopupZoneEnter() {
  popupZoneHovered = true
  cancelLookupClose()
}

function onPopupZoneLeave() {
  popupZoneHovered = false
  armLookupClose()
}

/** 词/弹窗任一区域离开 → 220ms 缓冲后关闭（另一区域进入会取消；固定态不关；指针在弹窗内不关） */
function armLookupClose() {
  if (!lookup.value || lookupPinned.value || popupZoneHovered) return
  window.clearTimeout(lookupCloseTimer)
  lookupCloseTimer = window.setTimeout(() => {
    if (lookup.value && !lookupPinned.value) closeLookup()
  }, 220)
}

function cancelLookupClose() {
  window.clearTimeout(lookupCloseTimer)
}

/** 真全屏进出时收起查词弹窗：内嵌/悬浮两种挂载方式切换，位置语义不同 */
watch(paneFullscreen, () => {
  if (lookup.value) closeLookup()
})

function onLookup(word: string, ev: MouseEvent, context?: string) {
  cancelLookupClose()
  if (lookup.value && lookupPinned.value) {
    // 固定中：原位换词（位置不动，同词点击不动作）；确保暂停但沿用首次记录的恢复标志
    if (lookup.value.word === word) return
    videoPane.value?.pauseAll()
    videoPane.value?.blockAutoResume()
    const i = activeIdx.value >= 0 ? sentOfCueMap.value[activeIdx.value] : -1
    lookup.value = {
      word,
      x: lookup.value.x,
      y: lookup.value.y,
      context: context ?? (i >= 0 ? sentences.value[i]?.text ?? '' : ''),
      token: lookup.value.token,
    }
    return
  }
  if (lookup.value?.word === word) {
    closeLookup() // 同词再点 = 收起（resumeAfterLookup 保留首次查词记录 → 恢复播放）
    return
  }
  // 新弹窗：记录查词前播放状态并暂停（同词收起路径不能重记，否则已暂停态会把恢复标志冲掉）
  resumeAfterLookup = videoPane.value?.pauseAll() ?? false
  // 阻断 seek 两段式恢复的兜底 playAll（如 AB 应用/点句跳转后 1.2s 内点词），保证查词暂停不被覆盖
  videoPane.value?.blockAutoResume()
  const i = activeIdx.value >= 0 ? sentOfCueMap.value[activeIdx.value] : -1
  detachLookupToken()
  const pos = popupPos(ev)
  lookup.value = {
    word,
    x: pos.x,
    y: pos.y,
    context: context ?? (i >= 0 ? sentences.value[i]?.text ?? '' : ''),
    token: tokenRectOf(ev.target),
  }
  // 监听触发词：鼠标离开词（未进弹窗）也自动关闭
  if (ev.target instanceof HTMLElement) {
    lookupToken = ev.target
    ev.target.addEventListener('mouseenter', cancelLookupClose)
    ev.target.addEventListener('mouseleave', armLookupClose)
  }
}

/* ---------- 学习模式暂停租约：句菜单（视频叠加/文稿/全屏板块）与 AI 讲解/句笔记弹窗 ----------
 * 任一打开即暂停视频，全部关闭后恢复播放（查词悬浮窗有独立的恢复记账，不进本租约池） */
const pauseLeases = new Set<string>()
let pauseLeaseWasPlaying = false
let pauseResumeTimer: number | undefined

function acquirePauseLease(id: string) {
  window.clearTimeout(pauseResumeTimer) // 取消待执行的恢复（同拍先释放又打开的场景）
  pauseResumeTimer = undefined
  pauseLeases.add(id)
  if (pauseLeaseWasPlaying) {
    // 播放态记账保持粘性：同拍「关菜单又开弹窗」时视频已被首次租约暂停，
    // 不能重拍暂停前状态（会误记为已暂停导致关闭后不恢复），沿用首次快照保持暂停即可
    return
  }
  // #61（2026-12-04）：面板已开时导航进播放器，video 尚未挂载 → pauseAll 返回 false 且租约形同虚设；
  // 记下「待补暂停」，视频就绪（能播放）后再执行一次，避免自动播放把租约绕过。
  if (!videoPane.value) {
    pendingPauseLease = true
    return
  }
  pauseLeaseWasPlaying = videoPane.value?.pauseAll() ?? false
  videoPane.value?.blockAutoResume()
}

/** #61：video 真正挂载/可播后补执行「等待中的暂停租约」（immediate 进页场景）。
 *  仅看 videoPane 组件实例不够——实例就绪时内部 <video> 还没挂，pauseAll 依旧打空。 */
let pendingPauseLease = false
function flushPendingPauseLease() {
  if (!pendingPauseLease || !videoPane.value) return
  if (pauseLeases.size === 0) { pendingPauseLease = false; return } // 期间面板被关 → 不必暂停
  const pane = videoPane.value as unknown as { $el?: HTMLElement }
  const hasVideo = !!(pane.$el?.querySelector('video') ?? document.querySelector('.video-pane video'))
  if (!hasVideo) return // 继续等
  pendingPauseLease = false
  pauseLeaseWasPlaying = videoPane.value.pauseAll() ?? false
  videoPane.value.blockAutoResume()
}

function releasePauseLease(id: string) {
  if (!pauseLeases.delete(id)) return
  if (pauseLeases.size > 0 || !pauseLeaseWasPlaying) return
  // 关菜单又立刻开弹窗（如菜单点「AI 讲解/笔记」）发生在同一 tick：延迟一拍复查，避免闪播
  window.clearTimeout(pauseResumeTimer)
  pauseResumeTimer = window.setTimeout(() => {
    pauseResumeTimer = undefined
    if (pauseLeases.size === 0 && pauseLeaseWasPlaying) {
      pauseLeaseWasPlaying = false
      videoPane.value?.playAll()
    }
  }, 60)
}

/** 学习模式关闭/面板卸载：清空全部租约（卸载不回放关闭事件），不触发恢复 */
function resetPauseLeases() {
  pendingPauseLease = false
  window.clearTimeout(pauseResumeTimer)
  pauseLeases.clear()
  pauseLeaseWasPlaying = false
}

/** 句菜单/弹窗开合统一入口（VideoPane 叠加菜单与板块、TranscriptPane 句菜单经此登记） */
function onMediaPause(v: boolean, id: string) {
  if (v) acquirePauseLease(id)
  else releasePauseLease(id)
}

// AI 讲解 / 句笔记弹窗（播放器层）：打开暂停、关闭恢复
watch(explainVisible, (v) => onMediaPause(v, 'explain'))
watch(noteDialogVisible, (v) => onMediaPause(v, 'note'))
// #61（2026-12-04）：AI 助手面板开合 → 暂停/恢复（设置→常规「打开 AI 助手时暂停视频」，默认开）。
// immediate 保证「面板已开时从别的页面导航进播放器」也立即暂停；开关关掉时自动释放租约恢复。
watch(
  [() => aiPanelOpen.value, () => uiPrefs.aiPauseVideo],
  ([open, pauseOn]) => onMediaPause(open && pauseOn, 'ai'),
  { immediate: true },
)
// videoPane 挂载后轮询等待内部 <video> 就绪 → 补执行 immediate 场景积压的暂停租约
watch(videoPane, (v) => {
  if (!v) return
  let tries = 0
  const timer = window.setInterval(() => {
    tries++
    flushPendingPauseLease()
    if (!pendingPauseLease || tries > 40) window.clearInterval(timer)
  }, 500)
  window.setTimeout(() => window.clearInterval(timer), 25000)
})

/* ---------- 可拖拽三区布局：抓手交换槽位 + 分隔条调整大小（localStorage 持久化） ---------- */
type PanelKey = 'video' | 'summary' | 'transcript'
type SlotKey = 'top' | 'bottom' | 'right'
const LAYOUT_KEY = 'v2n-player-layout-v1'
const panelLabels: Record<PanelKey, string> = { video: '视频播放区', summary: '总结 / 导图', transcript: '文稿' }
// 2026-12-05 用户要求：总结板块与字幕（文稿）板块换位置 → 下=总结/导图、右=文稿
// 2026-12-05-9 用户需求：默认布局可在「设置 → 常规 → 修改页面布局」自定义，「重置布局」恢复它。
//  ★2026-12-05-17 用户反馈「保存为默认后重置布局没更新」——根因是这里原来是
//   `const DEFAULT_SLOTS = loadDefaultSlots()`（组件创建时读一次的**常量快照**），
//   而保存为默认走同路由 router.replace 不重挂组件 → 快照永远是旧值。
//   改为每次用时现读（readDefaultSlots()），编辑保存后立刻生效。
const readDefaultSlots = (): Record<SlotKey, PanelKey> => loadDefaultLayout().slots
const slots = ref<Record<SlotKey, PanelKey>>({ ...readDefaultSlots() })
const colRight = ref<number | null>(null) // 右列宽 px；null = 默认比例，左列自适应铺满剩余宽度
const rowTop = ref<number | null>(null) // 上排高 px；null = 随视频自适应
const dragFrom = ref<SlotKey | null>(null)
const dropTarget = ref<SlotKey | null>(null)
const layoutEl = ref<HTMLElement>()

function loadLayout() {
  try {
    const o = JSON.parse(localStorage.getItem(LAYOUT_KEY) || '{}')
    const valid = (v: unknown): v is PanelKey => v === 'video' || v === 'summary' || v === 'transcript'
    if (o.slots && valid(o.slots.top) && valid(o.slots.bottom) && valid(o.slots.right) && new Set(Object.values(o.slots)).size === 3) {
      slots.value = o.slots
    }
    if (typeof o.colRight === 'number') colRight.value = o.colRight
    if (typeof o.rowTop === 'number') rowTop.value = o.rowTop
  } catch {
    /* 持久化数据损坏时使用默认布局 */
  }
}
loadLayout()
/* 需求5（2026-11-13）：手机端布局固定=视频在上+sheet 两页（抓手/分隔条已隐藏无法交换）。
   2026-11-13 平板横屏反馈扩展：触屏 sheet 固定布局设备（isNarrow 竖屏窄屏 / isLandscapePhone 触屏横屏含平板）
   一律归位到新默认（视频在上 + 字幕左页 + 总结右页）——旧版持久化的旧默认（总结左/字幕右）或
   被换进 sheet 轨道的视频槽会让平板横屏字幕落右页/整页散架；进页与转屏时归位
   （仅内存态，不写 localStorage，桌面用户自己的交换布局不被清除） */
const sheetFixedDevice = () => isNarrow.value || isLandscapePhone.value
const slotsOffDefault = () =>
  slots.value.top !== 'video' || slots.value.bottom !== 'transcript' || slots.value.right !== 'summary'
if (sheetFixedDevice() && slotsOffDefault()) {
  slots.value = { ...readDefaultSlots() }
}
watch([isNarrow, isLandscapePhone], () => {
  if (sheetFixedDevice() && slotsOffDefault()) {
    slots.value = { ...readDefaultSlots() }
  }
})

function persistLayout() {
  // 默认布局编辑模式：不写「本次布局」（那是用户实际使用中的布局），
  // 改动只在内存里等着被「保存为默认」采集
  if (layoutEditMode.value) return
  try {
    localStorage.setItem(LAYOUT_KEY, JSON.stringify({ slots: slots.value, colRight: colRight.value, rowTop: rowTop.value }))
  } catch {
    /* ignore */
  }
}

/* ---------- 默认布局编辑模式（2026-12-05-10；尺寸入默认 2026-12-05-17） ---------- */
function enterLayoutEdit() {
  layoutEditSnapshot = { slots: { ...slots.value }, colRight: colRight.value, rowTop: rowTop.value }
  // 从当前默认值开始编辑（而不是用户此刻的临时布局），所见即默认；尺寸也一并还原成默认值
  const d = loadDefaultLayout()
  slots.value = { ...d.slots }
  colRight.value = d.colRight
  rowTop.value = d.rowTop
  layoutEditMode.value = true
}
function saveLayoutAsDefault() {
  const set = new Set([slots.value.top, slots.value.bottom, slots.value.right])
  if (set.size !== 3) {
    ElMessage.warning('三个位置必须各放一个不同的板块')
    return
  }
  // 槽位 + 编辑时拖出的列宽/行高一起存为默认（用户口径：编辑所见 = 重置布局后所见）
  saveDefaultLayout({ slots: { ...slots.value }, colRight: colRight.value, rowTop: rowTop.value })
  layoutEditMode.value = false
  layoutEditSnapshot = null
  ElMessage.success('已保存为默认布局，播放器「重置布局」将恢复此版式')
  // ★2026-12-05-17 修复：原来 replace 到不带 query 的 /player/:id，会把 from=settings 冲掉，
  //  顶栏返回按钮就从「设置」变回「工作台」。保留 query（只去掉 layoutEdit），从哪进回哪。
  const q = { ...route.query }
  delete q.layoutEdit
  router.replace({ path: `/player/${taskId}`, query: q })
}
function cancelLayoutEdit() {
  if (layoutEditSnapshot) {
    slots.value = { ...layoutEditSnapshot.slots }
    colRight.value = layoutEditSnapshot.colRight
    rowTop.value = layoutEditSnapshot.rowTop
  }
  layoutEditMode.value = false
  layoutEditSnapshot = null
  const q = { ...route.query }
  delete q.layoutEdit
  router.replace({ path: `/player/${taskId}`, query: q })
}
/** 编辑模式下统一走「重置到当前已保存的默认」：槽位与尺寸都回到默认值 */
function resetToDefaultInEdit() {
  const d = loadDefaultLayout()
  slots.value = { ...d.slots }
  colRight.value = d.colRight
  rowTop.value = d.rowTop
  ElMessage.success('已恢复到当前默认版式')
}

/** 恢复默认布局：槽位归位（左上视频 / 左下总结导图 / 右列文稿）、清除手动拖出的列宽/行高。
 *  ★2026-12-05-2 用户要求（两条合并）：
 *   ① **横屏和竖屏都按同一个默认布局**（用户截图的形态：视频左上、总结左下、文稿右列）——
 *     所以不再对竖版做任何特判。
 *   ② **视频要显示完整、不留黑边** —— 槽位若沿用 50/50 等分，620 宽的 16:9 画面只能缩到
 *      524×295（左右各 48px 黑边，实测）。因此横版按「左列宽 ÷ 视频比例」把上排推到刚好容纳
 *      画面（宽度撑满、四边零黑边）；放不下时收窄左列，让画面在可用高度内铺满。
 *   竖版（aspect<1）按比例需要的高度远超可用高度，机械照做会把上排撑爆，故保持默认等分
 *      （此时画面 contain 居中、左右留黑边 —— 与用户截图中竖版视频的形态一致）。 */
function resetLayout() {
  // ★2026-12-05-17：默认值每次现读（保存为默认后立刻生效）；
  //  若用户在编辑态保存过列宽/行高，重置时也一并还原成那套尺寸，否则才走下面的按比例自动计算。
  const d = loadDefaultLayout()
  slots.value = { ...d.slots }
  colRight.value = d.colRight
  rowTop.value = d.rowTop
  const hasSavedSize = d.colRight != null || d.rowTop != null
  const aspect = videoPane.value?.videoAspect ?? null
  const el = layoutEl.value
  if (!hasSavedSize && aspect && aspect >= 1 && slots.value.top === 'video' && el) {
    const rect = el.getBoundingClientRect()
    const SPLIT_V = 5
    const SLOT_PAD_X = 20
    const SLOT_HEAD_H = 24
    const BOTTOM_MIN = 200
    const defRight = Math.max(320, Math.floor((rect.width - SPLIT_V) / 2))
    const defLeft = Math.max(MIN_LEFT_COL, rect.width - defRight - SPLIT_V)
    const defTop = Math.floor((rect.height - SPLIT_V) / 2)
    const availH = Math.max(120, defTop - SLOT_HEAD_H) // 槽内可用画面高
    const needH = Math.round((defLeft - SLOT_PAD_X) / aspect) // 宽度撑满所需画面高
    if (needH <= availH) {
      // 宽度撑满：抬高上排到刚好容纳画面
      const total = needH + SLOT_HEAD_H
      if (total >= MIN_TOP_ROW && total <= rect.height - BOTTOM_MIN) rowTop.value = total
    } else {
      // 高度受限：收窄左列，令画面按可用高度等比铺满（依旧零黑边）
      const videoW = Math.round(availH * aspect)
      const leftW = videoW + SLOT_PAD_X
      const rightW = rect.width - leftW - SPLIT_V
      if (leftW >= MIN_LEFT_COL && rightW >= MIN_RIGHT_COL) colRight.value = rightW
    }
  }
  persistLayout()
  ElMessage.success('布局已重置')
}

function onDragStart(s: SlotKey, e: DragEvent) {
  dragFrom.value = s
  if (e.dataTransfer) {
    e.dataTransfer.effectAllowed = 'move'
    e.dataTransfer.setData('text/plain', s)
  }
}
function onDragEnd() {
  dragFrom.value = null
  dropTarget.value = null
}
function isDropTarget(s: SlotKey) {
  return dropTarget.value === s && dragFrom.value !== null && dragFrom.value !== s
}
function onDropTo(s: SlotKey) {
  const from = dragFrom.value
  if (from && from !== s) {
    const tmp = slots.value[s]
    slots.value[s] = slots.value[from]
    slots.value[from] = tmp
    persistLayout()
  }
  onDragEnd()
}

/** #46（2026-12-04）：分栏最小值集中常量——左列 560（探针实测学习模式全开时控制条 560 才完整，
 *  520~540 因容器查询「阈值回显」反而更差）；上排 220（旧 140 会拖出必裁高度）。 */
const MIN_LEFT_COL = 560
const MIN_RIGHT_COL = 300
const MIN_TOP_ROW = 220

function startV(e: PointerEvent) {
  ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  const move = (ev: PointerEvent) => {
    const el = layoutEl.value
    if (!el) return
    const rect = el.getBoundingClientRect()
    colRight.value = Math.min(Math.max(rect.right - ev.clientX - 18, MIN_RIGHT_COL), rect.width - MIN_LEFT_COL)
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    persistLayout()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
}
function startH(e: PointerEvent) {
  ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  const move = (ev: PointerEvent) => {
    const el = layoutEl.value
    if (!el) return
    const rect = el.getBoundingClientRect()
    rowTop.value = Math.min(Math.max(ev.clientY - rect.top, MIN_TOP_ROW), rect.height - 200)
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    persistLayout()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
}

/* ---------- 布局尺寸：渲染值 = 期望值按视口钳制（★L3 2026-12-07，用户反馈「窗口缩窄后再放大布局回不去」）----------
 * 旧实现 clampLayoutToViewport 在 resize 时**改写 colRight/rowTop 并写盘**——单向棘轮：
 * 940 → 缩到 1000 宽被钳成 570 落盘 → 放回 1920 仍是 570，永远回不到用户拖出的值（实测复现）。
 * 现在拖动/持久化只保存「用户意图」，渲染时按视口取 min；窗口变大自然回到意图值，不需要任何恢复逻辑。 */
const viewportW = ref(window.innerWidth)
const viewportH = ref(window.innerHeight)
function onViewportResize() {
  viewportW.value = window.innerWidth
  viewportH.value = window.innerHeight
}
/** 右列渲染宽：不超过「视口宽 - 430」，且不窄于 MIN_RIGHT_COL */
const colRightRender = computed<number | null>(() =>
  colRight.value == null ? null : Math.min(colRight.value, Math.max(MIN_RIGHT_COL, viewportW.value - 430)),
)
/** 上排渲染高：不超过「视口高 - 200」，且不矮于 MIN_TOP_ROW */
const rowTopRender = computed<number | null>(() =>
  rowTop.value == null ? null : Math.min(rowTop.value, Math.max(MIN_TOP_ROW, viewportH.value - 200)),
)

const layoutVars = computed(() => {
  const style: Record<string, string> = {}
  if (colRightRender.value != null) style['--col-right'] = `${colRightRender.value}px`
  if (rowTopRender.value != null) style['--row-top'] = `${rowTopRender.value}px`
  return style
})

/** 当前视频是否横版/方版（VideoPane 的 videoAspect；加载完成前按 16:9 视为横版） */
const isWideVideo = computed(() => {
  const a = videoPane.value?.videoAspect
  return a == null ? true : a >= 1
})
/** ★2026-12-08：横版视频在上排时**恒**按内容高（不再要求 rowTop == null）。
 *  用户反馈「浏览器全屏时视频与总结紧挨，退出全屏后中间一大片空白」——根因是 rowTop 里存着
 *  某个固定像素（点「重置布局」按当时窗口算出来的，或曾拖过分隔条），窗口变小后视频自然高变矮，
 *  固定行高的差额全变成死区（实测 rowTop=600 @1194×920：视频 219、槽 600、死区 357px）。
 *  横版 pane 的高度由「槽宽 ÷ 比例」唯一决定，拖高上排只会制造空白、拖矮只会裁切画面，
 *  这个维度本来就没有调节价值——所以横版恒交由 CSS 走 auto，rowTop 若存在只作 --video-max-h
 *  的上限（拖矮仍然生效，拖高被忽略）。竖版不受影响（其 pane 有 --video-max-h 封顶，
 *  auto 会把上排顶满、挤扁总结，仍走 1fr 等分）。 */
const wideVideoRows = computed(
  () => slots.value.top === 'video' && isWideVideo.value && !wideMode.value,
)
/** 手动拖出上排高度后，视频扣除抓手空间后跟随该高度。
 *  ★2026-12-08：横版上排走内容高（.wide-video-rows）时忽略 rowTop——否则存量的固定行高
 *  会变成 max-height，把画面压小留左右黑边；改用 VideoPane 默认的视口上限兜底。 */
const topVideoMaxH = computed(() =>
  wideVideoRows.value || rowTopRender.value == null ? null : `${Math.max(rowTopRender.value - 30, 120)}px`,
)

/* ---------- L1（2026-12-07 用户反馈）：总结面板被拖窄后，工具行（总结定位/历史/编辑/重构/重置…）压住页签 ----------
 * 现状 .tabs-regen 是 absolute + max-width: calc(100% - 160px)，而三个页签实际占 ~290px——
 * 面板一旦窄于 ~700（导图页签按钮更多，更早）工具行就向左伸到页签上（实测 1000px 窗口面板 479px，
 * 「总结定位」直接盖住「思维导图」）。按面板**实际宽度**分两档收：
 *   · icon（<600）：按钮文字收起只留图标（各钮 title 保留说明）；
 *   · stack（<460）：文字仍放不下 → 工具行改流内独立一行（排在页签上方），横向滑动兜底。
 * 不用 @container：container-type 会给面板建立包含块，把「全网页导图」的 position:fixed 劫持成
 * 相对面板定位（项目既有坑，见本文件 m-swipe 注释）。手机 sheet（≤768 / 触屏横屏）不参与——
 * 那里本就是流内行 + 横向滑动，且触屏没有 hover 可看 title。 */
const sumPanelEl = ref<HTMLElement | null>(null)
const sumHeadMode = ref<'full' | 'icon' | 'stack'>('full')
const SUM_ICON_BP = 600
const SUM_STACK_BP = 460
let sumRo: ResizeObserver | null = null
function measureSumHead() {
  const el = sumPanelEl.value
  if (!el || isNarrow.value || isLandscapePhone.value) {
    sumHeadMode.value = 'full'
    return
  }
  const w = el.clientWidth
  sumHeadMode.value = w < SUM_STACK_BP ? 'stack' : w < SUM_ICON_BP ? 'icon' : 'full'
}
function setSumPanelRef(el: unknown) {
  const next = (el as HTMLElement | null) ?? null
  const prev = sumPanelEl.value
  if (prev && prev !== next) sumRo?.unobserve(prev)
  sumPanelEl.value = next
  if (next) {
    if (!sumRo) sumRo = new ResizeObserver(() => measureSumHead())
    sumRo.observe(next)
    measureSumHead()
  }
}
watch([isNarrow, isLandscapePhone], measureSumHead)

/* ---------- 宽屏模式：纵向可滚动（视频全宽 → 总结/导图 → 文稿），由 VideoPane 宽屏按钮驱动 ---------- */
const wideMode = ref(false)
function onWide(v: boolean) {
  wideMode.value = v
  if (v) layoutEl.value?.scrollTo({ top: 0 })
}
/** 宽屏模式切换（快捷键宽屏动作：与 VideoPane 宽屏按钮同语义，:wide 双向绑定回传面板） */
function toggleWideMode() {
  onWide(!wideMode.value)
}

/* ---------- 手机端（≤768 纵向）总结/导图与文稿左右滑切换：每屏只显示一个板块 ----------
 * 桌面/横屏/宽屏下 .m-swipe/.m-track/.m-slide 均 display:contents，不参与布局；
 * 滑动用 scrollLeft（不恒定 transform：transformed 祖先会把板块内 position:fixed 的
 * 「全网页导图」劫持成相对 track 定位，小窗铺满全错位）；手势：水平位移超过垂直判定阈值
 * 才接管（面板内竖向滚动不受影响），导图拖拽/控件起点跳过；滚动边界钳制即天然阻尼 */
const mSwipeEl = ref<HTMLElement>()
const mSlide = ref(0) // 0/1 = 轨道两屏（2026-11-13 需求5：0=文稿「字幕」在左为默认页，1=总结/导图在右）
/** sheet 头页签文案（需求5）：slide0=下排槽位（默认文稿→「字幕」，在左为默认页）、slide1=右列槽位（默认总结） */
function mTabLabel(i: number): string {
  const panel: PanelKey = i === 0 ? slots.value.bottom : slots.value.right
  if (panel === 'transcript') return '字幕'
  if (panel === 'summary') return '总结'
  return panelLabels[panel]
}
let mTouch: { x: number; y: number; base: number; horiz: boolean } | null = null
const MSWIPE_SKIP = '.mindmap-pane, .mm-svg, input, textarea, .el-switch, .el-slider, .el-select, .el-radio-group, button, a, .splitter'
function setMSlide(i: number, smooth = true) {
  mSlide.value = Math.max(0, Math.min(1, i))
  const el = mSwipeEl.value
  if (!el) return
  el.scrollTo({ left: mSlide.value * el.clientWidth, behavior: smooth ? 'smooth' : 'auto' })
}
function onMSwipeStart(e: TouchEvent) {
  // 竖屏窄屏 + 触屏横屏（手机/平板，isLandscapePhone）都启用板块滑动（横屏=视频左全高、右列单屏板块区，
  // 与竖屏同款交互）；宽屏模式是三区纵向整页滚动形态，不启用
  if (wideMode.value) return
  if (!isNarrow.value && !isLandscapeLow.value && !isLandscapePhone.value) return
  const t = e.touches[0]
  if (!t) return
  if ((t.target as Element | null)?.closest?.(MSWIPE_SKIP)) return
  mTouch = { x: t.clientX, y: t.clientY, base: mSwipeEl.value?.scrollLeft ?? 0, horiz: false }
}
function onMSwipeMove(e: TouchEvent) {
  if (!mTouch) return
  const t = e.touches[0]
  if (!t) return
  const dx = t.clientX - mTouch.x
  const dy = t.clientY - mTouch.y
  if (!mTouch.horiz) {
    if (Math.abs(dx) < 10 && Math.abs(dy) < 10) return
    if (Math.abs(dx) <= Math.abs(dy) * 1.2) {
      // 垂直意图=本手势永久交还面板内滚（mTouch 置 null）——真机反馈：上下滚动文稿/总结内容时
      // 不能再被斜向轨迹的后续水平分量拉回横滑（旧实现每次 move 重新判定，先横后竖会误接管）
      mTouch = null
      return
    }
    mTouch.horiz = true
  }
  const el = mSwipeEl.value
  if (!el) return
  el.scrollLeft = Math.max(0, Math.min(el.clientWidth, mTouch.base - dx)) // 边界钳制=天然阻尼
  if (e.cancelable) e.preventDefault()
}
function onMSwipeEnd() {
  const el = mSwipeEl.value
  if (mTouch?.horiz && el) setMSlide(el.scrollLeft > el.clientWidth / 2 ? 1 : 0)
  mTouch = null
}
/** 竖屏↔横屏切换：clientWidth 变了，按当前板块号重设 scrollLeft（无动画），
 *  否则转屏后轨道停在旧像素偏移上，显示错板块/半截板块 */
watch([isNarrow, isLandscapeLow, isLandscapePhone], () => setMSlide(mSlide.value, false))

/* ---------- 手机端竖屏全屏（video-full，2026-11-13 需求5：B站 App 式 sheet 交互） ----------
 * videoFull=true：视频容器 100dvh 黑底全屏、sheet（tab 条+滑动板块）收起；
 * sheet 头下拖超阈值进入（跟手阻尼），全屏态上滑/点 overlay ⌄ 还原；手机横屏自动进入、转回竖屏自动还原。
 * 桌面（isTouch=false）不参与：矮窗口的 isLandscapeLow 误判不会触发自动全屏。 */
const videoFull = ref(false)
/** 本次全屏是否由横屏自动触发（转回竖屏时只还原自动进入的，用户手动进入的保持） */
const vfAuto = ref(false)
/** 拖动中：视频容器跟手增量 px（dragstart 时原始高度记入 vfBaseH，直接内联 height 控制容器） */
const vfDrag = ref(0)
const vfDragging = ref(false)
const panelVideoEl = ref<HTMLElement>()
let vfBaseH = 0
const VF_THRESHOLD = 80

function enterVideoFull(byLand = false) {
  vfAuto.value = byLand
  videoFull.value = true
  vfDrag.value = 0
  vfDragging.value = false
}
function exitVideoFull() {
  if (!videoFull.value) return
  videoFull.value = false
  vfAuto.value = false
  vfDrag.value = 0
  vfDragging.value = false
  clearInlineVfH()
}
/** overlay ⌄：全屏态=收起还原，普通态=返回上一页 */
function onVcBack() {
  if (videoFull.value) exitVideoFull()
  else backToWorkbench()
}
function clearInlineVfH() {
  const el = panelVideoEl.value
  if (el) el.style.height = ''
}
/* 横屏不再自动进 video-full（2026-11-13 真机反馈：手机横屏一律左视频右板块两列布局；
 * 全屏由用户 ⛶ 或 sheet 下拖手势主动触发），vfAuto 仅保留兼容标记 */
watch(isLandscapePhone, () => setMSlide(mSlide.value, false))

/* sheet 头下拖 → 全屏：touch 流兜底（pointercancel 会被系统接管）；方向一次性锁定（向下才接管）；
   位移按按下点累计（勿逐事件校准原点）；tap（位移<8）不拦截，tab 点击/下载下拉照常 */
let vfTouch: { y0: number } | null = null
function onVfDragStart(e: TouchEvent) {
  if ((!isNarrow.value && !isLandscapePhone.value) || videoFull.value || wideMode.value) return
  if ((e.target as Element | null)?.closest?.('.el-dropdown, button, a, input')) return
  const t = e.touches[0]
  if (!t) return
  vfTouch = { y0: t.clientY }
}
function onVfDragMove(e: TouchEvent) {
  if (!vfTouch) return
  const t = e.touches[0]
  if (!t) return
  const dy = t.clientY - vfTouch.y0
  if (!vfDragging.value) {
    if (Math.abs(dy) < 8) return
    if (dy < 0) {
      vfTouch = null // 上滑=非本手势
      return
    }
    vfDragging.value = true // 方向一次性锁定：向下
    vfBaseH = panelVideoEl.value?.offsetHeight ?? 0
  }
  vfDrag.value = Math.min(Math.max(dy, 0), window.innerHeight)
  if (e.cancelable) e.preventDefault()
}
function onVfDragEnd() {
  if (vfDragging.value) {
    if (vfDrag.value >= VF_THRESHOLD) enterVideoFull(false)
    else {
      vfDrag.value = 0
      vfDragging.value = false
      clearInlineVfH()
    }
  }
  vfTouch = null
}
/* 拖动中视频容器跟手高度（基础高+增量）；videoFull 态由 CSS 100dvh 接管 */
const vfPaneStyle = computed(() => {
  if (vfDragging.value && vfDrag.value > 0) {
    return { height: `${vfBaseH + vfDrag.value}px` }
  }
  return undefined
})
/* 全屏态上滑还原：视频容器 touch 手势（跳过控制条/遮挡板等交互元素） */
let vfUpTouch: { y0: number } | null = null
function onVfUpStart(e: TouchEvent) {
  if (!videoFull.value) return
  if ((e.target as Element | null)?.closest?.('.custom-controls, .vc-top, .learn-mask, .mask-stage, .pop-menu, .more-sheet, button, input')) return
  const t = e.touches[0]
  if (!t) return
  vfUpTouch = { y0: t.clientY }
}
function onVfUpMove(e: TouchEvent) {
  if (!vfUpTouch) return
  const t = e.touches[0]
  if (!t) return
  const dy = t.clientY - vfUpTouch.y0
  if (dy < -70) {
    vfUpTouch = null // 上滑超阈值：还原普通布局（触发即消费）
    exitVideoFull()
    if (e.cancelable) e.preventDefault()
  }
}
function onVfUpEnd() {
  vfUpTouch = null
}

/* ---------- 画中画收起视频槽：PiP 开启时视频板块整体让位，剩余两槽占满（关闭小窗自动恢复） ---------- */
const pipOn = ref(false)
/** PiP 期间动态网格模板：视频槽 display:none 后剩余两槽按原相对排布占满——
 *  视频在右槽 → 上/下槽垂直栈（隐藏纵向分隔条）；视频在上/下槽 → 剩余槽与右槽左右分栏（隐藏横向分隔条）。
 *  宽屏模式下 .player-layout 本就是 flex，这些 grid 内联属性不生效、仅靠 .pip-video-off 收起视频槽 */
const pipLayoutStyle = computed<Record<string, string> | null>(() => {
  if (!pipOn.value) return null
  // #45（2026-12-04）：触屏横屏是「左视频 + 右 sheet」两列 MQ 布局（grid-areas: video vsplit sheet），
  // 这里的三槽内联模板只有 top/bottom/right 区域名 → .m-sheet(grid-area:sheet) 匹配不到、被排进隐式轨道，
  // 显式三列仍占位 → 左侧全黑。该场景交给 CSS MQ（.player-layout.pip-on → 单列 'sheet'）处理，不输出内联样式。
  if (isLandscapePhone.value) return null
  if (slots.value.right === 'video') {
    return {
      gridTemplateColumns: 'minmax(0, 1fr)',
      gridTemplateRows: 'minmax(0, 1fr) 5px minmax(0, 1fr)',
      gridTemplateAreas: "'top' 'hsplit' 'bottom'",
    }
  }
  const leftSlot = slots.value.top === 'video' ? 'bottom' : 'top'
  return {
    gridTemplateColumns: 'minmax(0, 1fr) 5px var(--col-right, minmax(320px, 1fr))',
    gridTemplateRows: 'minmax(0, 1fr)',
    gridTemplateAreas: `'${leftSlot} vsplit right'`,
  }
})
const layoutStyle = computed(() => ({ ...layoutVars.value, ...(pipLayoutStyle.value ?? {}) }))

/* ---------- 下载菜单（F8.6 增强：文稿可去时间戳 / 导图 / 音视频） ---------- */
function downloadBlob(name: string, blob: Blob) {
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = name
  a.click()
  URL.revokeObjectURL(a.href)
}

function safeName(): string {
  return (note.value?.title || '笔记').replace(/[\\/:*?"<>|]/g, ' ').trim()
}

/** 签名 URL 里源文件的真实扩展名（文件名按真实容器命名，不再写死 .mp4/.m4a） */
function extFromUrl(url: string | null | undefined, def = 'mp4'): string {
  const m = (url ?? '').split('?')[0].match(/\.([A-Za-z0-9]{1,5})$/)
  return m ? m[1].toLowerCase() : def
}

function triggerUrl(url: string | null | undefined, name?: string) {
  if (!url) return
  const a = document.createElement('a')
  a.href = url
  if (name) a.download = name
  a.click()
}

/** 笔记 Markdown 内容与文稿 TXT 生成在 utils/downloadContent（与工作台批量下载共用同口径） */

/* ---------- 下载弹窗：预填 dlPrefs（设置→下载设置），确认后写回（下次预填/直接下载同值） ---------- */
type DocFmtSel = 'txt' | 'docx'
const dlgTxt = reactive({ visible: false, ts: false, spk: false, bi: false, fmt: 'txt' as DocFmtSel })
const dlgMd = reactive({ visible: false, keepTs: true, fmt: 'txt' as DocFmtSel })
const dlgMap = reactive({ visible: false, fmt: 'png' as 'png' | 'svg' })
const dlgVideo = reactive({ visible: false, q: 720 as import('../stores/dlPrefs').VideoQuality, fmt: 'mp4' as 'mp4' | 'mkv' | 'ts' })
/** #63：音频格式弹窗（原样/M4A/MP3/WAV；默认取设置值，确认后写回设置） */
const dlgAudio = reactive({ visible: false, fmt: 'source' as 'source' | 'm4a' | 'mp3' | 'wav' })
const dlgArticle = reactive({ visible: false, bi: false, fmt: 'txt' as DocFmtSel })
const dlgSrt = reactive({ visible: false, bi: false, fmt: 'txt' as DocFmtSel })
const pdfVisible = ref(false)
/** 多说话人才显示「保留说话人区分」选项（单说话人句首挂「说话人1」无信息量） */
const dlMultiSpk = computed(() => (note.value ? hasMultipleSpeakers(note.value.cues) : false))
/** 下载输出副语言（双语输出开关按类型独立）：开启时按「偏好语言与视频语言相同则自动翻转」确定
 *  （与导出 PDF/批量同规则）；关闭返回 null */
const secLangFor = (enabled: boolean): SubLang | null => {
  if (!enabled || !cues.value.length) return null
  return subPrefs.sec !== videoLang.value ? subPrefs.sec : subPrefs.sec === 'zh' ? 'en' : 'zh'
}
/** 句级译文 Map（副语言 lang 非空时拼整句译文）：与原文相同的句不收录（回退态无信息量）；
 *  主行恒为原文，比较基准固定 joinSentTexts(videoLang)（与 buildTranscriptTxt 输出口径一致） */
const sentSecMapFor = (lang: SubLang | null): Map<number, string> | null => {
  if (!lang) return null
  const sec = joinSentTexts(lang)
  const main = joinSentTexts(videoLang.value)
  const filtered = new Map<number, string>()
  for (const [k, v] of sec) if (v !== main.get(k)) filtered.set(k, v)
  return filtered.size ? filtered : null
}
/** 文稿 TXT 双语副语言：「文稿双语」输出开关优先，其次跟随「文稿双语」显示开关（旧习惯保留，
 *  后者沿用 transcriptSecLang 派生——与主字幕语言比较，非视频语言翻转规则） */
const txtDlSecLang = computed<SubLang | null>(() => {
  if (dlPrefs.biTxt) return secLangFor(true)
  return subPrefs.transcriptDual ? transcriptSecLang.value : null
})
/** 双语提示（弹窗提示行）：文稿 TXT 是否逐句附带译文行 */
const dlTxtDual = computed(() => !!txtDlSecLang.value)

async function doDownloadTxt(ts: boolean, spk: boolean, fmt: DocFmtSel) {
  const secMap = sentSecMapFor(txtDlSecLang.value)
  const text = buildTranscriptTxt(sentences.value, { ts, spk: spk && dlMultiSpk.value, secMap })
  const name = `${safeName()}${ts ? '-带时间戳' : ''}${secMap ? '-双语' : ''}`
  if (fmt === 'docx') {
    return downloadBlob(`${name}.docx`, await textLinesToDocxBlob(name, text))
  }
  downloadBlob(`${name}.txt`, new Blob([text], { type: 'text/plain;charset=utf-8' }))
}

async function doDownloadArticle(fmt: DocFmtSel) {
  const n = note.value
  if (!n) return
  const secMap = sentSecMapFor(secLangFor(dlPrefs.biArticle))
  const text = buildArticleTxt(n.cues, { spkHints: speakerHintsOn(), secMap, sentences: sentences.value })
  const name = `${safeName()}-文章${secMap ? '-双语' : ''}`
  if (fmt === 'docx') {
    return downloadBlob(`${name}.docx`, await textLinesToDocxBlob(name, text))
  }
  downloadBlob(`${name}.txt`, new Blob([text], { type: 'text/plain;charset=utf-8' }))
}

async function doDownloadSrt(fmt: DocFmtSel = dlPrefs.docFmt) {
  const n = note.value
  if (!n) return
  // 双语输出：「字幕双语」下载开关（副语言按视频语言自动翻转）优先；关=跟随「双语字幕」开关
  // （视频画面副字幕）。每条 cue 主行+副行两行（与画面顺序一致），译文取页面已加载的译文缓存
  // （不新增翻译调用、不等待），缺失/为空/与原文相同（回退态）的 cue 回退单语不打断；关闭=单语走后端产物
  const dlSec = dlPrefs.biSrt
    ? secLangFor(true)
    : subPrefs.dual && subPrefs.sel !== 'off'
      ? secLang.value
      : null
  // docx：cues 本地生成（buildBilingualSrt 传 null 译文=单语 SRT 文本），不依赖后端 srt 产物
  if (dlSec || fmt === 'docx') {
    if (!cues.value.length) return ElMessage.warning('字幕尚未生成')
    const text = buildBilingualSrt(cues.value, dlSec ? i18nState[dlSec] : null)
    if (fmt === 'docx') {
      return downloadBlob(`${safeName()}-字幕${dlSec ? '-双语' : ''}.docx`, await textLinesToDocxBlob(`${safeName()}-字幕${dlSec ? '（双语）' : ''}`, text))
    }
    return downloadBlob(`${safeName()}-双语.srt`, new Blob([text], { type: 'text/plain;charset=utf-8' }))
  }
  if (!n.srtUrl) return ElMessage.warning('字幕尚未生成')
  return triggerUrl(n.srtUrl)
}

async function doDownloadMd(keepTs: boolean, fmt: DocFmtSel) {
  const n = note.value
  if (!n) return
  const md = buildNoteMarkdown(n.title || '视频笔记', n.summaryMd || '', keepTs)
  if (fmt === 'docx') {
    return downloadBlob(`${safeName()}-总结.docx`, await markdownToDocxBlob(md))
  }
  downloadBlob(`${safeName()}-总结.md`, new Blob([md], { type: 'text/markdown;charset=utf-8' }))
}

async function doDownloadMap(fmt: 'png' | 'svg') {
  const n = note.value
  if (!n?.mapTree) return
  try {
    // 独立离屏重渲染，无需先切换到导图页签
    await exportMindmap(n.mapTree, fmt, safeName() || '思维导图')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败')
  }
}

function doDownloadVideo(q: number, fmt: 'mp4' | 'mkv' | 'ts') {
  const n = note.value
  if (!n?.downloadVideoUrl) return
  // downloadVideoUrl 自带 ?token= 签名（签名只覆盖任务与 scope，附加 q/fmt 不破坏鉴权）
  triggerUrl(`${n.downloadVideoUrl}&q=${q}&fmt=${fmt}`, `${safeName()}.${fmt}`)
}

function confirmTxt() {
  dlPrefs.txtTs = dlgTxt.ts
  dlPrefs.txtSpk = dlgTxt.spk
  dlPrefs.biTxt = dlgTxt.bi
  dlPrefs.docFmt = dlgTxt.fmt
  dlgTxt.visible = false
  doDownloadTxt(dlgTxt.ts, dlgTxt.spk, dlgTxt.fmt)
}

function confirmArticle() {
  dlPrefs.biArticle = dlgArticle.bi
  dlPrefs.docFmt = dlgArticle.fmt
  dlgArticle.visible = false
  doDownloadArticle(dlgArticle.fmt)
}

function confirmSrt() {
  dlPrefs.biSrt = dlgSrt.bi
  dlPrefs.docFmt = dlgSrt.fmt
  dlgSrt.visible = false
  doDownloadSrt(dlgSrt.fmt)
}

function confirmMd() {
  dlPrefs.mdKeepTs = dlgMd.keepTs
  dlPrefs.docFmt = dlgMd.fmt
  dlgMd.visible = false
  doDownloadMd(dlgMd.keepTs, dlgMd.fmt)
}

function confirmMap() {
  dlPrefs.mapFmt = dlgMap.fmt
  dlgMap.visible = false
  doDownloadMap(dlgMap.fmt)
}

function confirmVideo() {
  dlPrefs.videoQ = dlgVideo.q
  dlPrefs.videoFmt = dlgVideo.fmt
  dlgVideo.visible = false
  doDownloadVideo(dlgVideo.q, dlgVideo.fmt)
}

/** #63：按格式下载音频（source=原样 / m4a / mp3 / wav）；文件名统一「标题-音频.<ext>」 */
function doDownloadAudio(fmt: 'source' | 'm4a' | 'mp3' | 'wav') {
  const n = note.value
  if (!n?.mediaUrl) return ElMessage.warning('音频尚未生成')
  if (fmt === 'source') {
    return triggerUrl(n.mediaUrl, `${safeName()}-音频.${extFromUrl(n.mediaUrl, 'm4a')}`)
  }
  return triggerUrl(`${n.mediaUrl}&fmt=${fmt}`, `${safeName()}-音频.${fmt}`)
}
function confirmAudio() {
  dlPrefs.audioFmt = dlgAudio.fmt // 与视频清晰度/文稿选项同语义：弹窗确认即记住
  dlgAudio.visible = false
  doDownloadAudio(dlgAudio.fmt)
}

async function onDownload(cmd: string) {
  const n = note.value
  if (!n) return
  if (cmd === 'srt') {
    if (!cues.value.length && !n.srtUrl) return ElMessage.warning('字幕尚未生成')
    if (dlPrefs.confirm) {
      dlgSrt.bi = dlPrefs.biSrt
      dlgSrt.fmt = dlPrefs.docFmt
      dlgSrt.visible = true
      return
    }
    return doDownloadSrt()
  }
  if (cmd === 'txt') {
    // 下载弹窗可选：时间戳 / 说话人前缀（多说话人视频）/ 双语（与设置→下载设置同一开关）/ 文档格式
    if (!sentences.value.length) return ElMessage.warning('文稿尚未生成')
    if (dlPrefs.confirm) {
      dlgTxt.ts = dlPrefs.txtTs
      dlgTxt.spk = dlPrefs.txtSpk
      dlgTxt.bi = dlPrefs.biTxt
      dlgTxt.fmt = dlPrefs.docFmt
      dlgTxt.visible = true
      return
    }
    return doDownloadTxt(dlPrefs.txtTs, dlPrefs.txtSpk, dlPrefs.docFmt)
  }
  if (cmd === 'article') {
    // 文章 TXT：与文稿「文章」模式同款分段（多说话人=按对话轮次分段，单说话人=按句间停顿分段），
    // 无时间戳纯段落；「文章双语」开启时每段原文后跟整段译文（段后译文段，段内缺失句回退原文）
    if (!sentences.value.length) return ElMessage.warning('文稿尚未生成')
    if (dlPrefs.confirm) {
      dlgArticle.bi = dlPrefs.biArticle
      dlgArticle.fmt = dlPrefs.docFmt
      dlgArticle.visible = true
      return
    }
    return doDownloadArticle(dlPrefs.docFmt)
  }
  if (cmd === 'markdown') {
    // 下载弹窗可选：是否保留要点时间戳（默认值见设置→下载设置）/ 文档格式
    if (!(n.summaryMd || '').trim()) return ElMessage.warning('总结内容为空')
    if (dlPrefs.confirm) {
      dlgMd.keepTs = dlPrefs.mdKeepTs
      dlgMd.fmt = dlPrefs.docFmt
      dlgMd.visible = true
      return
    }
    return doDownloadMd(dlPrefs.mdKeepTs, dlPrefs.docFmt)
  }
  if (cmd === 'quick') {
    // 随记：Markdown 原文直接下载（无时间戳/文档格式选项）
    const md = (await getQuickNote(n.taskId)) || ''
    if (!md.trim()) return ElMessage.warning('随记内容为空')
    return downloadBlob(`${safeName()}-随记.md`, new Blob([md], { type: 'text/markdown;charset=utf-8' }))
  }
  if (cmd === 'audio') {
    // #63（2026-12-04）：音频格式以设置→下载设置「音频格式」为唯一口径；
    // 开着「下载时弹出选择窗口」→ 弹格式窗（默认=设置值，确认后写回设置，与视频清晰度/文稿同一套语义）。
    if (dlPrefs.confirm) {
      dlgAudio.fmt = dlPrefs.audioFmt
      dlgAudio.visible = true
      return
    }
    return doDownloadAudio(dlPrefs.audioFmt)
  }
  if (cmd === 'video') {
    // 链接任务弹窗选清晰度+容器（mkv/ts 仅换容器零质量损失）；上传/本地任务源文件即原画质，
    // 无档位/容器可选不弹窗，文件名按源文件真实扩展名
    if (!n.downloadVideoUrl) return triggerUrl(n.mediaUrl, `${safeName()}.${extFromUrl(n.mediaUrl)}`)
    if (dlPrefs.confirm) {
      dlgVideo.q = dlPrefs.videoQ
      dlgVideo.fmt = dlPrefs.videoFmt
      dlgVideo.visible = true
      return
    }
    return doDownloadVideo(dlPrefs.videoQ, dlPrefs.videoFmt)
  }
  if (cmd === 'map') {
    // 下载弹窗可选：PNG 图片 / SVG 矢量图
    if (!n.mapTree) return ElMessage.warning('思维导图尚未生成')
    if (dlPrefs.confirm) {
      dlgMap.fmt = dlPrefs.mapFmt
      dlgMap.visible = true
      return
    }
    return doDownloadMap(dlPrefs.mapFmt)
  }
  if (cmd === 'pdf') {
    // 字幕 PDF：与学习中心「导出 PDF」同款弹窗（样式/范围可调并自动记住，见设置→下载设置）
    if (!sentences.value.length) return ElMessage.warning('字幕尚未生成')
    pdfVisible.value = true
    return
  }
}

/* ---------- 数据加载 ---------- */
onMounted(async () => {
  loadLearnPrefs().then(() => applyNativeSecDefault(learnPrefs.nativeLang))
  // 提示条显隐 + 总结定位时间戳展示格式取自用户设置（设置→大模型），失败按默认（显示提示条 / 单点）处理
  getSettings()
    .then((s) => {
      regenHintOff.value = s.regenOldHintOff
      sumTsMode.value = s.summaryTsMode === 'range' ? 'range' : 'point'
      regenClearLearn.value = s.regenClearLearn
      regenClearPrompt.value = s.regenClearPrompt
      // 双语字幕关联（设置→大模型，默认开）：菜单里两个双语开关联动写透
      subPrefs.link = s.subBilingualLink !== false
    })
    .catch(() => {})
  try {
    // 素材库点卡片预取的 note 命中则直接消费（2026-11-13 起播提速：省进页后首请求等待）；未预取正常拉取
    const prefetched = takePrefetchedNote(taskId)
    note.value = prefetched ? await prefetched : await getNote(taskId)
    cues.value = note.value.cues
    document.title = `${note.value.title || '视频笔记'} · Vid2Note`
    // ★2026-12-05-14 首屏提速（用户反馈「长视频页打开会卡」）：
    // 原实现把 fillFromHistory / getTask / loadSubtitleI18n / loadIpa 全部串行 await 完才置
    // loading=false —— 用户在这几秒里只能看骨架屏，然后才一次性挂载 505 个节点（实测 8x 降速下
    // 首屏 5.7s 才进 DOM）。改为：note 到手就先放行渲染，其余请求全部后台进行。
    // 依赖关系：fillFromHistory 会写 cues（重新生成期间的旧内容回显）★保持 await，否则会先闪空；
    // 其余（任务状态轮询、学习数据、译文状态、IPA）都不影响首屏内容正确性。
    await fillFromHistory()
    if (!cues.value.length) {
      loadError.value = '该任务还没有文稿：可能仍在处理中，或转写失败'
    }
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : '加载失败'
    loading.value = false
    return
  }
  // 首屏数据就绪 → 立即放行渲染（下面这些都不阻塞显示）
  loading.value = false

  // ---- 以下均为后台补充加载（不阻塞首屏） ----
  // 打开时任务仍在处理（重新生成/首次生成）→ 接管进度轮询，完成后自动刷新为新内容
  void (async () => {
    try {
      const t = await getTask(taskId)
      if (t.status !== 'DONE' && t.status !== 'FAILED' && t.status !== 'DELETED' && !regenState.value) {
        regenState.value = { targets: [], status: t.status, progress: t.progress, detail: t.stepDetail || '处理中…' }
        pollRegen()
        regenTimer = window.setInterval(pollRegen, 3000)
      }
    } catch {
      // 状态查询失败不阻塞页面使用
    }
  })()
  loadLearnData()
  // 字幕译文缓存状态加载后，按当前主/副字幕选择自动补翻译
  void loadSubtitleI18n().then(() => ensureNeededLangs())
  // 整句 IPA（开关开启才请求；后端首访同步生成）
  void loadIpa()
})

/* ---------- 总结定位：内容总结每条要点后的时间戳（生成总结时写入）可点击跳转 ---------- */
const SUM_SEEK_KEY = 'v2n-summary-seek'
const sumSeekOn = ref(localStorage.getItem(SUM_SEEK_KEY) === '1')
watch(sumSeekOn, (v) => {
  try {
    localStorage.setItem(SUM_SEEK_KEY, v ? '1' : '0')
  } catch {
    /* ignore */
  }
})
/** 时间戳展示格式（设置→大模型：单点/时间段）——切换设置后按此就地转换显示，不需要重新生成总结 */
const sumTsMode = ref<'point' | 'range'>('point')
/** 点总结里的时间戳 → 跳到对应位置（与文稿点句同款两段式 seek：先暂停落点再按需续播） */
function onSumSeek(t: number) {
  videoPane.value?.seekTo(t, true)
}

/* ---------- 总结编辑：Markdown 就地编辑，保存后服务端本地重解析导图（秒级同步，不走 LLM） ----------
 * 编辑前的总结由后端自动快照入历史（与重新生成同机制，可在「历史版本」回看找回）；
 * 视频笔记页/导出 PDF/重新生成导图读的都是同一份产物，保存后全局生效。 */
const sumEditing = ref(false)
const sumEditText = ref('')
const sumSaving = ref(false)
/** 编辑态视图：edit=Markdown 文本域 / preview=渲染预览（与句笔记弹窗同款切换） */
const sumEditView = ref<'edit' | 'preview'>('edit')
const sumEditPreviewHtml = computed(() => (sumEditing.value ? renderMd(sumEditText.value) : ''))

function startSumEdit() {
  if (regenState.value) return
  // 没有总结也允许进入编辑（从零手写总结/笔记），保存时后端创建 summary.md
  sumEditText.value = note.value?.summaryMd || '' 
  sumEditView.value = 'edit'
  sumEditing.value = true
}

function cancelSumEdit() {
  if (sumSaving.value) return
  sumEditing.value = false
  sumEditText.value = ''
}

async function saveSumEdit() {
  if (!sumEditing.value || sumSaving.value) return
  const md = sumEditText.value
  if (!md.trim()) {
    ElMessage.warning('总结内容不能为空')
    return
  }
  sumSaving.value = true
  try {
    const res = await saveTaskSummary(taskId, md)
    note.value!.summaryMd = md
    note.value!.mapTree = res.mapTree
    sumEditing.value = false
    sumEditText.value = ''
    ElMessage.success('总结已保存，思维导图已同步更新')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败')
  } finally {
    sumSaving.value = false
  }
}

// 编辑文稿 / 编辑总结时暂停视频、退出编辑恢复（2026-11-04 真机反馈；复用暂停租约——
// 学习模式关闭/重新生成等场景把 editMode 置回 false 同样走释放；sumSaving 失败保持编辑态=租约保持）
watch(editMode, (v) => onMediaPause(v, 'transcript-edit'))
watch(sumEditing, (v) => onMediaPause(v, 'summary-edit'))

/* ---------- 历史版本（重新生成 / 总结编辑保存前自动快照）：查看 + 恢复总结/字幕 ---------- */
const histVisible = ref(false)

function onHistRestored(what: 'summary' | 'cues', restoredCues?: { s: number; e: number; t: string }[]) {
  if (what === 'cues' && restoredCues) cues.value = restoredCues
  refreshNote()
}

/* ---------- 重新生成（文稿/总结/导图）：入队 → 轮询进度 → 完成刷新笔记 ---------- */
const regenState = ref<{ targets: RegenTarget[]; status: string; progress: number; detail: string } | null>(null)
/** 重新生成文稿时清空该视频收藏/笔记（设置→常规板块，均默认开） */
const regenClearLearn = ref(true)
const regenClearPrompt = ref(true)
let regenTimer: number | null = null

function regenerating(t: RegenTarget) {
  return regenState.value?.targets.includes(t) ?? false
}

/* 重新生成确认面板：文稿/总结可换总结模板，默认选中生成该笔记所用的模板；导图按现有总结本地重解析，不走此面板 */
const regenAskVisible = ref(false)
const regenAskTarget = ref<RegenTarget>('summary')
const regenAskMessage = ref('')
const regenTemplateId = ref(0)
const regenTemplates = ref<SummaryTemplateVO[]>([])
let regenTemplatesLoaded = false

async function askRegen(target: RegenTarget) {
  if (regenState.value) return
  if (sumEditing.value) {
    ElMessage.warning('正在编辑总结，请先保存或取消后再重新生成')
    return
  }
  const hasSummary = !!note.value?.summaryMd?.trim()
  const msg =
    target === 'transcript'
      ? hasSummary
        ? '将按当前「语音识别」设置重新转写（不使用平台字幕），并基于新文稿重新生成内容总结与思维导图，现有内容会被替换。'
        : '将按当前「语音识别」设置重新转写（不使用平台字幕），现有文稿会被替换。'
      : target === 'summary'
        ? '将按当前「大模型」设置重新生成内容总结，思维导图同步更新，现有内容会被替换。'
        : '将根据当前内容总结重新生成思维导图。'
  if (target === 'mindmap') {
    try {
      await ElMessageBox.confirm(msg, '重新生成', {
        confirmButtonText: '重新生成',
        cancelButtonText: '取消',
        type: 'warning',
      })
    } catch {
      return // 用户取消
    }
    startRegen([target])
    return
  }
  regenAskMessage.value = msg
  regenAskTarget.value = target
  regenTemplateId.value = note.value?.templateId ?? 0
  regenAskVisible.value = true
  if (!regenTemplatesLoaded) {
    regenTemplatesLoaded = true
    try {
      regenTemplates.value = await listTemplates()
      // 回退：自定义模板已删（>0 不在列表）或 id 已下线（-3 精简速览，2026-12-08 移除，存量任务已迁到 0）
      const builtinKnown =
        regenTemplateId.value === 0 || regenTemplateId.value === -1 || regenTemplateId.value === -2
      if (!builtinKnown && !regenTemplates.value.some((t) => t.id === regenTemplateId.value)) {
        regenTemplateId.value = 0
      }
    } catch {
      regenTemplates.value = [] // 模板列表加载失败不阻塞重新生成
    }
  }
}

async function confirmRegen() {
  const target = regenAskTarget.value
  regenAskVisible.value = false
  // 重新生成文稿：按设置决定是否顺带清空该视频的句子收藏/笔记（有数据且开了提示时先询问）
  let clearLearn = false
  if (target === 'transcript' && regenClearLearn.value) {
    clearLearn = true
    if ((sentFavs.value.size > 0 || sentNotes.value.size > 0) && regenClearPrompt.value) {
      try {
        await ElMessageBox.confirm(
          '是否同时清空该视频的句子收藏与笔记？重新生成会重建句子边界；选择保留则会按时间就近映射到新文稿。',
          '重新生成文稿',
          { confirmButtonText: '清空并重新生成', cancelButtonText: '保留', type: 'warning' },
        )
      } catch {
        clearLearn = false // 用户选择保留：重生成后按时间戳重映射
      }
    }
  }
  startRegen([target], regenTemplateId.value, clearLearn)
}

async function startRegen(targets: RegenTarget[], templateId?: number, clearLearn?: boolean) {
  if (regenState.value) return
  try {
    await regenTask(taskId, targets, templateId, clearLearn)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '请求失败')
    return
  }
  regenState.value = { targets, status: 'PENDING', progress: 0, detail: '已加入队列，等待处理…' }
  pollRegen()
  regenTimer = window.setInterval(pollRegen, 3000)
}

async function pollRegen() {
  try {
    const t = await getTask(taskId)
    if (!regenState.value) return
    regenState.value.status = t.status
    regenState.value.progress = t.progress
    regenState.value.detail = t.stepDetail || ''
    if (t.status === 'DONE' || t.status === 'FAILED') {
      stopRegenWatch()
      const failed = t.status === 'FAILED'
      await refreshNote()
      if (failed) ElMessage.error(`重新生成失败：${t.errorMsg || '未知错误'}`)
      else ElMessage.success('重新生成完成')
      regenState.value = null
    }
  } catch {
    // 单次轮询失败（网络抖动/续期中）忽略，等下一轮
  }
}

function stopRegenWatch() {
  if (regenTimer != null) {
    window.clearInterval(regenTimer)
    regenTimer = null
  }
}

/* ---------- 词块标注按需补标（2026-11-17） ----------
 * 播放器「设置」里打开「词块标注」显示开关时，该视频还没有词块标注 → 立即入队生成（regen chunks，forceChunks 绕过
 * 设置→大模型的生成开关）；仅在切换为开的瞬间触发，页面加载/开关本来已开不打扰。非英文字幕直接提示不浪费流水线。 */
watch(
  () => learnPrefs.chunkHints,
  (v) => {
    if (v) void maybeGenChunks()
  },
)

/** 与后端 ChunkStep.isEnglish 同口径：cue 文本前 5000 字符里 ASCII 字母占非空白字符比例 >60% */
function isEnglishCues(): boolean {
  let text = ''
  for (const c of cues.value) {
    text += (c.t ?? '') + ' '
    if (text.length >= 5000) break
  }
  text = text.slice(0, 5000)
  let letters = 0
  let total = 0
  for (const ch of text) {
    if (/\s/.test(ch)) continue
    total++
    if (/[a-zA-Z]/.test(ch)) letters++
  }
  return total > 0 && letters / total > 0.6
}

async function maybeGenChunks() {
  // regen 进行中/笔记未加载/无文稿/已有标注/不可编辑（买家看平台内容）→ 不触发
  if (regenState.value || !note.value || !cues.value.length) return
  if (note.value.chunks?.chunks?.length) return
  if (!canEdit.value) return
  if (!isEnglishCues()) {
    ElMessage.info('该视频不是英文字幕，无需词块标注')
    return
  }
  startRegen(['chunks'])
}

/* ---------- 重新生成期间回显旧内容 ----------
 * regen 一触发旧产物即被删除，处理完成前 note 接口里产物为空。
 * 打开/刷新笔记时若产物缺失，用最近一次历史快照（regen 前自动存档）回填显示，
 * 新内容生成完成 refreshNote 后按原逻辑展示。 */
const showingOld = ref(false)
/** 提示条关闭：regenOldHintOff=用户设置（设置→大模型，持久化）；oldBannerClosed=本次页面内点 × 关闭 */
const regenHintOff = ref(false)
const oldBannerClosed = ref(false)

const histLatest = (list: { id: number; type: string }[], type: string) =>
  list.find((h) => h.type === type)

async function fillFromHistory() {
  if (!note.value) return
  let list: { id: number; type: string }[] = []
  try {
    list = await getTaskHistory(taskId)
  } catch {
    return // 历史接口失败按无旧内容处理
  }
  if (!list.length) return
  const need: string[] = []
  if (!cues.value.length && histLatest(list, 'cues')) need.push('cues')
  if (!note.value.summaryMd?.trim() && histLatest(list, 'summary')) need.push('summary')
  if (!note.value.mapTree && histLatest(list, 'map')) need.push('map')
  if (!note.value.vocab && histLatest(list, 'vocab')) need.push('vocab')
  if (!need.length) {
    showingOld.value = false // 产物齐全（重新生成已完成）→ 不再是旧内容展示
    return
  }
  let filled = false
  await Promise.all(
    need.map(async (type) => {
      const h = histLatest(list, type)!
      try {
        const c = await getTaskHistoryContent(taskId, h.id)
        if (type === 'cues' && c.cues?.length) {
          cues.value = c.cues
          filled = true
        } else if (type === 'summary' && c.text) {
          note.value!.summaryMd = c.text
          filled = true
        } else if (type === 'map' && c.mapTree) {
          note.value!.mapTree = c.mapTree
          filled = true
        } else if (type === 'vocab' && c.vocab) {
          note.value!.vocab = c.vocab
          filled = true
        }
      } catch {
        // 单项快照读取失败跳过
      }
    }),
  )
  showingOld.value = filled
}

async function refreshNote() {
  try {
    note.value = await getNote(taskId)
    cues.value = note.value.cues
    document.title = `${note.value.title || '视频笔记'} · Vid2Note`
    activeIdx.value = -1
    // 文稿重生成后译文缓存已被后端失效：重置本地译文并重新拉取/按需补翻
    i18nState.zh = null
    i18nState.en = null
    prevI18nBusy = { zh: false, en: false }
    await loadSubtitleI18n()
    ensureNeededLangs()
    // 重新生成成功则产物齐全（不再回填）；失败则继续用历史快照兜底显示旧内容
    await fillFromHistory()
    // 句子边界已重排（后端已按下标重映射收藏/笔记）：重拉学习数据，旧内存态会贴错句子
    loadLearnData()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '刷新笔记失败')
  }
}

/* ---------- 播放同步高亮（#29 交叠区稳定化，2026-11-20） ----------
   旧 ptr 游标按「数组序最后一个 s≤t」判定：豆包 ASR cue 端点大面积交叠（988468 实锤 401/453 条）
   且数组起点非单调，判定可在相邻句间来回（实测回跳最大 4.6s）→ 高亮与滚动目标抖动 = 长距离
   「滚过头再回正」的抖动源之一。改按「起始时间最接近 t 者」：s≤t 的 cue 里取 s 最大者（同 s 取
   数组序靠后者），t 单调递增时判定结果单调不回跳；二分基于按 (s, 原下标) 升序预排的 cue 下标表
   （cues 每次整体替换由 computed 重算，8605 条毫秒级）。 */
const cueStartOrder = computed(() => {
  const list = cues.value
  return list.map((_, i) => i).sort((a, b) => list[a].s - list[b].s || a - b)
})

/** 当前时刻的活跃 cue 下标（-1 = 播放尚未进入任何 cue） */
function activeCueIdxAt(t: number): number {
  const list = cues.value
  const order = cueStartOrder.value
  if (!order.length || list[order[0]].s > t) return -1
  let lo = 0
  let hi = order.length - 1
  while (lo < hi) {
    const mid = (lo + hi + 1) >> 1
    if (list[order[mid]].s <= t) lo = mid
    else hi = mid - 1
  }
  return order[lo]
}

/* ---------- 观看历史上报（2026-11-13）：≥15s 节流且正在播放；暂停/播完立即上报一次 ----------
   2026-11-16 观看计数埋点（管理后台数据分析）：fresh=本次会话（进播放器页）首次起播，后端 play_count+1；
   deltaSeconds=playingSince 锚点到上报时刻的净播放秒数——仅真实播放态累计（暂停沿清锚点、恢复重设，
   切后台视频轨被挂起=暂停沿同样清锚；seek 不影响墙钟口径不虚增），单次后端封顶 30s（节流 15s 双倍余量） */
let lastHistAt = 0
let playingSince: number | null = null // 起播锚点（null=暂停中）；每次上报后重置为当前时刻
let histWasPlaying = false // 起播沿检测（timeupdate 驱动，±250ms 精度足够）
let freshSent = false // 本次会话已发 fresh=true（每次进播放器页计 1 次播放）

function reportWatchNow(extra?: { fresh?: boolean }) {
  const t = videoPane.value?.currentTime()
  if (t == null || !Number.isFinite(t)) return
  let delta = 0
  if (playingSince != null) {
    delta = Math.min(30, Math.max(0, (Date.now() - playingSince) / 1000)) // 前端同口径钳 30s 双保险
    playingSince = Date.now()
  }
  reportHistory({
    taskId,
    position: t,
    duration: note.value?.duration ?? undefined,
    device: isNarrow.value ? '手机' : '桌面',
    deltaSeconds: Math.round(delta * 10) / 10,
    fresh: extra?.fresh,
  }).catch(() => {}) // 历史上报失败静默（不干扰播放）
}
function onHistTick() {
  const playing = !!videoPane.value?.isPlaying
  // 起播沿：本会话首次起播发 fresh=true（计播放次数）；会话内暂停后恢复只重设锚点不再计次
  if (playing && !histWasPlaying) {
    if (!freshSent) {
      freshSent = true
      playingSince = Date.now()
      lastHistAt = Date.now()
      reportWatchNow({ fresh: true })
    } else if (playingSince == null) {
      playingSince = Date.now()
    }
  }
  histWasPlaying = playing
  if (Date.now() - lastHistAt < 15000) return
  if (!playing) return
  lastHistAt = Date.now()
  reportWatchNow()
}
function onWatchPause() {
  // 起播前 metadata 阶段的 pause 抖动不上报（position<1s 无意义），但锚点照清（暂停期间不计时长）
  const t = videoPane.value?.currentTime() ?? 0
  if (t >= 1) reportWatchNow() // 暂停上报含最后一段净播放（锚点段）
  playingSince = null
  // 暂停期间 timeupdate 停发：起播沿检测标志在此同步落位，否则恢复播放检测不到沿、锚点不重置
  histWasPlaying = false
}
function onWatchEnded() {
  reportWatchNow() // ended 前浏览器已发 pause（锚点已清）→ 此条 delta=0，仅补齐 position/最近观看时间
}

function onTimeUpdate(t: number) {
  onHistTick()
  // seeking 期间与点击后 600ms 内屏蔽抢占（防高亮闪烁回旧位置）
  if (videoPane.value?.isSuppressing()) return
  // 听写播句（P1）：越过句尾自动暂停（听写态要停在那句写；拖走=用户换位置，取消本次登记）
  const ds = dictSent.value
  if (ds) {
    if (t >= ds.e) {
      dictSent.value = null
      videoPane.value?.pauseAll()
    } else if (t < ds.s - 1) {
      dictSent.value = null
    }
  }
  const list = cues.value
  if (!list.length) return
  let idx = activeCueIdxAt(t)
  // 单句复读：文稿高亮与视频字幕叠加钉在复读句的 cue 段内——越过句尾（及复读停顿期间）位置已指向
  // 下一句，不能让文稿/叠加字幕闪到下一句再滚回；复读句内多段字幕仍随播放逐段推进。
  // 窗口与复读循环同一口径（拖出窗口=用户换位置，高亮照常跟随，复读目标在下方 else 分支同步）。
  if (sentenceRepeat.value && repeatSentIdx.value >= 0) {
    const sent = sentences.value[repeatSentIdx.value]
    if (sent && t >= sent.s - 0.5 && t <= sent.e + 2) {
      if (idx > sent.endIdx) idx = sent.endIdx
      else if (idx < sent.startIdx) idx = sent.startIdx
    }
  }
  if (idx !== activeIdx.value) activeIdx.value = idx

  /* ---------- 语言学习：AB 循环 / 逐句复读 ---------- */
  if (ab.active && ab.a != null && ab.b != null && t >= ab.b - 0.05) {
    videoPane.value?.seekTo(ab.a, true, { quiet: true }) // 播过 B 点回到 A 点（程序化回跳不唤醒控制条）
    return
  }
  if (sentenceRepeat.value) {
    if (repeatSentIdx.value < 0) {
      // Q 开启时还没进入任何句子：播放进入句子后自动锁定当前句
      repeatSentIdx.value = currentSentenceIdx(t)
    } else {
      const sent = sentences.value[repeatSentIdx.value]
      if (sent) {
        if (t >= sent.s - 0.5 && t <= sent.e + 2) {
          if (t > sent.e + 0.05) {
            if (repeatPausing.value) return // 停顿计时中（已暂停，防御重复触发）
            // 越过句尾：设置了复读遍数时计数，满 N 遍自动下一句（末句播完停止复读）
            const n = learnPrefs.repeatCount
            const pauseMs = (learnPrefs.repeatPauseSec || 0) * 1000
            const finishLoop = () => {
              if (n > 0) {
                repeatLoops.value++
                if (repeatLoops.value >= n) {
                  repeatLoops.value = 0
                  if (repeatSentIdx.value + 1 < sentences.value.length) {
                    seekSentence(repeatSentIdx.value + 1, true) // 自动下一句（程序化，不唤醒控制条）
                  } else {
                    sentenceRepeat.value = false
                    repeatSentIdx.value = -1
                  }
                } else {
                  videoPane.value?.seekTo(sent.s, true, { quiet: true }) // 回句首再听一遍
                }
              } else {
                videoPane.value?.seekTo(sent.s, true, { quiet: true }) // 手动模式：回句首重听
              }
            }
            if (pauseMs > 0) {
              // 复读完停顿：暂停播放，N 秒后重听/下一句（程序化暂停不唤醒控制条）
              repeatPausing.value = true
              videoPane.value?.pauseAll(true)
              repeatPauseTimer = window.setTimeout(() => {
                repeatPauseTimer = undefined
                repeatPausing.value = false
                if (!sentenceRepeat.value) return
                // 停顿期间被用户接管则放弃自动重听：旧实现到期无条件 finishLoop，
                // 手动续播（空格）或拖到别处仍被拽回句首
                if (videoPane.value?.isPlaying) return
                const now = videoPane.value?.currentTime() ?? sent.s
                if (now < sent.s - 0.5 || now > sent.e + 2) return
                finishLoop()
              }, pauseMs)
            } else {
              finishLoop()
            }
          }
        } else {
          // 用户拖到别处：复读目标跟随新位置
          repeatSentIdx.value = currentSentenceIdx(t)
        }
      }
    }
  }
}

/** 全屏字幕板块（LearnPanel）点句：与主文稿 onSelect 同语义——复读开启时重钉目标句，
 *  否则停顿期/句尾越界的窗口判断会把它弹回旧复读句 */
function onPanelSeek(t: number) {
  if (sentenceRepeat.value) repeatSentIdx.value = currentSentenceIdx(t)
}

/* ---------- 点击句子跳转：乐观高亮 + 两段式 seek ---------- */
function onSelect(_cue: Cue, idx: number) {
  // 拖选文字后松手会派发 click（mousedown 时选区还没建立、mouseup 时非空）——非空选区时不跳句防误触发；
  // 下一次普通点击 mousedown 会先收起选区，跳句恢复（SentRow.onBodyClick 同款守卫兜住两侧入口）
  if ((window.getSelection()?.toString().length ?? 0) > 0) return
  activeIdx.value = idx // 乐观高亮，不等 timeupdate，杜绝文稿闪回
  if (sentenceRepeat.value) repeatSentIdx.value = sentOfCueMap.value[idx] ?? -1
  const cue = cues.value[idx]
  videoPane.value?.seekTo(cue.s, true)
}

/* ---------- 控制条上一句/下一句：跳到前/后一句（显示句）开头（B 站式） ---------- */
function onPrevCue() {
  const list = sentences.value
  if (!list.length) return
  const t = videoPane.value?.currentTime() ?? 0
  let target = 0
  for (let i = 0; i < list.length; i++) {
    if (list[i].s < t - 0.8) target = i
    else break
  }
  activeIdx.value = list[target].startIdx
  if (sentenceRepeat.value) repeatSentIdx.value = target
  videoPane.value?.seekTo(list[target].s, true)
}
function onNextCue() {
  const list = sentences.value
  if (!list.length) return
  const t = videoPane.value?.currentTime() ?? 0
  const i = list.findIndex((s) => s.s > t + 0.2)
  if (i === -1) return
  activeIdx.value = list[i].startIdx
  if (sentenceRepeat.value) repeatSentIdx.value = i
  videoPane.value?.seekTo(list[i].s, true)
}

/* ---------- 键盘操作（F8.4 + 语言学习）：空格播放/暂停，←/→ 快退/快进 5s；
 * 学习模式快捷键（Q/E/S 等）与播放控制快捷键：全部走 设置→快捷键 注册表（stores/shortcuts），
 * 按键 → 规范化绑定串 → 反查动作分发；A/D（上一句/下一句）默认绑定已随右簇重复按钮移除，可在设置里重绑 */
/** 学习模式限定动作（学习模式关闭时不响应） */
const LEARN_ONLY_ACTIONS = new Set(['sentPrev', 'sentNext', 'repeatOne', 'repeatAb', 'mask'])
/** 字幕开关关闭前的主字幕语言记忆（再按恢复） */
let subSelBeforeOff: 'zh' | 'en' | 'auto' | null = null

/** 当前播放到的句下标（句序），未进入任何句返回 -1 */
function currentSentOrder(): number {
  if (activeIdx.value < 0) return -1
  return sentOfCueMap.value[activeIdx.value] ?? -1
}

function dispatchShortcut(action: string): boolean {
  const vp = videoPane.value
  switch (action) {
    case 'playPause':
      vp?.toggle()
      return true
    case 'seekBack':
      vp?.nudge(-5)
      return true
    case 'seekForward':
      vp?.nudge(5)
      return true
    case 'fullscreen':
      vp?.toggleFullscreen()
      return true
    case 'speedCycle':
      vp?.cycleRate()
      return true
    case 'muteToggle':
      vp?.toggleMute()
      return true
    case 'pipToggle':
      void vp?.togglePip()
      return true
    case 'sentPrev':
      learnPrev()
      return true
    case 'sentNext':
      learnNext()
      return true
    case 'repeatOne':
      toggleSentenceRepeat()
      return true
    case 'repeatAb':
      toggleAb()
      return true
    case 'mask':
      toggleMask()
      return true
    case 'favCurrent':
    case 'noteCurrent':
    case 'explainCurrent': {
      const si = currentSentOrder()
      if (si < 0) {
        ElMessage.warning('请先播放到字幕句子')
        return true
      }
      if (action === 'favCurrent') onSentAction('fav', sentences.value[si].startIdx)
      else if (action === 'noteCurrent') onSentAction('note', sentences.value[si].startIdx)
      else onSentAction('explain', sentences.value[si].startIdx)
      return true
    }
    case 'subToggle': {
      if (subPrefs.sel !== 'off') {
        subSelBeforeOff = subPrefs.sel
        if (subPrefs.dual) setVideoDual(false, videoLang.value)
        subPrefs.sel = 'off'
      } else {
        subPrefs.sel = subSelBeforeOff ?? 'auto'
      }
      return true
    }
    case 'dualToggle':
      setVideoDual(!subPrefs.dual, videoLang.value)
      return true
    case 'autoscrollToggle':
      syncScroll.value = !syncScroll.value
      return true
    case 'wideMode':
      toggleWideMode()
      return true
    default:
      return false
  }
}

/** 弹窗让位（2026-11-18 #4）：任一模态弹窗打开时播放器快捷键全部停用，焦点交给弹窗 */
const playerModalOpen = computed(
  () => noteDialogVisible.value || explainVisible.value || abPanelVisible.value
    || pdfVisible.value || histVisible.value || regenAskVisible.value,
)

function onKeydown(e: KeyboardEvent) {
  const target = e.target as HTMLElement | null
  if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.isContentEditable)) {
    return
  }
  // Esc 固定语义：退出讲解选句（弹窗打开时 el-dialog 自己处理 Esc，这里不抢）
  if (e.key === 'Escape') {
    if (transPickMode.value && !explainVisible.value && !noteDialogVisible.value) {
      transPickMode.value = false
      transPicked.value = new Set()
    }
    return
  }
  // 任意弹窗（AI 讲解/句笔记/AB 面板/PDF/历史/重新生成确认）打开时焦点在弹窗，
  // 播放器快捷键一律让位（2026-11-18 #4：此前 A/B/Q/E/S、空格等会穿透弹窗继续生效）
  if (playerModalOpen.value) return
  if (isModifierKey(e)) return
  const action = actionForBinding(eventBinding(e))
  if (!action) return
  if (LEARN_ONLY_ACTIONS.has(action) && !learnMode.value) return
  if (dispatchShortcut(action)) {
    e.preventDefault()
  }
}

/** #60：发布时间格式化（视频信息页签已抽成 VideoInfoPane 组件，本函数作为 prop 传入，
 *  也与顶栏等其它位置共用同一口径） */
function fmtPublished(v: string | null | undefined): string {
  if (!v) return '—'
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return v
  const p2 = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())} ${p2(d.getHours())}:${p2(d.getMinutes())}`
}

function switchTab(name: 'info' | 'summary' | 'map' | 'quick') {
  tab.value = name
  if (name === 'map') mapActivated.value = true
}

/** ★L3（2026-12-07）：这里不再改写 colRight/rowTop——钳制只在渲染层做（colRightRender/rowTopRender）。
 *  旧实现在 resize 时把钳制后的值写进内存和 localStorage，是不可逆的：窗口放大后用户原来拖出的宽度
 *  回不来（实测 940 → 缩窗 570 落盘 → 放宽仍 570）。只更新视口尺寸供渲染计算即可。 */
function clampLayoutToViewport() {
  onViewportResize()
}

/** 学习模式设置：切到后台自动暂停（开启时记住暂停前播放态，切回恢复）；
 *  未开启时浏览器会静默暂停无声的视频轨（音频轨通常继续播）→ 返回前台由 VideoPane 按两轨实际进度对齐，
 *  音频在后台继续播时把视频追上去、两轨都停了才按「锚点 + 流逝时长」补足（等效后台连续播放） */
let hiddenWasPlaying = false
/** 本次切后台是否因「后台暂停」设置主动暂停（设置可能在后台期间被改，用离开时的判定） */
let hiddenPausedBySetting = false
function onVisChange() {
  if (document.hidden) {
    hiddenWasPlaying = videoPane.value?.noteBackgroundStart() ?? false
    if (!hiddenWasPlaying) return
    hiddenPausedBySetting = learnPrefs.pauseHidden && learnMode.value
    if (hiddenPausedBySetting) {
      videoPane.value?.pauseAll()
    }
  } else {
    if (!hiddenWasPlaying) return
    hiddenWasPlaying = false
    if (hiddenPausedBySetting) {
      hiddenPausedBySetting = false
      if (!videoPane.value?.isEnded()) videoPane.value?.playAll() // 后台期间播完的不从头重放
      return
    }
    videoPane.value?.resumeFromBackground()
  }
}

/**
 * 整页全屏（2026-12-14 用户需求）：「手机端播放器页面，下载入口左侧加一个全屏图标，点击后
 * 播放器页面全屏展示（浏览器地址栏 / 系统功能栏隐藏），全屏后图标变成退出全屏」。
 *
 * 对 `document.documentElement` 请求全屏（**整页**，不是视频面板）——用户要的是「播放器页面全屏」：
 * 视频 + 总结/字幕板块都在屏幕上，只是浏览器 UI 被隐藏、可视高度变大。
 * 图标随 `fullscreenchange` 切换（统一用播放器 `CtlIcon`：进入=`full` 四角向外 / 退出=`fullExit`
 * 四角括号向内——2026-12-14 用户从 6 个方案中选定 D，与视频控制条退出全屏同一套）；
 * 该按钮与「网页全屏」（VideoPane 的 expanded）互相独立。任何元素全屏时此按钮都显示「退出全屏」
 * （此时点它就是退出当前全屏，语义一致）。
 */
const pageFs = ref(false)
function onPageFsChange() {
  pageFs.value = document.fullscreenElement != null
}
async function togglePageFullscreen() {
  try {
    if (document.fullscreenElement) await document.exitFullscreen()
    else await document.documentElement.requestFullscreen()
  } catch {
    /* 内嵌浏览器 / 系统不允许全屏：静默失败（图标保持原状态） */
  }
}
let uninstallScopedSelectAll: (() => void) | null = null
onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('resize', clampLayoutToViewport)
  measureSumHead()
  document.addEventListener('visibilitychange', onVisChange)
  document.addEventListener('fullscreenchange', onPageFsChange) // 整页全屏按钮图标随状态切换（2026-12-14）
  uninstallScopedSelectAll = installScopedSelectAll() // Ctrl+A 按光标所在内容板块局部全选（2026-11-28）
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('resize', clampLayoutToViewport)
  sumRo?.disconnect()
  sumRo = null
  document.removeEventListener('visibilitychange', onVisChange)
  document.removeEventListener('fullscreenchange', onPageFsChange)
  uninstallScopedSelectAll?.()
  clearRepeatPause()
  stopRegenWatch()
  stopI18nPoll()
  unregisterChatContext(noteCtxProvider)
  unregisterChatSeek(noteSeekHandler)
  chatHostEl.value = null
  document.body.classList.remove('v2n-ai-ball-hide') // #19 卸载兜底（watch 不会在卸载后再触发）
})

/* ---------- 全局 AI 助手：页面上下文白名单注册（2026-11-16 一期） ----------
 * 播放器页注入 note 上下文（标题/时长/总结/文稿带【mm:ss】行前缀）：2026-11-18 #3 文稿全量注入，
 * 预算=后端档位（chatCtxBudget）扣去总结开销；超档位（3h 级）头 70%+尾 30% 并标注未注入范围。 */

const noteCtxProvider = (): ChatPageContext | null => {
  const n = note.value
  if (!n) return null
  const cues = n.cues ?? []
  const summary = (n.summaryMd || '').slice(0, 8000)
  // 文稿字符预算=上下文档位（后端 ChatConfig 按豁免档下发，chatCtxBudget）扣掉总结等字段开销；
  // 2026-11-18 #3 文稿全量注入：≤1.5h 视频全文进上下文，不再 12k 头部截断。后端仍按档位封顶兜底。
  const cap = Math.max(8000, chatCtxBudget.value - summary.length - 1200)
  const lines = cues.map((c) => `[${fmtChatTs(c.s)}] ${c.t ?? ''}`)
  const fullLen = lines.reduce((a, l) => a + l.length + 1, 0)
  let transcript: string
  if (fullLen <= cap) {
    transcript = lines.join('\n')
  } else {
    // 3h 级长视频物理装不下（988409≈30 万字符）：头 70% + 尾 30%（尾部兜住收尾结论），中间省略并标注范围
    const headCap = Math.floor(cap * 0.7)
    const tailCap = cap - headCap
    const head: string[] = []
    let used = 0
    let hi = 0
    for (; hi < lines.length; hi++) {
      if (used + lines[hi].length > headCap) break
      used += lines[hi].length + 1
      head.push(lines[hi])
    }
    const tail: string[] = []
    let usedT = 0
    let lo = lines.length
    for (; lo > hi; lo--) {
      const l = lines[lo - 1]
      if (usedT + l.length > tailCap) break
      usedT += l.length + 1
      tail.unshift(l)
    }
    const mid = hi < lo ? `…（文稿过长截断：第 ${hi + 1}~${lo} 句未注入，全篇共 ${lines.length} 句，只可引用已注入部分）…` : ''
    transcript = [...head, mid, ...tail].filter(Boolean).join('\n')
  }
  return {
    page: 'note',
    data: {
      taskId,
      title: n.title,
      durationSec: n.duration,
      cuesTotal: cues.length,
      summary,
      transcript,
    },
  }
}
const noteSeekHandler = (t: number) => videoPane.value?.seekTo(t, true)
onMounted(() => {
  registerChatContext(noteCtxProvider)
  registerChatSeek(noteSeekHandler)
})
// 真全屏时 AI 面板 teleport 进视频面板（fixed 在 top layer 外不可见，参照全屏查词 a517912）
watch(paneFullscreen, (fs) => {
  chatHostEl.value = fs ? (videoPane.value?.paneEl ?? null) : null
})
// #19（2026-11-17）：CSS 态沉浸布局（网页全屏/宽屏/手机视频全屏）中隐藏 AI 悬浮球（body 类，AiAssistant 全局样式响应）；全屏中面板已关时无再唤出入口=接受口径（退出全屏再开）
watch([paneExpanded, () => wideMode.value, () => videoFull.value], ([exp, wide, vfull]) => {
  document.body.classList.toggle('v2n-ai-ball-hide', !!(exp || wide || vfull))
})
</script>

<template>
  <div class="player-page v2n-no-select">
    <div class="player-topbar">
      <el-button text :icon="Back" @click="backToWorkbench">{{ backLabel }}</el-button>
      <div class="player-title" :title="note?.title || '视频笔记'">{{ note?.title || '视频笔记' }}</div>
      <div style="flex: 1" />
      <!-- 会员到期倒计时（2026-11-16 续费预警前置）：≤30 天显示，点击跳兑换页；买家隐藏（管理件巡检） -->
      <el-button v-if="!layoutEditMode" text size="small" class="desktop-only" @click="resetLayout">重置布局</el-button>
      <!-- 默认布局编辑模式（2026-12-05-10）：拖抓手换槽位、拖分隔条调宽高，确认后保存为默认 -->
      <template v-if="layoutEditMode">
        <el-button size="small" @click="resetToDefaultInEdit">恢复当前默认</el-button>
        <el-button size="small" @click="cancelLayoutEdit">取消</el-button>
        <el-button size="small" type="primary" @click="saveLayoutAsDefault">保存为默认</el-button>
      </template>
      <!-- 学习模式/同步滚动已移出顶栏（2026-11-15 用户需求）：学习模式=视频控制条常驻学士帽按钮，
           同步滚动=控制条「设置」弹层行——顶栏只留布局/主题/下载 -->
      <ThemeToggle />
      <el-dropdown v-if="!auth.isBuyer" @command="onDownload">
        <el-button size="small" type="primary" plain :icon="Download">
          <span class="dl-text">下载</span>
          <el-icon class="dl-arrow"><ArrowDown /></el-icon>
        </el-button>
        <template #dropdown>
          <el-dropdown-menu>
            <!-- 括号说明收进悬停 title（2026-11-05 用户反馈：菜单项太啰嗦）；下载时弹窗选项见设置→下载设置 -->
            <el-dropdown-item command="txt" title="下载时可选时间戳 / 说话人区分 / 双语（逐句附译文行）">文稿 TXT</el-dropdown-item>
            <el-dropdown-item command="article" title="与文稿「文章」模式同款分段排版（无时间戳）；下载时可勾双语（段后译文段）">文章 TXT</el-dropdown-item>
            <el-dropdown-item command="srt" divided title="下载时可勾双语（逐句原文+译文两行）">字幕 SRT</el-dropdown-item>
            <el-dropdown-item command="markdown" title="下载时可选是否保留要点时间戳">总结</el-dropdown-item>

            <el-dropdown-item command="quick" title="下载随手笔记 Markdown 原文">随记</el-dropdown-item>
            <el-dropdown-item command="audio" title="当前音轨；格式（m4a/mp3）见设置→下载设置">音频</el-dropdown-item>
            <el-dropdown-item command="video" :disabled="!note?.downloadVideoUrl && !note?.mediaUrl" title="在线解析合流下载；清晰度/容器（mp4/mkv/ts）下载时可选（上传/本地视频固定原画质）">视频</el-dropdown-item>
            <el-dropdown-item command="map" divided :disabled="!note?.mapTree" title="下载时可选 PNG 图片或 SVG 矢量图">思维导图</el-dropdown-item>
            <el-dropdown-item command="pdf" title="字幕学习手册 PDF（A4 分页，样式/范围可调并自动记住）">字幕 PDF</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>

    <!-- 重新生成期间（或上次失败后）：旧产物已删、新内容未出，当前展示的是历史快照的旧内容；
         可在设置→大模型板块永久关闭，或点 × 本次页面内关闭 -->
    <div v-if="note && showingOld && !regenHintOff && !oldBannerClosed" class="old-banner">
      <el-icon><Clock /></el-icon>
      <span class="old-banner-text">当前显示的是重新生成前的旧内容，重新生成完成后自动替换为新内容</span>
      <el-icon class="old-banner-close" title="关闭提示" @click="oldBannerClosed = true"><Close /></el-icon>
    </div>

    <div v-if="loading" class="player-loading">
      <el-skeleton style="width: 100%" :rows="10" animated />
    </div>


    <div v-else-if="loadError" class="player-loading">
      <el-empty :description="loadError">
        <el-button type="primary" @click="backToWorkbench">返回{{ backLabel }}</el-button>
      </el-empty>
    </div>

    <div
      v-else-if="note"
      ref="layoutEl"
      class="player-layout"
      :class="{ 'wide-mode': wideMode, 'video-full': videoFull, 'vf-dragging': vfDragging, 'pip-on': pipOn, 'wide-video-rows': wideVideoRows }"
      :style="layoutStyle"
    >
      <!-- 上排槽位：默认视频。面板顶部抓手可拖动与其他槽位交换位置；
           手机端（需求5）：视频上方无导航栏（topbar 隐藏），全屏态上滑还原手势在此容器上 -->
      <section
        ref="panelVideoEl"
        class="pane-slot slot-top"
        :class="[slots.top === 'video' ? 'panel-video' : slots.top === 'summary' ? 'panel-summary' : 'panel-transcript', { 'drag-over': isDropTarget('top'), 'pip-video-off': pipOn && slots.top === 'video' }]"
        :style="[topVideoMaxH ? { '--video-max-h': topVideoMaxH } : undefined, slots.top === 'video' ? vfPaneStyle : undefined]"
        @dragover.prevent="dropTarget = 'top'"
        @dragleave="dropTarget === 'top' && (dropTarget = null)"
        @drop.prevent="onDropTo('top')"
        @touchstart="onVfUpStart"
        @touchmove="onVfUpMove"
        @touchend="onVfUpEnd"
        @touchcancel="onVfUpEnd"
      >
        <div class="slot-grip" draggable="true" @dragstart="onDragStart('top', $event)" @dragend="onDragEnd">
          <span class="grip-dots">⠿</span>{{ panelLabels[slots.top] }}
        </div>
        <div class="slot-body">
          <VideoPane
            v-if="slots.top === 'video'"
            ref="videoPane"
            :src="mediaUrl"
            :stream-video-src="note.streamVideoUrl"
            :poster="note.coverFileUrl ?? note.coverUrl"
            :expected-duration="note.duration"
            :subtitle="subMainText"
            :subtitle-sec="subSecText"
            :video-lang="videoLang"
            :caps="langCaps"
            :sub-translating="subTranslating"
            :wide="wideMode"
            :learn-mode="learnMode"
            :learn-state="{ repeat: sentenceRepeat, abActive: ab.active, maskOn }"
            :repeat-sent-idx="sentenceRepeat ? repeatSentIdx : -1"
            :mask-on="maskOn"
            :mask-key="taskId"
            :ab-start="ab.a"
            :ab-end="ab.b"
            @timeupdate="onTimeUpdate"
            @seek="onPanelSeek"
            :page-title="note?.title || '视频笔记'"
            :video-full="videoFull"
            v-model:sync-scroll="syncScroll"
            @back="onVcBack"
            @learnmode="learnMode = !learnMode"
            @pause="onWatchPause"
            @ended="onWatchEnded"
            @prev="onPrevCue"
            @next="onNextCue"
            @lookup="onLookup"
            @learnrepeat="toggleSentenceRepeat"
            @learnab="toggleAb"
            @learnabpanel="openAbPanel"
            @learnabclear="clearAbRange"
            @learnmask="toggleMask"
            @update:wide="onWide"
            :task-id="taskId"
            :cues="cues"
            :sent-notes="sentNotes"
            :sent-favs="sentFavs"
            :learn-active="learnActiveInfo"
            :panel-sec-texts="sentSecMap"
            :panel-main-texts="sentMainMap"
            :panel-ipa-texts="sentIpaMap"
            :panel-cloze="clozeOn"
            :panel-vocab-freq="vocabFreqMap"
            :panel-chunk-items="sentChunkMap"
            @dict-play="onDictPlay"
            @sentaction="onOverlayAction"
            @cues="(c: Cue[]) => (cues = c)"
            @mediapause="onMediaPause"
            @notesaved="onNoteSaved"
            @favtoggled="onFavToggled"
            @pip="pipOn = $event"
            @edittranslation="onEditTranslation"
          />
          <div v-else-if="slots.top === 'summary'" :ref="setSumPanelRef" class="tabs-panel" :class="`sum-head-${sumHeadMode}`">
            <div class="tabs-regen">
              <span v-if="!(tab === 'summary' && note.summaryMd)" class="tabs-regen-spacer" />
              <label
                v-if="tab === 'summary' && note.summaryMd"
                class="sum-loc"
                title="总结定位：开启后每条总结要点后显示时间戳，点击时间戳跳转到视频对应位置（时间戳由生成总结时写入，旧总结点「重新生成」后才有）"
              >
                <el-switch v-model="sumSeekOn" size="small" />
                <span>总结定位</span>
              </label>
              <span v-if="regenState" class="regen-chip">
                <el-icon class="is-loading"><Loading /></el-icon>{{ regenState.detail || '处理中…' }}
              </span>
              <template v-else-if="sumEditing && tab === 'summary'">
                <el-button text size="small" :icon="EditPen" :type="sumEditView === 'edit' ? 'primary' : undefined" title="编辑 Markdown" @click="sumEditView = 'edit'">编辑</el-button>
                <el-button text size="small" :icon="View" :type="sumEditView === 'preview' ? 'primary' : undefined" title="预览渲染效果" @click="sumEditView = 'preview'">预览</el-button>
                <el-button text size="small" :icon="Close" :disabled="sumSaving" title="取消编辑" @click="cancelSumEdit">取消</el-button>
                <el-button text size="small" type="primary" :icon="Check" :loading="sumSaving" title="保存（Ctrl+Enter）" @click="saveSumEdit">保存</el-button>
              </template>
              <template v-else-if="tab === 'quick'">
                <span v-if="quickLoading" class="regen-chip">加载中…</span>
                <template v-else-if="quickEditing || quickView === 'edit'">
                  <el-button text size="small" :icon="EditPen" :type="quickView === 'edit' ? 'primary' : undefined" title="编辑随记（Markdown）" @click="quickSetView('edit')">编辑</el-button>
                  <el-button text size="small" :icon="View" :type="quickView === 'preview' ? 'primary' : undefined" title="预览随记" @click="quickSetView('preview')">预览</el-button>
                  <el-button text size="small" :icon="Close" :disabled="quickSaving" title="取消编辑（恢复已保存内容）" @click="quickCancelEdit">取消</el-button>
                  <el-button text size="small" type="primary" :icon="Check" :loading="quickSaving" title="保存随记（Ctrl+Enter）" @click="quickSave">保存</el-button>
                </template>
                <el-button v-else text size="small" :icon="EditPen" title="编辑随记" @click="quickStartEdit">编辑</el-button>
              </template>
              <template v-else>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  :icon="Clock"
                  :disabled="!!regenState"
                  title="历史版本：重构与编辑保存前的自动快照，可查看并恢复"
                  @click="histVisible = true"
                >历史</el-button>
                <el-button
                  v-if="canEdit && tab === 'summary'"
                  text
                  size="small"
                  :icon="EditPen"
                  title="编辑总结 Markdown（没有总结也可以从零手写），保存后思维导图自动同步"
                  @click="startSumEdit"
                >编辑</el-button>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  :icon="RefreshRight"
                  :disabled="!!regenState"
                  @click="askRegen(tab === 'map' ? 'mindmap' : 'summary')"
                >重构</el-button>
                <template v-if="tab === 'map'">
                  <el-button text size="small" :icon="RefreshLeft" title="恢复初始展开状态与视口位置" @click="mapPane?.resetView()">重置</el-button>
                  <el-button text size="small" :icon="Monitor" @click="mapPane?.toggleExpanded()">{{ mapPane?.expanded ? '退出' : '全网页' }}</el-button>
                  <el-button text size="small" :icon="FullScreen" title="全屏" @click="mapPane?.toggleFullscreen()">全屏</el-button>
                </template>
              </template>
            </div>
            <el-tabs v-model="tab" @tab-change="(n: string | number) => switchTab(n as 'info' | 'summary' | 'map')">
              <!-- #60（2026-12-04）：简介（全名称/作者/发布时间/订阅/简介）；排在内容总结左侧 -->
              <el-tab-pane label="简介" name="info">
                <VideoInfoPane :note="note" :fmt-published="fmtPublished" />
              </el-tab-pane>
              <el-tab-pane label="总结" name="summary">
                <div class="tab-scroll" data-select-scope>
                  <template v-if="sumEditing">
                    <el-input
                      v-if="sumEditView === 'edit'"
                      v-model="sumEditText"
                      class="sum-edit"
                      type="textarea"
                      :autosize="{ minRows: 12, maxRows: 32 }"
                      placeholder="以 Markdown 编辑总结（## 标题、- 列表），保存后思维导图自动同步"
                      @keydown.ctrl.enter.prevent="saveSumEdit"
                      @keydown.esc.prevent="cancelSumEdit"
                    />
                    <div v-else class="summary-prose sum-edit-preview" v-html="sumEditPreviewHtml" />
                  </template>
                  <SummaryPane v-else-if="note.summaryMd" :md="note.summaryMd" :seek-on="sumSeekOn" :ts-mode="sumTsMode" @seek="onSumSeek" />
                  <el-empty
                    v-else
                    description="未生成总结。可以自己动手写一份，或在「设置 → 大模型」配置 API Key 后生成。"
                    :image-size="80"
                  >
                    <el-button v-if="canEdit" :disabled="!!regenState" @click="startSumEdit">自己写总结</el-button>
                    <el-button v-if="canEdit && cues.length" type="primary" :disabled="!!regenState" @click="startRegen(['summary'])">生成总结</el-button>
                  </el-empty>
                </div>
              </el-tab-pane>
              <el-tab-pane label="导图" name="map">
                <div class="tab-scroll map-scroll" data-select-scope>
                  <MindmapPane v-if="mapActivated" ref="mapPane" :tree="note.mapTree" />
                  <span v-else class="muted">加载中…</span>
                </div>
              </el-tab-pane>
              <el-tab-pane label="随记" name="quick">
                <div class="tab-scroll quick-scroll" data-select-scope>
                  <QuickNotePane :task-id="note.taskId" />
                </div>
              </el-tab-pane>
            </el-tabs>
          </div>
          <div v-else class="transcript-panel">
            <div class="transcript-header">
              <span>文稿</span>
              <div class="transcript-tools">
                <span v-if="regenerating('transcript')" class="regen-chip">
                  <el-icon class="is-loading"><Loading /></el-icon>{{ regenState?.detail || '处理中…' }}
                </span>
                <el-radio-group v-model="transcriptMode" size="small" class="mode-toggle" title="切换文稿显示模式">
                  <el-radio-button value="subtitle">字幕</el-radio-button>
                  <el-radio-button value="article">文章</el-radio-button>
                </el-radio-group>
                <div
                  class="dual-toggle"
                  title="文稿与全屏字幕板块显示双语副字幕行；与视频画面字幕是否联动由 设置→大模型「双语字幕关联」决定"
                  @click="onDualToggleClick($event)"
                >
                  <span>双语</span>
                  <el-switch
                    size="small"
                    :model-value="subPrefs.transcriptDual"
                    @change="(v: string | number | boolean) => setTranscriptDual(!!v)"
                  />
                </div>
                <el-button
                  v-if="canEdit && !learnMode"
                  text
                  size="small"
                  class="regen-btn"
                  :type="editMode ? 'primary' : 'default'"
                  :icon="editMode ? Check : EditPen"
                  @click="editMode = !editMode"
                >{{ editMode ? '退出编辑' : '编辑' }}</el-button>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  class="regen-btn"
                  :icon="RefreshRight"
                  :disabled="!!regenState"
                  @click="askRegen('transcript')"
                >重构</el-button>
              </div>
            </div>
            <!-- 学习功能栏（与全屏字幕板块同款）：自动滚动/已收藏句/讲解/词汇/编辑 -->
            <div v-if="learnMode" class="learn-tools-row">
              <LearnTools
                :auto-scroll="syncScroll"
                :view="transView"
                :edit-mode="editMode"
                :caps="langCaps"
                :pick-mode="transPickMode"
                :pick-count="transPicked.size"
                @toggle-auto="syncScroll = !syncScroll"
                @view="onToolView"
                @explain="onToolExplain"
                @edit="onToolEdit"
                @pick-exit="exitTransPick"
                :cloze="clozeOn"
                @toggle-cloze="subPrefs.cloze = !subPrefs.cloze"
              />
            </div>
            <TranscriptPane
              :cues="cues"
              :sentences="sentences"
              :active-idx="activeIdx"
              :sync-scroll="syncScroll"
              :mode="transcriptMode"
              :learn-mode="learnMode"
              :favs="sentFavs"
              :notes="sentNotes"
              :edit-mode="editMode"
              :view="transView"
              :vocab-words="vocabWords"
              :task-id="taskId"
              :sec-texts="sentSecMap"
              :main-texts="sentMainMap"
              :ipa-texts="sentIpaMap"
              :cloze="clozeOn"
              :vocab-freq="vocabFreqMap"
              :chunk-items="sentChunkMap"
              @dict-play="onDictPlay"
              :video-lang="videoLang"
              :main-lang="mainLang"
              :sec-lang="transcriptSecLang"
              :pick-mode="transPickMode"
              :picked="transPicked"
              @select="onSelect"
              @lookup="onLookup"
              @action="onSentAction"
              @edit-sentence="onEditSentence"
              @edit-translation="onEditTranslation"
              @gen-vocab="genVocab"
              @pick="onTransPick"
              @mediapause="onMediaPause"
            />
          </div>
        </div>
      </section>

      <!-- 横版视频在上排时上排是内容高（.wide-video-rows），拖高只会产生空白、拖矮只是裁切画面，
           该维度没有调节价值 → 隐藏这条分隔条（竖版仍显示）。 -->
      <div
        v-if="!wideVideoRows"
        class="splitter split-h"
        :class="{ 'pip-off': pipOn && slots.right !== 'video' }"
        title="拖动调整上排高度"
        @pointerdown="startH"
      />

      <!-- 手机端（≤768 纵向）：总结/导图与文稿左右滑动切换（每屏只显示一个板块，视频固定在上方）；
           桌面/横屏/宽屏下 .m-swipe/.m-track/.m-slide 均 display:contents，不影响原有 grid 布局 -->
      <!-- sheet（需求5 二轮 2026-11-13）：页签条+滑动板块包一层做进出场动画——
           下拖进竖屏全屏时卡片向下滑出（leave），全屏态上滑/⌄ 还原时卡片从底部滑入（enter）；
           桌面 .m-sheet display:contents 不参与布局。动画结束即摘 transform（不给 swipe 轨道留恒定矩阵，防劫持板块内 fixed 元素） -->
      <Transition name="sheet">
        <div v-show="!videoFull" class="m-sheet">
      <!-- sheet 头：字幕|总结 页签 + 下拖全屏手势起点 + 手机端下载入口（顶栏手机端移除后的落点）；
           下拖跟手进竖屏全屏，tap（位移<8）不拦截，页签点击/下载下拉照常 -->
      <div
        class="m-sheet-tabs"
        @touchstart="onVfDragStart"
        @touchmove="onVfDragMove"
        @touchend="onVfDragEnd"
        @touchcancel="onVfDragEnd"
      >
        <button class="m-tab" :class="{ on: mSlide === 0 }" @click="setMSlide(0)">{{ mTabLabel(0) }}</button>
        <button class="m-tab" :class="{ on: mSlide === 1 }" @click="setMSlide(1)">{{ mTabLabel(1) }}</button>
        <div class="m-tab-spacer" />
        <!-- 2026-12-14 用户需求：下载入口左侧加整页全屏按钮（全屏后浏览器地址栏/功能栏隐藏），图标随状态切换 -->
        <el-button
          class="m-tabs-fs"
          size="small"
          type="primary"
          plain
          :title="pageFs ? '退出全屏' : '全屏'"
          @click="togglePageFullscreen"
        >
          <!-- 与视频控制条同一套 CtlIcon（进入 full / 退出 fullExit），不再用 Element Plus 的 ScaleToOriginal -->
          <CtlIcon :name="pageFs ? 'fullExit' : 'full'" size="1.15em" />
        </el-button>
        <el-dropdown class="m-tabs-dl" trigger="click" @command="onDownload">
          <el-button size="small" type="primary" plain :icon="Download" title="下载" />
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="txt" title="下载时可选时间戳 / 说话人区分 / 双语（逐句附译文行）">文稿 TXT</el-dropdown-item>
              <el-dropdown-item command="article" title="与文稿「文章」模式同款分段排版（无时间戳）；下载时可勾双语（段后译文段）">文章 TXT</el-dropdown-item>
              <el-dropdown-item command="srt" divided title="下载时可勾双语（逐句原文+译文两行）">字幕 SRT</el-dropdown-item>
              <el-dropdown-item command="markdown" title="下载时可选是否保留要点时间戳">总结</el-dropdown-item>

              <el-dropdown-item command="quick" title="下载随手笔记 Markdown 原文">随记</el-dropdown-item>
              <el-dropdown-item command="audio" title="当前音轨；格式（m4a/mp3）见设置→下载设置">音频</el-dropdown-item>
              <el-dropdown-item command="video" :disabled="!note?.downloadVideoUrl && !note?.mediaUrl" title="在线解析合流下载；清晰度/容器（mp4/mkv/ts）下载时可选（上传/本地视频固定原画质）">视频</el-dropdown-item>
              <el-dropdown-item command="map" divided :disabled="!note?.mapTree" title="下载时可选 PNG 图片或 SVG 矢量图">思维导图</el-dropdown-item>
              <el-dropdown-item command="pdf" title="字幕学习手册 PDF（A4 分页，样式/范围可调并自动记住）">字幕 PDF</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
      <div class="m-swipe" ref="mSwipeEl" @touchstart="onMSwipeStart" @touchmove="onMSwipeMove" @touchend="onMSwipeEnd" @touchcancel="onMSwipeEnd">
        <div class="m-track">
          <div class="m-slide">
      <!-- 下排槽位：默认总结/导图 -->
      <section
        class="pane-slot slot-bottom"
        :class="[slots.bottom === 'video' ? 'panel-video' : slots.bottom === 'summary' ? 'panel-summary' : 'panel-transcript', { 'drag-over': isDropTarget('bottom'), 'pip-video-off': pipOn && slots.bottom === 'video' }]"
        @dragover.prevent="dropTarget = 'bottom'"
        @dragleave="dropTarget === 'bottom' && (dropTarget = null)"
        @drop.prevent="onDropTo('bottom')"
      >
        <div class="slot-grip" draggable="true" @dragstart="onDragStart('bottom', $event)" @dragend="onDragEnd">
          <span class="grip-dots">⠿</span>{{ panelLabels[slots.bottom] }}
        </div>
        <div class="slot-body">
          <VideoPane
            v-if="slots.bottom === 'video'"
            ref="videoPane"
            :src="mediaUrl"
            :stream-video-src="note.streamVideoUrl"
            :poster="note.coverFileUrl ?? note.coverUrl"
            :expected-duration="note.duration"
            :subtitle="subMainText"
            :subtitle-sec="subSecText"
            :video-lang="videoLang"
            :caps="langCaps"
            :sub-translating="subTranslating"
            :wide="wideMode"
            :learn-mode="learnMode"
            :learn-state="{ repeat: sentenceRepeat, abActive: ab.active, maskOn }"
            :repeat-sent-idx="sentenceRepeat ? repeatSentIdx : -1"
            :mask-on="maskOn"
            :mask-key="taskId"
            :ab-start="ab.a"
            :ab-end="ab.b"
            @timeupdate="onTimeUpdate"
            @seek="onPanelSeek"
            :page-title="note?.title || '视频笔记'"
            :video-full="videoFull"
            v-model:sync-scroll="syncScroll"
            @back="onVcBack"
            @learnmode="learnMode = !learnMode"
            @pause="onWatchPause"
            @ended="onWatchEnded"
            @prev="onPrevCue"
            @next="onNextCue"
            @lookup="onLookup"
            @learnrepeat="toggleSentenceRepeat"
            @learnab="toggleAb"
            @learnabpanel="openAbPanel"
            @learnabclear="clearAbRange"
            @learnmask="toggleMask"
            @update:wide="onWide"
            :task-id="taskId"
            :cues="cues"
            :sent-notes="sentNotes"
            :sent-favs="sentFavs"
            :learn-active="learnActiveInfo"
            :panel-sec-texts="sentSecMap"
            :panel-main-texts="sentMainMap"
            :panel-ipa-texts="sentIpaMap"
            :panel-cloze="clozeOn"
            :panel-vocab-freq="vocabFreqMap"
            :panel-chunk-items="sentChunkMap"
            @dict-play="onDictPlay"
            @sentaction="onOverlayAction"
            @cues="(c: Cue[]) => (cues = c)"
            @mediapause="onMediaPause"
            @notesaved="onNoteSaved"
            @favtoggled="onFavToggled"
            @pip="pipOn = $event"
            @edittranslation="onEditTranslation"
          />
          <div v-else-if="slots.bottom === 'summary'" :ref="setSumPanelRef" class="tabs-panel" :class="`sum-head-${sumHeadMode}`">
            <div class="tabs-regen">
              <span v-if="!(tab === 'summary' && note.summaryMd)" class="tabs-regen-spacer" />
              <label
                v-if="tab === 'summary' && note.summaryMd"
                class="sum-loc"
                title="总结定位：开启后每条总结要点后显示时间戳，点击时间戳跳转到视频对应位置（时间戳由生成总结时写入，旧总结点「重新生成」后才有）"
              >
                <el-switch v-model="sumSeekOn" size="small" />
                <span>总结定位</span>
              </label>
              <span v-if="regenState" class="regen-chip">
                <el-icon class="is-loading"><Loading /></el-icon>{{ regenState.detail || '处理中…' }}
              </span>
              <template v-else-if="sumEditing && tab === 'summary'">
                <el-button text size="small" :icon="EditPen" :type="sumEditView === 'edit' ? 'primary' : undefined" title="编辑 Markdown" @click="sumEditView = 'edit'">编辑</el-button>
                <el-button text size="small" :icon="View" :type="sumEditView === 'preview' ? 'primary' : undefined" title="预览渲染效果" @click="sumEditView = 'preview'">预览</el-button>
                <el-button text size="small" :icon="Close" :disabled="sumSaving" title="取消编辑" @click="cancelSumEdit">取消</el-button>
                <el-button text size="small" type="primary" :icon="Check" :loading="sumSaving" title="保存（Ctrl+Enter）" @click="saveSumEdit">保存</el-button>
              </template>
              <template v-else-if="tab === 'quick'">
                <span v-if="quickLoading" class="regen-chip">加载中…</span>
                <template v-else-if="quickEditing || quickView === 'edit'">
                  <el-button text size="small" :icon="EditPen" :type="quickView === 'edit' ? 'primary' : undefined" title="编辑随记（Markdown）" @click="quickSetView('edit')">编辑</el-button>
                  <el-button text size="small" :icon="View" :type="quickView === 'preview' ? 'primary' : undefined" title="预览随记" @click="quickSetView('preview')">预览</el-button>
                  <el-button text size="small" :icon="Close" :disabled="quickSaving" title="取消编辑（恢复已保存内容）" @click="quickCancelEdit">取消</el-button>
                  <el-button text size="small" type="primary" :icon="Check" :loading="quickSaving" title="保存随记（Ctrl+Enter）" @click="quickSave">保存</el-button>
                </template>
                <el-button v-else text size="small" :icon="EditPen" title="编辑随记" @click="quickStartEdit">编辑</el-button>
              </template>
              <template v-else>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  :icon="Clock"
                  :disabled="!!regenState"
                  title="历史版本：重构与编辑保存前的自动快照，可查看并恢复"
                  @click="histVisible = true"
                >历史</el-button>
                <el-button
                  v-if="canEdit && tab === 'summary'"
                  text
                  size="small"
                  :icon="EditPen"
                  title="编辑总结 Markdown（没有总结也可以从零手写），保存后思维导图自动同步"
                  @click="startSumEdit"
                >编辑</el-button>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  :icon="RefreshRight"
                  :disabled="!!regenState"
                  @click="askRegen(tab === 'map' ? 'mindmap' : 'summary')"
                >重构</el-button>
                <template v-if="tab === 'map'">
                  <el-button text size="small" :icon="RefreshLeft" title="恢复初始展开状态与视口位置" @click="mapPane?.resetView()">重置</el-button>
                  <el-button text size="small" :icon="Monitor" @click="mapPane?.toggleExpanded()">{{ mapPane?.expanded ? '退出' : '全网页' }}</el-button>
                  <el-button text size="small" :icon="FullScreen" title="全屏" @click="mapPane?.toggleFullscreen()">全屏</el-button>
                </template>
              </template>
            </div>
            <el-tabs v-model="tab" @tab-change="(n: string | number) => switchTab(n as 'info' | 'summary' | 'map')">
              <!-- #60（2026-12-04）：简介（全名称/作者/发布时间/订阅/简介）；排在内容总结左侧 -->
              <el-tab-pane label="简介" name="info">
                <VideoInfoPane :note="note" :fmt-published="fmtPublished" />
              </el-tab-pane>
              <el-tab-pane label="总结" name="summary">
                <div class="tab-scroll" data-select-scope>
                  <template v-if="sumEditing">
                    <el-input
                      v-if="sumEditView === 'edit'"
                      v-model="sumEditText"
                      class="sum-edit"
                      type="textarea"
                      :autosize="{ minRows: 12, maxRows: 32 }"
                      placeholder="以 Markdown 编辑总结（## 标题、- 列表），保存后思维导图自动同步"
                      @keydown.ctrl.enter.prevent="saveSumEdit"
                      @keydown.esc.prevent="cancelSumEdit"
                    />
                    <div v-else class="summary-prose sum-edit-preview" v-html="sumEditPreviewHtml" />
                  </template>
                  <SummaryPane v-else-if="note.summaryMd" :md="note.summaryMd" :seek-on="sumSeekOn" :ts-mode="sumTsMode" @seek="onSumSeek" />
                  <el-empty
                    v-else
                    description="未生成总结。可以自己动手写一份，或在「设置 → 大模型」配置 API Key 后生成。"
                    :image-size="80"
                  >
                    <el-button v-if="canEdit" :disabled="!!regenState" @click="startSumEdit">自己写总结</el-button>
                    <el-button v-if="canEdit && cues.length" type="primary" :disabled="!!regenState" @click="startRegen(['summary'])">生成总结</el-button>
                  </el-empty>
                </div>
              </el-tab-pane>
              <el-tab-pane label="导图" name="map">
                <div class="tab-scroll map-scroll" data-select-scope>
                  <MindmapPane v-if="mapActivated" ref="mapPane" :tree="note.mapTree" />
                  <span v-else class="muted">加载中…</span>
                </div>
              </el-tab-pane>
              <el-tab-pane label="随记" name="quick">
                <div class="tab-scroll quick-scroll" data-select-scope>
                  <QuickNotePane :task-id="note.taskId" />
                </div>
              </el-tab-pane>
            </el-tabs>
          </div>
          <div v-else class="transcript-panel">
            <div class="transcript-header">
              <span>文稿</span>
              <div class="transcript-tools">
                <span v-if="regenerating('transcript')" class="regen-chip">
                  <el-icon class="is-loading"><Loading /></el-icon>{{ regenState?.detail || '处理中…' }}
                </span>
                <el-radio-group v-model="transcriptMode" size="small" class="mode-toggle" title="切换文稿显示模式">
                  <el-radio-button value="subtitle">字幕</el-radio-button>
                  <el-radio-button value="article">文章</el-radio-button>
                </el-radio-group>
                <div
                  class="dual-toggle"
                  title="文稿与全屏字幕板块显示双语副字幕行；与视频画面字幕是否联动由 设置→大模型「双语字幕关联」决定"
                  @click="onDualToggleClick($event)"
                >
                  <span>双语</span>
                  <el-switch
                    size="small"
                    :model-value="subPrefs.transcriptDual"
                    @change="(v: string | number | boolean) => setTranscriptDual(!!v)"
                  />
                </div>
                <el-button
                  v-if="canEdit && !learnMode"
                  text
                  size="small"
                  class="regen-btn"
                  :type="editMode ? 'primary' : 'default'"
                  :icon="editMode ? Check : EditPen"
                  @click="editMode = !editMode"
                >{{ editMode ? '退出编辑' : '编辑' }}</el-button>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  class="regen-btn"
                  :icon="RefreshRight"
                  :disabled="!!regenState"
                  @click="askRegen('transcript')"
                >重构</el-button>
              </div>
            </div>
            <!-- 学习功能栏（与全屏字幕板块同款）：自动滚动/已收藏句/讲解/词汇/编辑 -->
            <div v-if="learnMode" class="learn-tools-row">
              <LearnTools
                :auto-scroll="syncScroll"
                :view="transView"
                :edit-mode="editMode"
                :caps="langCaps"
                :pick-mode="transPickMode"
                :pick-count="transPicked.size"
                @toggle-auto="syncScroll = !syncScroll"
                @view="onToolView"
                @explain="onToolExplain"
                @edit="onToolEdit"
                @pick-exit="exitTransPick"
                :cloze="clozeOn"
                @toggle-cloze="subPrefs.cloze = !subPrefs.cloze"
              />
            </div>
            <TranscriptPane
              :cues="cues"
              :sentences="sentences"
              :active-idx="activeIdx"
              :sync-scroll="syncScroll"
              :mode="transcriptMode"
              :learn-mode="learnMode"
              :favs="sentFavs"
              :notes="sentNotes"
              :edit-mode="editMode"
              :view="transView"
              :vocab-words="vocabWords"
              :task-id="taskId"
              :sec-texts="sentSecMap"
              :main-texts="sentMainMap"
              :ipa-texts="sentIpaMap"
              :cloze="clozeOn"
              :vocab-freq="vocabFreqMap"
              :chunk-items="sentChunkMap"
              @dict-play="onDictPlay"
              :video-lang="videoLang"
              :main-lang="mainLang"
              :sec-lang="transcriptSecLang"
              :pick-mode="transPickMode"
              :picked="transPicked"
              @select="onSelect"
              @lookup="onLookup"
              @action="onSentAction"
              @edit-sentence="onEditSentence"
              @edit-translation="onEditTranslation"
              @gen-vocab="genVocab"
              @pick="onTransPick"
              @mediapause="onMediaPause"
            />
          </div>
        </div>
      </section>
          </div>
          <div class="splitter split-v" :class="{ 'pip-off': pipOn && slots.right === 'video' }" title="拖动调整左右宽度" @pointerdown="startV" />
          <div class="m-slide">
      <!-- 右列槽位：默认文稿 -->
      <section
        class="pane-slot slot-right"
        :class="[slots.right === 'video' ? 'panel-video' : slots.right === 'summary' ? 'panel-summary' : 'panel-transcript', { 'drag-over': isDropTarget('right'), 'pip-video-off': pipOn && slots.right === 'video' }]"
        @dragover.prevent="dropTarget = 'right'"
        @dragleave="dropTarget === 'right' && (dropTarget = null)"
        @drop.prevent="onDropTo('right')"
      >
        <div class="slot-grip" draggable="true" @dragstart="onDragStart('right', $event)" @dragend="onDragEnd">
          <span class="grip-dots">⠿</span>{{ panelLabels[slots.right] }}
        </div>
        <div class="slot-body">
          <VideoPane
            v-if="slots.right === 'video'"
            ref="videoPane"
            :src="mediaUrl"
            :stream-video-src="note.streamVideoUrl"
            :poster="note.coverFileUrl ?? note.coverUrl"
            :expected-duration="note.duration"
            :subtitle="subMainText"
            :subtitle-sec="subSecText"
            :video-lang="videoLang"
            :caps="langCaps"
            :sub-translating="subTranslating"
            :wide="wideMode"
            :learn-mode="learnMode"
            :learn-state="{ repeat: sentenceRepeat, abActive: ab.active, maskOn }"
            :repeat-sent-idx="sentenceRepeat ? repeatSentIdx : -1"
            :mask-on="maskOn"
            :mask-key="taskId"
            :ab-start="ab.a"
            :ab-end="ab.b"
            @timeupdate="onTimeUpdate"
            @seek="onPanelSeek"
            :page-title="note?.title || '视频笔记'"
            :video-full="videoFull"
            v-model:sync-scroll="syncScroll"
            @back="onVcBack"
            @learnmode="learnMode = !learnMode"
            @pause="onWatchPause"
            @ended="onWatchEnded"
            @prev="onPrevCue"
            @next="onNextCue"
            @lookup="onLookup"
            @learnrepeat="toggleSentenceRepeat"
            @learnab="toggleAb"
            @learnabpanel="openAbPanel"
            @learnabclear="clearAbRange"
            @learnmask="toggleMask"
            @update:wide="onWide"
            :task-id="taskId"
            :cues="cues"
            :sent-notes="sentNotes"
            :sent-favs="sentFavs"
            :learn-active="learnActiveInfo"
            :panel-sec-texts="sentSecMap"
            :panel-main-texts="sentMainMap"
            :panel-ipa-texts="sentIpaMap"
            :panel-cloze="clozeOn"
            :panel-vocab-freq="vocabFreqMap"
            :panel-chunk-items="sentChunkMap"
            @dict-play="onDictPlay"
            @sentaction="onOverlayAction"
            @cues="(c: Cue[]) => (cues = c)"
            @mediapause="onMediaPause"
            @notesaved="onNoteSaved"
            @favtoggled="onFavToggled"
            @pip="pipOn = $event"
            @edittranslation="onEditTranslation"
          />
          <div v-else-if="slots.right === 'summary'" :ref="setSumPanelRef" class="tabs-panel" :class="`sum-head-${sumHeadMode}`">
            <div class="tabs-regen">
              <span v-if="!(tab === 'summary' && note.summaryMd)" class="tabs-regen-spacer" />
              <label
                v-if="tab === 'summary' && note.summaryMd"
                class="sum-loc"
                title="总结定位：开启后每条总结要点后显示时间戳，点击时间戳跳转到视频对应位置（时间戳由生成总结时写入，旧总结点「重新生成」后才有）"
              >
                <el-switch v-model="sumSeekOn" size="small" />
                <span>总结定位</span>
              </label>
              <span v-if="regenState" class="regen-chip">
                <el-icon class="is-loading"><Loading /></el-icon>{{ regenState.detail || '处理中…' }}
              </span>
              <template v-else-if="sumEditing && tab === 'summary'">
                <el-button text size="small" :icon="EditPen" :type="sumEditView === 'edit' ? 'primary' : undefined" title="编辑 Markdown" @click="sumEditView = 'edit'">编辑</el-button>
                <el-button text size="small" :icon="View" :type="sumEditView === 'preview' ? 'primary' : undefined" title="预览渲染效果" @click="sumEditView = 'preview'">预览</el-button>
                <el-button text size="small" :icon="Close" :disabled="sumSaving" title="取消编辑" @click="cancelSumEdit">取消</el-button>
                <el-button text size="small" type="primary" :icon="Check" :loading="sumSaving" title="保存（Ctrl+Enter）" @click="saveSumEdit">保存</el-button>
              </template>
              <template v-else-if="tab === 'quick'">
                <span v-if="quickLoading" class="regen-chip">加载中…</span>
                <template v-else-if="quickEditing || quickView === 'edit'">
                  <el-button text size="small" :icon="EditPen" :type="quickView === 'edit' ? 'primary' : undefined" title="编辑随记（Markdown）" @click="quickSetView('edit')">编辑</el-button>
                  <el-button text size="small" :icon="View" :type="quickView === 'preview' ? 'primary' : undefined" title="预览随记" @click="quickSetView('preview')">预览</el-button>
                  <el-button text size="small" :icon="Close" :disabled="quickSaving" title="取消编辑（恢复已保存内容）" @click="quickCancelEdit">取消</el-button>
                  <el-button text size="small" type="primary" :icon="Check" :loading="quickSaving" title="保存随记（Ctrl+Enter）" @click="quickSave">保存</el-button>
                </template>
                <el-button v-else text size="small" :icon="EditPen" title="编辑随记" @click="quickStartEdit">编辑</el-button>
              </template>
              <template v-else>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  :icon="Clock"
                  :disabled="!!regenState"
                  title="历史版本：重构与编辑保存前的自动快照，可查看并恢复"
                  @click="histVisible = true"
                >历史</el-button>
                <el-button
                  v-if="canEdit && tab === 'summary'"
                  text
                  size="small"
                  :icon="EditPen"
                  title="编辑总结 Markdown（没有总结也可以从零手写），保存后思维导图自动同步"
                  @click="startSumEdit"
                >编辑</el-button>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  :icon="RefreshRight"
                  :disabled="!!regenState"
                  @click="askRegen(tab === 'map' ? 'mindmap' : 'summary')"
                >重构</el-button>
                <template v-if="tab === 'map'">
                  <el-button text size="small" :icon="RefreshLeft" title="恢复初始展开状态与视口位置" @click="mapPane?.resetView()">重置</el-button>
                  <el-button text size="small" :icon="Monitor" @click="mapPane?.toggleExpanded()">{{ mapPane?.expanded ? '退出' : '全网页' }}</el-button>
                  <el-button text size="small" :icon="FullScreen" title="全屏" @click="mapPane?.toggleFullscreen()">全屏</el-button>
                </template>
              </template>
            </div>
            <el-tabs v-model="tab" @tab-change="(n: string | number) => switchTab(n as 'info' | 'summary' | 'map')">
              <!-- #60（2026-12-04）：简介（全名称/作者/发布时间/订阅/简介）；排在内容总结左侧 -->
              <el-tab-pane label="简介" name="info">
                <VideoInfoPane :note="note" :fmt-published="fmtPublished" />
              </el-tab-pane>
              <el-tab-pane label="总结" name="summary">
                <div class="tab-scroll" data-select-scope>
                  <template v-if="sumEditing">
                    <el-input
                      v-if="sumEditView === 'edit'"
                      v-model="sumEditText"
                      class="sum-edit"
                      type="textarea"
                      :autosize="{ minRows: 12, maxRows: 32 }"
                      placeholder="以 Markdown 编辑总结（## 标题、- 列表），保存后思维导图自动同步"
                      @keydown.ctrl.enter.prevent="saveSumEdit"
                      @keydown.esc.prevent="cancelSumEdit"
                    />
                    <div v-else class="summary-prose sum-edit-preview" v-html="sumEditPreviewHtml" />
                  </template>
                  <SummaryPane v-else-if="note.summaryMd" :md="note.summaryMd" :seek-on="sumSeekOn" :ts-mode="sumTsMode" @seek="onSumSeek" />
                  <el-empty
                    v-else
                    description="未生成总结。可以自己动手写一份，或在「设置 → 大模型」配置 API Key 后生成。"
                    :image-size="80"
                  >
                    <el-button v-if="canEdit" :disabled="!!regenState" @click="startSumEdit">自己写总结</el-button>
                    <el-button v-if="canEdit && cues.length" type="primary" :disabled="!!regenState" @click="startRegen(['summary'])">生成总结</el-button>
                  </el-empty>
                </div>
              </el-tab-pane>
              <el-tab-pane label="导图" name="map">
                <div class="tab-scroll map-scroll" data-select-scope>
                  <MindmapPane v-if="mapActivated" ref="mapPane" :tree="note.mapTree" />
                  <span v-else class="muted">加载中…</span>
                </div>
              </el-tab-pane>
              <el-tab-pane label="随记" name="quick">
                <div class="tab-scroll quick-scroll" data-select-scope>
                  <QuickNotePane :task-id="note.taskId" />
                </div>
              </el-tab-pane>
            </el-tabs>
          </div>
          <div v-else class="transcript-panel">
            <div class="transcript-header">
              <span>文稿</span>
              <div class="transcript-tools">
                <span v-if="regenerating('transcript')" class="regen-chip">
                  <el-icon class="is-loading"><Loading /></el-icon>{{ regenState?.detail || '处理中…' }}
                </span>
                <el-radio-group v-model="transcriptMode" size="small" class="mode-toggle" title="切换文稿显示模式">
                  <el-radio-button value="subtitle">字幕</el-radio-button>
                  <el-radio-button value="article">文章</el-radio-button>
                </el-radio-group>
                <div
                  class="dual-toggle"
                  title="文稿与全屏字幕板块显示双语副字幕行；与视频画面字幕是否联动由 设置→大模型「双语字幕关联」决定"
                  @click="onDualToggleClick($event)"
                >
                  <span>双语</span>
                  <el-switch
                    size="small"
                    :model-value="subPrefs.transcriptDual"
                    @change="(v: string | number | boolean) => setTranscriptDual(!!v)"
                  />
                </div>
                <el-button
                  v-if="canEdit && !learnMode"
                  text
                  size="small"
                  class="regen-btn"
                  :type="editMode ? 'primary' : 'default'"
                  :icon="editMode ? Check : EditPen"
                  @click="editMode = !editMode"
                >{{ editMode ? '退出编辑' : '编辑' }}</el-button>
                <el-button
                  v-if="canEdit"
                  text
                  size="small"
                  class="regen-btn"
                  :icon="RefreshRight"
                  :disabled="!!regenState"
                  @click="askRegen('transcript')"
                >重构</el-button>
              </div>
            </div>
            <!-- 学习功能栏（与全屏字幕板块同款）：自动滚动/已收藏句/讲解/词汇/编辑 -->
            <div v-if="learnMode" class="learn-tools-row">
              <LearnTools
                :auto-scroll="syncScroll"
                :view="transView"
                :edit-mode="editMode"
                :caps="langCaps"
                :pick-mode="transPickMode"
                :pick-count="transPicked.size"
                @toggle-auto="syncScroll = !syncScroll"
                @view="onToolView"
                @explain="onToolExplain"
                @edit="onToolEdit"
                @pick-exit="exitTransPick"
                :cloze="clozeOn"
                @toggle-cloze="subPrefs.cloze = !subPrefs.cloze"
              />
            </div>
            <TranscriptPane
              :cues="cues"
              :sentences="sentences"
              :active-idx="activeIdx"
              :sync-scroll="syncScroll"
              :mode="transcriptMode"
              :learn-mode="learnMode"
              :favs="sentFavs"
              :notes="sentNotes"
              :edit-mode="editMode"
              :view="transView"
              :vocab-words="vocabWords"
              :task-id="taskId"
              :sec-texts="sentSecMap"
              :main-texts="sentMainMap"
              :ipa-texts="sentIpaMap"
              :cloze="clozeOn"
              :vocab-freq="vocabFreqMap"
              :chunk-items="sentChunkMap"
              @dict-play="onDictPlay"
              :video-lang="videoLang"
              :main-lang="mainLang"
              :sec-lang="transcriptSecLang"
              :pick-mode="transPickMode"
              :picked="transPicked"
              @select="onSelect"
              @lookup="onLookup"
              @action="onSentAction"
              @edit-sentence="onEditSentence"
              @edit-translation="onEditTranslation"
              @gen-vocab="genVocab"
              @pick="onTransPick"
              @mediapause="onMediaPause"
            />
          </div>
        </div>
      </section>
          </div>
        </div>
      </div>
        </div>
      </Transition>
    </div>

    <!-- 查词悬浮窗（有道取词式）：头部悬停展开（默认只显示结果），以触发词矩形智能翻转定位（下方放不下弹上方、右侧放不下翻左侧）
         真全屏时内嵌进视频面板根节点（body 下 fixed 元素在全屏 top layer 外不可见），可在面板内（含视频区域上）拖动 -->
    <WordPopup
      v-if="lookup"
      :word="lookup.word"
      :x="lookup.x"
      :y="lookup.y"
      :token-rect="lookup.token ?? null"
      :context="lookup.context"
      :task-id="taskId"
      :lang="videoLang"
      :pinned="lookupPinned"
      :inline="paneFullscreen"
      :teleport-to="paneFullscreen ? videoPane?.paneEl ?? null : null"
      :bounds="paneFullscreen ? videoPane?.paneEl ?? null : null"
      @update:pin="lookupPinned = $event"
      @zone-enter="onPopupZoneEnter"
      @zone-leave="onPopupZoneLeave"
      @close="closeLookup"
    />

    <!-- AB 选取对话框（从控制条 AB 复读按钮的菜单 / 学习模式 E 键打开）：按句子 / 按时间 / 历史三选法。
         append-to：全屏/网页全屏时挂进视频面板根节点，否则 body 弹窗在全屏 top layer 外不可见、网页全屏时被面板盖住 -->
    <el-dialog
      :persistent="false"
      v-model="abPanelVisible"
      title="选取 AB 复读区间"
      width="500px"
      :append-to="dialogTeleport ?? 'body'"
    >
      <el-tabs v-model="abTab" class="ab-tabs">
        <el-tab-pane label="按句子" name="sent">
          <div class="ab-row">
            <el-select
              v-model="abSentA"
              filterable
              :teleported="false"
              placeholder="A 点（开始句）"
              class="ab-select"
            >
              <el-option v-for="(_, i) in sentences" :key="'a' + i" :label="sentLabel(i)" :value="i" />
            </el-select>
            <span class="ab-arrow">→</span>
            <el-select
              v-model="abSentB"
              filterable
              :teleported="false"
              placeholder="B 点（结束句）"
              class="ab-select"
            >
              <el-option v-for="(_, i) in sentences" :key="'b' + i" :label="sentLabel(i)" :value="i" />
            </el-select>
          </div>
          <div class="ab-actions">
            <el-button
              type="primary"
              size="small"
              :disabled="!sentences.length"
              @click="applyAb(sentences[abSentA]?.s ?? NaN, sentences[abSentB]?.e ?? NaN)"
            >从此开始复读</el-button>
            <span v-if="sentences.length" class="muted" style="font-size: 12px">
              {{ shortTime(sentences[abSentA]?.s ?? 0) }} → {{ shortTime(sentences[abSentB]?.e ?? 0) }}
            </span>
          </div>
        </el-tab-pane>
        <el-tab-pane label="按时间" name="time">
          <div class="ab-row">
            <el-input v-model="abTimeA" placeholder="A 点，如 01:23 或 83" clearable />
            <span class="ab-arrow">→</span>
            <el-input v-model="abTimeB" placeholder="B 点，如 01:40 或 100" clearable />
          </div>
          <div class="ab-actions">
            <el-button type="primary" size="small" @click="applyAb(parseTimeInput(abTimeA) ?? NaN, parseTimeInput(abTimeB) ?? NaN)">
              从此开始复读
            </el-button>
          </div>
        </el-tab-pane>
        <el-tab-pane label="历史" name="history">
          <div v-if="!abHistory.length" class="muted" style="padding: 8px 0; font-size: 13px">
            暂无历史记录——每次应用一个 AB 区间都会自动记入历史
          </div>
          <div v-for="h in abHistory" :key="h.id" class="ab-hist-row">
            <span class="ab-hist-range">{{ shortTime(h.tStart) }} → {{ shortTime(h.tEnd) }}</span>
            <span class="ab-hist-time">{{ h.createdAt }}</span>
            <el-button text type="primary" size="small" @click="applyAb(h.tStart, h.tEnd)">使用</el-button>
            <el-button text size="small" @click="removeAb(h)">删除</el-button>
          </div>
        </el-tab-pane>
      </el-tabs>
    </el-dialog>

    <!-- 重新生成确认面板：可选本次使用的总结模板（默认=生成该笔记所用的模板）；导图重解析与模板无关，不经过此面板 -->
    <el-dialog v-model="regenAskVisible" title="重新生成" width="480px" :persistent="false">
      <div class="regen-ask-msg">{{ regenAskMessage }}</div>
      <div class="regen-ask-template">
        <span class="regen-ask-label">总结模板</span>
        <el-select v-model="regenTemplateId" style="flex: 1" title="选择本次重新生成使用的总结模板">
          <el-option label="默认模板" :value="0" />
          <el-option label="内容总结" :value="-2" />
          <el-option label="灵活总结" :value="-1" />
          <el-option v-for="t in regenTemplates" :key="t.id" :label="t.name" :value="t.id" />
        </el-select>
      </div>
      <template #footer>
        <el-button @click="regenAskVisible = false">取消</el-button>
        <el-button type="primary" @click="confirmRegen">重构</el-button>
      </template>
    </el-dialog>

    <!-- 句子笔记页（学习模式竖三点菜单 / 笔记气泡进入）：笔记编辑 + 字幕句子 + 收藏图标 -->
    <SentNoteDialog
      v-if="noteSentence"
      v-model="noteDialogVisible"
      :task-id="taskId"
      :sent-idx="noteSentIdx"
      :sentence="noteSentence.text"
      :time-label="shortTime(noteSentence.s)"
      :number="noteSentenceNo"
      :note="sentNotes.get(noteSentIdx) ?? ''"
      :fav="sentFavs.has(noteSentIdx)"
      :teleport-to="dialogTeleport"
      @saved="onNoteSaved"
      @fav="onFavToggled"
    />

    <!-- AI 讲解：可选择一/多句字幕讲解，支持追问，可保存为所选句子的笔记 -->
    <ExplainDialog
      v-model="explainVisible"
      :task-id="taskId"
      :sentences="sentences"
      :initial="explainInitial"
      :autostart="explainAutostart"
      :notes="sentNotes"
      :teleport-to="dialogTeleport"
      @saved="onNoteSaved"
    />
  
    <HistoryDialog :task-id="taskId" v-model="histVisible" @restored="onHistRestored" />

    <!-- 下载选项弹窗：预填 dlPrefs（设置→下载设置），确认后写回；「下载时弹出选择窗口」关闭时按默认直接下载 -->
    <el-dialog v-model="dlgTxt.visible" title="下载文稿 TXT" width="420px" :persistent="false">
      <div class="dl-opt-row"><el-checkbox v-model="dlgTxt.ts">带时间戳</el-checkbox></div>
      <div class="dl-opt-row">
        <el-checkbox v-model="dlgTxt.spk" :disabled="!dlMultiSpk">保留说话人区分</el-checkbox>
        <span class="dl-opt-hint">{{ dlMultiSpk ? '多说话人视频句首标注「说话人N」' : '该视频只有一位说话人' }}</span>
      </div>
      <div class="dl-opt-row">
        <el-checkbox v-model="dlgTxt.bi">双语（逐句附译文行）</el-checkbox>
        <span class="dl-opt-hint">与设置→下载设置「文稿双语」同一开关</span>
      </div>
      <div v-if="dlTxtDual" class="dl-opt-hint">将逐句附带译文行（副语言跟随偏好，与视频语言相同自动翻转）</div>
      <div class="dl-opt-row">
        <el-radio-group v-model="dlgTxt.fmt">
          <el-radio value="txt">TXT 文本</el-radio>
          <el-radio value="docx">Word 文档</el-radio>
        </el-radio-group>
      </div>
      <template #footer>
        <el-button @click="dlgTxt.visible = false">取消</el-button>
        <el-button type="primary" @click="confirmTxt">下载</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="dlgArticle.visible" title="下载文章" width="420px" :persistent="false">
      <div class="dl-opt-row">
        <el-checkbox v-model="dlgArticle.bi">双语（段后附译文段）</el-checkbox>
        <span class="dl-opt-hint">与设置→下载设置「文章双语」同一开关</span>
      </div>
      <div class="dl-opt-hint">与文稿「文章」模式同款分段排版，无时间戳纯段落；缺失译文的段落回退原文</div>
      <div class="dl-opt-row">
        <el-radio-group v-model="dlgArticle.fmt">
          <el-radio value="txt">TXT 文本</el-radio>
          <el-radio value="docx">Word 文档</el-radio>
        </el-radio-group>
      </div>
      <template #footer>
        <el-button @click="dlgArticle.visible = false">取消</el-button>
        <el-button type="primary" @click="confirmArticle">下载</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="dlgSrt.visible" title="下载字幕" width="420px" :persistent="false">
      <div class="dl-opt-row">
        <el-checkbox v-model="dlgSrt.bi">双语（逐句原文+译文两行）</el-checkbox>
        <span class="dl-opt-hint">与设置→下载设置「字幕双语」同一开关</span>
      </div>
      <div class="dl-opt-hint">双语使用页面已加载的译文（不新增翻译调用），缺失译文的字幕回退原文单语</div>
      <div class="dl-opt-row">
        <el-radio-group v-model="dlgSrt.fmt">
          <el-radio value="txt">SRT 字幕</el-radio>
          <el-radio value="docx">Word 文档</el-radio>
        </el-radio-group>
      </div>
      <template #footer>
        <el-button @click="dlgSrt.visible = false">取消</el-button>
        <el-button type="primary" @click="confirmSrt">下载</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="dlgMd.visible" title="下载总结" width="420px" :persistent="false">
      <div class="dl-opt-row"><el-checkbox v-model="dlgMd.keepTs">保留要点时间戳</el-checkbox></div>
      <div class="dl-opt-hint">关闭后导出的总结不含 [分:秒] 定位标记</div>
      <div class="dl-opt-row">
        <el-radio-group v-model="dlgMd.fmt">
          <el-radio value="txt">Markdown</el-radio>
          <el-radio value="docx">Word 文档</el-radio>
        </el-radio-group>
      </div>
      <template #footer>
        <el-button @click="dlgMd.visible = false">取消</el-button>
        <el-button type="primary" @click="confirmMd">下载</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="dlgMap.visible" title="下载思维导图" width="420px" :persistent="false">
      <div class="dl-opt-row">
        <el-radio-group v-model="dlgMap.fmt">
          <el-radio value="png">PNG 图片</el-radio>
          <el-radio value="svg">SVG 矢量图</el-radio>
        </el-radio-group>
      </div>
      <template #footer>
        <el-button @click="dlgMap.visible = false">取消</el-button>
        <el-button type="primary" @click="confirmMap">下载</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="dlgVideo.visible" title="下载视频" width="420px" :persistent="false">
      <div class="dl-opt-row">
        <el-select v-model="dlgVideo.q" style="width: 100%">
          <el-option :value="0" label="原画（平台最高可播档，多数平台即 1080P）" />
          <el-option :value="1080" label="1080P 全高清" />
          <el-option :value="720" label="720P 高清" />
          <el-option :value="480" label="480P 标清" />
          <el-option :value="360" label="360P 流畅" />
        </el-select>
      </div>
      <div class="dl-opt-row">
        <el-radio-group v-model="dlgVideo.fmt">
          <el-radio value="mp4">MP4</el-radio>
          <el-radio value="mkv">MKV</el-radio>
          <el-radio value="ts">TS</el-radio>
        </el-radio-group>
      </div>
      <div class="dl-opt-hint">清晰度以平台实际可取档位为准（在线解析合流，时间稍长；原画=不设高度上限的最高 H.264 档）；容器仅转换封装，画面音质不变</div>
      <template #footer>
        <el-button @click="dlgVideo.visible = false">取消</el-button>
        <el-button type="primary" @click="confirmVideo">下载</el-button>
      </template>
    </el-dialog>

    <!-- #63（2026-12-04）：音频格式（原样/M4A/MP3/WAV）；默认取设置值，确认后写回设置 -->
    <el-dialog v-model="dlgAudio.visible" title="下载音频" width="420px" :persistent="false">
      <div class="dl-opt-row">
        <el-radio-group v-model="dlgAudio.fmt" class="audio-fmt-group">
          <el-radio value="source">原样（跟随源：webm/m4a）</el-radio>
          <el-radio value="m4a">M4A（AAC，重新封装）</el-radio>
          <el-radio value="mp3">MP3（转码，通用）</el-radio>
          <el-radio value="wav">WAV（无损 PCM，体积大）</el-radio>
        </el-radio-group>
      </div>
      <div class="dl-opt-hint">原样=源文件直出（零损失）；M4A 在源为 AAC 时直接封装、否则转 192k；WAV 体积约为源 10 倍</div>
      <template #footer>
        <el-button @click="dlgAudio.visible = false">取消</el-button>
        <el-button type="primary" @click="confirmAudio">下载</el-button>
      </template>
    </el-dialog>

    <!-- 字幕 PDF：与学习中心「导出 PDF」同款（样式/范围可调并自动记住，见设置→下载设置） -->
    <ExportPdfDialog
      v-if="note"
      v-model="pdfVisible"
      :task-id="taskId"
      :title="note.title || '视频笔记'"
      :cover-url="note.coverUrl"
      :source-url="note.sourceUrl"
      :sentences="sentences"
      :cues="cues"
      :favs="sentFavs"
      :notes="sentNotes"
    />
  </div>
</template>

<style scoped>

.player-page {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.player-topbar {
  height: 52px;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 0 18px;
  background: var(--v2n-panel);
  border-bottom: 1px solid var(--v2n-border);
}

/* 重新生成期间旧内容回显提示条 */
.old-banner {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 10px 18px 0;
  padding: 7px 14px;
  font-size: 13px;
  color: var(--el-color-warning);
  background: var(--el-color-warning-light-9, #fdf6ec);
  border: 1px solid var(--el-color-warning-light-5, #f3d19e);
  border-radius: 8px;
}
.old-banner-text {
  flex: 1;
}
.old-banner-close {
  flex-shrink: 0;
  cursor: pointer;
  opacity: 0.75;
}
.old-banner-close:hover {
  opacity: 1;
}
.player-title {
  font-weight: 600;
  color: var(--v2n-heading);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 45vw;
}
.player-loading {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 40px;
}

/* ---------- AB 选取对话框（从控制条 AB 复读按钮菜单 / 学习模式 E 键打开） ---------- */
/* 两个句选下拉不 teleport 到 body（真全屏时 body 层在 top layer 外不可见，下拉会点不开），
   改为随对话框内联渲染，故放开 tabs 内容区裁剪 */
.ab-tabs :deep(.el-tabs__content) {
  overflow: visible;
}
.ab-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.ab-select {
  flex: 1;
  min-width: 0;
}
.ab-arrow {
  color: var(--v2n-muted, #8b93a5);
  flex-shrink: 0;
}
.ab-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
}
.ab-hist-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 0;
  font-size: 13px;
}
.ab-hist-row + .ab-hist-row {
  border-top: 1px solid var(--v2n-border, #ebeef5);
}
.ab-hist-range {
  font-variant-numeric: tabular-nums;
  color: var(--v2n-text, #303133);
  min-width: 110px;
}
.ab-hist-time {
  flex: 1;
  font-size: 12px;
  color: var(--v2n-muted, #8b93a5);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* 竖屏全屏（video-full）：块布局接管手机 flex / 横屏 grid，视频满屏（基础层兜底） */
.player-layout.video-full {
  display: block;
  padding: 0;
  background: #000;
}
/* sheet（需求5）：手机端=页签条+滑动板块的弹性容器（承载进出场动画），桌面 display:contents 不参与布局 */
.m-sheet {
  display: contents;
}
/* sheet 进出场（二轮反馈：下拖全屏卡片下滑消失、还原时从底部滑入）：动画结束即摘 transform，
   不给 swipe 轨道留恒定矩阵（防劫持板块内 position:fixed 的「全网页导图」） */
.sheet-enter-active,
.sheet-leave-active {
  transition: transform 0.3s ease, opacity 0.3s ease;
}
.sheet-enter-from,
.sheet-leave-to {
  transform: translateY(100%);
  opacity: 0;
}
/* sheet 头（需求5）：手机端专属，桌面整条隐藏（显式 grid 下自动放置会破坏布局） */
.m-sheet-tabs {
  display: none;
}
.player-layout {
  flex: 1;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 5px var(--col-right, minmax(320px, 1fr));
  /* 2026-12-05：默认行高由 auto 改 minmax(0,1fr) —— auto 会让上排按内容撑开、超出可用高度
     （用户反馈「恢复默认布局视频窗口超出最大限制」）。两排等分并允许收缩，配合视频槽 max-height 封顶。
     ★L2（2026-12-07 用户反馈「视频板块和总结板块之间有空隙」）：横版视频的 pane 高按 aspect-ratio
     算（宽度÷比例），而 1fr 等分把上排固定成一半高——两者不一致，差额全变成视频下方的死区
     （实测 1000×800：上排 359、视频 269.8、死区 65.2px）。wide-video-rows 时上排改按内容高度，
     总结吃剩余空间；竖版/方版仍走 1fr（竖版内容高由 --video-max-h 封顶，auto 会把它顶满反而挤压总结）。 */
  grid-template-rows: var(--row-top, minmax(0, 1fr)) 5px minmax(160px, 1fr);
  grid-template-areas:
    'top vsplit right'
    'hsplit vsplit right'
    'bottom vsplit right';
  padding: 10px 18px 14px;
  min-height: 0;
}
/* ---------- 宽屏模式：三区纵向排列，整页可滚动（视频全宽 → 总结/导图 → 文稿） ---------- */
.player-layout.wide-mode {
  display: flex;
  flex-direction: column;
  overflow-y: auto;
  padding: 12px 28px 20px;
}
.player-layout.wide-mode .splitter,
.player-layout.wide-mode .slot-grip {
  display: none;
}
.player-layout.wide-mode .pane-slot {
  width: 100%;
  min-height: 0;
  border-radius: 0;
}
.player-layout.wide-mode .pane-slot.panel-video {
  order: 1;
  flex: none;
  background: transparent; /* 视频居中为圆角黑卡，两侧透出页面底色（不再是黑色贴边） */
  border-radius: 10px;
  overflow: hidden;
}
.player-layout.wide-mode .pane-slot.panel-summary {
  order: 2;
  flex: none;
  height: min(78vh, 880px);
  padding: 14px 0 0;
}
.player-layout.wide-mode .pane-slot.panel-transcript {
  order: 3;
  flex: none;
  height: 62vh;
  min-height: 320px;
  padding: 14px 0 0;
}
.pane-slot {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  border-radius: 10px;
}
.pane-slot.drag-over {
  outline: 2px dashed var(--v2n-accent);
  outline-offset: -2px;
}
/* ★L2（2026-12-07）→ 2026-12-08 扩到「横版视频恒生效」：上排按视频内容高度，消除视频下方死区。
   --row-top 若存在仍被 grid 引用会覆盖 auto，所以这里显式用 auto 并让 rowTop 只作用于
   --video-max-h（VideoPane 的 max-height 上限），保证「拖矮上排裁切视频」仍有效。 */
.player-layout.wide-video-rows {
  grid-template-rows: minmax(0, auto) 5px minmax(160px, 1fr);
}
/* 可用高不足时由 slot-body 的 flex 收缩兜底（实测 1920×640：pane 374 < 内容高 414，不溢出） */
/* 手机端左右滑容器的桌面/横屏/宽屏形态：完全不参与布局（子元素直接成为 grid/flex 项） */
.m-swipe,
.m-track,
.m-slide {
  display: contents;
}
.m-indicator {
  display: none;
}

.slot-top {
  grid-area: top;
}
.slot-bottom {
  grid-area: bottom;
}
.slot-right {
  grid-area: right;
}
/* 槽位抓手：按住可把面板拖到其他槽位交换位置 */
.slot-grip {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 20px;
  padding: 0 8px;
  margin-bottom: 4px;
  width: fit-content;
  font-size: 11px;
  color: var(--v2n-muted, #8b93a5);
  cursor: grab;
  user-select: none;
  border-radius: 6px;
}
.slot-grip:active {
  cursor: grabbing;
}
.slot-grip:hover {
  color: var(--v2n-accent);
  background: var(--v2n-panel);
}
.grip-dots {
  letter-spacing: -1px;
  font-size: 13px;
}
.slot-body {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}
.splitter {
  border-radius: 4px;
  z-index: 2;
  transition: background 0.15s ease, opacity 0.15s ease;
}
.splitter:hover {
  background: var(--v2n-accent);
  opacity: 0.55;
}
.split-h {
  grid-area: hsplit;
  cursor: row-resize;
  margin: 2px 0;
}
.split-v {
  grid-area: vsplit;
  cursor: col-resize;
  margin: 0 2px;
}
/* 画中画收起：视频槽整体让位（宽屏/小屏 flex 布局同样生效），对应向的分隔条一并隐藏；
   剩余两槽的占满网格由 pipLayoutStyle 动态给出（按槽位交换后的排列自适应） */
.pane-slot.pip-video-off,
.splitter.pip-off {
  display: none;
}
.tabs-panel {
  flex: 1;
  position: relative;
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  border-radius: 10px;
  padding: 6px 14px 12px;
  display: flex;
  flex-direction: column;
  min-height: 0;
}
/* 导图内嵌工具行已并入 tabs-regen 统一右侧行（重置/全网页/全屏），内嵌份隐藏；
   但全网页展开（position:fixed 覆盖整页）/全屏（top layer）态下 tabs-regen 不可见，
   且 DOM 祖先未变、上面的隐藏规则仍命中=没有退出入口（2026-11-05 用户反馈）——两种态恢复内嵌份 */
.tabs-panel :deep(.map-tools) {
  display: none;
}
.tabs-panel :deep(.mindmap-wrap.expanded .map-tools),
.tabs-panel :deep(.mindmap-wrap:fullscreen .map-tools) {
  display: flex;
}
/* 页签行右侧的重构入口/进度片（浮在页签栏空白处） */
.tabs-regen {
  position: absolute;
  top: 11px;
  right: 14px;
  z-index: 3;
  display: flex;
  align-items: center;
  /* 手机端改流内行后成为 .tabs-panel（flex column）的子项：页签内容很高时 flex 收缩
     会把这行压成 0 高（按钮溢出被 overflow-x:auto 连带的 y 裁剪=手机横屏工具行整行不可见），
     基础层固定不收缩，高度交给内容 */
  flex-shrink: 0;
  flex-wrap: wrap; /* 桌面窄面板（如宽屏下 bottom 槽 <490px）时换行，避免 nowrap 向右溢出面板 */
  row-gap: 4px;
  /* 项间距统一走容器 gap（EP 相邻按钮 margin 已清零）；桌面 14px + EP 文本按钮自带 11px 水平内边距
     视觉间隔达 ~36px（2026-11-05 用户反馈间隔太大）→ 收紧为 8px + 按钮内边距 4px（视觉 ~16px） */
  column-gap: 8px;
  max-width: calc(100% - 160px);
}
/* 文稿/总结两条工具行统一：EP 相邻按钮默认 margin-left 12px 与容器 gap 叠加造成间隔忽宽忽窄，清零 */
.tabs-regen-spacer {
  display: none;
}
.tabs-regen .el-button + .el-button,
.transcript-tools .el-button + .el-button {
  margin-left: 0;
}
/* EP small 文本按钮默认水平内边距 11px 侧，与容器 gap 相加视觉间隔 ~36px；收窄到 4px（间隔全部来自 gap 节奏） */
.tabs-regen .el-button,
.transcript-tools .el-button {
  padding: 5px 4px;
}
.regen-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--v2n-muted, #8b93a5);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.regen-chip .el-icon {
  flex-shrink: 0;
}
/* 总结定位开关（内容总结页签右上角，与「重新生成」同一行；与相邻项的间隔由 tabs-regen gap 统一） */
.sum-loc {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--v2n-muted, #8b93a5);
  cursor: pointer;
  white-space: nowrap;
}
.sum-loc:hover {
  color: var(--v2n-accent, #3b82f6);
}
/* ---------- L1（2026-12-07 用户反馈）：总结面板被拖窄后工具行压住页签 ----------
 * 面板宽度由 ResizeObserver 量出后落到 .sum-head-*（不用 @container：会劫持「全网页导图」的 fixed）。
 * icon（<600）：按钮只剩图标，文字收起（各按钮 title 已带说明）；
 * stack（<460）：改流内独立一行排在页签上方，横向滑动兜底——再窄也不与页签相交。 */
/* 文字 span 在 ElButton 内部渲染，不带本组件的 data-v —— 必须 :deep 才能命中 */
.tabs-panel.sum-head-icon :deep(.tabs-regen .el-button > span) {
  display: none;
}
.tabs-panel.sum-head-icon .tabs-regen .sum-loc > span {
  display: none;
}
/* 图标态收紧间距：只剩图标时 4px 显得松散；max-width 仍给页签留够位置（页签实测 ~290px）。
   ★nowrap：绝对定位 + wrap 时换行是向下长，会垂直压到页签行；单行放不下改横向滑动。 */
.tabs-panel.sum-head-icon .tabs-regen {
  column-gap: 2px;
  max-width: calc(100% - 300px);
  flex-wrap: nowrap;
  overflow-x: auto;
  scrollbar-width: none;
}
.tabs-panel.sum-head-icon .tabs-regen::-webkit-scrollbar {
  display: none;
}
.tabs-panel.sum-head-icon .tabs-regen > * {
  flex-shrink: 0;
}
.tabs-panel.sum-head-icon .tabs-regen .el-button {
  padding: 5px 4px;
}
/* 总结定位开关只剩开关本体：给它留一点与相邻图标的间距 */
.tabs-panel.sum-head-icon .tabs-regen .sum-loc {
  gap: 0;
  margin-right: 2px;
}
.tabs-panel.sum-head-stack .tabs-regen {
  position: static;
  max-width: none;
  justify-content: flex-end;
  padding: 0 4px 6px;
  column-gap: 4px;
  overflow-x: auto;
  scrollbar-width: none;
}
.tabs-panel.sum-head-stack .tabs-regen::-webkit-scrollbar {
  display: none;
}
.tabs-panel.sum-head-stack :deep(.el-tabs) {
  height: auto;
  flex: 1;
  min-height: 0;
}
/* 总结编辑（内容总结页签就地编辑 Markdown）：跟随 tab-scroll 滚动，等宽字号贴近正文观感 */
.sum-edit {
  margin-bottom: 8px;
}
.sum-edit :deep(.el-textarea__inner) {
  font-size: 13px;
  line-height: 1.65;
  padding: 10px 12px;
}
/* 编辑 / 预览切换条（与句笔记弹窗 sn-mode 同款交互） */
.sum-edit-preview {
  border: 1px solid var(--v2n-border, #dcdfe6);
  border-radius: 6px;
  padding: 10px 12px;
  min-height: 120px;
  margin-bottom: 8px;
  overflow-y: auto;
}
/* 重新生成确认面板：说明文案 + 总结模板选择 */
.learn-tools-row {
  padding: 6px 12px;
  border-bottom: 1px solid var(--v2n-border);
}
.regen-ask-msg {
  color: var(--v2n-text, #303133);
  line-height: 1.7;
}
.regen-ask-template {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 16px;
}
.regen-ask-label {
  flex-shrink: 0;
  font-size: 13px;
  color: var(--v2n-muted, #8b93a5);
}
.tabs-panel :deep(.el-tabs) {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.tabs-panel :deep(.el-tabs__content) {
  flex: 1;
  overflow: hidden;
}
/* 补全高度链：el-tab-pane 默认 auto，百分比高度在此断链导致导图 SVG 塌缩到 150px */
.tabs-panel :deep(.el-tab-pane) {
  height: 100%;
}
.tab-scroll {
  height: 100%;
  overflow-y: auto;
  padding: 4px 4px 4px 0;
  /* 2026-12-06 用户反馈：视频信息页签「展开全部/收起」文字底部被裁一半。
     真因不是按钮自身——height:100% 在 content-box 下再加 8px 上下 padding，
     实际比父级 .el-tabs__content（overflow:hidden）高 8px，滚到底时最后一行的下沿
     正好落在这被裁的 8px 里（实测按钮 bottom 710.8 > 内容区 bottom 707，差 3.8px）。
     改 border-box 让 100% 含 padding，三个页签（信息/总结/导图）一并消除这 8px 隐形裁切。 */
  box-sizing: border-box;
}
.map-scroll {
  overflow: hidden;
}
.quick-scroll {
  padding: 0;
}
.transcript-panel {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-height: 0;
  /* 外框与总结面板（.tabs-panel）统一：标题/工具行收进卡片内（此前标题行裸露在卡片上方，
     2026-11-05 用户反馈两板块外框风格不一致） */
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  border-radius: 10px;
  padding: 8px 14px 10px;
}
.transcript-panel :deep(.transcript-wrap) {
  flex: 1;
  height: auto;
  min-height: 0;
  /* 卡片外框由 .transcript-panel 统一承担，内层去框避免双线 */
  background: transparent;
  border: none;
  border-radius: 0;
}
.transcript-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  padding: 0;
  /* 文稿面板作为容器：窄面板时收纳模式切换按钮（@container） */
  container-type: inline-size;
}
.transcript-header span:first-child {
  font-weight: 600;
  color: var(--v2n-heading);
  flex-shrink: 0;
}
.transcript-tools {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  row-gap: 4px;
  /* 列间距与总结工具行同节奏（EP 相邻 margin 已清零，间隔全部来自此处）；
     14px+按钮内边距视觉 ~36px 太大（2026-11-05 用户反馈）→ 8px（按钮内边距已统一收窄） */
  gap: 6px 8px;
}
/* 窄文稿面板：EP small radio inner 默认 8px 水平内边距使「文章」二字 40px 宽卡满、末字边缘被裁：放宽 1px */
@container (max-width: 640px) {
  .mode-toggle .el-radio-button__inner {
    padding: 5px 11px; /* 5px 9px 时「字幕」二字仍被裁 1-2px,再放宽 */
  }
}
.mode-toggle {
  flex-shrink: 0;
}
/* 文稿双语开关（文稿工具行，与字幕菜单「文稿双语」同状态；关联时写透同步视频画面双语） */
.dual-toggle {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--v2n-text-dim);
  cursor: pointer;
  user-select: none;
}
.regen-btn {
  flex-shrink: 0;
}

/* ---------- 手机端适配（≤768px）：需求5 重做——视频上方无导航栏，B站 App 式视频+sheet 布局 ---------- */
@media (max-width: 768px) {
  /* 顶栏整条移除（需求5）：返回/标题进视频 overlay（VideoPane .vc-top），学习模式进控制条常驻按钮，
     下载进 sheet 头右侧，主题走设置→常规；桌面端顶栏保留但学习模式/同步滚动同样移除（2026-11-15） */
  .player-topbar {
    display: none;
  }
  .player-layout,
  .player-layout.wide-mode {
    display: flex;
    flex-direction: column;
    overflow-y: auto;
    padding: 8px 10px 14px;
  }
  /* 非宽屏：单屏布局——视频固定在上（sheet 全宽贴边，B站式），字幕/总结左右滑切换 */
  .player-layout:not(.wide-mode) {
    overflow-y: hidden;
    overflow-x: hidden;
    padding: 0;
  }
  .player-layout:not(.wide-mode) .pane-slot.panel-video {
    order: 1;
    flex: none;
    /* 2026-12-05 修复「手机竖屏视频下方一片黑色空白」：原 max-height:46dvh 只封顶不收口——
       视频按比例算出较矮高度时，槽位盒子仍被拉到 46dvh，多出来的部分就是黑区（用户在 5:3 竖屏
       实测看到进度条底下一条黑）。改为「按内容收缩 + 上限」：槽位高度由内部 video-pane 决定，
       46dvh 仅作最高限制；同时给 video-pane 补 max-height 让它也不超。 */
    height: auto;
    max-height: 46dvh;
    border-radius: 0;
  }
  .player-layout:not(.wide-mode) .pane-slot.panel-video .video-pane {
    max-height: 46dvh;
  }
  /* sheet 容器（页签+滑动板块）：视频下方整体一块，进出场动画作用于此 */
  .player-layout:not(.wide-mode) .m-sheet {
    order: 2;
    flex: 1;
    min-height: 0;
    display: flex;
    flex-direction: column;
  }
  /* sheet 头：字幕|总结 页签 + 下载入口（需求5）；下拖全屏手势在此条上 */
  .m-sheet-tabs {
    flex: none;
    display: flex;
    align-items: center;
    gap: 4px;
    padding: 6px 10px 2px;
    background: var(--v2n-panel);
    touch-action: none; /* 纵向手势由 JS 接管（下拖全屏），页签点击不受影响 */
  }
  .m-tab {
    border: none;
    background: transparent;
    color: var(--v2n-text-dim);
    font-size: 15px;
    font-weight: 600;
    padding: 6px 10px;
    cursor: pointer;
    position: relative;
  }
  .m-tab.on {
    color: var(--v2n-text);
  }
  .m-tab.on::after {
    content: '';
    position: absolute;
    left: 10px;
    right: 10px;
    bottom: 0;
    height: 3px;
    border-radius: 2px;
    background: var(--v2n-accent);
  }
  .m-tab-spacer {
    flex: 1;
  }
  .m-tabs-dl {
    flex: none;
  }
  .m-tabs-fs {
    flex: none;
    margin-right: 6px;
  }
  .player-layout:not(.wide-mode) .m-swipe {
    flex: 1;
    min-height: 0;
    display: block;
    overflow: hidden;
    touch-action: pan-y; /* 纵向滚动交给面板内部，横向手势由 JS 接管 */
  }
  .player-layout:not(.wide-mode) .m-track {
    display: flex;
    width: 200%;
    height: 100%;
  }
  .player-layout:not(.wide-mode) .m-slide {
    display: flex;
    width: 50%;
    height: 100%;
    min-width: 0;
  }
  .player-layout:not(.wide-mode) .m-swipe .pane-slot {
    width: 100%;
    height: 100%;
    max-height: none;
    margin: 0;
    border-radius: 0;
  }
  .player-layout .splitter,
  .player-layout .slot-grip {
    display: none;
  }
  .player-layout .pane-slot {
    width: 100%;
    min-height: 0;
    border-radius: 10px;
  }
  /* 面板按类型排序：视频 → sheet 头 → 滑动板块（与槽位交换无关） */
  .player-layout .pane-slot.panel-video {
    order: 1;
    flex: none;
    background: #000;
    overflow: hidden;
  }
  .player-layout .pane-slot.panel-summary {
    order: 2;
    flex: none;
    height: auto;
    max-height: 80vh;
    margin-top: 10px;
  }
  .player-layout .pane-slot.panel-transcript {
    order: 3;
    flex: none;
    height: auto;
    max-height: 65vh;
    margin-top: 10px;
  }
  /* ---- 竖屏全屏（video-full，需求5）：视频容器满屏黑底，sheet 收起 ---- */
  .player-layout.video-full {
    padding: 0;
    background: #000;
  }
  .player-layout.video-full .pane-slot.panel-video {
    height: 100dvh;
    max-height: none;
    margin: 0;
    border-radius: 0;
  }
  /* 拖动中：放开 46dvh 上限，内联 height 才能实时跟手（sheet 卡片由 flex 自然下移=「卡片往下消失」） */
  .player-layout.vf-dragging .pane-slot.panel-video {
    max-height: none;
  }
  /* 进/出全屏的视频高度平滑（拖动中除外——跟手帧不需要过渡） */
  .player-layout:not(.vf-dragging) .pane-slot.panel-video {
    transition: height 0.3s ease;
  }
  /* 拖动中/全屏态：视频面板撑满容器（画面 contain 居中，上下露黑边不变形） */
  .player-layout.vf-dragging .pane-slot.panel-video .video-pane,
  .player-layout.video-full .pane-slot.panel-video .video-pane {
    width: 100%;
    height: 100%;
    aspect-ratio: auto;
    max-width: none;
    margin: 0;
  }
  /* 页签右上角的重新生成/格式切换工具行：绝对定位会盖住窄屏页签，改流内行排在页签上方。
     开关贴左+按钮组贴右（sum-loc margin-right:auto），左右各留 8px 与面板边距对称；
     原先 flex-end 聚右在内容偏宽时会向左溢出（leftGap 为负）且左间隔随内容宽漂移、无法对称 */
  .tabs-regen {
    position: static;
    max-width: none;
    padding: 0 8px 6px;
    overflow-x: auto;
    scrollbar-width: none;
    column-gap: 8px; /* 手机端收紧（基础 14px），间隔仍全部来自容器 gap */
  }
  .tabs-regen-spacer {
    display: block;
    flex: 1 1 0;
    min-width: 0;
  }
  .tabs-regen::-webkit-scrollbar {
    display: none;
  }
  .tabs-regen .sum-loc {
    margin-right: auto;
  }
  /* 按钮内边距收紧（水平 0：点按热区=文字宽+容器 gap 仍足够），保证「总结定位+编辑+重新生成+历史」375px 一行放下（el+el margin 已在基础层清零） */
  .tabs-regen .el-button {
    padding: 5px 0;
  }
  .tabs-panel :deep(.el-tabs) {
    height: auto;
    flex: 1;
    min-height: 0;
  }
  /* 文稿工具行（文稿+字幕/文章+双语+编辑字幕+重新生成）窄屏压间距挤进一行；
     极窄屏放不下时横向滑动兜底。处理中 chip 可被压缩让位 */
  .transcript-header {
    gap: 8px;
  }
  .transcript-tools {
    flex-wrap: nowrap;
    gap: 4px 6px;
    overflow-x: auto;
    scrollbar-width: none;
  }
  .transcript-tools::-webkit-scrollbar {
    display: none;
  }
  .transcript-tools .el-button {
    padding: 5px 6px;
  }
  /* EP 相邻按钮默认 12px margin 会叠加在行 gap 上（编辑字幕↔重新生成出现 18px 大空隙），统一走 gap */
  .transcript-tools .el-button + .el-button {
    margin-left: 0;
  }
  .transcript-tools :deep(.el-radio-button__inner) {
    /* 贴文字盒（宽度随文本自适应，任意字号不裁）：盒缘节奏与按钮一致，视觉间隔统一 */
    padding: 5px 4px;
  }
  .transcript-tools .regen-chip {
    flex-shrink: 1;
    min-width: 0;
  }
  .desktop-only {
    display: none !important;
  }
}

/* ---------- 手机/平板横屏（触屏+横向，2026-11-13 真机反馈重做）：左视频全高 + 右字幕/总结 sheet 两列
   （按触屏判定不按 500px 内容高——真机浏览器横屏内容区常 >500px，旧判定漏触发）。
   宽>768 时 ≤768 块不命中，本块独立成完整布局；写在 ≤768 块之后以覆盖其堆叠规则。
   桌面（hover:hover/pointer:fine）不命中，矮横窗保持桌面三区 grid */
@media (orientation: landscape) and (hover: none), (orientation: landscape) and (pointer: coarse) {
  .player-topbar {
    display: none; /* 触屏横屏同样无导航栏：返回/标题在视频 overlay（vc-top） */
  }
  .player-layout:not(.wide-mode) {
    display: grid;
    grid-template-columns: minmax(0, 1fr) 5px minmax(300px, 1fr);
    grid-template-rows: minmax(0, 1fr);
    grid-template-areas: 'video vsplit sheet';
    overflow: hidden;
    padding: 0;
  }
  .player-layout .pane-slot.panel-video {
    grid-area: video;
    height: 100%;
    max-height: none;
    margin: 0;
    border-radius: 0;
    background: #000;
    overflow: hidden;
  }
  /* 左列视频撑满全高（2026-11-13 真机反馈「横屏界面优化」）：pane 100% 高、画面 contain 居中
     ——黑边上下均匀分布（旧版 pane 按 aspect-ratio 缩、余量全堆在底部），控制条/恒显进度条
     贴面板底=屏幕底（YouTube 横屏式观感）。
     ★2026-12-05 补 max-height:none：VideoPane 里横版视频新加了 `.video-pane.is-wide`
     （height:auto + aspect-ratio + max-height:var(--video-max-h)），手机横屏 MQ 的 100vh-120px
     上限压过这里的 height:100% —— pane 只有 294px 而 slot 414px，底下露出 120px 纯黑（用户截图）。
     横屏左列本就要撑满全高、黑边交给 contain 均匀分布，故显式放开上限。 */
  .player-layout .pane-slot.panel-video .video-pane {
    width: 100%;
    height: 100%;
    aspect-ratio: auto;
    max-width: none;
    max-height: none;
    margin: 0;
  }
  .player-layout .splitter.split-v {
    grid-area: vsplit;
    display: block; /* 右列宽度可拖（pointer 拖动触屏可用） */
  }
  .player-layout .splitter.split-h {
    display: none;
  }
  .player-layout:not(.wide-mode) .m-sheet {
    grid-area: sheet;
    display: flex;
    flex-direction: column;
    min-width: 0;
    min-height: 0;
  }
  /* #45（2026-12-04）：小窗（PiP）开启 + 触屏横屏——视频槽收起后原两列网格半屏留黑。
     桌面三槽的 pipLayoutStyle 内联 grid-template-areas 里没有 sheet 区域名，.m-sheet 被排进隐式轨道，
     显式三列仍占位 → 左侧全黑。这里覆盖为单列（sheet 独占满宽），并隐藏无意义的左右拖柄。 */
  .player-layout.pip-on:not(.wide-mode) {
    grid-template-columns: minmax(0, 1fr) !important;
    grid-template-areas: 'sheet' !important;
  }
  .player-layout.pip-on:not(.wide-mode) .splitter.split-v {
    display: none !important;
  }
  .player-layout.pip-on:not(.wide-mode) .pane-slot.panel-video {
    display: none !important;
  }
  .m-sheet-tabs {
    flex: none;
    display: flex;
    align-items: center;
    gap: 4px;
    padding: 4px 10px 2px;
    background: var(--v2n-panel);
    touch-action: none;
  }
  /* 页签按钮：与竖屏同一套样式（2026-11-13 平板横屏反馈——旧版 .m-tab 只写在竖屏 MQ，
     横屏退化为浏览器原生灰按钮、无选中指示条） */
  .m-tab {
    border: none;
    background: transparent;
    color: var(--v2n-text-dim);
    font-size: 15px;
    font-weight: 600;
    padding: 6px 10px;
    cursor: pointer;
    position: relative;
  }
  .m-tab.on {
    color: var(--v2n-text);
  }
  .m-tab.on::after {
    content: '';
    position: absolute;
    left: 10px;
    right: 10px;
    bottom: 0;
    height: 3px;
    border-radius: 2px;
    background: var(--v2n-accent);
  }
  .m-tab-spacer {
    flex: 1;
  }
  .m-tabs-dl {
    flex: none;
  }
  .player-layout:not(.wide-mode) .m-swipe {
    flex: 1;
    min-height: 0;
    display: block;
    overflow: hidden;
    touch-action: pan-y; /* 右列内保留 字幕↔总结 左右滑切换 */
  }
  .player-layout:not(.wide-mode) .m-track {
    position: relative; /* 轨道内分隔条走绝对定位（脱离 flex 流），slide 保持各 50% 整宽 */
    display: flex;
    width: 200%;
    height: 100%;
  }
  /* 轨道内分栏拖柄定位在页 0 右缘（页 1 不越界漏缝）；grid 中缝 5px 由 player-layout 的列定义承担 */
  .player-layout:not(.wide-mode) .m-track .splitter.split-v {
    position: absolute;
    left: calc(50% - 5px);
  }
  .player-layout:not(.wide-mode) .m-slide {
    display: flex;
    width: 50%;
    height: 100%;
    min-width: 0;
    overflow: hidden;
  }
  .player-layout:not(.wide-mode) .m-swipe .pane-slot {
    width: 100%;
    height: 100%;
    max-height: none;
    margin: 0;
    border-radius: 0;
  }
  .player-layout .slot-grip {
    display: none; /* HTML5 drag 触屏不可用 */
  }
  .player-layout .pane-slot {
    width: auto;
  }
  /* 宽屏模式保持三区纵向整页滚动（视频上限放开） */
  .player-layout.wide-mode .pane-slot.panel-video {
    max-height: none;
  }
  /* 竖屏/横屏全屏（video-full）：块布局接管两列 grid，视频满屏 */
  .player-layout.video-full {
    display: block;
    padding: 0;
    background: #000;
  }
  .player-layout.video-full .pane-slot.panel-video {
    height: 100dvh;
    max-height: none;
    margin: 0;
    border-radius: 0;
  }
  .player-layout.video-full .m-sheet {
    display: none;
  }
  .player-layout.vf-dragging .pane-slot.panel-video {
    max-height: none;
  }
  .player-layout:not(.vf-dragging) .pane-slot.panel-video {
    transition: height 0.3s ease;
  }
  .player-layout.vf-dragging .pane-slot.panel-video .video-pane,
  .player-layout.video-full .pane-slot.panel-video .video-pane {
    width: 100%;
    height: 100%;
    aspect-ratio: auto;
    max-width: none;
    margin: 0;
  }
  /* sheet 内容工具行紧凑（横屏矮视口） */
  .tabs-regen {
    position: static;
    max-width: none;
    padding: 0 8px 4px;
    column-gap: 8px;
    overflow-x: auto;
    scrollbar-width: none;
  }
  .tabs-regen-spacer {
    display: block;
    flex: 1 1 0;
    min-width: 0;
  }
  .tabs-regen::-webkit-scrollbar {
    display: none;
  }
  .tabs-panel :deep(.el-tabs) {
    height: auto;
    flex: 1;
    min-height: 0;
  }
  .transcript-header {
    gap: 8px;
  }
  .transcript-tools {
    flex-wrap: nowrap;
    gap: 4px 8px;
  }
  .transcript-tools .el-button {
    padding: 5px 4px;
  }
  .transcript-panel :deep(.el-radio-button__inner) {
    padding: 4px 8px;
  }
}

/* ---------- 下载选项弹窗 ---------- */
.dl-opt-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 8px 0;
}
.dl-opt-hint {
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
  line-height: 1.5;
}

/* 视频信息页签的 .info-* 样式已随组件搬到 components/player/VideoInfoPane.vue */
</style>
