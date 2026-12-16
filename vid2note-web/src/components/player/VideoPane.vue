<script setup lang="ts">
import { computed, inject, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch, type Ref } from 'vue'
import { ArrowDown, ArrowLeft, ArrowRight, ChatDotRound, Close, RefreshLeft } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { shortTime } from '@/utils/format'
import { isLookupable, splitWords } from '@/utils/words'
import { renderMd } from '@/utils/markdown'
import type { LangCaps, SubLang, VideoLang } from '@/utils/lang'
import type { Cue } from '@/api/types'
import { subPrefs, setVideoDual } from '@/stores/subPrefs'
import { learnPrefs, setChunkHints } from '@/stores/learnPrefs'
import { uiPrefs } from '@/stores/uiPrefs'
import { isTouch, isNarrow, isLandscapeLow, isLandscapePhone } from '@/composables/useDevice'
import { startPipKeepalive, stopPipKeepalive, takeOverOnMount, markPipSource, clearPipSource, PIP_SUBS_PROVIDER, type PipSubsSnapshot } from '@/composables/pipKeepalive'
import { burnSubtitleBlock } from '@/utils/pipBurn'
import CtlIcon from './CtlIcon.vue'
import LearnPanel from './LearnPanel.vue'
import type { ChunkItem } from '@/api/types'
import SentMenu from './SentMenu.vue'

/**
 * 视频面板（F8 + 在线播放增强，B 站式控制条）：
 * - 双流模式（链路任务）：无声视频轨（B站在线流代理）+ 本地音轨 双元素同步，视频为时钟源；
 * - 单媒体模式（上传视频 / 音频回退）：同一套自定义控制条；
 * - B站式交互：细进度条 hover 变粗 + 时间气泡 + 缓冲条 + 拖动跳转；
 *   上一句/下一句（跳转字幕句）、倍速、字幕（主字幕语言 中文/英文/自动 + 双语副字幕行）、音量（悬浮竖滑条 + 静音）、
 *   设置（镜像画面/单集循环/自动开播，持久化）、画中画、宽屏模式、网页全屏、进入全屏（F 键）；
 * - 两段式精确 seek（技术文档 §5.6）在两种模式下均生效；
 * - 语言学习模式：AI 字幕单词可点击查词、遮挡板（盖住视频内嵌字幕，可拖动/缩放，按笔记持久化）、
 *   AB 复读区间在进度条上渲染高亮带。
 */
const props = defineProps<{
  src: string | null
  streamVideoSrc: string | null
  poster: string | null
  expectedDuration: number | null
  /** 当前句文本（AI 字幕叠加显示，随播放同步） */
  subtitle: string
  /** 双语副字幕当前句文本（''=不显示副字幕行；主副语言相同或译文未就绪时为空） */
  subtitleSec?: string
  /** 视频语言（字幕「自动」档的实际取向，菜单展示用；#38 四向化 ja/ko 只作原文语言标记） */
  videoLang?: VideoLang
  /** 语言能力矩阵（#38）：英语特化件（词块/音标/挖空/听写/词汇）按语种支持面，非英文隐藏；
   *  转发给全屏字幕板块（LearnPanel→LearnTools）并门控设置弹层「词块标注」行 */
  caps?: LangCaps
  /** 字幕译文翻译中标志（字幕菜单对应语言行提示「翻译中…」） */
  subTranslating?: { zh: boolean; en: boolean }
  /** 语言学习模式：字幕单词可点击查词；控制条功能区切换为学习功能 */
  learnMode?: boolean
  /** 学习功能开关状态（控制条按钮高亮同步） */
  learnState?: { repeat?: boolean; abActive?: boolean; maskOn?: boolean }
  /** 遮挡板开关（语言学习模式 S 键） */
  maskOn?: boolean
  /** 遮挡板几何持久化键（笔记 taskId） */
  maskKey?: string | number
  /** AB 复读区间（秒，null=未设置），进度条渲染高亮带 */
  abStart?: number | null
  abEnd?: number | null
  /** 语言学习模式全屏字幕板块：任务 id + 完整 cue（面板自持收藏/笔记/词汇数据） */
  taskId?: number
  cues?: Cue[]
  /** 学习模式字幕叠加的当前句信息（句号/笔记/收藏态，null=尚未进入句子） */
  learnActive?: { no: number; note: string; fav: boolean } | null
  /** 文稿双语同步（字幕菜单「文稿双语」，与文稿字幕始终同状态）：全屏字幕板块句行的副字幕文本（sentIdx → 译文，null=不显示） */
  panelSecTexts?: Map<number, string> | null
  panelMainTexts?: Map<number, string> | null
  /** 整句 IPA（P1）：全屏板块句卡音标行（sent.startIdx → 音标串） */
  panelIpaTexts?: Map<number, string> | null
  /** 挖空模式（P1）：全屏板块主行遮词 */
  panelCloze?: boolean
  /** 视频词频（挖空加权） */
  panelVocabFreq?: Map<string, number> | null
  /** 词块高亮（P1）：句内短语（sent.startIdx → items；null=关闭/未生成） */
  panelChunkItems?: Map<number, ChunkItem[] | null> | null
  /** 句子笔记（sentIdx → 内容）与收藏集合：文稿区与全屏字幕板块共用同一份（父级 Player 持有） */
  sentNotes?: Map<number, string>
  sentFavs?: Set<number>
  /** 单句复读锁定的句下标（sentences 序，-1=未复读）：转发给全屏字幕板块，把高亮/自动滚动钉在复读句 */
  repeatSentIdx?: number
  /** 需求5（2026-11-13）：手机端 overlay 顶部行标题（视频上方无导航栏，标题随 tap 显示自动隐藏） */
  pageTitle?: string
  /** 竖屏全屏态（Player 管理的手势/吸附）：⌄ 顶部钮=收起还原；控制条全屏钮=切换该态 */
  videoFull?: boolean
  /** 同步滚动（文稿/字幕列表跟随播放进度）：顶栏复选框移除后收进控制条设置菜单（2026-11-15） */
  syncScroll?: boolean
}>()
const emit = defineEmits<{
  (e: 'timeupdate', t: number): void
  (e: 'ended'): void
  /** 真实暂停事件（视频轨 pause；观看历史在暂停时立即上报用，2026-11-13） */
  (e: 'pause'): void
  /** 需求5 手机端：overlay ⌄（Player 侧判定：全屏态=收起还原，普通态=返回上一页） */
  (e: 'back'): void
  /** 学习模式开关（控制条常驻按钮，Player 持有状态） */
  (e: 'learnmode'): void
  (e: 'prev'): void
  (e: 'next'): void
  (e: 'update:wide', v: boolean): void
  /** 面板内（学习字幕板块）点句跳转上报：父级按主文稿同语义重钉复读句 */
  (e: 'seek', t: number): void
  /** 听写（P1）：转发全屏板块的播句事件（父级登记句尾自动暂停） */
  (e: 'dictPlay', sent: { s: number; e: number; startIdx: number }): void
  (e: 'lookup', word: string, ev: MouseEvent, context?: string): void
  (e: 'learnrepeat'): void
  (e: 'learnab'): void
  (e: 'learnabpanel'): void
  (e: 'learnabclear'): void
  (e: 'learnmask'): void
  /** 全屏字幕板块内编辑字幕落库后的 cue 整表（父级同步本地状态） */
  (e: 'cues', cues: Cue[]): void
  /** 视频字幕叠加的句子功能动作（AI讲解/收藏/笔记/复制，作用于当前句） */
  (e: 'sentaction', name: 'explain' | 'fav' | 'note' | 'copy'): void
  /** 句菜单（视频叠加/全屏板块）开合上报父级登记暂停租约：true=打开（暂停），false=关闭（可恢复） */
  (e: 'mediapause', v: boolean, id: string): void
  /** 全屏字幕板块内笔记保存 / 收藏切换上报（父级同步文稿区数据，全屏做完立即生效不必刷新） */
  (e: 'notesaved', sentIdx: number, content: string): void
  (e: 'favtoggled', sentIdx: number, fav: boolean): void
  /** 画中画开合上报（canvas 流与回退两条路径都汇到 pip ref）：父级收起视频槽位让其余面板占满 */
  (e: 'pip', v: boolean): void
  /** 全屏板块译文行编辑转发（Player 统一 i18n 整表保存） */
  (e: 'edittranslation', sentIdx: number, lang: SubLang, text: string): void
  /** 同步滚动开关（控制条设置菜单）：Player 持有状态（文稿区三处绑定共用） */
  (e: 'update:syncScroll', v: boolean): void
}>()

const PREFS_KEY = 'v2n-player-prefs-v1'

const dual = computed(() => !!props.streamVideoSrc && !!props.src)

const videoRef = ref<HTMLVideoElement>()
const audioRef = ref<HTMLAudioElement>()
const paneEl = ref<HTMLElement>()
const seekWrapEl = ref<HTMLElement>()
const expanded = ref(false)
const widescreen = ref(false)
const isPlaying = ref(false)
const buffering = ref(false)
const mediaError = ref(false)
/** 播完态（未开单集循环）：显示中央重播按钮；任何起播/拖动即退出 */
const endedState = ref(false)

function onMediaError() {
  // 签名流失效/网络断开等：明确报错并可重试，而不是永远停在「加载中…」
  mediaError.value = true
  buffering.value = false
}

function mediaRetry() {
  mediaError.value = false
  buffering.value = true
  videoRef.value?.load()
  audioRef.value?.load()
}
const pip = ref(false)
// 画中画开合上报父级（开=视频槽位收起、其余面板占满；关=恢复）——canvas 流/回退元素级两条路径都改 pip ref，此处统一汇出
watch(pip, (v) => emit('pip', v))
/* Canvas 烧字幕画中画：元素级 PiP 的小窗里无法显示 DOM 叠加字幕（浏览器限制，Safari 除外），改为把
 * 「视频帧 + 当前字幕」实时绘制到 canvas，PiP 窗口显示 canvas 流——字幕烧进画面，天然随小窗比例缩放；
 * 烧不烧字幕跟随字幕开关（subOn=主字幕语言非 off，关闭时只烧画面不烧字幕）；声音仍由主文档的视频/音轨播放。 */
const pipVideoRef = ref<HTMLVideoElement | null>(null)
let pipCanvas: HTMLCanvasElement | null = null
let pipStream: MediaStream | null = null
let pipRafId = 0
/** 画布流载体是否已预热到 have-metadata（见 warmPipCarrier；点击时可跳过所有 await） */
let pipWarmed = false
/** 烧帧 canvas 高度上限：桌面 1080p；触屏/窄屏 720p——移动 GPU 逐帧大画布 drawImage+captureStream
 *  会加重整页合成压力（真机反馈：PiP 开启后页面白膜闪烁更频繁），小窗显示 720p 足够 */
const PIP_MAX_H = isTouch.value || isNarrow.value ? 720 : 1080
/** #33 iPhone Safari 专有 presentation mode 通道与「页面卸载仍保活」语义不兼容——常驻/离开自动开
 *  两开关仅标准 Document PiP 环境提供（iOS 维持现状离开即关，开关不渲染） */
const isWkPipEnv = typeof HTMLVideoElement.prototype.webkitSetPresentationMode === 'function'
/** Player 提供的字幕快照构建器（卸载移交时按当前语言配置逐 cue 取文本，保活侧按 currentTime 自查烧帧） */
const pipSubsProvider = inject<(() => PipSubsSnapshot | null) | null>(PIP_SUBS_PROVIDER, null)
/** #33 同任务返回：保活期间在播→页面媒体可播后接着播（onCanplay 消费，优先于 autoStart 语义） */
const keepaliveWasPlaying = ref(false)

/** 收口画布流。keepWarm=true：用户只是关闭小窗（面板回来了），保留 canvas/流/载体预热度，
 *  下次点击小窗仍无需 await（流 640x360 静置成本极低，避免「关一次→再点又失败」的回归）。 */
function stopCanvasPip(keepWarm = false) {
  // 先退出小窗再停流：离开笔记页/组件卸载时 PiP 窗口必须跟着关闭——只停流不清窗，
  // 小窗会定格在最后一帧悬挂（实测 Edge 中载体元素随页面卸载移除后并不自动退出 PiP）；
  // canvas 流与元素级回退（主视频入 PiP）两条路径都靠这里收口，exitPictureInPicture 对
  // 已在退出的窗口重复调用会被拒，catch 吞掉即可
  if (document.pictureInPictureElement) {
    document.exitPictureInPicture().catch(() => {})
  }
  if (pipRafId) {
    cancelAnimationFrame(pipRafId)
    pipRafId = 0
  }
  if (keepWarm && pipCanvas && pipStream) {
    const pvw = pipVideoRef.value
    pvw?.pause() // 定格预热帧（不要继续 play：暂停态不耗资源，重开时再联动）
    pipWarmed = true
    clearPipSource(props.taskId ?? null) // 小窗已关：清除「返回标签页回播放器」的来源标记
    pip.value = false
    return
  }
  pipStream?.getTracks().forEach((t) => t.stop())
  pipStream = null
  clearPipSource(props.taskId ?? null)
  const pv = pipVideoRef.value
  if (pv) {
    try {
      pv.srcObject = null
    } catch {
      /* ignore */
    }
  }
  pipCanvas = null
  pipWarmed = false // 流已停：下次开小窗需重新预热
  pip.value = false
}

function onPipLeave() {
  stopCanvasPip(true) // 用户关小窗（面板恢复显示）：停绘制但保留预热，下次点击仍走同步路径
}

/** PiP 系统控件作用的是 canvas 流载体：⏯ 联动回主视频（播完态 playAll 会自动回零重播）。
 *  pipMirrorQuietUntil 窗内的 play/pause 是本方镜像调用触发的（非 PiP 窗口操作），忽略防反向联动 */
let pipMirrorQuietUntil = 0
function pipMirrorQuiet() {
  pipMirrorQuietUntil = performance.now() + 300
}
function onPipMediaPause() {
  if (pip.value && performance.now() >= pipMirrorQuietUntil) pauseAll()
}
function onPipMediaPlay() {
  if (pip.value && performance.now() >= pipMirrorQuietUntil) playAll()
}

/** 主视频播放/暂停镜像到 canvas 流载体：PiP 窗口的 ⏯ 按钮状态与真实播放态一致（暂停=小窗画面定格） */
watch(isPlaying, (playing) => {
  if (!pip.value) return
  const pv = pipVideoRef.value
  if (!pv) return
  pipMirrorQuiet()
  if (playing) pv.play().catch(() => {})
  else pv.pause()
})

function drawPipFrame() {
  paintPipFrame()
  pipRafId = requestAnimationFrame(drawPipFrame)
}

/** 单帧绘制（预热与 rAF 循环共用）：视频帧未解码/画布被污染时只保留底色，绝不抛错
 *  （预热发生在挂载早期，此时主视频 readyState 常为 0，drawImage 会抛 InvalidStateError） */
function paintPipFrame() {
  const canvas = pipCanvas
  if (!canvas) return
  const v = videoRef.value
  let w = v?.videoWidth || 640
  let h = v?.videoHeight || 360
  if (h > PIP_MAX_H) {
    w = Math.round((w * PIP_MAX_H) / h)
    h = PIP_MAX_H
  }
  if (canvas.width !== w || canvas.height !== h) {
    canvas.width = w
    canvas.height = h
  }
  const ctx = canvas.getContext('2d')
  if (!ctx) return
  ctx.fillStyle = '#000'
  ctx.fillRect(0, 0, w, h)
  if (v && v.readyState >= 2) {
    try {
      ctx.drawImage(v, 0, 0, w, h)
    } catch {
      /* 未解码/跨域污染：保留底色即可 */
    }
  }
  // 字幕开关关闭（sel=off）时只烧画面；主/副行文本与页面叠加同源（props.subtitle/subtitleSec）——
  // 绘制逻辑抽 utils/pipBurn（#33 保活会话在组件卸载后继续烧帧，口径共用）
  const main = subOn.value ? (props.subtitle || '').trim() : ''
  const sec = subOn.value ? (props.subtitleSec || '').trim() : ''
  if (main || sec) burnSubtitleBlock(ctx, w, h, main, sec)
}

/** 画布流载体是否已预热到 have-metadata（点击时可跳过所有 await，回到同步手势路径） */

/** 建立 canvas 流并把载体预热到 readyState≥1。
 *  ★2026-12-05 真因（有头 Edge 实测）：requestPictureInPicture 要求载体 metadata 已加载，
 *  否则抛 `InvalidStateError: Metadata for the video element are not loaded yet`。原实现「点击时才建流
 *  + 只等 120ms 就发请求」，机器稍慢（首个 MediaStream 帧还没送达）必失败；headless 恰好够快，
 *  所以前两轮探针全绿、用户实测全挂。修法：挂载即预热（muted 播放到 metadata 后暂停定格，
 *  不烧帧不耗 CPU），点击时载体早已就绪 → 无需任何 await。 */
async function warmPipCarrier(ms = 3000): Promise<boolean> {
  const pv = pipVideoRef.value
  if (!pv) return false
  if (pipWarmed && pipStream && pv.srcObject === pipStream && pv.readyState >= 1) return true
  if (!pipCanvas || !pipStream) {
    pipCanvas = document.createElement('canvas')
    pipCanvas.width = 640
    pipCanvas.height = 360
    // 先 getContext 再 captureStream（实测反序偶发零帧）；预填底色保证首帧有像素
    const ctx0 = pipCanvas.getContext('2d')
    if (ctx0) {
      ctx0.fillStyle = '#000'
      ctx0.fillRect(0, 0, pipCanvas.width, pipCanvas.height)
    }
    pipStream = pipCanvas.captureStream(30)
  }
  if (pv.srcObject !== pipStream) pv.srcObject = pipStream
  paintPipFrame()
  pv.play().catch(() => {}) // muted 载体：播放才会产出帧/进入 have-metadata
  if (pv.readyState >= 1) {
    pv.pause()
    pipWarmed = true
    return true
  }
  const ok = await new Promise<boolean>((resolve) => {
    let done = false
    const fin = (v: boolean) => {
      if (done) return
      done = true
      resolve(v)
    }
    pv.addEventListener('loadedmetadata', () => fin(true), { once: true })
    setTimeout(() => fin(pv.readyState >= 1), ms)
  })
  if (ok) {
    pv.pause() // 定格预热帧；真正进 PiP 时再按主视频播放态联动
    pipWarmed = true
  }
  return ok
}
const cur = ref(0)
const duration = ref(0)
const vidH = ref(0)
const volume = ref(100)
const muted = ref(false)
let lastVol = 100
/** 视频真实宽高比（loadedmetadata 时更新），面板盒子据此自适应，杜绝黑边 */
const videoAspect = ref(1.7778)
/** 2026-12-05：横版/方版（aspect ≥ 1）→ 容器按 aspect-ratio 自适应高度（无上下黑边）；
 *  竖版仍走「满宽 + maxH」以保持 #46 的满槽宽观感。 */
const isWideAspect = computed(() => (videoAspect.value || 1.7778) >= 1)

/* ---------- B 站式偏好（倍速/设置/清晰度），持久化；字幕语言开关在 stores/subPrefs（全局） ---------- */
const rate = ref(1)
/** 字幕总开关 = 主字幕语言选择非 off（off/中文/英文/自动） */
const subOn = computed(() => subPrefs.sel !== 'off')
/* ---------- 双语按行编辑的语言判定（与 Player mainLang/transcriptSecLang 同口径，供全屏板块 SentRow） ---------- */
const lpMainLang = computed<VideoLang>(() =>
  subPrefs.sel === 'zh' || subPrefs.sel === 'en' ? subPrefs.sel : (props.videoLang ?? 'en'),
)
const lpSecLang = computed<SubLang | null>(() =>
  subPrefs.transcriptDual && subPrefs.sec !== lpMainLang.value ? subPrefs.sec : null,
)
const mirror = ref(false)
const loopOne = ref(false)
const autoStart = ref(true)
/** #33 画中画常驻：离开播放器页面 PiP 不关（用户手关；回到同一笔记自动接管进度续播） */
const pipStay = ref(false)
/** #33 离开自动开启（仅常驻开启时生效）：离开播放器时自动请求 PiP，手势过期被拒=静默跳过 */
const pipAutoLeave = ref(false)
/** 原画哨兵值（仅播放菜单内部用；0 已被「自动」占用）：下发 q=0，后端按无高度上限解析。声明在偏好恢复 try 块之前（const 无提升，勿下移） */
const Q_ORIGINAL = -1
/** 清晰度偏好：-1=原画，1080/720/480/360，0=自动（按网络状况选档），默认自动 */
const qualityPref = ref(0)

try {
  const o = JSON.parse(localStorage.getItem(PREFS_KEY) || '{}')
  if ([0.5, 0.75, 1, 1.25, 1.5, 2].includes(o.rate)) rate.value = o.rate
  if (typeof o.mirror === 'boolean') mirror.value = o.mirror
  if (typeof o.loop === 'boolean') loopOne.value = o.loop
  if (typeof o.auto === 'boolean') autoStart.value = o.auto
  if (typeof o.pipStay === 'boolean') pipStay.value = o.pipStay
  if (typeof o.pipAutoLeave === 'boolean') pipAutoLeave.value = o.pipAutoLeave
  if (o.q === Q_ORIGINAL || o.q === 0 || o.q === 1080 || o.q === 720 || o.q === 480 || o.q === 360) qualityPref.value = o.q
} catch {
  /* 持久化数据损坏时用默认偏好 */
}
watch([rate, mirror, loopOne, autoStart, pipStay, pipAutoLeave, qualityPref], () => {
  try {
    localStorage.setItem(PREFS_KEY, JSON.stringify({ rate: rate.value, mirror: mirror.value, loop: loopOne.value, auto: autoStart.value, pipStay: pipStay.value, pipAutoLeave: pipAutoLeave.value, q: qualityPref.value }))
  } catch {
    /* ignore */
  }
})
watch(pipStay, (v) => {
  if (!v) pipAutoLeave.value = false // ② 仅①开启时生效：关①联动关②
})

// immediate：持久化恢复的倍速发生在本 watch 注册之前，注册后再改才生效；
// 但双流下 audio 元素加载更晚且无 loadedmetadata 处理 → 音频轨停留在 1x，
// alignTracks 每 ~0.5s 把音频强拉到视频位置=持续跳音。onAudioMeta 补上加载时的倍速写入。
watch(rate, (r) => {
  if (videoRef.value) videoRef.value.playbackRate = r
  if (audioRef.value) audioRef.value.playbackRate = r
}, { immediate: true })

function onAudioMeta() {
  const a = audioRef.value
  if (!a) return
  a.playbackRate = rate.value
  // 进度恢复对齐音轨：音轨元数据晚到且已被 alignTracks 追上时容差跳过，避免回拉
  if (restorePos != null) {
    if (Math.abs(a.currentTime - restorePos) > 0.5) a.currentTime = restorePos
    restorePos = null
  }
}
function setRate(r: number) {
  rate.value = r
  rateOpen.value = false
}

/** 倍速循环切换（快捷键用）：2 → 1.5 → 1.25 → 1 → 0.75 → 0.5 → 2 */
function cycleRate() {
  const list = [2, 1.5, 1.25, 1, 0.75, 0.5]
  setRate(list[(list.indexOf(rate.value) + 1) % list.length])
}

function applyVolume() {
  const target = dual.value ? audioRef.value : videoRef.value
  if (!target) return
  const vol = muted.value ? 0 : volume.value
  target.volume = vol / 100
  if (!dual.value) (target as HTMLVideoElement).muted = muted.value
}

/**
 * 双流主视频恒静音守卫（2026-11-13 重音修复）：主 video 播的是代理视频流——多数平台为无声
 * DASH 视频轨，但 muxed 直链平台（如头条回退）流自带音轨，声音全靠 muted 属性压住。
 * 元素级 PiP 的系统控件/iOS 系统小窗可能解除 muted（applyVolume 在 dual 下不管理 video.muted，
 * 解除后无人纠正）→ 代理流声音与本地音轨 audio.m4a 同时播 = 重音。volumechange 强制压回。
 */
function onMainVolChange() {
  const v = videoRef.value
  if (dual.value && v && !v.muted) v.muted = true
}
watch([volume, muted, dual], applyVolume)
function toggleMute() {
  if (muted.value || volume.value === 0) {
    muted.value = false
    if (!volume.value) volume.value = lastVol || 100
  } else {
    muted.value = true
  }
}
watch(volume, (v) => {
  if (v > 0) lastVol = v
})

/** 滑条显示值：静音时固定 0（滑块落底，与图标/数值一致）；拖动非 0 自动取消静音；取消静音由 volume 原值恢复静音前音量 */
const sliderVol = computed<number>({
  get: () => (muted.value ? 0 : volume.value),
  set: (v) => {
    volume.value = v
    if (v > 0) muted.value = false
  },
})

/* ---------- 清晰度（双流在线模式可选；默认 720P 准高清；「自动」按网络状况选档，卡顿自动降档；
   「原画」=无高度上限取平台最高可播 H.264 档（多数平台即 1080P），2026-11-13 新增；Q_ORIGINAL 声明在偏好区） ---------- */
type QualityTier = 1080 | 720 | 480 | 360
const QUALITY_OPTIONS: { h: number; label: string }[] = [
  { h: Q_ORIGINAL, label: '原画' },
  { h: 1080, label: '1080P 高清' },
  { h: 720, label: '720P 准高清' },
  { h: 480, label: '480P 标清' },
  { h: 360, label: '360P 流畅' },
]
const qualityOpen = ref(false)

function labelOfTier(h: number): string {
  return QUALITY_OPTIONS.find((o) => o.h === h)?.label ?? '自动'
}

/** 实际播放像素高度 → 最近档位（loadedmetadata 后按真实分辨率展示，平台无该档位时反映回落结果） */
function tierOfHeight(h: number): QualityTier {
  if (h >= 900) return 1080
  if (h >= 600) return 720
  if (h >= 420) return 480
  return 360
}

/** 网络状况估速选档（Network Information API，Chrome）；拿不到信号保守取 720P */
function autoHeight(): QualityTier {
  try {
    const c = (navigator as Navigator & { connection?: { saveData?: boolean; downlink?: number; effectiveType?: string } })
      .connection
    if (c?.saveData) return 360
    if (c && typeof c.downlink === 'number' && c.downlink > 0) {
      if (c.downlink >= 8) return 1080
      if (c.downlink >= 3) return 720
      if (c.downlink >= 1) return 480
      return 360
    }
    if (c?.effectiveType === '3g') return 480
    if (c?.effectiveType === '2g' || c?.effectiveType === 'slow-2g') return 360
  } catch {
    /* ignore */
  }
  return 720
}

/** 自动档当前取值：打开新视频时重估，播放卡顿时降一档 */
const autoH = ref<QualityTier>(720)

/** 双流视频实际加载地址（签名流地址 + q 档位参数），换清晰度即换此地址 */
const streamSrc = ref<string | null>(null)
function buildStreamUrl(h: number): string | null {
  const base = props.streamVideoSrc
  return base ? base + (base.includes('?') ? '&' : '?') + 'q=' + h : null
}

let pendingSeek: number | null = null
let pendingPlay = false

/** 切换清晰度：记住进度与播放状态，换流载入后恢复（本地音轨不动，loadedmetadata 后对齐） */
function switchQuality(h: number) {
  const url = buildStreamUrl(h)
  const v = videoRef.value
  if (!url || !v || url === streamSrc.value) return
  pendingSeek = currentTime() // 取有效进度：视频轨卡住/被挂起时以音频轨为准，恢复后不倒退
  pendingPlay = !v.paused
  suppressUntil = performance.now() + 2000
  pauseAll()
  buffering.value = true
  streamSrc.value = url
}

function setQuality(pref: number) {
  qualityOpen.value = false
  if (pref === qualityPref.value) return
  qualityPref.value = pref
  if (pref === 0) autoH.value = autoHeight()
  switchQuality(pref === 0 ? autoH.value : pref === Q_ORIGINAL ? 0 : pref)
}

/** 卡顿降档：自动档下 waiting 持续 6s 降一档（网速突变兜底），恢复播放即取消 */
let stallTimer: number | undefined
function clearStallTimer() {
  window.clearTimeout(stallTimer)
  stallTimer = undefined
}
function onVideoWaiting() {
  buffering.value = true
  if (qualityPref.value !== 0 || !dual.value) return
  clearStallTimer()
  stallTimer = window.setTimeout(() => {
    stallTimer = undefined
    if (qualityPref.value !== 0) return
    const down: QualityTier = autoH.value === 1080 ? 720 : autoH.value === 720 ? 480 : 360
    if (down < autoH.value) {
      autoH.value = down
      switchQuality(down)
    }
  }, 6000)
}
function onBufferDone() {
  buffering.value = false
  mediaError.value = false // 数据成功到达=错误自愈（如网络恢复后重试成功）
  clearStallTimer()
}

/** 控制条清晰度展示：双流显示所选档（自动档显示实时估速结果）；单媒体显示实际分辨率 */
const qualityLabel = computed(() => {
  if (!dual.value) {
    const h = vidH.value
    if (h >= 2000) return '4K 超清'
    return labelOfTier(tierOfHeight(h))
  }
  if (qualityPref.value === Q_ORIGINAL) {
    return vidH.value ? `原画(${labelOfTier(tierOfHeight(vidH.value))})` : '原画'
  }
  const req = qualityPref.value === 0 ? autoH.value : qualityPref.value
  if (qualityPref.value === 0) return `自动(${labelOfTier(req)})`
  return vidH.value ? labelOfTier(tierOfHeight(vidH.value)) : labelOfTier(req)
})

/** 板块态短清晰度标签（2026-11-04 用户反馈：板块打开时控制条缩进视频区，长标签
 *  「自动(480P 标清)」占宽过大把功能按钮挤到第二行且被屏底裁掉——短格式保单行放下） */
const shortQualityLabel = computed(() => {
  const m = /(\d+P|4K)/.exec(qualityLabel.value)
  const tier = m ? m[1] : ''
  if (qualityLabel.value.startsWith('自动')) return `自动·${tier}`
  if (qualityLabel.value.startsWith('原画')) return `原画·${tier}`
  return tier
})

/** B 站式控制条：鼠标移动显示，静止 2.5s 或移出后（播放中）隐藏 */
const controlsVisible = ref(true)

/* ---------- 弹出菜单（桌面 hover 展开，触屏点击开合） ---------- */
const rateOpen = ref(false)
const volOpen = ref(false)
const setOpen = ref(false)
/** AB 复读按钮的 hover 菜单（学习模式）：开始/停止、选取区间、清除区间 */
const abMenuOpen = ref(false)
/** AB 区间是否已设置（菜单显示当前区间/清除项用） */
const abRangeSet = computed(() => props.abStart != null && props.abEnd != null)
/** 主字幕语言选择（关闭/中文/英文）；双语开关与副字幕语言在菜单内直接改 subPrefs。
 *  选「关闭」= 全部字幕关掉：双语（含关联的文稿双语）一并写透关闭 */
function pickSub(sel: 'off' | 'zh' | 'en' | 'auto') {
  if (sel === 'off' && subPrefs.dual) setVideoDual(false, props.videoLang ?? undefined)
  subPrefs.sel = sel
}
/** 双语开关：开启时自带识别视频语言（主字幕=视频语言、副字幕=另一语言），见 subPrefs.setVideoDual */
function onDualToggle(ev: Event) {
  setVideoDual((ev.target as HTMLInputElement).checked, props.videoLang ?? undefined)
}

/** 字幕快捷开关（手机端功能行 CC 图标，2026-11-15）：开=主字幕跟随视频语言单语显示——
 *  显式关掉画面双语（「不是双语」，直接写 dual 不走 setVideoDual，避免联动关掉文稿双语）；关=关闭字幕。
 *  主/副字幕语言与双语设置保留在 ⚙更多弹层（手机）与字幕菜单（桌面）不动 */
function toggleCcSub() {
  // 用户手动动字幕开关：置 dualTouched（此后买家默认双语不再强开，见 subPrefs.applySessionDualDefault）
  subPrefs.dualTouched = true
  subPrefs.dualDefaultApplied = false
  if (subPrefs.sel === 'off') {
    // #38：sel 是目标档位（off/zh/en/auto），ja/ko 不落具体档 → auto（mainLang 回落视频语言显示原文）
    const vl = props.videoLang
    subPrefs.sel = vl === 'zh' || vl === 'en' ? vl : vl === 'ja' || vl === 'ko' ? 'auto' : 'en'
    if (subPrefs.dual) subPrefs.dual = false
  } else {
    subPrefs.sel = 'off'
  }
}

/** 同步滚动开关（控制条设置菜单行）：状态在 Player（文稿区三处绑定共用），回传父级 */
function onSyncScrollToggle(ev: Event) {
  emit('update:syncScroll', (ev.target as HTMLInputElement).checked)
}

/* 需求5 手机端控制条形态（竖屏窄屏/触屏横屏——真机横屏内容区常 >500px，按触屏判定不漏）：
   顶部 overlay 行 + 重排控制条 + ⚙更多底部弹层；桌面（hover:hover/pointer:fine）恒为桌面控制条 */
const mobileCtl = computed(() => isNarrow.value || isLandscapeLow.value || isLandscapePhone.value)
/** ⚙更多底部弹层（手机端）：清晰度/倍速/字幕/音量/画中画/上一句/下一句/设置开关全部收纳 */
const moreOpen = ref(false)
/**
 * ⚙更多挂载点（二轮反馈 2026-11-13）：非沉浸态挂 body（position:fixed=窗口底部展开，
 * 视频未全屏时面板不再被压在视频面板内太小）；沉浸态（系统全屏/网页全屏/竖屏全屏）挂面板根
 * ——全屏 top layer 外的 body fixed 不可见（WordPopup 同款坑）。fixed 在容器查询
 * （container-type 布局包含）内会被劫持为相对面板定位，但沉浸态面板=满视口，等价窗口底部。
 */
const moreTarget = computed(() =>
  (fullscreen.value || expanded.value || props.videoFull) && paneEl.value ? paneEl.value : 'body',
)

/* 设置弹层二级页「更多选项」（2026-11-15 用户需求：不常用项移入二级页——镜像/单集循环/画中画/宽屏/网页全屏；
   返回钮回常用项；整个弹层关闭后下次打开回首页） */
const setMoreOpen = ref(false)
watch(setOpen, (v) => {
  if (!v) setMoreOpen.value = false
})

/* 弹出菜单统一点击开合（2026-11-15 用户需求：桌面 hover 移入不再展开面板/出提示气泡，
   点图标展开、再点同一图标关闭、点外部关闭——触屏行为原样，两端口径一致） */
const touchMode = isTouch
type PopName = 'quality' | 'rate' | 'vol' | 'set' | 'abmenu'
const popRefs: Record<PopName, Ref<boolean>> = { quality: qualityOpen, rate: rateOpen, vol: volOpen, set: setOpen, abmenu: abMenuOpen }
/** 只响应真实输入（isTrusted）：部分自动化/嵌入环境一次点击会追加派发一个合成 click，导致开了又关 */
let lastPopToggle: { name: PopName | ''; t: number } = { name: '', t: 0 }
function popToggle(n: PopName, e?: Event) {
  if (e && !e.isTrusted) return
  const now = performance.now()
  if (lastPopToggle.name === n && now - lastPopToggle.t < 350) return
  lastPopToggle = { name: n, t: now }
  const next = !popRefs[n].value
  closeAllPops()
  popRefs[n].value = next
  showControls() // 点开后重新计时，菜单打开期间 anyPopOpen 守卫阻止自动隐藏
}
function closeAllPops(except?: PopName) {
  for (const k of Object.keys(popRefs) as PopName[]) {
    if (k !== except) popRefs[k].value = false
  }
}
function onDocClick(e: MouseEvent) {
  const t = e.target
  if (!(t instanceof Element) || !t.closest('.pop-wrap')) closeAllPops()
}

/* ---------- 进度条：hover 时间气泡 + 缓冲 + 拖动 ---------- */
const bufferedPct = ref(0)
const hoverT = ref<number | null>(null)
const hoverX = ref(0)
const dragging = ref(false)
const dragT = ref(0)
let dragWasPlaying = false

const total = computed(() => duration.value || props.expectedDuration || 0)
const playedPct = computed(() => {
  if (!total.value) return 0
  const t = dragging.value ? dragT.value : cur.value
  return Math.min(100, Math.max(0, (t / total.value) * 100))
})

function onProgress() {
  const v = videoRef.value
  if (!v || !v.duration || !v.buffered.length) return
  bufferedPct.value = Math.min(100, (v.buffered.end(v.buffered.length - 1) / v.duration) * 100)
}

function seekPos(e: MouseEvent): { t: number; x: number } {
  const el = seekWrapEl.value
  if (!el) return { t: 0, x: 0 }
  const r = el.getBoundingClientRect()
  const x = Math.min(Math.max(e.clientX - r.left, 0), r.width)
  return { t: (x / r.width) * total.value, x }
}
function onSeekHover(e: MouseEvent) {
  const p = seekPos(e)
  hoverT.value = p.t
  hoverX.value = p.x
}
function onSeekLeave() {
  if (!dragging.value) hoverT.value = null
}
/** 按住拖动：暂停预览，松手落点（保持拖动前播放状态），B 站式两段式 seek 保证精确。
 *  Pointer 事件统一鼠标与触屏（触屏拖动需配合 .seek-wrap 的 touch-action:none 阻止页面滚动） */
function startSeekDrag(e: PointerEvent) {
  const v = videoRef.value
  if (!v || !total.value) return
  const p = seekPos(e)
  dragT.value = p.t
  hoverT.value = p.t
  hoverX.value = p.x
  dragging.value = true
  dragWasPlaying = !v.paused
  pauseAll()
  const move = (ev: PointerEvent) => {
    const q = seekPos(ev)
    dragT.value = q.t
    hoverT.value = q.t
    hoverX.value = q.x
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    dragging.value = false
    hoverT.value = null
    seekTo(dragT.value, dragWasPlaying)
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}

/* ---------- 播放核心（双流同步 / 两段式 seek，保持原有逻辑） ---------- */
let seekToken = 0
let suppressUntil = 0
let hideTimer: number | undefined
let autoTried = false
/** 自动恢复播放阻断窗：查词暂停期间，seek 的两段式恢复/兜底不得自动起播 */
let autoResumeBlockedUntil = 0
function blockAutoResume(ms = 3000) {
  autoResumeBlockedUntil = performance.now() + ms
}
function canAutoResume(): boolean {
  return performance.now() >= autoResumeBlockedUntil
}

/** 程序化循环静默窗（单句/AB 复读回跳、单集循环）：窗内 play/pause 状态变化不唤醒控制条与光标，
 *  否则每次循环回跳都把进度条拉出来又收回去。用户鼠标移动（mousemove→showControls）不受影响，
 *  窗口只压掉 seekTo/pauseAll 自身触发的状态事件；时长覆盖 两段式 seek + seeked 恢复 + 1.2s 兜底起播 */
let quietMediaUntil = 0

function showControls() {
  controlsVisible.value = true
  armHide()
}

/** 面板悬停显示控制条：仅桌面真实鼠标生效。触屏点按会合成 mouseenter/mousemove/mouseleave——
 *  mouseenter 先于 click 点亮 → onVideoTap 误判「已显」走隐藏分支（真机单击唤不回进度条真因） */
function onPaneHover() {
  if (touchMode.value) return
  showControls()
}
function onPaneLeave() {
  if (touchMode.value) return
  hideNow()
}

/** 有弹出菜单打开或正在拖进度条时不自动隐藏 */
function anyPopOpen(): boolean {
  return rateOpen.value || volOpen.value || setOpen.value || qualityOpen.value || abMenuOpen.value || moreOpen.value || dragging.value
}

/** 鼠标静止后隐藏（暂停时同样生效，B 站式）；触屏无 hover 悬停确认，延时放宽到 7s（用户反馈 4s 消失太快） */
function armHide() {
  window.clearTimeout(hideTimer)
  hideTimer = window.setTimeout(() => {
    if (anyPopOpen()) {
      armHide()
      return
    }
    controlsVisible.value = false
  }, touchMode.value ? 7000 : 2000)
}

/** 移出播放区：延迟隐藏，给用户反应时间 */
function hideNow(delay = 800) {
  window.clearTimeout(hideTimer)
  hideTimer = window.setTimeout(() => {
    if (anyPopOpen()) return
    controlsVisible.value = false
  }, delay)
}

const fullscreen = ref(false)
const onFsChange = () => {
  // 只认本面板发起的全屏：导图等元素 requestFullscreen 时不得误置面板全屏态
  fullscreen.value = document.fullscreenElement != null && document.fullscreenElement === paneEl.value
}

async function toggleFullscreen() {
  const el = paneEl.value
  if (!el) return
  try {
    if (document.fullscreenElement) await document.exitFullscreen()
    else await el.requestFullscreen()
  } catch {
    // 内嵌环境可能不支持全屏
  }
  showControls()
}

/** iPhone Safari 专有 presentation mode（标准 Document PiP API 之外的画中画通道） */
declare global {
  interface HTMLVideoElement {
    webkitSetPresentationMode?: (mode: string) => void
    webkitPresentationMode?: string
  }
}

/** 元素级画中画请求：标准 Document PiP API 优先；iPhone Safari 没有该 API，
 *  用 webkit 专有 presentation mode 切换（小窗 ⏯ 由系统接管，状态经 webkitpresentationmodechanged 同步） */
async function requestElPip(el: HTMLVideoElement): Promise<void> {
  const wk = el as HTMLVideoElement & { webkitSetPresentationMode?: (m: string) => void }
  if (typeof wk.webkitSetPresentationMode === 'function') {
    wk.webkitSetPresentationMode('picture-in-picture')
    return
  }
  await el.requestPictureInPicture()
}

/** iPhone webkit presentation mode 变化：同步 pip 状态（该路径不派发 enter/leavepictureinpicture 事件） */
function onWkPipMode(e: Event) {
  const el = e.target as HTMLVideoElement & { webkitPresentationMode?: string }
  if (el.webkitPresentationMode === 'picture-in-picture') pip.value = true
  else if (el === videoRef.value) pip.value = false
}

async function togglePip() {
  // 已在画中画：关闭小窗（leavepictureinpicture 回调会停绘制、恢复主文档显示）
  if (pip.value) {
    try {
      if (document.pictureInPictureElement) await document.exitPictureInPicture()
      else videoRef.value?.webkitSetPresentationMode?.('inline')
    } catch {
      /* ignore */
    }
    stopCanvasPip(true) // 保留预热：再次点击小窗时无需重新等 metadata
    return
  }
  stopPipKeepalive() // #33 保活会话仍在时先收口（挂载接管已关，防御性兜底防双烧帧/双声）
  await openCanvasPip()
}

/** 打开 canvas 烧字幕画中画（togglePip 与 #33 离开自动开启共用）：成功返回 true（pip=true）。
 *  ★2026-12-05 第三次修复（前两次 headless 绿、用户实测挂，见 warmPipCarrier 注释）：
 *  点击时若预热未完成，最多等 300ms 载体 metadata —— 但 PiP 请求必须在**手势有效期**内发出。
 *  Edge（Chromium）对 requestPictureInPicture 的用户手势要求是「上一次用户交互后的短暂窗口」，
 *  实测 300ms 内的 await 仍可成功；若预热已完成（绝大多数情况）则全程同步、无竞态。 */
async function openCanvasPip(): Promise<boolean> {
  const v = videoRef.value
  const pv = pipVideoRef.value
  if (!v || !pv) return false
  try {
    if (!pipWarmed) {
      // 预热没赶上（挂载就点/预热失败）：现场补一次，最长 300ms
      const ok = await warmPipCarrier(300)
      if (!ok) {
        ElMessage.warning('小窗准备中，请稍候再点一次')
        return false
      }
    }
    // 让载体有实时帧（预热阶段是暂停定格帧，小窗里必须是动态画面）
    drawPipFrame()
    pipMirrorQuiet()
    pv.play().catch(() => {})
    if (!isPlaying.value) {
      pipMirrorQuiet()
      pv.pause() // 主视频本就暂停：载体定格当前帧，PiP 的 ⏯ 按钮直接显示播放态
    }
    // 载体已预热到 readyState≥1 且流持续供帧：此处不再有 await，请求全程在手势窗口内
    await requestElPip(pv)
    markPipSource(props.taskId ?? null) // 记录来源：切走标签页再回来时自动落回本播放器
    pip.value = true // PiP 已建立，此时再把状态同步给父组件（父组件收槽位 → 界面切换为「小窗中」）
    return true
  } catch (err) {
    const name = (err as { name?: string })?.name ?? ''
    // 兜底重试：极慢机器上首个流帧也可能撞上「metadata 尚未加载」（InvalidStateError）。
    // 此时手势窗口通常仍有效——等 metadata 就绪后重试一次，而不是直接把失败抛给用户。
    if (name === 'InvalidStateError' && !pipWarmed) {
      try {
        const ok2 = await warmPipCarrier(1500)
        if (ok2) {
          drawPipFrame()
          pipMirrorQuiet()
          pv.play().catch(() => {})
          if (!isPlaying.value) {
            pipMirrorQuiet()
            pv.pause()
          }
          await requestElPip(pv)
          markPipSource(props.taskId ?? null)
          pip.value = true
          return true
        }
      } catch {
        /* 落到下方失败收口 */
      }
    }
    stopCanvasPip()
    // 失败分类提示（原来一律静默，用户只看到「点了没反应」）
    if (name === 'NotAllowedError') ElMessage.warning('浏览器拒绝了小窗请求，请再点一次「小窗」按钮')
    else if (name === 'NotSupportedError') ElMessage.error('当前浏览器不支持画中画（需 Chrome/Edge 等桌面版）')
    // canvas 方案失败（极老环境）→ 回退元素级 PiP（仅画面）。
    // 双流不回退（2026-11-13 重音修复）：主 video 是代理流，进系统小窗后控件/iOS 可能解除
    // muted——muxed 直链平台会与本地音轨双声；宁可不开小窗也不引入重音风险
    if (!dual.value) {
      try {
        if (document.pictureInPictureElement) await document.exitPictureInPicture()
        else await requestElPip(v)
        markPipSource(props.taskId ?? null)
        pip.value = true
        return true
      } catch {
        // 内嵌环境可能不支持画中画
      }
    }
    return false
  }
}

/* ---------- #33 保活移交（画中画常驻/离开自动开启，2026-11-23 用户需求） ---------- */
/** 卸载时把 PiP 会话移交给 composables/pipKeepalive：不停流不退窗，小窗与播放继续。
 *  canvas 烧字幕路径移交烧帧循环+流+媒体元素引用（文档内隐藏容器保活——实测脱离 DOM 即被 Chrome
 *  暂停）；元素级回退路径移交主 video 引用（小窗由载体自身渲染，无烧帧循环）。
 *  收口由会话自理：用户关 PiP 窗/换另一视频挂载（自动关防叠加）/同任务返回页面接管，
 *  三处进度都按 v2n-play-pos 口径落盘，回笔记页从大窗续播 */
/** PiP 保活是否已接手媒体元素（2026-12-06 #69）：卸载时的 src 释放必须跳过这种情形，
 *  否则会把小窗里正在播放的流打断（保活会话持有同一个 video/audio 元素） */
let keepaliveHandedOff = false

function handoffKeepalive(autoRequest = false) {
  const v = videoRef.value
  const pv = pipVideoRef.value
  if (!v || !pv || !pip.value) {
    stopCanvasPip()
    return
  }
  const common = {
    taskId: props.taskId ?? 0,
    source: v,
    audio: dual.value ? audioRef.value ?? null : null,
    maxH: PIP_MAX_H,
    subs: pipSubsProvider ? pipSubsProvider() : null,
  }
  if (pipCanvas && pipStream) {
    // canvas 烧字幕路径（含「离开自动开启」：流已建但 PiP 未授，容器落位后由会话补发请求）
    if (pipRafId) {
      cancelAnimationFrame(pipRafId)
      pipRafId = 0
    }
    startPipKeepalive({ ...common, carrier: pv, canvas: pipCanvas, stream: pipStream }, { requestGrant: autoRequest })
    pipCanvas = null
    pipStream = null
  } else {
    // 元素级回退（主 video 本体在小窗）：载体=来源本体，无烧帧循环
    startPipKeepalive({ ...common, carrier: v, canvas: null, stream: null })
  }
  pip.value = false // 组件状态复位（emit 对已卸载父级无害）；媒体不停——保活侧持有引用
  keepaliveHandedOff = true // 供卸载钩子判定：媒体元素已移交保活，不能再释放 src
}

/* ---------- 字幕叠加自由拖动（2D）：x/y 相对面板尺寸持久化（全局偏好，随面板自适应） ----------
 * 2026-11-15 用户需求：① 不再只能上下拖——气泡可在视频范围内任意拖（水平=居中位置平移，
 * translateX(cqw) 与面板等比缩放）；② 沉浮规则改「贴边才沉」——只有气泡贴近进度条功能区时
 * 才随控制条隐/显下沉抬升（--sub-sink），拖到较高位置后位置固定不动；③ 进度条功能区仍不可
 * 进入（拖到底部被排出，钉在控制条上方）。旧 v2n-sub-drag-y（仅 Y）自动迁移。 */
const SUB_POS_KEY = 'v2n-sub-drag-pos'
const SUB_Y_LEGACY_KEY = 'v2n-sub-drag-y'
const overlayEl = ref<HTMLElement>()
const subBottomPct = ref<number | null>(null)
/** 水平偏移（面板宽百分比，0=居中；正=右移）。null=未拖过保持居中 */
const subDxPct = ref<number | null>(null)
;(() => {
  // y：新键优先；无新键回落旧 v2n-sub-drag-y（升级不丢已拖位置）
  try {
    const o = JSON.parse(localStorage.getItem(SUB_POS_KEY) || '{}')
    if (Number.isFinite(o.y) && o.y > 0.02 && o.y < 0.9) subBottomPct.value = o.y
    if (Number.isFinite(o.x) && Math.abs(o.x) < 0.48) subDxPct.value = o.x
  } catch {
    /* ignore */
  }
  if (subBottomPct.value == null) {
    const v = parseFloat(localStorage.getItem(SUB_Y_LEGACY_KEY) || '')
    if (Number.isFinite(v) && v > 0.02 && v < 0.9) subBottomPct.value = v
  }
})()
const subDragging = ref(false)
let subDrag: {
  startX: number
  startY: number
  startBottomPx: number
  startDxPx: number
  moved: boolean
} | null = null
/** 刚拖完的一拍里吞掉 click（幽灵点击会误触查词/句菜单） */
let subDragGhost = false

function onSubPointerDown(e: PointerEvent) {
  const el = overlayEl.value
  const pane = paneEl.value
  if (!el || !pane || e.button !== 0) return
  const paneRect = pane.getBoundingClientRect()
  const rect = el.getBoundingClientRect()
  subDrag = {
    startX: e.clientX,
    startY: e.clientY,
    startBottomPx: paneRect.bottom - rect.bottom,
    startDxPx: rect.left + rect.width / 2 - (paneRect.left + paneRect.width / 2),
    moved: false,
  }
  // 此处不立即 setPointerCapture：捕获会把后续 pointerup/click 重定向到气泡根节点，
  // 单词的 click 永远触发不了 → 点词查词失效；等拖动真正开始（位移过阈值）再捕获
}

function onSubPointerMove(e: PointerEvent) {
  const d = subDrag
  const el = overlayEl.value
  const pane = paneEl.value
  if (!d || !el || !pane) return
  const dx = e.clientX - d.startX
  const dy = e.clientY - d.startY
  if (!d.moved && Math.hypot(dx, dy) < 5) return
  if (!d.moved) {
    d.moved = true
    subDragging.value = true
    // 拖动真正开始的这一刻才捕获指针（此刻指针仍压在气泡上，不会丢事件）
    try {
      el.setPointerCapture(e.pointerId)
    } catch {
      /* ignore */
    }
  }
  const paneRect = pane.getBoundingClientRect()
  const rect = el.getBoundingClientRect()
  // Y：控制条上方（功能区排出，贴底也钉在控制条顶）；底部抽屉打开时再抬到抽屉上缘（--lp-h 为 vh，换算回 px）
  const drawerPx = panelOpen.value && panelBottom.value ? (window.innerHeight * lpHvh.value) / 100 : 0
  const minPx = drawerPx + 46
  const maxPx = Math.max(minPx, paneRect.height - rect.height - 10)
  const bottomPx = Math.min(maxPx, Math.max(minPx, d.startBottomPx - dy))
  // X：气泡按居中定位后整体平移，钳制在面板内（左右各留 4px 防贴边出界）
  const maxDx = Math.max(0, (paneRect.width - rect.width) / 2 - 4)
  const dxPx = Math.min(maxDx, Math.max(-maxDx, d.startDxPx + dx))
  subBottomPct.value = bottomPx / paneRect.height
  subDxPct.value = dxPx / paneRect.width
}

function onSubPointerUp(e: PointerEvent) {
  const d = subDrag
  subDrag = null
  try {
    overlayEl.value?.releasePointerCapture(e.pointerId)
  } catch {
    /* ignore */
  }
  if (!d) return
  if (d.moved) {
    subDragging.value = false
    subDragGhost = true
    setTimeout(() => {
      subDragGhost = false
    }, 0)
    try {
      localStorage.setItem(
        SUB_POS_KEY,
        JSON.stringify({ x: subDxPct.value ?? 0, y: subBottomPct.value ?? 0 }),
      )
    } catch {
      /* ignore */
    }
  }
}

function onSubClickCapture(e: MouseEvent) {
  if (subDragGhost) {
    e.stopPropagation()
    e.preventDefault()
    subDragGhost = false
  }
}

/** 是否贴近进度条（bottom < 控制条高 + 一个下沉距离 3em）：贴近=随控制条隐/显沉浮（保持原行为），
 *  拖到较高位置=位置固定不随控制条变化。未拖过（默认 4em 贴底）恒为贴近。 */
const subLow = computed(() => {
  const pane = paneEl.value
  const el = overlayEl.value
  if (!el || !pane || !paneSize.value.w) return true
  const bar = pane.querySelector('.custom-controls')
  const barH = bar ? bar.getBoundingClientRect().height : 0
  const em = parseFloat(getComputedStyle(el).fontSize) || 16
  const bottomPx = subBottomPct.value != null ? subBottomPct.value * paneSize.value.h : em * 4
  return bottomPx < barH + em * 3
})
const subStyle = computed(() => {
  if (subBottomPct.value == null && subDxPct.value == null) return undefined
  const s: Record<string, string> = {}
  if (subBottomPct.value != null) s['--sub-bottom'] = `${(subBottomPct.value * 100).toFixed(2)}%`
  if (subDxPct.value != null) s['--sub-dx'] = String(Math.round(subDxPct.value * 10000) / 100)
  if (!subLow.value) s['--sub-sink'] = '0em'
  return s
})

/* ---------- 学习模式字幕叠加：笔记预览默认展开，× 收起回气泡图标 ---------- */
const ovNoteOpen = ref(true)
watch(
  () => props.learnActive?.note,
  (n) => {
    ovNoteOpen.value = !!n
  },
)
/** 叠加笔记预览：Markdown 渲染（与文稿句行笔记气泡同款，深色适配），限高 3 行、超出末尾省略号 */
const ovNoteHtml = computed(() => renderMd(props.learnActive?.note ?? ''))

/** 叠加句菜单开合 → 上报父级登记暂停租约（打开暂停/收起恢复播放，与其他句菜单/弹窗共用同一租约池） */

/* ---------- 全屏/网页全屏右侧字幕板块（语言学习模式） ---------- */
const panelOpen = ref(false)
/** 打开过一次后常驻（v-show 切换）：1700+ 句行的面板反复重建会产生秒级长任务与大量临时内存，
 *  开关改为零成本显隐；退出学习模式时销毁释放 */
const panelEverOpened = ref(false)
const inImmersive = computed(() => fullscreen.value || expanded.value || props.videoFull)
/** 竖屏窄屏（≤768px 非横屏）全屏时字幕板块改底部抽屉：右侧 46% 在手机竖屏只剩 ~175px 不可用；
 *  手机横屏矮视口宽度充足仍用右侧板块（isLandscapeLow 时 isNarrow 可能为 true，如 iPhone SE 横屏 667px） */
const panelBottom = computed(() => isNarrow.value && !isLandscapeLow.value)
/** 抽屉高度（vh，30–80）：顶部拖动条调整，localStorage 持久化 */
const LP_H_KEY = 'v2n-learn-panel-h'
const lpHvh = ref(
  (() => {
    const v = parseFloat(localStorage.getItem(LP_H_KEY) || '')
    return Number.isFinite(v) ? Math.min(80, Math.max(30, v)) : 45
  })(),
)
function persistPanelH() {
  try {
    localStorage.setItem(LP_H_KEY, String(lpHvh.value))
  } catch {
    /* ignore */
  }
}
/** 抽屉打开时向根节点注入 --lp-h（video/控制条/字幕叠加/抽屉本体统一引用该变量让位） */
const paneVarsStyle = computed(() => ({
  ...(panelBottom.value && panelOpen.value ? { '--lp-h': `${lpHvh.value}vh` } : null),
  // 字幕文字缩放（设置→常规「文字大小」）：副行 0.85em 相对主行自动联动
  '--sub-text-scale': String(uiPrefs.textScaleSub),
}))
/** 抽屉顶部拖动条：pointer 拖动调整高度（夹取 30–80vh），松手持久化 */
function startPanelResize(e: PointerEvent) {
  const bar = e.currentTarget as HTMLElement
  try {
    bar.setPointerCapture(e.pointerId)
  } catch {
    /* 合成事件无有效 pointerId，忽略 */
  }
  const move = (ev: PointerEvent) => {
    const vh = ((window.innerHeight - ev.clientY) / window.innerHeight) * 100
    lpHvh.value = Math.min(80, Math.max(30, Math.round(vh * 10) / 10))
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    persistPanelH()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}
function toggleLearnPanel() {
  panelOpen.value = !panelOpen.value
  if (panelOpen.value) panelEverOpened.value = true
  showControls()
}
// 退出全屏/网页全屏时板块随之隐藏，下次进入不再自动展开
watch(inImmersive, (v) => {
  if (!v) panelOpen.value = false
})
// 退出学习模式：销毁常驻面板并复位
watch(
  () => props.learnMode,
  (v) => {
    if (!v) {
      panelEverOpened.value = false
      panelOpen.value = false
    }
  },
)

function dialogOpen(): boolean {
  // Element Plus 打开的弹窗渲染为可见 .el-overlay（关闭态带 display:none 内联）
  return !!document.querySelector('.el-overlay:not([style*="display: none"]) .el-dialog')
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    if (dialogOpen()) return // 弹窗自身的 Esc 负责关弹窗，不要连带退出网页全屏/宽屏
    if (expanded.value) expanded.value = false
    else if (widescreen.value) {
      widescreen.value = false
      emit('update:wide', false)
    }
  }
  // F 系统全屏改由设置→快捷键注册表驱动（Player 统一分发，见 stores/shortcuts），此处不再监听
}

onMounted(() => {
  // #33 保活会话接管判定：异任务自动关（防两路叠加=「进另一个视频画中画自动关闭」）；
  // 同任务抓进度快照后关——会话期间进度已按 v2n-play-pos 口径落盘（最新位置），页面媒体走既有
  // loadPos 恢复流程从大窗续播，起播状态由 keepaliveWasPlaying 在 onCanplay 接管
  const kaSnap = takeOverOnMount(props.taskId ?? 0)
  if (kaSnap) keepaliveWasPlaying.value = kaSnap.playing
  document.addEventListener('click', onDocClick) // 触屏点外部关闭弹出菜单（无 mouseleave）
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('pagehide', onPageHide)
  document.addEventListener('fullscreenchange', onFsChange)
  if (paneEl.value) {
    paneRo = new ResizeObserver(() => measurePane())
    paneRo.observe(paneEl.value)
  }
  // ★2026-12-05：桌面端提前预热画布流载体（手机端不预热：iPhone 走 webkit presentation mode、
  // Android 点击时建流也够快，且移动端 captureStream 逐帧成本高）。预热=建流后播放到 metadata
  // 立即暂停，载体停在 have-metadata 且不耗 CPU；这样点击小窗时无需任何 await，
  // 彻底消除「carrier readyState=0 → InvalidStateError」的竞态（本次真因）。
  if (!isWkPipEnv && !isTouch.value && props.src && document.pictureInPictureEnabled) {
    nextTick(() => warmPipCarrier())
  }
})
onBeforeUnmount(() => {
  onPageHide() // 路由离开（组件卸载不触发 pagehide）：进度落盘
  document.removeEventListener('click', onDocClick)
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('pagehide', onPageHide)
  document.removeEventListener('fullscreenchange', onFsChange)
  paneRo?.disconnect()
  window.clearTimeout(hideTimer)
  clearStallTimer()
  // #33 画中画常驻/离开自动开启（2026-11-23 用户需求）：卸载不再一律关 PiP——
  // ① 常驻+PiP 开：移交保活会话（烧帧/流/媒体元素引用保活，小窗与播放继续，用户关窗自收口）
  // ② 常驻+离开自动开+PiP 未开：先开再移交（路由点击的手势窗内请求；手势过期被拒=静默放弃照常关）
  // ③ iPhone webkit 通道不兼容保活语义维持现状（离开即关）；其余照旧 stopCanvasPip
  if (isWkPipEnv) {
    stopCanvasPip()
  } else if (pip.value && pipStay.value) {
    handoffKeepalive()
  } else if (!pip.value && pipStay.value && pipAutoLeave.value && props.src) {
    // ② 离开自动开启：canvas 流在卸载前同步建好并移交（容器保活媒体），PiP 请求由会话在容器落位后
    // 补发（卸载前发会被拒——元素随即脱离文档；手势取路由点击窗口，过期被拒=静默不开照常离开）
    const pv = pipVideoRef.value
    if (pv) {
      // 优先复用预热好的画布/流（未预热时才现场建）
      if (!pipCanvas || !pipStream) {
        pipCanvas = document.createElement('canvas')
        pipCanvas.width = 640
        pipCanvas.height = 360
        const ctx0 = pipCanvas.getContext('2d')
        if (ctx0) {
          ctx0.fillStyle = '#000'
          ctx0.fillRect(0, 0, pipCanvas.width, pipCanvas.height)
        }
        pipStream = pipCanvas.captureStream(30)
      }
      if (pv.srcObject !== pipStream) pv.srcObject = pipStream
      pip.value = true
      markPipSource(props.taskId ?? null) // 保活交接前登记来源：返回标签页时回到本播放器
      drawPipFrame()
      pv.play().catch(() => {})
      handoffKeepalive(true)
    } else {
      stopCanvasPip()
    }
  } else {
    stopCanvasPip() // 非常驻：停止烧帧并退出画中画（避免残留冻结流）
  }
  // 2026-12-06 #69 内存专项：显式释放媒体元素。
  // 背景：<video>/<audio> 的 src 与已缓冲的媒体数据在被移出 DOM 后不会立刻释放，
  // 要等元素本身被 GC（而它常被组件闭包/事件回调短暂吊住）；反复进出播放器时，
  // 每份整段视频缓冲都成了待回收垃圾，任务管理器里表现为 renderer 内存持续抬高。
  // 做法=下一拍摘掉 src 并 load()（规范定义的「重置媒体元素」路径，当场释放解码器与缓冲）。
  // 前提：不能与 PiP 保活冲突——保活会话要继续用这些元素播放（元素已移入保活容器），
  // 释放会打断小窗播放，故仅在「未发生保活交接」时释放。
  if (!keepaliveHandedOff) {
    const vEl = videoRef.value
    const aEl = audioRef.value
    nextTick(() => {
      for (const el of [vEl, aEl]) {
        if (!el) continue
        try {
          el.pause()
          el.removeAttribute('src')
          el.load() // 重置媒体元素：释放解码器与缓冲区
        } catch {
          /* 元素已销毁等异常忽略 */
        }
      }
    })
  }
})

function isSuppressing(): boolean {
  return performance.now() < suppressUntil
}

/* ---------- 语言学习模式：字幕单词查词 / AB 区间渲染 / 遮挡板 ---------- */

function canLookup(t: string): boolean {
  return isLookupable(t)
}

/** AB 区间（进度条高亮带）：a/b 都已设置且有效时显示 */
const abActive = computed(() => props.abStart != null && props.abEnd != null && props.abEnd > props.abStart)
const abStyle = computed(() => {
  if (!abActive.value || !total.value) return {}
  const a = Math.min(100, Math.max(0, (props.abStart! / total.value) * 100))
  const b = Math.min(100, Math.max(0, (props.abEnd! / total.value) * 100))
  return { left: a + '%', width: Math.max(0.4, b - a) + '%' }
})

/** 遮挡板：盖住视频内嵌字幕的黑色板（拖动移动、右下角手柄缩放、双击复位，几何按笔记持久化） */
const maskRect = reactive({ x: 6, y: 70, w: 88, h: 24 })
const maskStyle = computed(() => ({
  left: maskRect.x + '%',
  top: maskRect.y + '%',
  width: maskRect.w + '%',
  height: maskRect.h + '%',
}))
function maskStorageKey(): string {
  return `v2n-learn-mask-${props.maskKey ?? 'default'}`
}
function loadMask() {
  const fallback = { x: 6, y: 70, w: 88, h: 24 }
  try {
    const o = JSON.parse(localStorage.getItem(maskStorageKey()) || 'null')
    if (o && [o.x, o.y, o.w, o.h].every((v) => typeof v === 'number')) {
      Object.assign(maskRect, o)
    } else {
      Object.assign(maskRect, fallback)
    }
  } catch {
    Object.assign(maskRect, fallback)
  }
  clampMask()
}
function persistMask() {
  try {
    localStorage.setItem(maskStorageKey(), JSON.stringify({ x: maskRect.x, y: maskRect.y, w: maskRect.w, h: maskRect.h }))
  } catch {
    /* ignore */
  }
}
watch(() => props.maskKey, () => loadMask(), { immediate: true })

function clampMask() {
  maskRect.w = Math.min(Math.max(maskRect.w, 10), 100)
  maskRect.h = Math.min(Math.max(maskRect.h, 6), 100)
  maskRect.x = Math.min(Math.max(maskRect.x, 0), 100 - maskRect.w)
  maskRect.y = Math.min(Math.max(maskRect.y, 0), 100 - maskRect.h)
}

function startMaskDrag(e: PointerEvent) {
  const pane = maskStageEl.value ?? paneEl.value
  if (!pane) return
  try {
    ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  } catch {
    /* 合成事件无有效 pointerId，忽略（自动化测试/部分内嵌环境） */
  }
  const pr = pane.getBoundingClientRect()
  const startX = e.clientX
  const startY = e.clientY
  const ox = maskRect.x
  const oy = maskRect.y
  const move = (ev: PointerEvent) => {
    maskRect.x = ox + ((ev.clientX - startX) / pr.width) * 100
    maskRect.y = oy + ((ev.clientY - startY) / pr.height) * 100
    clampMask()
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    persistMask()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}

function startMaskResize(e: PointerEvent) {
  const pane = maskStageEl.value ?? paneEl.value
  if (!pane) return
  try {
    ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  } catch {
    /* 同上 */
  }
  const pr = pane.getBoundingClientRect()
  const startX = e.clientX
  const startY = e.clientY
  const ow = maskRect.w
  const oh = maskRect.h
  const move = (ev: PointerEvent) => {
    maskRect.w = ow + ((ev.clientX - startX) / pr.width) * 100
    maskRect.h = oh + ((ev.clientY - startY) / pr.height) * 100
    clampMask()
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    persistMask()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}

/* ---------- 遮挡板舞台：字幕板块展开时收进视频实际显示区（左区域内 contain 居中），坐标仍为舞台百分比 ---------- */
const paneSize = ref({ w: 0, h: 0 })
const maskStageEl = ref<HTMLElement>()
let paneRo: ResizeObserver | undefined
function measurePane() {
  const el = paneEl.value
  if (el) paneSize.value = { w: el.clientWidth, h: el.clientHeight }
}
watch(panelOpen, (v) => {
  if (v) measurePane()
})
const maskStageStyle = computed(() => {
  if (!panelOpen.value) return undefined
  // paneSize 由 ResizeObserver 维护；兜底读实时尺寸（RO 未触发/刚挂载场景）
  const pw = paneSize.value.w || paneEl.value?.clientWidth || 0
  const ph = paneSize.value.h || paneEl.value?.clientHeight || 0
  if (!pw || !ph) return undefined
  let boxW: number
  let boxH: number
  if (panelBottom.value) {
    // 底部抽屉：视频显示区 = 面板去抽屉高度后的上部（--lp-h 为 vh，换算回 px）
    boxW = pw
    boxH = ph - (window.innerHeight * lpHvh.value) / 100
  } else {
    // 与 .video-pane.panel-open 的 --lp-w 同式：min(380px, 46%)
    const lpPx = Math.min(380, pw * 0.46)
    boxW = pw - lpPx
    boxH = ph
  }
  const a = videoAspect.value || 1.7778
  const w = Math.min(boxW, boxH * a)
  const h = w / a
  return {
    left: `${(boxW - w) / 2}px`,
    top: `${(boxH - h) / 2}px`,
    width: `${w}px`,
    height: `${h}px`,
  }
})

/** 双击复位到默认位置（底部字幕区） */
function resetMask() {
  Object.assign(maskRect, { x: 6, y: 70, w: 88, h: 24 })
  persistMask()
}

/** 有效播放进度：双流取两轨靠前者——浏览器在后台/遮挡时会静默暂停无声的视频轨
 * （音频轨继续播，用户听到的进度在该轨上），画面卡住时进度显示与字幕跟随不应倒退 */
function currentTime(): number {
  const v = videoRef.value
  if (!v) return 0
  const a = audioRef.value
  return dual.value && a ? Math.max(v.currentTime, a.currentTime) : v.currentTime
}

/** 音画对齐（双流）：原则=**绝不把任何一轨往回拉**，落后者向前追。
 *  音频在前（视频轨被浏览器后台挂起 / 代理流卡住）→ 视频追到音频位置（回拉音频=重播用户已听内容）；
 *  视频在前（音频轨异常落后）→ 拉音频（音频 seek 廉价、无画面跳变）。
 *  例外：视频仍在片头（<1.5s）且音频领先不多（<8s）= 冷启动竞态（代理流首帧慢），仍以视频为准从头一起放；
 *  视频在片头但音频已远在前，是「刚开播就切后台」的情形，按追帧处理（回拉=整段重播）。 */
const AUDIO_AHEAD_EPS = 0.5
const VIDEO_AHEAD_EPS = 0.4
/** 视频追帧时间窗：代理流追上后要重新缓冲，密集连发 seek 反而不可能播起来 */
let lastVideoCatchupAt = 0
function alignTracks() {
  const v = videoRef.value
  const a = audioRef.value
  if (!dual.value || !v || !a || v.seeking || a.seeking) return
  const dv = a.currentTime - v.currentTime
  if (dv > AUDIO_AHEAD_EPS) {
    if (v.currentTime < 1.5 && a.currentTime < 8) {
      a.currentTime = v.currentTime // 冷启动竞态：从头一起放
      return
    }
    const now = performance.now()
    if (now - lastVideoCatchupAt < 4000) return
    lastVideoCatchupAt = now
    suppressUntil = now + 600
    v.currentTime = a.currentTime
  } else if (dv < -VIDEO_AHEAD_EPS) {
    a.currentTime = v.currentTime
  }
}

/* ---------- 后台播放：回前台对齐（未开启「切到后台暂停」时） ---------- */
/** 切后台锚点：离开那一刻的有效进度/时刻/倍速；两轨都停着不记（回前台不动作） */
let bgAnchor: { atMs: number; at: number; rate: number } | null = null

function anyPlaying(): boolean {
  const v = videoRef.value
  const a = audioRef.value
  return (!!v && !v.paused) || (!!a && !a.paused)
}

/** 播放是否已到结尾（动画/音轨任一 ended）——后台期间播完的不得回前台又从头重放 */
function isEnded(): boolean {
  const v = videoRef.value
  const a = audioRef.value
  return (!!v && v.ended) || (!!a && a.ended)
}

/** 切到后台（返回是否有媒体在播，调用方据此决定回前台是否续播） */
function noteBackgroundStart(): boolean {
  const playing = anyPlaying()
  bgAnchor = playing ? { atMs: Date.now(), at: currentTime(), rate: rate.value } : null
  return playing
}

/** 回前台：音频轨在后台继续播时把落后的视频轨追上去；两轨都被挂起时按「锚点 + 流逝时长 × 倍速」补足进度 */
function resumeFromBackground() {
  const v = videoRef.value
  if (!v) return
  if (isEnded()) return // 后台播完（音轨先到头也算）：保持结束态，不从头重放
  const cur = currentTime()
  const anchor = bgAnchor
  bgAnchor = null
  const wall = anchor ? anchor.at + ((Date.now() - anchor.atMs) / 1000) * anchor.rate : cur
  const dur = v.duration || duration.value || 0
  const target = dur ? Math.min(Math.max(cur, wall), Math.max(0, dur - 0.3)) : Math.max(cur, wall)
  if (target - cur > 2) {
    seekTo(target) // 两轨都被挂起：按流逝时长补足（等效后台连续播放）
    return
  }
  alignTracks() // 音频在后台继续播：视频追上（绝不回拉音频 = 不回退、不重播）
  playAll()
}

/* ---------- 播放进度记忆（按笔记 localStorage 持久化，与遮挡板几何同款模式）----------
 * 播放中节流写入、暂停/seek/卸载/刷新关页即时落盘；刷新与退出重进在 loadedmetadata 时恢复；
 * 播完自动清零（下次从头）；单句/AB 复读循环内不写入（循环位置不代表主进度）。 */
const POS_SAVE_INTERVAL = 5000
let lastPosSave = 0
function posKey(): string {
  return `v2n-play-pos-${props.taskId ?? 'default'}`
}
function savePos(force = false) {
  if (endedState.value) return // 播完已清零，不得回写末尾位置
  if (props.learnState?.repeat || props.learnState?.abActive) return
  const v = videoRef.value
  if (!v) return
  const now = performance.now()
  if (!force && now - lastPosSave < POS_SAVE_INTERVAL) return
  if (!force) lastPosSave = now
  const t = currentTime()
  const d = v.duration || props.expectedDuration || 0
  if (!d) return
  if (t < 0.5 || t >= d - 0.5) {
    clearPos() // 拖回开头 / 已到结尾：清零（下次从头）
    return
  }
  try {
    localStorage.setItem(posKey(), JSON.stringify({ t, d, at: Date.now() }))
  } catch {
    /* ignore */
  }
}
function loadPos(): { t: number; d: number } {
  try {
    const o = JSON.parse(localStorage.getItem(posKey()) || 'null')
    if (o && typeof o.t === 'number' && typeof o.d === 'number') return { t: o.t, d: o.d }
  } catch {
    /* 持久化数据损坏时按无进度处理 */
  }
  return { t: 0, d: 0 }
}
function clearPos() {
  try {
    localStorage.removeItem(posKey())
  } catch {
    /* ignore */
  }
}
/** 待对齐到音轨的恢复位置：视频轨 loadedmetadata 先应用，音轨元数据到达后在 onAudioMeta 补齐 */
let restorePos: number | null = null

/** 刷新/关页（pagehide 在移动端比 beforeunload 可靠）与路由离开（组件卸载）：同步落盘进度 */
function onPageHide() {
  savePos(true)
}

/** 起播代际：pauseAll 递增使未完成的 play 重试失效——弹窗/菜单暂停后，早先挂起的 playAll 重试不得把视频再拉起来 */
let playGen = 0

function playAll() {
  const gen = ++playGen
  const v = videoRef.value
  if (!v) return
  if (isEnded()) {
    // 播完后的重播：两轨显式回零再播（双轨各自 ended，仅靠 play() 的规范回零会错位）
    v.currentTime = 0
    if (audioRef.value) audioRef.value.currentTime = 0
  }
  endedState.value = false
  alignTracks()
  v.play().then(() => {
    // play() 成功但仍处暂停（冷启动缓冲竞态）时补一次
    if (gen !== playGen) return
    if (v.paused) v.play().catch(() => undefined)
  }).catch(() => {
    if (gen !== playGen) return
    // play() 被打断（代理冷启动缓冲较久），间隔重试直至起播
    let tries = 0
    const retry = () => {
      if (gen !== playGen || videoRef.value !== v || !v.paused || v.ended || tries++ >= 5) return
      v.play().then(() => {
        if (v.paused) retry()
      }).catch(() => window.setTimeout(retry, 800))
    }
    window.setTimeout(retry, 800)
  })
  audioRef.value?.play().catch((e) => {
    // 自动播放策略拦截非静音音频（刷新后 onCanplay 自动开播无用户手势，手机 WebView 必拦；
    // 静音视频轨照播=「有画面没声音」假象，音频被吞）。整场暂停回播放键，
    // 用户下一次点击（真手势）起播即有声（2026-11-12 手机端刷新后无声修复）
    if ((e as DOMException)?.name === 'NotAllowedError' && gen === playGen) pauseAll()
  })
}

/** 暂停全部媒体，返回暂停前视频是否在播放（查词暂停→弹窗关闭恢复用）；quiet=程序化暂停不唤醒控制条 */
function pauseAll(quiet = false): boolean {
  playGen++ // 使挂起的 playAll 重试失效
  if (quiet) quietMediaUntil = performance.now() + 3500
  const v = videoRef.value
  const wasPlaying = !!v && !v.paused
  videoRef.value?.pause()
  audioRef.value?.pause()
  savePos(true)
  return wasPlaying
}

function toggle() {
  const v = videoRef.value
  if (!v) return
  if (v.paused) playAll()
  else pauseAll()
}

/** 视频区点按：桌面=单击直接暂停/播放；触屏=单击立即切换控制条显隐（唤起/隐藏/唤起连点皆稳），
 *  300ms 内第二击附加暂停/播放切换（两手势共存：慢节奏连点=纯开关控制条不受延迟判定影响） */
let lastTapAt = 0
function onVideoTap() {
  if (!touchMode.value) {
    toggle()
    return
  }
  if (controlsVisible.value) {
    window.clearTimeout(hideTimer)
    controlsVisible.value = false
  } else {
    showControls()
  }
  const now = Date.now()
  if (now - lastTapAt < 300) {
    toggle() // 双击：暂停/继续
    showControls()
    lastTapAt = 0
    return
  }
  lastTapAt = now
}

/** 两段式 seek：暂停 → 跳转 → seeked 校验落点 → 二次校准 → 恢复播放并同步音轨；
 *  quiet=程序化循环回跳（单句/AB 复读、单集循环），整个操作链的播放/暂停状态变化不唤醒控制条 */
function seekTo(t: number, autoplay = true, opts?: { quiet?: boolean }) {
  const v = videoRef.value
  if (!v) return
  const my = ++seekToken
  suppressUntil = performance.now() + 600
  if (opts?.quiet) quietMediaUntil = performance.now() + 3500
  if (autoplay) pauseAll(opts?.quiet === true)
  v.currentTime = t
  if (audioRef.value) audioRef.value.currentTime = t
  endedState.value = false
  savePos(true) // seek 即落盘：seek 后立刻刷新也能从新位置续播

  v.addEventListener(
    'seeked',
    () => {
      if (my !== seekToken) return
      if (Math.abs(v.currentTime - t) > 0.25) {
        suppressUntil = performance.now() + 600
        v.currentTime = t
        v.addEventListener(
          'seeked',
          () => {
            if (my !== seekToken) return
            alignTracks()
            if (autoplay && canAutoResume()) playAll()
          },
          { once: true },
        )
      } else {
        alignTracks()
        if (autoplay && canAutoResume()) playAll()
      }
    },
    { once: true },
  )

  window.setTimeout(() => {
    if (my === seekToken && autoplay && canAutoResume() && v.paused && !v.seeking) playAll()
  }, 1200)
}

function nudge(delta: number) {
  const v = videoRef.value
  if (!v) return
  // 用有效进度（双轨取 max）而不是视频轨：视频轨落后时按其快进会把音频回拉重播
  const t = Math.max(0, currentTime() + delta)
  seekTo(t, !v.paused) // 播放中保持播放，暂停中保持暂停
}

function onMeta(e: Event) {
  const v = e.target as HTMLVideoElement
  duration.value = v.duration || 0
  if (v.videoWidth && v.videoHeight) {
    videoAspect.value = v.videoWidth / v.videoHeight
    vidH.value = v.videoHeight
  }
  applyVolume()
  if (videoRef.value) videoRef.value.playbackRate = rate.value
  // 上次播放进度恢复（换清晰度的 pendingSeek 优先）：媒体时长对不上=换源，丢弃；
  // 已接近结尾=上次播完，清零从头
  if (pendingSeek == null) {
    const saved = loadPos()
    const dur = v.duration || 0
    const sameMedia = !saved.d || !dur || Math.abs(saved.d - dur) <= Math.max(5, dur * 0.1)
    if (saved.t >= 1 && sameMedia) {
      if (dur && saved.t >= dur - 3) {
        clearPos()
      } else {
        restorePos = saved.t
        suppressUntil = performance.now() + 1200
        v.currentTime = saved.t
      }
    }
  }
  // 换清晰度载入完成：恢复进度与播放，音轨对齐
  if (pendingSeek != null) {
    const t = pendingSeek
    pendingSeek = null
    v.currentTime = t
    alignTracks()
    if (pendingPlay) {
      pendingPlay = false
      playAll()
    }
  }
}

/** 自动开播：首个数据可播时执行一次（可关），手动暂停不受影响 */
function onCanplay() {
  if (keepaliveWasPlaying.value) {
    keepaliveWasPlaying.value = false
    playAll() // #33 保活续播：离开时在播，回页面接着播（离开时本就在播，优先于 autoStart 开关）
    return
  }
  if (autoTried || !autoStart.value) return
  autoTried = true
  playAll()
}

function onTimeUpdate() {
  const v = videoRef.value
  if (!v) return
  cur.value = currentTime() // 有效进度（视频轨被挂起时取音频轨，进度条/高亮不倒退）
  savePos() // 节流落盘，刷新/关页时最多回退一个间隔
  if (!v.seeking && performance.now() >= suppressUntil) {
    // 漂移校准：落后者向前追（音频在前=视频轨被后台挂起/卡流 → 视频追上，绝不回拉音频）
    alignTracks()
    if (performance.now() < suppressUntil) return // 追帧触发的 seek：本拍不推进高亮，防闪回
    emit('timeupdate', cur.value)
  }
}

function onEnded() {
  if (loopOne.value) {
    seekTo(0, true, { quiet: true }) // 单集循环：回到片头继续播（程序化回跳不唤醒控制条）
    return
  }
  isPlaying.value = false
  endedState.value = true // 先置播完态再暂停：pauseAll 的落盘被 guard 挡住，不会回写末尾位置
  clearPos()
  pauseAll()
  emit('ended')
  showControls()
}

/** 播完重播：两轨回零从头播放（中央重播按钮 / 播放键 / 空格均可触发——playAll 对 ended 同样回零） */
function replay() {
  endedState.value = false
  const v = videoRef.value
  if (v) {
    suppressUntil = performance.now() + 600
    v.currentTime = 0
    if (audioRef.value) audioRef.value.currentTime = 0
  }
  playAll()
}

function onPlayState() {
  const v = videoRef.value
  const was = isPlaying.value
  isPlaying.value = !!v && !v.paused
  if (!isPlaying.value && was) emit('pause') // 真实播放→暂停沿（初始化/seek 不触发；观看历史用）
  // 视频轨被浏览器后台挂起后自动恢复（或被缓存数据唤醒）→ 立即补对齐，不等下一拍 timeupdate
  if (v && !v.paused) alignTracks()
  // 程序化循环（单句/AB 复读回跳、单集循环）静默窗内不唤醒控制条——用户鼠标移动仍正常唤出
  if (performance.now() >= quietMediaUntil) showControls() // 播放/暂停切换时重新显示并重新计时，静止后照常隐藏
}

// 流地址变化（重开笔记）时重置状态；新视频重估自动档并重建带 q 参数的流地址
watch(
  () => [props.src, props.streamVideoSrc],
  () => {
    seekToken++
    isPlaying.value = false
    cur.value = 0
    bufferedPct.value = 0
    autoTried = false
    pendingSeek = null
    pendingPlay = false
    bgAnchor = null
    restorePos = null
    endedState.value = false
    lastVideoCatchupAt = 0
    clearStallTimer()
    autoH.value = autoHeight()
    streamSrc.value = buildStreamUrl(qualityPref.value === 0 ? autoH.value : qualityPref.value)
  },
  { immediate: true },
)

defineExpose({ seekTo, nudge, toggle, isSuppressing, currentTime, isPlaying, pauseAll, playAll, replay, blockAutoResume, fullscreen, toggleFullscreen, expanded, paneEl, noteBackgroundStart, resumeFromBackground, isEnded, cycleRate, toggleMute, togglePip, videoAspect })
</script>

<template>
  <div
    ref="paneEl"
    class="video-pane"
    :class="{ expanded, wide: widescreen && !expanded, mirrored: mirror, 'controls-hidden': !controlsVisible, 'panel-open': panelOpen && inImmersive, 'panel-bottom': panelOpen && inImmersive && panelBottom, 'mobile-ctl': mobileCtl, 'video-full-mode': videoFull, 'is-wide': isWideAspect }"
    :style="{ '--video-aspect': videoAspect, ...paneVarsStyle }"
    @mousemove="onPaneHover"
    @mouseenter="onPaneHover"
    @mouseleave="onPaneLeave"
  >
    <!-- 双流：无声视频（在线代理）+ 本地音轨 -->
    <template v-if="dual && src">
      <video
        ref="videoRef"
        :src="streamSrc!"
        muted
        playsinline
        preload="auto"
        :poster="poster ?? undefined"
        @volumechange="onMainVolChange"
        @timeupdate="onTimeUpdate"
        @ended="onEnded"
        @play="onPlayState"
        @pause="onPlayState"
        @waiting="onVideoWaiting"
        @playing="onBufferDone"
        @canplay="onBufferDone"
        @seeking="buffering = true"
        @seeked="onBufferDone"
        @loadedmetadata="onMeta"
        @loadeddata="onCanplay"
        @progress="onProgress"
        @enterpictureinpicture="pip = true"
        @leavepictureinpicture="pip = false"
        @webkitpresentationmodechanged="onWkPipMode"
        @error="onMediaError"
        @click="onVideoTap"
      />
      <audio ref="audioRef" :src="src" preload="auto" @ended="onEnded" @loadedmetadata="onAudioMeta" @error="onMediaError" />
      <!-- 烧字幕画中画的 canvas 流载体（双流）：藏在面板内 -->
      <video
        ref="pipVideoRef"
        class="pip-stream-video"
        muted
        playsinline
        @enterpictureinpicture="pip = true"
        @leavepictureinpicture="onPipLeave"
        @pause="onPipMediaPause"
        @play="onPipMediaPlay"
      />
    </template>

    <!-- 单媒体：同一套自定义控制条 -->
    <video
      v-else-if="src"
      ref="videoRef"
      :src="src"
      playsinline
      preload="auto"
      :poster="poster ?? undefined"
      @timeupdate="onTimeUpdate"
      @ended="onEnded"
      @play="onPlayState"
      @pause="onPlayState"
      @waiting="buffering = true"
      @playing="buffering = false"
      @seeking="buffering = true"
      @seeked="buffering = false"
      @loadedmetadata="onMeta"
      @loadeddata="onCanplay"
      @progress="onProgress"
      @enterpictureinpicture="pip = true"
      @leavepictureinpicture="pip = false"
      @webkitpresentationmodechanged="onWkPipMode"
      @error="onMediaError"
      @click="onVideoTap"
    />
    <!-- 烧字幕画中画的 canvas 流载体（单流）：藏在面板内（!dual 防止双流任务两分支载体重复渲染） -->
    <video
      v-if="src && !dual"
      ref="pipVideoRef"
      class="pip-stream-video"
      muted
      playsinline
      @enterpictureinpicture="pip = true"
      @leavepictureinpicture="onPipLeave"
      @pause="onPipMediaPause"
      @play="onPipMediaPlay"
    />
    <template v-if="src">
      <div v-if="mediaError" class="buffering">加载失败<span style="cursor:pointer;text-decoration:underline;margin-left:8px" @click="mediaRetry">重试</span></div>
      <div v-else-if="buffering" class="buffering">加载中…</div>

      <!-- 播完重播：中央重播按钮（单集循环开启时不会进入播完态）；点按钮或视频任意处重播 -->
      <div v-if="endedState" class="replay-overlay" @click="replay">
        <div class="replay-btn">
          <CtlIcon name="replay" size="2em" />
          <span>重新播放</span>
        </div>
      </div>

      <!-- 遮挡板（语言学习模式 S 键）：舞台默认铺满面板；字幕板块展开时按视频实际显示区定位，拖动/缩放以舞台为基准 -->
      <div v-if="maskOn" ref="maskStageEl" class="mask-stage" :style="maskStageStyle">
        <div
          class="learn-mask"
          :style="maskStyle"
          title="遮挡板：拖动移动 · 右下角缩放 · 双击复位"
          @pointerdown.stop="startMaskDrag"
          @dblclick.stop="resetMask"
        >
          <div class="mask-resize" title="拖动调整大小" @pointerdown.stop.prevent="startMaskResize" />
          <!-- 触屏小工具钮：双击复位在触屏不可靠、S 键无键盘，常显复位/关闭入口（桌面隐藏仍走原交互） -->
          <div class="mask-tools">
            <button class="mask-tool" title="复位遮挡板" @pointerdown.stop.prevent @click.stop="resetMask">
              <el-icon><RefreshLeft /></el-icon>
            </button>
            <button class="mask-tool" title="关闭遮挡板" @pointerdown.stop.prevent @click.stop="emit('learnmask')">
              <el-icon><Close /></el-icon>
            </button>
          </div>
        </div>
      </div>

      <!-- AI 字幕叠加（主字幕语言开启时显示当前句）；双语时同一气泡内下方叠加副字幕行（与非学习模式格式一致）；
           学习模式：左侧竖点菜单（打开暂停/收起恢复）+ 上方句号/笔记预览（默认展开），单词可点击查词；
           整个气泡可在视频范围内自由拖动（2D，localStorage 持久化，拖完一拍吞掉幽灵点击防误触查词）；
           贴近进度条时随控制条隐/显沉浮，拖高后位置固定（--sub-sink，见样式与 subLow） -->
      <div
        v-if="subOn && (subtitle || subtitleSec)"
        ref="overlayEl"
        class="subtitle-overlay"
        :class="{ clickable: learnMode, learn: learnMode, dragging: subDragging }"
        :style="subStyle"
        @click.stop
        @click.capture="onSubClickCapture"
        @pointerdown.stop="onSubPointerDown"
        @pointermove.stop="onSubPointerMove"
        @pointerup.stop="onSubPointerUp"
        @pointercancel.stop="onSubPointerUp"
      >
        <template v-if="learnMode">
          <div v-if="learnActive" class="ov-top">
            <!-- 槽位列与竖三点同宽同位：笔记图标/× 在竖三点正上方，数字与字幕条左缘对齐 -->
            <template v-if="learnActive.note">
              <button v-if="ovNoteOpen" class="ov-slot ov-note-close" title="收起笔记预览" @click.stop="ovNoteOpen = false">
                <el-icon><Close /></el-icon>
              </button>
              <button v-else class="ov-slot ov-note-chip" title="查看笔记" @click.stop="ovNoteOpen = true">
                <el-icon><ChatDotRound /></el-icon>
              </button>
            </template>
            <span v-else class="ov-slot ov-slot-empty" />
            <template v-if="learnActive.note && ovNoteOpen">
              <div class="ov-note-part" title="打开笔记页" @click.stop="emit('sentaction', 'note')">
                <div class="note-md" v-html="ovNoteHtml" />
              </div>
            </template>
            <template v-else>
              <span class="ov-no">{{ learnActive.no }}</span>
            </template>
          </div>
          <div class="ov-main">
            <SentMenu
              v-if="learnActive"
              up dark auto-close
              :fav="learnActive?.fav ?? false"
              @open="(v) => emit('mediapause', v, 'ov-menu')"
              @action="(n) => emit('sentaction', n)"
            />
            <div class="ov-text-pill">
              <span
                v-for="(tk, ti) in splitWords(subtitle)"
                :key="ti"
                :class="{ 'w-token': canLookup(tk.text) }"
                @click.stop="canLookup(tk.text) && emit('lookup', tk.text, $event, subtitle)"
              >{{ tk.text }}</span>
              <div v-if="subtitleSec" class="ov-sec">{{ subtitleSec }}</div>
            </div>
          </div>
        </template>
        <template v-else>
          <div class="sub-main">{{ subtitle }}</div>
          <div v-if="subtitleSec" class="sub-sec">{{ subtitleSec }}</div>
        </template>
      </div>

      <!-- 手机端 overlay 顶部行（需求5，2026-11-13）：⌄ 返回/收起 + 标题；显隐与控制条同生命周期（tap 唤出、自动隐藏） -->
      <div v-if="mobileCtl" class="vc-top" @click.stop>
        <button class="vc-back" :title="videoFull ? '收起' : '返回'" @click.stop="emit('back')">
          <el-icon :size="22" :style="{ transform: videoFull ? 'rotate(180deg)' : 'none' }"><ArrowDown /></el-icon>
        </button>
        <span class="vc-title" :title="pageTitle">{{ pageTitle }}</span>
        <!-- ⚙更多 移到视频右上角（2026-11-14 用户需求）：弹层面板入口，显隐随控制条同生命周期 -->
        <span class="vc-spacer" />
        <button class="bar-btn bar-icon vc-more" :class="{ active: moreOpen }" data-tip="更多" @click.stop="moreOpen = true">
          <CtlIcon name="settings" />
        </button>
      </div>

      <!-- B 站式控制条：顶部进度条 + 一行操作 -->
      <div class="custom-controls" @click.stop>
        <div
          v-if="!mobileCtl"
          ref="seekWrapEl"
          class="seek-wrap"
          @mousemove="onSeekHover"
          @mouseleave="onSeekLeave"
          @pointerdown.prevent="startSeekDrag"
        >
          <div class="seek-track">
            <div class="seek-buffered" :style="{ width: bufferedPct + '%' }" />
            <div class="seek-played" :style="{ width: playedPct + '%' }" />
            <div v-if="abActive" class="seek-ab" :style="abStyle" title="AB 复读区间" />
            <div class="seek-knob" :style="{ left: playedPct + '%' }" />
          </div>
          <div v-if="hoverT != null" class="seek-tip" :style="{ left: hoverX + 'px' }">
            {{ shortTime(hoverT) }}
          </div>
        </div>


        <div class="ctl-row">
          <!-- 2026-12-05 用户要求：控制条移除上一句/下一句图标（功能保留：快捷键与句菜单仍可用） -->
          <button v-show="false" class="ctl-btn" data-tip="上一句" @click="emit('prev')"><CtlIcon name="prev" size="1.3em" /></button>
          <button class="ctl-btn play-btn" :data-tip="isPlaying ? '暂停' : '播放'" @click="toggle">
            <CtlIcon :name="isPlaying ? 'pause' : 'play'" size="1.5em" />
          </button>
          <button v-show="false" class="ctl-btn" data-tip="下一句" @click="emit('next')"><CtlIcon name="next" size="1.3em" /></button>
          <span class="time">{{ shortTime(cur) }}<span class="time-dur"> / {{ shortTime(total) }}</span></span>
          <span class="bar-spacer" />

          <!-- 清晰度：双流在线模式弹出选档（默认 720P 准高清；自动=按网络状况），单媒体仅展示实际分辨率；
               触屏/板块态用短标签保控制条单行（弹窗内仍是完整档位名） -->
          <div v-if="dual" class="pop-wrap quality-pop">
            <button class="bar-btn" :class="{ active: qualityOpen }" @click.stop="popToggle('quality', $event)">{{ touchMode || panelOpen ? shortQualityLabel : qualityLabel }}</button>
            <div v-if="qualityOpen" class="pop-menu" @click.stop>
              <button
                v-for="o in QUALITY_OPTIONS"
                :key="o.h"
                class="pop-item"
                :class="{ active: qualityPref === o.h }"
                @click="setQuality(o.h)"
              >
                {{ o.label }}
              </button>
              <button class="pop-item" :class="{ active: qualityPref === 0 }" @click="setQuality(0)">
                自动({{ labelOfTier(autoH) }})
              </button>
            </div>
          </div>
          <span v-else class="quality-label">{{ touchMode || panelOpen ? shortQualityLabel : qualityLabel }}</span>

          <!-- 倍速 -->
          <div class="pop-wrap ctl-rate">
            <button class="bar-btn" :class="{ active: rateOpen }" @click.stop="popToggle('rate', $event)">{{ rate === 1 ? '1x' : rate + 'x' }}</button>
            <div v-if="rateOpen" class="pop-menu rate-menu" @click.stop>
              <button
                v-for="r in [2, 1.5, 1.25, 1, 0.75, 0.5]"
                :key="r"
                class="pop-item"
                :class="{ active: r === rate }"
                @click="setRate(r)"
              >
                {{ r }}x
              </button>
            </div>
          </div>

              <!-- 字幕弹层已移除（2026-11-15 用户需求：桌面与手机统一用 CC 图标开关）——
                   主/副字幕语言与双语设置收进「设置」弹层字幕组（下方 set-menu 顶部） -->
          <!-- 功能区（2026-11-15 重排，参考手机端 ⚙更多 收纳口径）：CC 字幕快捷开关（两端通用，开=视频语言单语，
               主/副/双语设置在 ⚙更多（手机）/设置弹层字幕组（桌面））；学习模式时追加单句复读/AB/遮挡板；
               音量/设置常驻——同步滚动/镜像/单集循环/自动开播/词块标注/画中画/宽屏/网页全屏收进设置弹层；
               学习模式开关常驻；全屏恒驻 -->
          <button
            class="bar-btn bar-icon btn-cc"
            :class="{ active: subPrefs.sel !== 'off' }"
            :data-tip="subPrefs.sel === 'off' ? '开启字幕（视频语言）' : '关闭字幕'"
            @click.stop="toggleCcSub"
          >
            <CtlIcon name="cc" />
          </button>
          <template v-if="learnMode">
            <button
              class="bar-btn bar-icon learn-ctl"
              :class="{ active: learnState?.repeat }"
              data-tip="单句复读 (Q)"
              @click.stop="emit('learnrepeat')"
            >
              <CtlIcon name="repeatOne" />
            </button>
            <div class="pop-wrap">
              <button
                class="bar-btn bar-icon learn-ctl"
                :class="{ active: learnState?.abActive || abMenuOpen }"
                :data-tip="learnState?.abActive ? '停止 AB 复读 (E)' : 'AB 复读 (E)'"
                @click.stop="popToggle('abmenu', $event)"
              >
                <CtlIcon name="abLoop" />
              </button>
              <!-- AB 复读 hover 菜单（触屏点击开合）：当前区间 / 开始停止 / 选取 / 清除 -->
              <div v-if="abMenuOpen" class="pop-menu ab-menu" @click.stop>
                <span class="ab-menu-range">
                  {{ abRangeSet ? `当前区间 ${shortTime(props.abStart!)} → ${shortTime(props.abEnd!)}` : '尚未选取区间' }}
                </span>
                <button
                  v-if="abRangeSet"
                  class="pop-item"
                  :class="{ active: learnState?.abActive }"
                  @click="emit('learnab'); abMenuOpen = false"
                >{{ learnState?.abActive ? '停止复读' : '开始复读' }}</button>
                <button class="pop-item" @click="emit('learnabpanel'); abMenuOpen = false">选取区间…</button>
                <button v-if="abRangeSet" class="pop-item" @click="emit('learnabclear'); abMenuOpen = false">清除区间</button>
              </div>
            </div>
            <button
              class="bar-btn bar-icon learn-ctl"
              :class="{ active: learnState?.maskOn }"
              data-tip="遮挡板 (S)"
              @click.stop="emit('learnmask')"
            >
              <CtlIcon name="mask" />
            </button>
          </template>
          <!-- 画中画（#44/#59 2026-12-04 用户拍板：桌面控制条也放入口，与手机同口径；active 跟随 pip 状态） -->
          <button
            class="bar-btn bar-icon btn-pip desktop-pip"
            :class="{ active: pip }"
            :data-tip="pip ? '退出画中画' : '画中画'"
            @click.stop="togglePip()"
          >
            <CtlIcon name="pip" />
          </button>
          <!-- 音量：悬浮竖向滑条，点击图标静音（手机端隐藏，音量在 ⚙更多弹层） -->
          <div class="pop-wrap ctl-vol">
            <button
              class="bar-btn bar-icon btn-vol"
              :class="{ active: muted || volume === 0 || volOpen }"
              :data-tip="muted ? '取消静音' : '静音'"
              @click.stop="popToggle('vol', $event)"
            >
              <CtlIcon :name="muted || volume === 0 ? 'volumeOff' : 'volume'" />
            </button>
            <div v-if="volOpen" class="pop-menu vol-pop" @click.stop>
              <button class="vol-mute" :class="{ active: muted || volume === 0 }" @click.stop="toggleMute()">
                {{ muted || volume === 0 ? '取消静音' : '静音' }}
              </button>
              <span class="vol-num">{{ muted ? 0 : volume }}</span>
              <input v-model.number="sliderVol" class="vol-range" type="range" min="0" max="100" />
            </div>
          </div>

          <!-- 设置面板（2026-11-15 扩容）：同步滚动（顶栏复选框移入）/ 镜像 / 单集循环 / 自动开播 +
               画中画 / 宽屏 / 网页全屏（原行内按钮移入，与手机端 ⚙更多 同口径） -->
          <div class="pop-wrap ctl-set">
            <button class="bar-btn bar-icon" :class="{ active: setOpen }" data-tip="设置" @click.stop="popToggle('set', $event)"><CtlIcon name="settings" /></button>
            <div v-if="setOpen" class="pop-menu set-menu" @click.stop>
            <template v-if="!setMoreOpen">
              <!-- 常用项第一页：字幕组 + 同步滚动/自动开播/词块标注（2026-11-15 用户需求：不常用项移入「更多选项」二级页） -->
              <div class="set-title">字幕</div>
              <div class="sub-lang-row">
                <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'off' }" @click="pickSub('off')">关闭</button>
                <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'zh' }" @click="pickSub('zh')">
                  中文<span v-if="subTranslating?.zh" class="sub-busy">（翻译中…）</span>
                </button>
                <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'en' }" @click="pickSub('en')">
                  英文<span v-if="subTranslating?.en" class="sub-busy">（翻译中…）</span>
                </button>
              </div>
              <label
                class="set-row sub-dual-row"
                title="开启后自动识别视频语言：主字幕=视频语言、副字幕=另一语言（之后仍可手动改）；文稿区开关在文稿工具行「双语」"
              >
                <span>双语字幕</span>
                <input type="checkbox" :checked="subPrefs.dual" @change="onDualToggle($event)" />
              </label>
              <template v-if="subPrefs.dual">
                <div class="sub-lang-row">
                  <span class="sub-lang-label">主字幕</span>
                  <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'zh' }" @click="subPrefs.sel = 'zh'">中文</button>
                  <button class="sub-lang-opt" :class="{ active: subPrefs.sel === 'en' }" @click="subPrefs.sel = 'en'">英文</button>
                </div>
                <div class="sub-lang-row">
                  <span class="sub-lang-label">副字幕</span>
                  <button class="sub-lang-opt" :class="{ active: subPrefs.sec === 'zh' }" :disabled="!subPrefs.dual" @click="subPrefs.sec = 'zh'">中文</button>
                  <button class="sub-lang-opt" :class="{ active: subPrefs.sec === 'en' }" :disabled="!subPrefs.dual" @click="subPrefs.sec = 'en'">英文</button>
                </div>
              </template>
              <div class="set-sep" />
              <label class="set-row" title="文稿/字幕列表跟随播放进度自动滚动">
                <span>同步滚动</span>
                <input type="checkbox" :checked="syncScroll" @change="onSyncScrollToggle($event)" />
              </label>
              <label class="set-row"><span>自动开播</span><input v-model="autoStart" type="checkbox" /></label>
              <!-- #38：词块标注是英语特化件，非英文视频隐藏（caps 由 Player 按视频语言下发） -->
              <label v-if="caps?.chunkHints ?? true" class="set-row" title="句内按短语分色标注（蓝/绿/红=基础/进阶/高级表达）；与设置→学习模式「词块级高亮」开关同步；没有标注的英文视频打开后会即时补标">
                <span>词块标注</span>
                <input v-model="learnPrefs.chunkHints" type="checkbox" @change="setChunkHints(learnPrefs.chunkHints)" />
              </label>
              <div class="set-sep" />
              <button class="set-row more-row" @click="setMoreOpen = true">
                <span>更多选项</span>
                <el-icon class="more-arrow"><ArrowRight /></el-icon>
              </button>
            </template>
            <template v-else>
              <!-- 更多选项二级页：不常用功能（2026-11-15 用户需求），顶部返回钮回常用项 -->
              <button class="set-row more-row back-row" @click="setMoreOpen = false">
                <el-icon class="more-arrow"><ArrowLeft /></el-icon>
                <span>返回设置</span>
              </button>
              <div class="set-sep" />
              <label class="set-row"><span>镜像画面</span><input v-model="mirror" type="checkbox" /></label>
              <label class="set-row"><span>单集循环</span><input v-model="loopOne" type="checkbox" /></label>
              <!-- 2026-12-05 用户要求：控制条已有小窗图标入口，设置弹层里的画中画行删除 -->
              <!-- #33 画中画常驻+离开自动开启（仅标准 Document PiP 环境；iOS webkit 通道维持离开即关不渲染） -->
              <template v-if="!isWkPipEnv">
                <label
                  class="set-row"
                  title="离开播放器页面后画中画小窗继续播放（不自动关闭，点小窗关闭钮收口）；回到同一笔记自动按最新进度续播"
                ><span>画中画常驻</span><input v-model="pipStay" type="checkbox" /></label>
                <label
                  class="set-row"
                  :class="{ 'set-row-disabled': !pipStay }"
                  title="离开播放器页面时自动开启画中画（仅常驻开启时生效；受浏览器手势限制，失败时静默跳过）"
                ><span>离开自动开启</span><input v-model="pipAutoLeave" type="checkbox" :disabled="!pipStay" /></label>
              </template>
            </template>
            </div>
          </div>

          <!-- 学习模式开关（2026-11-15 重绘学士帽图标；手机顶栏移除后的唯一入口，桌面顶栏按钮同步收进此处） -->
          <button
            class="bar-btn bar-icon btn-learn"
            :class="{ active: learnMode }"
            data-tip="学习模式：逐句复读 / AB / 遮挡板 / 点词查词"
            @click.stop="emit('learnmode')"
          >
            <CtlIcon name="learn" />
          </button>
          <!-- ⚙更多 入口已移至 vc-top 右上角（2026-11-14）；画质/倍速/字幕/音量/画中画/上一句下一句/设置开关仍全部收纳于底部弹层 -->
          <!-- 画中画（#44 2026-12-04）：手机控制条功能行直接入口（B 站小窗按钮贴全屏组） -->
          <button
            class="bar-btn bar-icon btn-pip pip-mobile"
            :class="{ active: pip }"
            :data-tip="pip ? '退出画中画' : '画中画'"
            @click.stop="togglePip()"
          >
            <CtlIcon name="pip" />
          </button>
          <!-- 全屏：手机端 = 竖屏全屏模式切换（videoFull，非系统全屏）；桌面 = 系统全屏 -->
          <button
            class="bar-btn bar-icon"
            :class="{ active: fullscreen }"
            :data-tip="fullscreen ? '退出全屏 (f)' : '进入全屏 (f)'"
            @click.stop="toggleFullscreen"
          >
            <CtlIcon :name="fullscreen ? 'fullExit' : 'full'" />
          </button>
        </div>
      </div>

      <!-- 手机端恒显细进度条（需求5 二轮，YouTube 式）：贴视频底缘=视频与字幕/总结 sheet 之间，
           控制条隐藏时仍显示；桌面进度条仍在控制条顶部（seek-wrap 二选一渲染，共享拖动逻辑） -->
      <div
        v-if="mobileCtl"
        ref="seekWrapEl"
        class="m-seek"
        @pointerdown.prevent="startSeekDrag"
      >
        <div class="seek-track">
          <div class="seek-buffered" :style="{ width: bufferedPct + '%' }" />
          <div class="seek-played" :style="{ width: playedPct + '%' }" />
          <div v-if="abActive" class="seek-ab" :style="abStyle" title="AB 复读区间" />
          <div class="seek-knob" :style="{ left: playedPct + '%' }" />
        </div>
      </div>

      <!-- ⚙更多 = 底部弹层面板（需求5 手机端，2026-11-13）：B站式点选列表——
           画质/倍速/字幕（主副/双语开关）/音量/上一句/下一句/画中画/镜像/单集循环/自动开播 全部收纳，
           复用与桌面弹层同一组状态（setQuality/setRate/pickSub/subPrefs），交互改平铺点选（触屏友好） -->
      <Teleport :to="moreTarget">
        <div v-if="moreOpen" class="more-mask" @click.stop="moreOpen = false" />
        <div v-if="moreOpen" class="more-sheet" @click.stop>
        <div class="ms-handle" />
        <div class="ms-scroll">
          <div v-if="dual" class="ms-group">
            <div class="ms-title">画质</div>
            <div class="ms-opts">
              <button
                v-for="o in QUALITY_OPTIONS"
                :key="o.h"
                class="ms-opt"
                :class="{ active: qualityPref === o.h }"
                @click="setQuality(o.h)"
              >{{ o.label }}</button>
              <button class="ms-opt" :class="{ active: qualityPref === 0 }" @click="setQuality(0)">
                自动({{ labelOfTier(autoH) }})
              </button>
            </div>
          </div>
          <div class="ms-group">
            <div class="ms-title">倍速</div>
            <div class="ms-opts">
              <button
                v-for="r in [2, 1.5, 1.25, 1, 0.75, 0.5]"
                :key="r"
                class="ms-opt"
                :class="{ active: r === rate }"
                @click="setRate(r)"
              >{{ r }}x</button>
            </div>
          </div>
          <div class="ms-group">
            <div class="ms-title">字幕</div>
            <div class="ms-opts">
              <button class="ms-opt" :class="{ active: subPrefs.sel === 'off' }" @click="pickSub('off')">关闭</button>
              <button class="ms-opt" :class="{ active: subPrefs.sel === 'zh' }" @click="pickSub('zh')">
                中文<span v-if="subTranslating?.zh">（翻译中…）</span>
              </button>
              <button class="ms-opt" :class="{ active: subPrefs.sel === 'en' }" @click="pickSub('en')">
                英文<span v-if="subTranslating?.en">（翻译中…）</span>
              </button>
            </div>
            <label
              class="ms-row"
              title="开启后自动识别视频语言：主字幕=视频语言、副字幕=另一语言；文稿区开关在文稿工具行「双语」"
            >
              <span>双语字幕</span>
              <input type="checkbox" :checked="subPrefs.dual" @change="onDualToggle($event)" />
            </label>
            <template v-if="subPrefs.dual">
              <div class="ms-sub-row">
                <span>主字幕</span>
                <button class="ms-opt" :class="{ active: subPrefs.sel === 'zh' }" @click="subPrefs.sel = 'zh'">中文</button>
                <button class="ms-opt" :class="{ active: subPrefs.sel === 'en' }" @click="subPrefs.sel = 'en'">英文</button>
              </div>
              <div class="ms-sub-row">
                <span>副字幕</span>
                <button class="ms-opt" :class="{ active: subPrefs.sec === 'zh' }" :disabled="!subPrefs.dual" @click="subPrefs.sec = 'zh'">中文</button>
                <button class="ms-opt" :class="{ active: subPrefs.sec === 'en' }" :disabled="!subPrefs.dual" @click="subPrefs.sec = 'en'">英文</button>
              </div>
            </template>
          </div>
          <div class="ms-group">
            <div class="ms-title">音量</div>
            <div class="ms-opts ms-vol-line">
              <button class="ms-opt" :class="{ active: muted || volume === 0 }" @click="toggleMute()">
                {{ muted || volume === 0 ? '取消静音' : '静音' }}
              </button>
              <input v-model.number="sliderVol" class="ms-vol-range" type="range" min="0" max="100" />
            </div>
          </div>
          <div class="ms-group ms-actions">
            <button class="ms-opt" @click="emit('prev'); moreOpen = false">上一句</button>
            <button class="ms-opt" @click="emit('next'); moreOpen = false">下一句</button>
            <button class="ms-opt" :class="{ active: pip }" @click="togglePip(); moreOpen = false">
              {{ pip ? '退出画中画' : '画中画' }}
            </button>
          </div>
          <div class="ms-group">
            <label class="ms-row"><span>镜像画面</span><input v-model="mirror" type="checkbox" /></label>
            <label class="ms-row"><span>单集循环</span><input v-model="loopOne" type="checkbox" /></label>
            <label class="ms-row"><span>自动开播</span><input v-model="autoStart" type="checkbox" /></label>
            <!-- #33 画中画常驻+离开自动开启（仅标准 Document PiP 环境；iOS 维持离开即关不渲染） -->
            <template v-if="!isWkPipEnv">
              <label class="ms-row" title="离开播放器页面后画中画小窗继续播放（不自动关闭）；回到同一笔记自动按最新进度续播">
                <span>画中画常驻</span><input v-model="pipStay" type="checkbox" />
              </label>
              <label class="ms-row" :class="{ 'ms-row-disabled': !pipStay }" title="离开播放器页面时自动开启画中画（仅常驻开启时生效；失败时静默跳过）">
                <span>离开自动开启</span><input v-model="pipAutoLeave" type="checkbox" :disabled="!pipStay" />
              </label>
            </template>
            <label
              v-if="caps?.chunkHints ?? true"
              class="ms-row"
              title="句内按短语分色标注（蓝/绿/红=基础/进阶/高级表达）；与设置→学习模式「词块级高亮」开关同步；没有标注的英文视频打开后会即时补标"
            >
              <span>词块标注</span>
              <input v-model="learnPrefs.chunkHints" type="checkbox" @change="setChunkHints(learnPrefs.chunkHints)" />
            </label>
          </div>
        </div>
        </div>
      </Teleport>

      <!-- 学习模式全屏字幕板块：右侧控制图标（显隐跟随控制条），点击在视频右侧展开字幕板块；
           板块已打开时隐藏（2026-11-04 真机反馈：图标与板块并存显得多余，板块内自带关闭） -->
      <button
        v-if="learnMode && inImmersive && !panelOpen"
        class="learn-side-btn"
        title="字幕板块（收藏 / 笔记 / 讲解 / 词汇 / 编辑）"
        @click.stop="toggleLearnPanel"
      >
        <CtlIcon name="transcript" size="1.35em" />
      </button>
      <!-- 底部抽屉（竖屏窄屏）顶部拖动条：调整抽屉高度 30–80vh，松手持久化 -->
      <div
        v-if="panelOpen && inImmersive && panelBottom"
        class="lp-drag-bar"
        title="拖动调整字幕板块高度"
        @pointerdown.stop="startPanelResize"
      />
      <!-- 面板打开过一次后常驻（v-show 显隐）：反复开关零重建；退出学习模式即刻销毁释放 -->
      <LearnPanel
        v-if="learnMode && inImmersive && panelEverOpened && taskId"
        v-show="panelOpen"
        :task-id="taskId"
        :cues="cues ?? []"
        :cur="cur"
        :pin-sent-idx="repeatSentIdx ?? -1"
        :sec-texts="panelSecTexts ?? null"
        :main-texts="panelMainTexts ?? null"
        :ipa-texts="panelIpaTexts ?? null"
        :cloze="panelCloze ?? false"
        :vocab-freq="panelVocabFreq ?? null"
        :chunk-items="panelChunkItems"
        :notes="sentNotes"
        :favs="sentFavs"
        :dialog-teleport="paneEl ?? null"
        :video-lang="videoLang ?? null"
        :main-lang="lpMainLang"
        :sec-lang="lpSecLang"
        :caps="caps"
        @close="panelOpen = false"
        @seek="(t: number) => { seekTo(t, true); showControls(); emit('seek', t) }"
        @dict-play="(s) => emit('dictPlay', s)"
        @cues="(c: Cue[]) => emit('cues', c)"
        @edit-translation="(i: number, lang: SubLang, t: string) => emit('edittranslation', i, lang, t)"
        @lookup="(w: string, ev: MouseEvent, ctx?: string) => emit('lookup', w, ev, ctx)"
        @mediapause="(v: boolean, id: string) => emit('mediapause', v, id)"
        @notesaved="(i: number, c: string) => emit('notesaved', i, c)"
        @favtoggled="(i: number, f: boolean) => emit('favtoggled', i, f)"
      />
    </template>

    <div v-else class="video-empty muted">该任务没有可播放的媒体文件</div>
  </div>
</template>

<style scoped>
.video-pane {
  background: #000;
  border-radius: 10px;
  overflow: hidden;
  /* 控制条尺寸基准：控件用 em 相对此字号缩放，随面板宽度（cqw）同比例变化 */
  container-type: inline-size;
  /* #46（2026-12-04）：容器驱动替代「视频比例驱动」——槽宽恒为可用宽、高受 --video-max-h 限制，
     画面 object-fit: contain 居中（竖版/方版自然出现左右黑边，控制条拿到完整槽宽不再被裁）。
     2026-12-05 用户反馈：横版视频默认也出现黑边。根因是原式用 100vw 估算高度——
     左右两栏时 100vw/1.78 远大于实际槽宽，height 恒被 max-height 顶满 → 垂直方向多出黑边。
     修法按视频比例分档（CSS 无法直接比较变量，用 --is-portrait 开关变量在模板里算好）：
       · 横版/方版（aspect ≥ 1）：宽 100% + aspect-ratio 自动推高（高度=自身宽/比例），横版严丝合缝无黑边；
       · 竖版（aspect < 1）：宽 100% + 固定高 cap（原 #46 口径，容器满宽、画面 contain 居中留左右黑边）。 */
  width: 100%;
  height: min(var(--video-max-h, calc(100vh - 250px)), calc(100vw / var(--video-aspect, 1.7778)));
  max-height: var(--video-max-h, calc(100vh - 250px));
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
}
/* 烧字幕画中画的 canvas 流载体：藏在面板内（display:none 的 video 无法进入 PiP） */
/* 2026-12-05：横版/方版（--is-wide=1）→ 宽 100% + aspect-ratio 推高，画面铺满宽、无左右黑边。
   ★2026-12-05-2：原式「aspect-ratio + max-height」在拖窄分栏后会让宽度回缩留黑边（620 槽只出 524 画面）。
   CSS 无法「先占满宽、高度超出就裁左边」——所以改为：高度 = 宽度/比例 与上限取小，
   宽度恒 100%；若所需高度超上限，则**由父级 slot 滚动/裁切**而不是缩窄画面。 */
.video-pane.is-wide {
  width: 100%;
  /* 用 aspect-ratio 在「高度不受限」时精确推高；受 max-height 限制时由下方 .is-wide-capped 分支接管 */
  height: auto;
  aspect-ratio: var(--video-aspect, 1.7778);
  max-height: var(--video-max-h, calc(100vh - 250px));
  /* 关键：允许尺寸被 max-height 压缩时不回缩宽度（min-width 锁住槽宽） */
  min-width: 100%;
}
.pip-stream-video {
  position: absolute;
  width: 1px;
  height: 1px;
  opacity: 0;
  pointer-events: none;
}
/* B 站式控制条：隐藏时光标也隐藏，控制条淡出 */
.video-pane.controls-hidden {
  cursor: none;
}
.video-pane.controls-hidden .custom-controls,
.video-pane.controls-hidden .buffering {
  opacity: 0;
  pointer-events: none;
}
.custom-controls {
  transition: opacity 0.2s ease;
}
/* 学习模式全屏字幕板块的右侧开关图标：显隐跟随控制条 */
.learn-side-btn {
  position: absolute;
  right: 10px;
  top: 50%;
  transform: translateY(-50%);
  z-index: 7;
  width: 2.2em;
  height: 2.2em;
  font-size: clamp(12px, 1.8cqw, 30px);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  border-radius: 8px;
  background: rgba(0, 0, 0, 0.5);
  color: #d7dbe4;
  cursor: pointer;
  transition: opacity 0.2s ease, background 0.15s, color 0.15s;
}
.learn-side-btn:hover {
  background: rgba(0, 0, 0, 0.72);
  color: #fff;
}
.learn-side-btn.on {
  color: #7ea6ff;
  background: rgba(126, 166, 255, 0.24);
}
.video-pane.controls-hidden .learn-side-btn {
  opacity: 0;
  pointer-events: none;
}
/* 字幕板块展开：视频让位到板块左侧，不被遮挡（板块与视频共用 --lp-w 宽度） */
.video-pane.panel-open {
  --lp-w: min(380px, 46%);
}
.video-pane.panel-open video {
  width: calc(100% - var(--lp-w));
  height: 100%;
  object-fit: contain;
  margin-left: auto;
  margin-right: var(--lp-w);
}
.video-pane.panel-open .custom-controls {
  /* 控制条跟随视频同步缩小到板块左侧视频区（用户 2026-11-04 需求：进度条与视频对齐并完整显示，
     全宽时右段被板块盖住；此前曾按另一条真机反馈改为全宽，以本条为准回退）；
     窄视频区放不下整排按钮，字号略降（cqw 随容器，板块态/手机横屏两列同时受益） */
  right: var(--lp-w);
  font-size: clamp(10px, 1.5cqw, 22px);
}
.video-pane.panel-open .ctl-row {
  /* 控制条已缩进视频区，按钮不再需要给板块让位；视频区较窄时换行兜底（bottom 锚定自动向上扩展） */
  flex-wrap: wrap;
  row-gap: 0.15em;
}
.video-pane.panel-open .time {
  /* 分屏态视频区收窄，隐藏播放时间进度（2026-11-04 用户指定：板块态收纳次要信息给按钮腾位，
     播放位置由进度条本身呈现）；清晰度/倍速等功能按钮保留，放不下时由 wrap 换行兜底 */
  display: none;
}
.video-pane.panel-open .subtitle-overlay {
  right: var(--lp-w); /* 右侧学习面板让位：在剩余宽度内居中（left/right:0+margin auto 方案） */
  max-width: calc((100% - var(--lp-w)) * 0.96);
}
/* ---------- 底部抽屉（竖屏窄屏全屏）：字幕板块从右侧改底部（--lp-h 高度），
   视频/控制条/字幕叠加整体上移让位；须写在 .panel-open 规则之后以同特异性覆盖 ---------- */
.video-pane.panel-bottom {
  --lp-w: 0px; /* 右侧让位清零，视频回满宽 */
}
.video-pane.panel-bottom video {
  width: 100%;
  height: calc(100% - var(--lp-h, 45vh));
  margin: 0;
  object-fit: contain;
  align-self: flex-start; /* 容器为 flex 居中，矮视频盒必须顶部锚定，否则下半被抽屉盖住 */
}
.video-pane.panel-bottom .custom-controls {
  right: 0;
  /* 贴抽屉上缘（拖动条已移入抽屉内部顶缘，不再与控制条同位遮挡进度条——上一版抬 22px 让进度条
     悬空脱离视频底部不美观，2026-11-04 用户反馈）；
     勿设 width:100%——width 是 content-box，加自身水平 padding 会超出视口，
     基础规则 left:0/right:0 拉伸已含 padding 对称铺满 */
  bottom: var(--lp-h, 45vh);
}
.video-pane.panel-bottom .subtitle-overlay {
  left: 50%;
  max-width: 96%; /* 单行能容纳的 cue 不再被迫换行（2026-11-02 用户反馈），左右各留 2% 防贴边 */
  /* --sub-bottom 为面板高度百分比，与抽屉的 vh 相加（全屏面板≈100vh，误差个位 px 可接受） */
  bottom: calc(var(--sub-bottom, 4em) + var(--lp-h, 45vh));
}
.video-pane.panel-bottom.controls-hidden .subtitle-overlay {
  bottom: calc(var(--sub-bottom, 4em) + var(--lp-h, 45vh) - var(--sub-sink, 3em));
}
/* LearnPanel 根节点（父级 scoped 可作用于子组件根元素）：改底部抽屉形态 */
.video-pane.panel-bottom .learn-panel {
  top: auto;
  left: 0;
  right: 0;
  bottom: 0;
  width: 100%;
  height: var(--lp-h, 45vh);
  border-left: none;
  border-top: 1px solid rgba(255, 255, 255, 0.08);
}
/* 抽屉态标题行让出顶部把手区（拖动条在抽屉内部顶缘 22px，不遮「字幕 N 叿」标题） */
.video-pane.panel-bottom .learn-panel .lp-head {
  padding-top: 30px;
}
/* 抽屉顶部拖动条：在抽屉内部顶缘（bottom=lp-h-22 往抽屉里缩）——原贴抽屉上缘横跨全宽
   会盖住控制条进度条（点击失效），抬出又让进度条悬空脱离视频底不美观（两轮用户反馈）；
   移入抽屉内部后进度条恢复贴视频底，拖动条=抽屉标题上方的把手行（常见抽屉交互） */
.lp-drag-bar {
  position: absolute;
  left: 0;
  right: 0;
  bottom: calc(var(--lp-h, 45vh) - 22px);
  height: 22px;
  z-index: 21; /* 抽屉(20)之上 */
  display: flex;
  align-items: center;
  justify-content: center;
  touch-action: none;
  cursor: ns-resize;
}
.lp-drag-bar::before {
  content: '';
  width: 46px;
  height: 5px;
  border-radius: 3px;
  background: rgba(255, 255, 255, 0.38);
}
.video-pane video,
.video-pane audio {
  width: 100%;
  height: 100%;
  outline: none;
}
/* #46：容器与视频比例不一致（竖版/方版/窄槽）时画面完整居中，不再被裁掉底部 */
.video-pane > video {
  object-fit: contain;
}
/* 视频提升独立合成层：Android WebView 播放中的视频重绘会拖累整页合成（真机反馈：起播后页面盖
   白色透明膜、开小窗后闪烁更频繁），translateZ(0) 把视频隔离到自己的层，镜像规则在其之上覆盖 */
.video-pane video {
  transform: translateZ(0);
  backface-visibility: hidden;
}
/* 镜像画面 */
.video-pane.mirrored video {
  transform: scaleX(-1);
}
.video-empty {
  height: 100%;
  display: flex;
  align-items: center;
}
.buffering {
  position: absolute;
  top: 12px;
  right: 14px;
  background: rgba(0, 0, 0, 0.6);
  color: #d7dbe4;
  font-size: 0.92em;
  padding: 0.3em 0.8em;
  border-radius: 12px;
  pointer-events: none;
  z-index: 6;
}
/* 播完重播：居中半透明遮罩 + 重播按钮 */
.replay-overlay {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0, 0, 0, 0.35);
  cursor: pointer;
  z-index: 5;
}
/* 播完重播层以「视频画面区」居中：右侧板块打开时视频缩到板块左侧，重播按钮跟着缩进
   （inset:0 会让它以整个面板居中，视觉上偏向板块——2026-11-04 用户反馈）；底部抽屉形态同理上移 */
.video-pane.panel-open .replay-overlay {
  right: var(--lp-w);
}
.video-pane.panel-bottom .replay-overlay {
  bottom: var(--lp-h, 45vh);
}
.replay-btn {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 0.4em;
  color: #fff;
  font-size: clamp(12px, 1.7cqw, 30px);
  padding: 0.9em 1.4em;
  border-radius: 12px;
  background: rgba(0, 0, 0, 0.55);
  transition: background 0.15s, transform 0.15s;
}
.replay-overlay:hover .replay-btn {
  background: rgba(0, 0, 0, 0.75);
  transform: scale(1.05);
}
/* AI 字幕叠加：控制条显示时悬于其上；仅贴近进度条时隐藏后下沉（--sub-sink，拖高后固定不动） */
.subtitle-overlay {
  position: absolute;
  /* 居中=left/right:0+margin auto（不能用 left:50%+translateX：绝对定位 shrink-to-fit 的
     可用宽度=容器宽−left(50%)=50%，气泡永远超不过半宽，手机窄面板长句必换行——真机实测）；
     width:fit-content 让 preferred width 按 max-content 计算，96% 只是上限 */
  left: 0;
  right: 0;
  margin-inline: auto;
  width: fit-content;
  /* 可拖动（2D）：bottom 由 --sub-bottom（拖动后的百分比）覆盖，未拖过用默认 4em；
     水平由 --sub-dx（面板宽百分比数）平移——保留 left/right:0+auto margin 的满宽收缩机制，
     再整体 translateX，宽度计算不受拖动位置影响（上一行注释的坑不复发） */
  bottom: var(--sub-bottom, 4em);
  transform: translateX(calc(var(--sub-dx, 0) * 1cqw));
  /* 控制条隐藏时相对当前位置下沉 --sub-sink（默认 3em；拖高后 JS 置 0em=固定不动） */
  transition: bottom 0.2s ease, transform 0.2s ease;
  max-width: 96%; /* 单行能容纳的 cue 不再被迫换行，左右各留 2% 防贴边 */
  padding: 0.35em 0.8em;
  background: rgba(0, 0, 0, 0.6);
  color: #fff;
  /* 文字大小（设置→常规）：clamp 基准 × --sub-text-scale（1=默认，副行/学习模式叠加元素均随 em 联动） */
  font-size: calc(clamp(11px, 1.9cqw, 36px) * var(--sub-text-scale, 1));
  line-height: 1.5;
  text-align: center;
  border-radius: 6px;
  pointer-events: auto;
  cursor: move;
  touch-action: none;
  z-index: 4;
  text-shadow: 0 1px 2px rgba(0, 0, 0, 0.8);
}
.subtitle-overlay.dragging {
  transition: none;
  cursor: move;
  user-select: none;
}
/* 双语副字幕行（非学习模式）：主字幕下方，字号略小、亮度略暗 */
.sub-sec {
  font-size: 0.85em;
  color: rgba(255, 255, 255, 0.88);
  margin-top: 2px;
}
.video-pane.controls-hidden .subtitle-overlay {
  /* --sub-sink：贴近进度条=3em（下沉腾出控制条区），拖高后=0em（位置固定，2026-11-15 用户需求） */
  bottom: calc(var(--sub-bottom, 4em) - var(--sub-sink, 3em));
}
/* 学习模式字幕可点击查词；单词 hover 提示可点（光标语义交给拖动：气泡整体 move） */
.subtitle-overlay.clickable {
  pointer-events: auto;
}
/* 学习模式叠加：外壳透明不再整体成条——竖点菜单/句号/笔记指示独立悬浮，只有字幕文本保留黑条 */
.subtitle-overlay.learn {
  text-align: left;
  background: none;
  padding: 0;
  text-shadow: none;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
}
/* 顶部行：槽位列（1.9em，与竖三点同宽同位）+ 内容——数字/预览与字幕条左缘对齐；尺寸全用 em 随字幕字号缩放（全屏等比放大） */
.ov-top {
  display: flex;
  align-items: center;
  gap: 0.375em;
  margin-bottom: 0.25em;
  min-height: 1.9em;
}
.ov-slot {
  width: 1.9em;
  height: 1.9em;
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  border-radius: 8px;
  padding: 0;
  cursor: pointer;
  line-height: 1;
  background: none;
  /* 笔记预览限高 3 行后顶部行变高：图标保持钉在顶部（与竖三点正上方对齐），不随预览垂直居中 */
  align-self: flex-start;
}
.ov-slot-empty {
  cursor: default;
  pointer-events: none;
}
.ov-note-chip {
  color: #9fc0ff;
  filter: drop-shadow(0 1px 2px rgba(0, 0, 0, 0.9));
}
.ov-note-chip:hover {
  background: rgba(0, 0, 0, 0.45);
  color: #cfe0ff;
}
.ov-note-chip .el-icon {
  font-size: 1em;
}
.ov-note-close {
  color: #9aa3b5;
}
.ov-note-close:hover {
  color: #ff7d7d;
  background: rgba(0, 0, 0, 0.45);
}
.ov-note-close .el-icon {
  font-size: 0.85em;
}
.ov-note-part {
  font-size: 0.78em;
  line-height: 1.4;
  background: rgba(0, 0, 0, 0.55);
  color: #e3e8f5;
  padding: 2px 8px;
  border-radius: 6px;
  cursor: pointer;
  max-width: 46ch;
}
.ov-note-part:hover {
  background: rgba(126, 166, 255, 0.32);
  color: #fff;
}
/* markdown 渲染内容限高 3 行，超出末尾省略号（-webkit-line-clamp 兼容块级子元素） */
.ov-note-part .note-md {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
  overflow: hidden;
}
/* 渲染子元素为 v-html 内容，需 :deep；紧凑排版与文稿句行笔记气泡一致 */
.ov-note-part :deep(p) {
  margin: 0;
}
.ov-note-part :deep(ul),
.ov-note-part :deep(ol) {
  margin: 0;
  padding-left: 1.4em;
}
.ov-note-part :deep(h1),
.ov-note-part :deep(h2),
.ov-note-part :deep(h3),
.ov-note-part :deep(h4) {
  font-size: 1em;
  font-weight: 600;
  color: inherit;
  margin: 2px 0 0;
}
.ov-note-part :deep(blockquote) {
  margin: 2px 0;
  padding: 0 6px;
  border-left: 2px solid #7ea6ff;
}
.ov-note-part :deep(code) {
  background: rgba(255, 255, 255, 0.1);
  border-radius: 3px;
  padding: 0 4px;
  font-size: 0.92em;
}
.ov-note-part :deep(pre) {
  margin: 2px 0;
  padding: 4px 6px;
  border-radius: 4px;
  background: rgba(255, 255, 255, 0.1);
  overflow: hidden;
}
.ov-note-part :deep(pre code) {
  background: none;
  padding: 0;
}
.ov-note-part :deep(a) {
  color: #9fc0ff;
  text-decoration: none;
  pointer-events: none; /* 气泡点击统一进笔记页，避免链接跳走 */
}
.ov-note-part :deep(img) {
  max-width: 100%;
}
.ov-note-part :deep(hr) {
  border: none;
  border-top: 1px solid rgba(255, 255, 255, 0.2);
  margin: 3px 0;
}
.ov-no {
  align-self: flex-end;
  font-size: 0.78em;
  line-height: 1.1;
  color: #9fc0ff;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  text-shadow: 0 1px 3px rgba(0, 0, 0, 0.9);
}
.ov-main {
  display: flex;
  align-items: flex-start;
  gap: 0.375em;
  max-width: 100%;
}
/* 竖三点独立悬浮：静止透明（描边阴影保可读），hover 轻底 */
.ov-main :deep(.menu-btn) {
  background: none;
  color: #e3e8f5;
  opacity: 1;
  width: 1.9em;
  height: 1.9em;
  border-radius: 8px;
  justify-content: center;
  align-items: center;
  filter: drop-shadow(0 1px 2px rgba(0, 0, 0, 0.9));
}
.ov-main :deep(.menu-btn:hover) {
  background: rgba(0, 0, 0, 0.45);
  color: #fff;
}
/* 竖三点 SVG 随字幕字号等比缩放（原固定 14px） */
.ov-main :deep(.menu-btn svg) {
  width: 1em;
  height: 1em;
}
/* 字幕文本自己的黑条（学习模式下唯一保留的条）：主副字幕同气泡，文本居中与非学习模式一致 */
.ov-text-pill {
  background: rgba(0, 0, 0, 0.6);
  border-radius: 6px;
  padding: 0.3em 0.8em;
  text-align: center;
  text-shadow: 0 1px 2px rgba(0, 0, 0, 0.8);
  min-width: 0;
}
/* 学习模式副字幕行：主字幕同一气泡内下方，字号略小、亮度略暗（与非学习模式 .sub-sec 一致） */
.ov-sec {
  font-size: 0.85em;
  line-height: 1.5;
  color: rgba(255, 255, 255, 0.88);
  margin-top: 2px;
}
.w-token {
  border-radius: 2px;
  transition: background 0.12s;
}
.w-token:hover {
  background: rgba(91, 140, 255, 0.35);
}
/* AB 复读区间：进度条上的高亮带（上下微出血盖住轨道） */
.seek-ab {
  position: absolute;
  top: -2px;
  bottom: -2px;
  background: rgba(91, 140, 255, 0.45);
  border-left: 2px solid var(--v2n-accent, #5b8cff);
  border-right: 2px solid var(--v2n-accent, #5b8cff);
  border-radius: 2px;
  pointer-events: none;
}
/* 遮挡板：不透明黑板盖住内嵌字幕，虚线边提示边界 */
/* 遮挡板舞台：默认铺满面板（与原行为一致）；panel-open 时由 maskStageStyle 按视频显示区定位 */
.mask-stage {
  position: absolute;
  inset: 0;
  pointer-events: none;
  z-index: 4;
}
.mask-stage .learn-mask {
  pointer-events: auto;
}
.learn-mask {
  position: absolute;
  z-index: 4;
  background: #000;
  border: 1px dashed rgba(255, 255, 255, 0.4);
  border-radius: 6px;
  cursor: move;
  touch-action: none;
  user-select: none;
}
.mask-resize {
  position: absolute;
  right: 0;
  bottom: 0;
  width: 18px;
  height: 18px;
  cursor: nwse-resize;
  touch-action: none;
  background: linear-gradient(135deg, transparent 0 55%, rgba(255, 255, 255, 0.55) 55% 75%, transparent 75%);
  border-bottom-right-radius: 6px;
}
.learn-mask:hover .mask-resize {
  background: linear-gradient(135deg, transparent 0 45%, rgba(255, 255, 255, 0.8) 45% 70%, transparent 70%);
}
/* 触屏：缩放手柄 18px 指尖难点中，放大到 32px */
@media (hover: none), (pointer: coarse) {
  .mask-resize {
    width: 32px;
    height: 32px;
  }
}
/* 遮挡板小工具钮：仅触屏常显（桌面隐藏，复位=双击、关闭=S 键/控制条按钮） */
.mask-tools {
  display: none;
  position: absolute;
  top: 4px;
  right: 4px;
  gap: 4px;
}
@media (hover: none), (pointer: coarse) {
  .mask-tools {
    display: flex;
  }
}
.mask-tool {
  width: 26px;
  height: 26px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  border-radius: 6px;
  background: rgba(255, 255, 255, 0.16);
  color: #e6e9f2;
  cursor: pointer;
  padding: 0;
  font-size: 14px;
}
.mask-tool:active {
  background: rgba(255, 255, 255, 0.32);
}
/* 宽屏模式：适度收窄——宽度取 内容区、80vw、视口高度约束 三者最小值（横竖屏统一公式），
 * 不再铺满全宽；槽位背景透明，视频黑卡圆角居中，两侧为页面底色而非黑边 */
.video-pane.wide {
  width: min(100%, 80vw, calc((100vh - 120px) * var(--video-aspect, 1.7778)));
  aspect-ratio: var(--video-aspect, 1.7778);
  margin-inline: auto;
  border-radius: 10px;
}
.video-pane.expanded {
  position: fixed;
  inset: 0;
  z-index: 3000;
  height: 100vh !important; /* fallback：旧浏览器无 dvh */
  height: 100dvh !important; /* 手机地址栏收展时以动态视口为准 */
  width: 100vw;
  border-radius: 0;
}
.video-pane:fullscreen {
  width: 100vw;
  height: 100vh;
  border-radius: 0;
}
/* 沉浸态（系统全屏/网页全屏）控制条字号上限收紧（2026-11-29 用户反馈：全屏下进度条功能区
   图标过大，参考 B 站全屏观感）：基准 clamp 上限 26px 在窗宽 ≥~1444px 即触顶，图标链
   bar-icon 1.2em × CtlIcon 1.3em ≈1.56× → 全屏 svg 图标 ≈40px、播放键 ≈49px；
   钳到 15px 基准后图标 ≈23px、播放键 ≈28px、时间文字 ≈14px，与 B 站全屏相当；
   cqw 渐变与 11px 下限保留（小窗仍随窗口变化，手机 mobile-ctl 基准 11px 不受影响）。
   写在 .panel-open 规则之后：同特异性下覆盖其 22px 上限（板块态在沉浸态下同样收紧） */
.video-pane:fullscreen .custom-controls,
.video-pane.expanded .custom-controls {
  font-size: clamp(11px, 1.8cqw, 15px);
}
.video-pane:fullscreen .learn-side-btn,
.video-pane.expanded .learn-side-btn {
  font-size: clamp(12px, 1.8cqw, 16px);
}

/* ---------- 需求5（2026-11-13）手机端 overlay 顶部行 + 控制条重排 + ⚙更多底部弹层 ---------- */
/* 顶部行：⌄ 返回/收起 + 标题；显隐与控制条同生命周期 */
.vc-top {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  z-index: 6;
  display: flex;
  /* 标题可多行后改首行对齐：⌄/⚙ 跟标题第一行同高（center 会让图标垂到多行标题中段，2026-11-15） */
  align-items: flex-start;
  gap: 6px;
  padding: 8px 12px 22px;
  background: linear-gradient(rgba(0, 0, 0, 0.6), transparent);
  transition: opacity 0.2s ease;
}
.video-pane.controls-hidden .vc-top {
  opacity: 0;
  pointer-events: none;
}
.vc-back {
  border: none;
  background: transparent;
  color: #fff;
  display: inline-flex;
  padding: 4px;
  cursor: pointer;
}
.vc-title {
  color: #fff;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.35;
  min-width: 0;
  /* 完整标题（2026-11-15 用户需求：此前 nowrap 省略号截断看不到全名）：
     自由换行不限行数——标题再长也完整显示，不裁切（控制条 tap/7s 自动隐藏，overlay 不长期占地） */
  white-space: normal;
  word-break: break-word;
  text-shadow: 0 1px 2px rgba(0, 0, 0, 0.5);
  /* 首行与 ⌄/⚙ 图标视觉居中对齐（按钮 30px 高、标题行 19px → 上补 5px） */
  padding-top: 5px;
}
/* 手机端（2026-11-14 用户四轮定稿）：进度线贴视频底边=下方板块顶，圆点居中于线、
   下半（4.5px）溢出盖在下方板块上——面板放开裁切并抬一层（container-type 使面板成为
   层叠上下文，不抬层溢出的圆点会被下方 sheet 盖住）；桌面无 mobile-ctl 类不受影响 */
.video-pane.mobile-ctl {
  overflow: visible;
  border-radius: 0;
  z-index: 1;
}
/* 手机端恒显细进度条（YouTube 式）：贴视频底缘；控制条隐藏时仍显示。
   轨道中心距视频底边 1.5px：线底=视频底边（贴住下方板块），12px 圆点居中于线、
   下半溢出到板块上；条高 12px=触摸高度 */
.m-seek {
  position: absolute;
  left: 0;
  right: 0;
  bottom: env(safe-area-inset-bottom, 0px);
  z-index: 6;
  height: 12px;
  display: flex;
  align-items: center;
  padding: 0 5px;
  cursor: pointer;
  /* 触屏拖进度条时阻止页面滚动（与桌面 seek-wrap 同口径） */
  touch-action: none;
}
.m-seek .seek-track {
  height: 3px;
  top: 4.5px; /* 轨道中心 6→1.5px：线贴底边、圆点居中且下半溢出 */
}
.m-seek .seek-knob {
  opacity: 1;
  width: 12px;
  height: 12px;
}
/* 横屏触屏（两列，面板底=屏幕底、下方无板块可溢出）：轨道中心回 6px=圆点完整相切收在屏内，
   功能行同步上移与圆点拉开距离（2026-11-15：原 7px 贴住圆点顶缘，现 16px 留出间隙；
   .m-seek/.mobile-ctl 仅触屏渲染，桌面不受此 MQ 影响） */
@media (orientation: landscape) {
  .video-pane.mobile-ctl .m-seek .seek-track { top: 0; }
  .video-pane.mobile-ctl .custom-controls { bottom: calc(env(safe-area-inset-bottom, 0px) + 16px); }
}
/* 竖屏全屏（video-full，面板=整屏）：同横屏口径 */
.video-pane.video-full-mode .m-seek .seek-track { top: 0; }
.video-pane.video-full-mode.mobile-ctl .custom-controls { bottom: calc(env(safe-area-inset-bottom, 0px) + 16px); }
/* 手机端控制条重排：功能行 = ⏯ · (学习功能) · 学习模式 · ⚙更多 · ⛶；其余桌面项隐藏（内容进 ⚙更多） */
.mobile-ctl .custom-controls {
  /* 功能行上移与进度条拉开距离（2026-11-15 用户反馈「图标离进度条太近」）：
     原 3px 贴住圆点顶缘，现抬到 14px——圆点顶缘 12px 之上留出明显间隙 */
  bottom: calc(env(safe-area-inset-bottom, 0px) + 14px);
  padding-bottom: 0;
  /* 去掉黑色渐变透明背景（2026-11-15 用户需求：功能行背后那条渐变黑膜不要了，
     图标直接浮在画面上）；桌面控制条渐变保留 */
  background: none;
}
.mobile-ctl .ctl-row .ctl-btn {
  display: none; /* 上一句/下一句收进 ⚙更多（文案区句菜单/快捷键仍可用） */
}
.mobile-ctl .ctl-row .ctl-btn.play-btn {
  display: inline-flex;
}
/* 时间显示在功能行播放键右侧（YouTube 式，二轮反馈）；桌面项（清晰度/倍速/字幕弹层、音量/设置）收进 ⚙更多 */
.mobile-ctl .ctl-row .quality-pop,
.mobile-ctl .ctl-row .quality-label,
.mobile-ctl .ctl-row .ctl-rate,
.mobile-ctl .ctl-row .ctl-vol,
.mobile-ctl .ctl-row .ctl-set {
  display: none;
}
/* #44/#2026-12-05 修复：桌面/手机各一个 pip 按钮——
   默认（桌面）只显示 .desktop-pip，隐藏手机版 .pip-mobile；
   .mobile-ctl 形态（手机竖屏/横屏触屏）反过来。原来手机按钮类名也叫 mobile-ctl，
   与根节点形态类同名 → 两条规则互相污染，手机上出现两个小窗图标。 */
.pip-mobile {
  display: none;
}
.mobile-ctl .ctl-row .desktop-pip {
  display: none;
}
.mobile-ctl .ctl-row .pip-mobile {
  display: inline-flex;
}
/* 功能图标加大（2026-11-14 用户需求）：手机端 bar-icon 1.6em（基准 ~11px→图标 ~19px），
   横向 padding 微收防 320px 窄屏学习态溢出；2026-11-15 CtlIcon 默认 1.2→1.3em 后按 1.45em 补偿，
   手机端图标视觉尺寸保持不变（电脑端加大不受此补偿影响） */
.mobile-ctl .bar-btn.bar-icon {
  font-size: 1.45em;
  padding: 0.3em 0.35em;
}
/* vc-top 右端 ⚙更多（顶行 flex：标题占内容宽、spacer 推右，长标题省略不挤图标） */
.vc-spacer {
  flex: 1;
}
.vc-more {
  flex: none;
}
/* ⚙更多底部弹层：遮罩 + 面板（absolute 于视频面板；video-full 态即全屏底部） */
.more-mask {
  position: fixed;
  inset: 0;
  z-index: 3000;
  background: rgba(0, 0, 0, 0.45);
}
.more-sheet {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 3001;
  max-height: 72%;
  display: flex;
  flex-direction: column;
  background: #1d2027;
  color: #e5e9f2;
  border-radius: 14px 14px 0 0;
  box-shadow: 0 -8px 30px rgba(0, 0, 0, 0.4);
  padding-bottom: env(safe-area-inset-bottom, 0px);
}
.ms-handle {
  flex: none;
  width: 44px;
  height: 4px;
  border-radius: 2px;
  background: rgba(255, 255, 255, 0.3);
  margin: 8px auto 2px;
}
.ms-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 6px 16px 14px;
}
.ms-group {
  padding: 8px 0;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}
.ms-group:last-child {
  border-bottom: none;
}
.ms-title {
  font-size: 13px;
  color: #9aa3b5;
  margin-bottom: 8px;
}
.ms-opts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.ms-opt {
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: transparent;
  color: #e5e9f2;
  border-radius: 16px;
  padding: 6px 14px;
  font-size: 13px;
  cursor: pointer;
}
.ms-opt.active {
  background: var(--v2n-accent, #3b82f6);
  border-color: var(--v2n-accent, #3b82f6);
  color: #fff;
  font-weight: 600;
}
.ms-opt:disabled {
  opacity: 0.4;
}
.ms-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 9px 0;
  font-size: 14px;
  cursor: pointer;
}
.ms-sub-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 0;
  font-size: 13px;
  color: #9aa3b5;
}
.ms-sub-row .ms-opt {
  padding: 4px 12px;
  font-size: 12px;
}
.ms-vol-line {
  align-items: center;
}
.ms-vol-range {
  flex: 1;
  min-width: 0;
  accent-color: var(--v2n-accent, #3b82f6);
}
.ms-actions .ms-opt {
  flex: 1;
  text-align: center;
}

/* ---------- B 站式控制条（em 相对 --ctl 基准字号缩放，随窗口同比例变化） ---------- */
.custom-controls {
  position: absolute;
  left: 0;
  right: 0;
  /* 手势条/全面屏安全区：控制条贴屏底会被系统手势条遮住下半截（真机反馈「功能没展示完整」） */
  bottom: env(safe-area-inset-bottom, 0px);
  z-index: 5;
  padding: 0 0.9em 0.3em;
  font-size: clamp(11px, 1.8cqw, 26px);
  background: linear-gradient(transparent, rgba(0, 0, 0, 0.75));
}
/* 细进度条：hover 变粗 + 圆点 + 时间气泡，缓冲条灰白 */
.seek-wrap {
  position: relative;
  height: 1.1em;
  display: flex;
  align-items: center;
  cursor: pointer;
  /* 触屏拖进度条时阻止页面滚动/双击缩放，保证 Pointer 事件连续 */
  touch-action: none;
}
.seek-track {
  position: relative;
  width: 100%;
  height: max(2px, 0.24em);
  background: rgba(255, 255, 255, 0.25);
  border-radius: 2px;
  transition: height 0.15s ease;
}
.seek-wrap:hover .seek-track {
  height: max(3px, 0.38em);
}
.seek-buffered {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  background: rgba(255, 255, 255, 0.35);
  border-radius: 2px;
}
.seek-played {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  background: var(--v2n-accent, #3b82f6);
  border-radius: 2px;
}
.seek-knob {
  position: absolute;
  top: 50%;
  width: 0.95em;
  height: 0.95em;
  border-radius: 50%;
  background: #fff;
  transform: translate(-50%, -50%);
  opacity: 0;
  transition: opacity 0.15s ease;
  box-shadow: 0 0 4px rgba(0, 0, 0, 0.4);
}
.seek-wrap:hover .seek-knob {
  opacity: 1;
}
.seek-tip {
  position: absolute;
  bottom: 1.2em;
  transform: translateX(-50%);
  background: rgba(0, 0, 0, 0.8);
  color: #fff;
  font-size: 0.92em;
  line-height: 1;
  padding: 0.3em 0.6em;
  border-radius: 4px;
  pointer-events: none;
  white-space: nowrap;
}
.ctl-row {
  display: flex;
  align-items: center;
  gap: 0.3em;
  /* ★2026-12-05-2 用户要求「调整宽度时进度条功能不要被挤得换行显示」：
     控制条恒为单行——不换行，靠容器查询分级缩小字号/间距/隐藏次要控件来腾空间。
     原来 flex-wrap:wrap（#46 为「换行也完整可见」而设）会让用户拖窄分栏时图标折到第二行；
     改为 nowrap 后，若极限窄仍溢出，由 §容器查询 逐级让位（清晰度/总时长/音量依次隐藏）。 */
  flex-wrap: nowrap;
  min-height: 2.6em;
  padding-block: 0.15em;
}
.ctl-btn {
  background: none;
  border: none;
  color: #fff;
  font-size: 1.25em;
  cursor: pointer;
  width: 2.3em;
  padding: 0;
  line-height: 1;
}
.play-btn {
  font-size: 1.45em;
  width: 2.8em;
}
.time {
  color: #d7dbe4;
  font-size: 0.92em;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  margin-left: 0.3em;
}
.quality-label {
  color: #d7dbe4;
  font-size: 1em;
  white-space: nowrap;
  padding: 0 0.6em;
  cursor: default;
}
.bar-spacer {
  flex: 1;
}
.bar-btn {
  background: none;
  border: none;
  color: #d7dbe4;
  font-size: 1em;
  padding: 0.3em 0.6em;
  cursor: pointer;
  white-space: nowrap;
  border-radius: 4px;
  line-height: 1;
}
.bar-btn:hover {
  color: #fff;
  background: rgba(255, 255, 255, 0.12);
}
.bar-icon {
  /* 1.15→1.2em（2026-11-15 用户需求「功能图标稍微大一些」，叠加 CtlIcon 默认 1.2→1.3em ≈ +13%） */
  font-size: 1.2em;
  text-align: center;
  letter-spacing: 0;
}
/* ---------- 图标动效：悬浮播放心跳式扩张收缩（放大→回落→轻弹→保持微放大），
 * 按下快速收缩、松手过冲回弹；功能激活变色+激活心跳 ---------- */
.ctl-svg {
  display: block;
  transition: transform 0.25s cubic-bezier(0.34, 1.56, 0.64, 1);
}
.ctl-btn:hover .ctl-svg,
.bar-btn:hover .ctl-svg {
  transform: scale(1.05);
  animation: ctl-hover-pulse 0.45s ease;
}
.ctl-btn:active .ctl-svg,
.bar-btn:active .ctl-svg {
  animation: none;
  transform: scale(0.84);
  transition-duration: 0.08s;
}
.bar-btn.active {
  color: var(--v2n-accent, #3b82f6);
}
/* 激活心跳写在 :hover 之后：悬停在已激活按钮上时优先播激活心跳 */
.bar-btn.active .ctl-svg {
  animation: ctl-heartbeat 0.55s ease;
}
@keyframes ctl-hover-pulse {
  0% {
    transform: scale(1);
  }
  35% {
    transform: scale(1.25);
  }
  70% {
    transform: scale(0.96);
  }
  100% {
    transform: scale(1.05);
  }
}
@keyframes ctl-heartbeat {
  0% {
    transform: scale(1);
  }
  28% {
    transform: scale(1.38);
  }
  52% {
    transform: scale(0.86);
  }
  74% {
    transform: scale(1.14);
  }
  100% {
    transform: scale(1);
  }
}
/* 学习功能按钮间距略收（一排 5 个 + 全屏） */
.learn-ctl {
  padding: 0.3em 0.45em;
}
/* AB 复读 hover 菜单 */
.ab-menu {
  min-width: 11em;
}
.ab-menu-range {
  display: block;
  padding: 0.4em 1.35em 0.55em;
  font-size: 0.92em;
  color: #8b93a5;
  white-space: nowrap;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  margin-bottom: 0.3em;
}
/* 控制条深色气泡提示（替代原生 title 白框） */
.ctl-btn,
.bar-btn {
  position: relative;
}
/* 控制条 data-tip 提示气泡已整体移除（2026-11-15 用户需求：hover 不展开面板也不显示提示，
   点击才是唯一交互；data-tip 属性保留在 DOM 便于日后恢复） */
/* ---------- 窄面板（竖屏视频）渐进收纳次要控件，保证核心控制完整可见 ---------- */
/* ≤500px：清晰度让位（.pop-wrap.quality-pop 提高特异性——后面的 .pop-wrap{display:flex} 会同特异性覆盖 display:none） */
@container (max-width: 500px) {
  .quality-label,
  .pop-wrap.quality-pop {
    display: none;
  }
}
/* ≤520px：收紧间距（宽屏按钮已移入设置弹层，2026-11-15） */
@container (max-width: 520px) {
  .ctl-row {
    gap: 0.15em;
  }
  .bar-btn {
    padding: 0.3em 0.45em;
  }
}
/* 窄视频容器（手机横屏两列左列 / 板块态视频区 / 桌面窄分栏）：控制条字号与间距略降，
   保功能按钮尽量单行放下（配合触屏/板块态的短清晰度标签）；换行行仍完整可见（bottom 锚定） */
@container (max-width: 700px) {
  .custom-controls {
    font-size: clamp(10px, 1.6cqw, 20px);
  }
  .ctl-row {
    gap: 7px;
  }
}
/* ≤430px：总时长让位（网页全屏保留——iPhone 不支持系统全屏，网页全屏是手机的主要全屏方式） */
@container (max-width: 430px) {
  .time-dur {
    display: none;
  }
}
/* ≤360px：字号进一步缩小，音量图标让位（系统音量仍可调；网页全屏已移入设置弹层，2026-11-15） */
@container (max-width: 360px) {
  .custom-controls {
    font-size: clamp(9px, 1.7cqw, 11px);
  }
  .btn-vol {
    display: none;
  }
}
/* ★2026-12-05-2：控制条改 nowrap 后的兜底让位阶梯——窄到放不下时继续收，绝不换行。
   （桌面桌面端拖窄分栏会走到这些档；手机端 mobile-ctl 早已把桌面项收进 ⚙更多，不受影响） */
@container (max-width: 320px) {
  .ctl-row {
    gap: 0.12em;
  }
  .bar-btn {
    padding: 0.25em 0.3em;
  }
  .time {
    margin-left: 0.1em;
  }
}
@container (max-width: 280px) {
  /* 再窄：播放键右边的时间让位（进度条上另有时间气泡），保全部功能图标 */
  .ctl-row > .time {
    display: none;
  }
  .custom-controls {
    font-size: clamp(8.5px, 1.75cqw, 10px);
  }
}
@container (max-width: 240px) {
  /* 极限窄：倍速文字让位（仍可从 ⚙更多/设置进入），保住播放/字幕/画中画/设置四件 */
  .pop-wrap.ctl-rate {
    display: none;
  }
}
/* 悬浮弹出菜单（倍速/字幕/音量/设置），展开在按钮上方 */
.pop-wrap {
  position: relative;
  display: flex;
  align-items: center;
}
.pop-menu {
  position: absolute;
  bottom: calc(100% + 0.75em);
  right: 0;
  background: rgba(22, 24, 30, 0.96);
  border-radius: 0.6em;
  padding: 0.45em 0;
  min-width: 8em;
  z-index: 30;
  box-shadow: 0 4px 16px rgba(0, 0, 0, 0.4);
}
/* 隐形桥：覆盖菜单与按钮之间的空隙，鼠标从按钮移入菜单不会中途触发 mouseleave 而关菜单 */
.pop-menu::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -0.75em;
  height: 0.75em;
}
.pop-item {
  display: block;
  width: 100%;
  background: none;
  border: none;
  color: #d7dbe4;
  font-size: 1em;
  padding: 0.6em 1.35em;
  cursor: pointer;
  text-align: left;
  line-height: 1.4;
  white-space: nowrap; /* 清晰度等长文案单行显示（菜单锚定按钮右缘，超宽自动向左伸展） */
}
.pop-item:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
}
.pop-item.active {
  color: var(--v2n-accent, #3b82f6);
}
/* 字幕组（设置弹层顶部，2026-11-15 自原「字幕」独立弹层移入）：翻译中提示 */
.sub-busy {
  color: #8b93a5;
  font-size: 0.85em;
  margin-left: 0.25em;
}
/* 双语开关行：标签加重 + 胶囊滑块（替代原生 checkbox） */
.sub-dual-row {
  padding: 0.45em 1.2em;
  font-weight: 500;
}
.sub-dual-row input[type='checkbox'] {
  appearance: none;
  -webkit-appearance: none;
  width: 2.3em;
  height: 1.25em;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.22);
  position: relative;
  cursor: pointer;
  transition: background 0.18s ease;
  flex-shrink: 0;
  margin: 0;
  outline: none;
}
.sub-dual-row input[type='checkbox']::after {
  content: '';
  position: absolute;
  top: 0.15em;
  left: 0.15em;
  width: 0.95em;
  height: 0.95em;
  border-radius: 50%;
  background: #fff;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.35);
  transition: transform 0.18s ease;
}
.sub-dual-row input[type='checkbox']:checked {
  background: var(--v2n-accent, #3b82f6);
}
.sub-dual-row input[type='checkbox']:checked::after {
  transform: translateX(1.05em);
}
.sub-lang-row {
  display: flex;
  align-items: center;
  gap: 0.3em;
  padding: 0.35em 1.2em 0.55em;
}
.sub-lang-label {
  font-size: 0.9em;
  color: #8b93a5;
  margin-right: 0.4em;
  white-space: nowrap;
}
.sub-lang-opt {
  background: none;
  border: none;
  color: #d7dbe4;
  font-size: 0.92em;
  padding: 0.2em 0.55em;
  border-radius: 999px;
  cursor: pointer;
  line-height: 1.3;
  white-space: nowrap;
  transition: background 0.15s ease;
}
.sub-lang-opt:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
}
/* 选中态：底色药丸（比纯变色更醒目） */
.sub-lang-opt.active {
  color: #fff;
  background: color-mix(in srgb, var(--v2n-accent, #3b82f6) 38%, transparent);
}
/* 双语关闭时副字幕行整行置灰不可点（保留高亮标记便于开启后辨认当前选择） */
.sub-lang-opt:disabled {
  pointer-events: none;
  opacity: 0.45;
}
.sub-lang-opt.active:disabled {
  opacity: 0.8;
}
/* 音量：竖向滑条 + 数值（B 站样式） */
.vol-pop {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 0.6em;
  padding: 0.9em 0.6em;
  min-width: 3em;
  right: 4px;
}
.vol-num {
  color: #d7dbe4;
  font-size: 0.92em;
  font-variant-numeric: tabular-nums;
}
.vol-range {
  writing-mode: vertical-lr;
  direction: rtl;
  width: 0.3em;
  height: 6.8em;
  accent-color: var(--v2n-accent, #3b82f6);
  cursor: pointer;
}
/* 设置面板（2026-11-15 扩容：字幕组+同步滚动/词块标注/画中画/宽屏/网页全屏移入，分组间加分隔线） */
.set-menu {
  min-width: 12.8em;
  padding: 0.6em 0;
  /* 字幕组+三段开关较高：矮面板（板块态/手机横屏两列）限高滚动防溢出屏幕顶 */
  max-height: min(30em, 72vh);
  overflow-y: auto;
}
/* 设置面板分组标题（字幕） */
.set-title {
  font-size: 0.85em;
  color: #8b93a5;
  padding: 0.2em 1.2em 0.3em;
}
/* 「更多选项」入口行（右箭头）与二级页「返回设置」行（左箭头）——
   button 元素须重置默认样式（浅色 buttonface 底+内联宽度会破坏 set-row 行式布局，用户截图反馈） */
/* #33 画中画「离开自动开启」在常驻关闭时置灰（仅①开启时生效） */
.set-row-disabled,
.ms-row-disabled {
  opacity: 0.45;
}
.set-row.more-row {

  width: 100%;
  background: none;
  border: none;
  text-align: left;
  outline: none;
  color: #d7dbe4;
  font-size: 1em;
}
.set-row.more-row .more-arrow {
  color: #8b93a5;
  font-size: 1em;
}
.set-row.more-row:hover .more-arrow {
  color: #fff;
}
.set-row.more-row.back-row {
  justify-content: flex-start;
  gap: 0.45em;
  font-weight: 500;
}
/* 音量面板静音行（点击图标展开面板后可一键静音；原来图标点击=静音） */
.vol-pop .vol-mute {
  border: none;
  background: none;
  color: #d7dbe4;
  font-size: 0.92em;
  padding: 0.3em 0.9em;
  border-radius: 4px;
  cursor: pointer;
  white-space: nowrap;
}
.vol-pop .vol-mute:hover {
  background: rgba(255, 255, 255, 0.08);
  color: #fff;
}
.vol-pop .vol-mute.active {
  color: var(--v2n-accent, #3b82f6);
}
.set-sep {
  border-top: 1px solid rgba(255, 255, 255, 0.08);
  margin: 0.35em 0;
}
.set-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 1.3em;
  padding: 0.65em 1.2em;
  color: #d7dbe4;
  font-size: 1em;
  cursor: pointer;
  user-select: none;
}
.set-row:hover {
  background: rgba(255, 255, 255, 0.08);
}
.set-row input[type='checkbox'] {
  accent-color: var(--v2n-accent, #3b82f6);
  cursor: pointer;
}

/* ---------- 手机横屏（横向且高≤500px）：默认上限 100vh-250px 在矮视口只剩 ~125px，
   改按顶栏 42px + 布局余量计算；仅影响三区内嵌布局（全屏/网页全屏有 100vw/100dvh 覆盖） ---------- */
@media (orientation: landscape) and (max-height: 500px) {
  .video-pane {
    --video-max-h: calc(100vh - 120px);
  }
  /* 手机横屏两列布局下视频面板只剩 ~350px 宽，容器查询会把倍速/字幕/设置/音量/画中画/全屏
     等按钮收纳隐藏（竖屏窄面板的渐进收纳策略）——横屏想用全部功能却找不到按钮（2026-11-04
     真机反馈「进度条功能显示不完整」）。横屏恢复这些按钮。
     2026-12-05-2：用户要求控制条不换行 —— 原 flex-wrap:wrap 改 nowrap，靠下方字号/间距收紧兜底。 */
  .video-pane .ctl-row {
    flex-wrap: nowrap;
  }
  /* 需求5（2026-11-13）：mobile-ctl（竖屏窄屏/横屏）下桌面项已全部收进 ⚙更多面板，
     这里只对非 mobile-ctl 形态恢复按钮（旧 2026-11-04 横屏恢复规则会被手机态覆盖） */
  .video-pane:not(.mobile-ctl) .time-dur,
  .video-pane:not(.mobile-ctl) .btn-vol,
  .video-pane:not(.mobile-ctl) .pop-wrap.quality-pop {
    display: flex;
  }
  .video-pane:not(.mobile-ctl) .quality-label {
    display: inline;
  }
  /* 时间已在功能行播放键右侧显示（需求5 二轮：时间不再隐藏） */
  .video-pane .ctl-row {
    gap: 5px;
  }
  .video-pane .bar-btn {
    padding-inline: 0.3em;
  }
  .video-pane .ctl-btn {
    padding-inline: 0.2em;
  }
}
</style>
