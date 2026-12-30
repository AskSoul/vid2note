import { computed, inject, reactive, ref, type ComputedRef, type InjectionKey, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { Cue, NoteVO, TranslateLang } from '@/api/types'
import type { Sentence } from '@/utils/transcript'
import type { SubLang, VideoLang } from '@/utils/lang'
import { buildArticleTxt, buildBilingualSrt, buildNoteMarkdown, buildTranscriptTxt } from '@/utils/downloadContent'
import { markdownToDocxBlob, textLinesToDocxBlob } from '@/utils/downloadDocx'
import { dlPrefs } from '@/stores/dlPrefs'
import { learnPrefs } from '@/stores/learnPrefs'
import { effectiveSecondLang, pickMapTranslation, pickSummaryTranslation, type DisplayLang } from '@/utils/translationUi'
import { subPrefs } from '@/stores/subPrefs'
import { speakerHintsOn } from '@/stores/uiPrefs'
import { hasMultipleSpeakers } from '@/utils/speaker'
import { exportMindmap } from '@/utils/mindmapExport'
import { getQuickNote } from '@/api/quickNote'
import { t as tr } from '@/i18n'

type DocFmtSel = 'txt' | 'docx'
type AudioFmtSel = 'source' | 'm4a' | 'mp3' | 'wav'

/** 当前任务实际第二语言（视频语言既非第一也非第二时由视频语言替代，后端 translation.lang 已按规则下发） */
function actualSecondLang(note: NoteVO | null | undefined): string {
  return effectiveSecondLang(
    learnPrefs.nativeLang as TranslateLang,
    learnPrefs.secondLang as TranslateLang,
    note?.translation?.lang,
  )
}

export interface PlayerDownloadsCtx {
  note: Ref<NoteVO | null>
  cues: Ref<Cue[]>
  sentences: ComputedRef<Sentence[]>
  videoLang: ComputedRef<VideoLang>
  secLang: ComputedRef<SubLang | null>
  transcriptSecLang: ComputedRef<SubLang | null>
  i18nState: { zh: Cue[] | null; en: Cue[] | null }
  joinSentTexts: (lang: VideoLang) => Map<number, string>
  /** #113 当前正在查看的显示语言（summary/map）：单任务下载优先取该译文语言 */
  getDisplayLang?: (kind: 'summary' | 'map') => DisplayLang
}

interface DlState {
  dlgTxt: { visible: boolean; ts: boolean; spk: boolean; bi: boolean; fmt: DocFmtSel }
  dlgMd: { visible: boolean; keepTs: boolean; trans: boolean; fmt: DocFmtSel }
  dlgMap: { visible: boolean; trans: boolean; fmt: 'png' | 'svg' }
  dlgVideo: { visible: boolean; q: import('@/stores/dlPrefs').VideoQuality; fmt: 'mp4' | 'mkv' | 'ts' }
  dlgAudio: { visible: boolean; fmt: AudioFmtSel }
  dlgArticle: { visible: boolean; bi: boolean; fmt: DocFmtSel }
  dlgSrt: { visible: boolean; bi: boolean; fmt: DocFmtSel }
  pdfVisible: Ref<boolean>
}

function createDownloadState(): DlState {
  return {
    dlgTxt: reactive({ visible: false, ts: false, spk: false, bi: false, fmt: 'txt' as DocFmtSel }),
    dlgMd: reactive({ visible: false, keepTs: true, trans: false, fmt: 'txt' as DocFmtSel }),
    dlgMap: reactive({ visible: false, trans: false, fmt: 'png' as 'png' | 'svg' }),
    dlgVideo: reactive({ visible: false, q: 720 as import('@/stores/dlPrefs').VideoQuality, fmt: 'mp4' as 'mp4' | 'mkv' | 'ts' }),
    dlgAudio: reactive({ visible: false, fmt: 'source' as AudioFmtSel }),
    dlgArticle: reactive({ visible: false, bi: false, fmt: 'txt' as DocFmtSel }),
    dlgSrt: reactive({ visible: false, bi: false, fmt: 'txt' as DocFmtSel }),
    pdfVisible: ref(false),
  }
}

/** 多说话人才显示「保留说话人区分」选项（单说话人句首挂「说话人1」无信息量） */
function dlMultiSpkOf(ctx: PlayerDownloadsCtx) {
  return computed(() => (ctx.note.value ? hasMultipleSpeakers(ctx.note.value.cues) : false))
}

/** 下载输出副语言（双语输出开关按类型独立）：开启时按「偏好语言与视频语言相同则自动翻转」确定
 *  （与导出 PDF/批量同规则）；关闭返回 null */
function secLangFor(ctx: PlayerDownloadsCtx, enabled: boolean): SubLang | null {
  if (!enabled || !ctx.cues.value.length) return null
  return subPrefs.sec !== ctx.videoLang.value ? subPrefs.sec : subPrefs.sec === 'zh' ? 'en' : 'zh'
}

/** 句级译文 Map（副语言 lang 非空时拼整句译文）：与原文相同的句不收录（回退态无信息量）；
 *  主行恒为原文，比较基准固定 joinSentTexts(videoLang)（与 buildTranscriptTxt 输出口径一致） */
function sentSecMapFor(ctx: PlayerDownloadsCtx, lang: SubLang | null): Map<number, string> | null {
  if (!lang) return null
  const sec = ctx.joinSentTexts(lang)
  const main = ctx.joinSentTexts(ctx.videoLang.value)
  const filtered = new Map<number, string>()
  for (const [k, v] of sec) if (v !== main.get(k)) filtered.set(k, v)
  return filtered.size ? filtered : null
}

/** 文稿双语副语言：「文稿双语」输出开关优先，其次跟随「文稿双语」显示开关（旧习惯保留，
 *  后者沿用 transcriptSecLang 派生——与主字幕语言比较，非视频语言翻转规则） */
function txtSecLangFor(ctx: PlayerDownloadsCtx): SubLang | null {
  if (dlPrefs.biTxt) return secLangFor(ctx, true)
  return subPrefs.transcriptDual ? ctx.transcriptSecLang.value : null
}

function downloadBlob(name: string, blob: Blob) {
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = name
  a.click()
  URL.revokeObjectURL(a.href)
}

function safeNameOf(ctx: PlayerDownloadsCtx): string {
  return (ctx.note.value?.title || tr('ui.ec4da261')).replace(/[\\/:*?"<>|]/g, ' ').trim()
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

async function doDownloadTxt(ctx: PlayerDownloadsCtx, ts: boolean, spk: boolean, fmt: DocFmtSel) {
  const multiSpk = ctx.note.value ? hasMultipleSpeakers(ctx.note.value.cues) : false
  const secMap = sentSecMapFor(ctx, txtSecLangFor(ctx))
  const text = buildTranscriptTxt(ctx.sentences.value, { ts, spk: spk && multiSpk, secMap })
  const name = `${safeNameOf(ctx)}${ts ? tr('ui.7412d40c') : ''}${secMap ? tr('ui.aa99c0b2') : ''}`
  if (fmt === 'docx') {
    return downloadBlob(`${name}.docx`, await textLinesToDocxBlob(name, text))
  }
  downloadBlob(`${name}.txt`, new Blob([text], { type: 'text/plain;charset=utf-8' }))
}

async function doDownloadArticle(ctx: PlayerDownloadsCtx, fmt: DocFmtSel) {
  const n = ctx.note.value
  if (!n) return
  const secMap = sentSecMapFor(ctx, secLangFor(ctx, dlPrefs.biArticle))
  const text = buildArticleTxt(n.cues, { spkHints: speakerHintsOn(), secMap, sentences: ctx.sentences.value })
  const name = tr('ui.1aa62ec8', [safeNameOf(ctx), secMap ? tr('ui.aa99c0b2') : ''])
  if (fmt === 'docx') {
    return downloadBlob(`${name}.docx`, await textLinesToDocxBlob(name, text))
  }
  downloadBlob(`${name}.txt`, new Blob([text], { type: 'text/plain;charset=utf-8' }))
}

/** 字幕下载副语言：双语输出开关优先，关=跟随「双语字幕」开关；返回 null 表示走后端单语产物 */
function srtSecLangFor(ctx: PlayerDownloadsCtx): SubLang | null {
  if (dlPrefs.biSrt) return secLangFor(ctx, true)
  return subPrefs.dual && subPrefs.sel !== 'off' ? ctx.secLang.value : null
}

async function doDownloadSrt(ctx: PlayerDownloadsCtx, fmt: DocFmtSel = dlPrefs.docFmt) {
  const n = ctx.note.value
  if (!n) return
  // 双语输出：「字幕双语」下载开关（副语言按视频语言自动翻转）优先；关=跟随「双语字幕」开关
  // （视频画面副字幕）。每条 cue 主行+副行两行（与画面顺序一致），译文取页面已加载的译文缓存
  // （不新增翻译调用、不等待），缺失/为空/与原文相同（回退态）的 cue 回退单语不打断；关闭=单语走后端产物
  const dlSec = srtSecLangFor(ctx)
  // docx：cues 本地生成（buildBilingualSrt 传 null 译文=单语 SRT 文本），不依赖后端 srt 产物
  if (dlSec || fmt === 'docx') {
    if (!ctx.cues.value.length) return ElMessage.warning(tr('ui.cc68db2c'))
    const text = buildBilingualSrt(ctx.cues.value, dlSec ? ctx.i18nState[dlSec] : null)
    if (fmt === 'docx') {
      return downloadBlob(tr('ui.ac06687c', [safeNameOf(ctx), dlSec ? tr('ui.aa99c0b2') : '']), await textLinesToDocxBlob(tr('ui.74ffc2a9', [safeNameOf(ctx), dlSec ? tr('ui.9c73a073') : '']), text))
    }
    return downloadBlob(tr('ui.f2ebf775', [safeNameOf(ctx)]), new Blob([text], { type: 'text/plain;charset=utf-8' }))
  }
  if (!n.srtUrl) return ElMessage.warning(tr('ui.cc68db2c'))
  return triggerUrl(n.srtUrl)
}

async function doDownloadMd(ctx: PlayerDownloadsCtx, keepTs: boolean, fmt: DocFmtSel, trans: boolean) {
  const n = ctx.note.value
  if (!n) return
  // #105/#113：勾选下载译文时按「当前查看语言 > 第一语言 > 第二语言」取有效译文，无译文回退原文
  const picked = trans
    ? pickSummaryTranslation(n.translation, ctx.getDisplayLang?.('summary'), learnPrefs.nativeLang, actualSecondLang(n))
    : null
  const src = picked ? picked.text : (n.summaryMd || '')
  const md = buildNoteMarkdown(n.title || tr('ui.cec2706e'), src, keepTs)
  if (fmt === 'docx') {
    return downloadBlob(tr('ui.82de3c98', [safeNameOf(ctx)]), await markdownToDocxBlob(md))
  }
  downloadBlob(tr('ui.f15ece7f', [safeNameOf(ctx)]), new Blob([md], { type: 'text/markdown;charset=utf-8' }))
}

async function doDownloadMap(ctx: PlayerDownloadsCtx, fmt: 'png' | 'svg', trans: boolean) {
  const n = ctx.note.value
  if (!n) return
  // #105/#113：勾选下载译文时按「当前查看语言 > 第一语言 > 第二语言」取导图译文树，无译文回退原文
  const picked = trans
    ? pickMapTranslation(n.translation, ctx.getDisplayLang?.('map'), learnPrefs.nativeLang, actualSecondLang(n))
    : null
  const tree = picked ? picked.tree : n.mapTree
  if (!tree) return
  try {
    // 独立离屏重渲染，无需先切换到导图页签
    await exportMindmap(tree, fmt, safeNameOf(ctx) || tr('ui.b5cca2e4'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('ui.437df494'))
  }
}

function doDownloadVideo(ctx: PlayerDownloadsCtx, q: number, fmt: 'mp4' | 'mkv' | 'ts') {
  const n = ctx.note.value
  if (!n?.downloadVideoUrl) return
  // downloadVideoUrl 自带 ?token= 签名（签名只覆盖任务与 scope，附加 q/fmt 不破坏鉴权）
  triggerUrl(`${n.downloadVideoUrl}&q=${q}&fmt=${fmt}`, `${safeNameOf(ctx)}.${fmt}`)
}

/** #63：按格式下载音频（source=原样 / m4a / mp3 / wav）；文件名统一「标题-音频.<ext>」 */
function doDownloadAudio(ctx: PlayerDownloadsCtx, fmt: AudioFmtSel) {
  const n = ctx.note.value
  if (!n?.mediaUrl) return ElMessage.warning(tr('ui.84cde42a'))
  if (fmt === 'source') {
    return triggerUrl(n.mediaUrl, tr('ui.3ffdf0fc', [safeNameOf(ctx), extFromUrl(n.mediaUrl, 'm4a')]))
  }
  return triggerUrl(`${n.mediaUrl}&fmt=${fmt}`, tr('ui.3ffdf0fc', [safeNameOf(ctx), fmt]))
}

async function confirmTxt(ctx: PlayerDownloadsCtx, st: DlState) {
  dlPrefs.txtTs = st.dlgTxt.ts
  dlPrefs.txtSpk = st.dlgTxt.spk
  dlPrefs.biTxt = st.dlgTxt.bi
  dlPrefs.docFmt = st.dlgTxt.fmt
  st.dlgTxt.visible = false
  return doDownloadTxt(ctx, st.dlgTxt.ts, st.dlgTxt.spk, st.dlgTxt.fmt)
}

async function confirmArticle(ctx: PlayerDownloadsCtx, st: DlState) {
  dlPrefs.biArticle = st.dlgArticle.bi
  dlPrefs.docFmt = st.dlgArticle.fmt
  st.dlgArticle.visible = false
  return doDownloadArticle(ctx, st.dlgArticle.fmt)
}

async function confirmSrt(ctx: PlayerDownloadsCtx, st: DlState) {
  dlPrefs.biSrt = st.dlgSrt.bi
  dlPrefs.docFmt = st.dlgSrt.fmt
  st.dlgSrt.visible = false
  return doDownloadSrt(ctx, st.dlgSrt.fmt)
}

/** 字幕弹窗内「导出 PDF…」：先关闭字幕弹窗再打开 ExportPdfDialog（互斥不叠加） */
function openSrtPdf(ctx: PlayerDownloadsCtx, st: DlState) {
  st.dlgSrt.visible = false
  if (!ctx.sentences.value.length) return ElMessage.warning(tr('ui.cc68db2c'))
  st.pdfVisible.value = true
}

async function confirmMd(ctx: PlayerDownloadsCtx, st: DlState) {
  dlPrefs.mdKeepTs = st.dlgMd.keepTs
  dlPrefs.mdTrans = st.dlgMd.trans
  dlPrefs.docFmt = st.dlgMd.fmt
  st.dlgMd.visible = false
  return doDownloadMd(ctx, st.dlgMd.keepTs, st.dlgMd.fmt, st.dlgMd.trans)
}

function confirmMap(ctx: PlayerDownloadsCtx, st: DlState) {
  dlPrefs.mapTrans = st.dlgMap.trans
  dlPrefs.mapFmt = st.dlgMap.fmt
  st.dlgMap.visible = false
  return doDownloadMap(ctx, st.dlgMap.fmt, st.dlgMap.trans)
}

function confirmVideo(ctx: PlayerDownloadsCtx, st: DlState) {
  dlPrefs.videoQ = st.dlgVideo.q
  dlPrefs.videoFmt = st.dlgVideo.fmt
  st.dlgVideo.visible = false
  doDownloadVideo(ctx, st.dlgVideo.q, st.dlgVideo.fmt)
}

function confirmAudio(ctx: PlayerDownloadsCtx, st: DlState) {
  dlPrefs.audioFmt = st.dlgAudio.fmt // 与视频清晰度/文稿选项同语义：弹窗确认即记住
  st.dlgAudio.visible = false
  doDownloadAudio(ctx, st.dlgAudio.fmt)
}

/** 字幕：弹窗可选双语/格式；「导出 PDF…」也在这个弹窗里 */
function handleSrtCmd(ctx: PlayerDownloadsCtx, st: DlState) {
  const n = ctx.note.value
  if (!n) return
  if (!ctx.cues.value.length && !n.srtUrl) return ElMessage.warning(tr('ui.cc68db2c'))
  if (dlPrefs.confirm) {
    st.dlgSrt.bi = dlPrefs.biSrt
    st.dlgSrt.fmt = dlPrefs.docFmt
    st.dlgSrt.visible = true
    return
  }
  return doDownloadSrt(ctx, dlPrefs.docFmt)
}

function handleTxtCmd(ctx: PlayerDownloadsCtx, st: DlState) {
  if (!ctx.note.value) return
  // 下载弹窗可选：时间戳 / 说话人前缀（多说话人视频）/ 双语（与设置→下载设置同一开关）/ 文档格式
  if (!ctx.sentences.value.length) return ElMessage.warning(tr('ui.d582537c'))
  if (dlPrefs.confirm) {
    st.dlgTxt.ts = dlPrefs.txtTs
    st.dlgTxt.spk = dlPrefs.txtSpk
    st.dlgTxt.bi = dlPrefs.biTxt
    st.dlgTxt.fmt = dlPrefs.docFmt
    st.dlgTxt.visible = true
    return
  }
  return doDownloadTxt(ctx, dlPrefs.txtTs, dlPrefs.txtSpk, dlPrefs.docFmt)
}

function handleArticleCmd(ctx: PlayerDownloadsCtx, st: DlState) {
  if (!ctx.note.value) return
  // 文章：与文稿「文章」模式同款分段（多说话人=按对话轮次分段，单说话人=按句间停顿分段），
  // 无时间戳纯段落；「文章双语」开启时每段原文后跟整段译文（段后译文段，段内缺失句回退原文）
  if (!ctx.sentences.value.length) return ElMessage.warning(tr('ui.d582537c'))
  if (dlPrefs.confirm) {
    st.dlgArticle.bi = dlPrefs.biArticle
    st.dlgArticle.fmt = dlPrefs.docFmt
    st.dlgArticle.visible = true
    return
  }
  return doDownloadArticle(ctx, dlPrefs.docFmt)
}

function handleMarkdownCmd(ctx: PlayerDownloadsCtx, st: DlState) {
  const n = ctx.note.value
  if (!n) return
  // 下载弹窗可选：是否保留要点时间戳（默认值见设置→下载设置）/ 文档格式
  if (!(n.summaryMd || '').trim()) return ElMessage.warning(tr('ui.a011c4ff'))
  if (dlPrefs.confirm) {
    st.dlgMd.keepTs = dlPrefs.mdKeepTs
    st.dlgMd.trans = dlPrefs.mdTrans && !!pickSummaryTranslation(n.translation, ctx.getDisplayLang?.('summary'), learnPrefs.nativeLang, actualSecondLang(n))
    st.dlgMd.fmt = dlPrefs.docFmt
    st.dlgMd.visible = true
    return
  }
  return doDownloadMd(ctx, dlPrefs.mdKeepTs, dlPrefs.docFmt, dlPrefs.mdTrans)
}

async function handleQuickCmd(ctx: PlayerDownloadsCtx) {
  const n = ctx.note.value
  if (!n) return
  // 随记：Markdown 原文直接下载（无时间戳/文档格式选项）
  const md = (await getQuickNote(n.taskId)) || ''
  if (!md.trim()) return ElMessage.warning(tr('ui.e82a0f16'))
  return downloadBlob(tr('ui.052b5baa', [safeNameOf(ctx)]), new Blob([md], { type: 'text/markdown;charset=utf-8' }))
}

function handleAudioCmd(ctx: PlayerDownloadsCtx, st: DlState) {
  if (!ctx.note.value) return
  // #63（2026-12-04）：音频格式以设置→下载设置「音频格式」为唯一口径；
  // 开着「下载时弹出选择窗口」→ 弹格式窗（默认=设置值，确认后写回设置，与视频清晰度/文稿同一套语义）。
  if (dlPrefs.confirm) {
    st.dlgAudio.fmt = dlPrefs.audioFmt
    st.dlgAudio.visible = true
    return
  }
  return doDownloadAudio(ctx, dlPrefs.audioFmt)
}

function handleVideoCmd(ctx: PlayerDownloadsCtx, st: DlState) {
  const n = ctx.note.value
  if (!n) return
  // 链接任务弹窗选清晰度+容器（mkv/ts 仅换容器零质量损失）；上传/本地任务源文件即原画质，
  // 无档位/容器可选不弹窗，文件名按源文件真实扩展名
  if (!n.downloadVideoUrl) return triggerUrl(n.mediaUrl, `${safeNameOf(ctx)}.${extFromUrl(n.mediaUrl)}`)
  if (dlPrefs.confirm) {
    st.dlgVideo.q = dlPrefs.videoQ
    st.dlgVideo.fmt = dlPrefs.videoFmt
    st.dlgVideo.visible = true
    return
  }
  return doDownloadVideo(ctx, dlPrefs.videoQ, dlPrefs.videoFmt)
}

function handleMapCmd(ctx: PlayerDownloadsCtx, st: DlState) {
  const n = ctx.note.value
  if (!n) return
  // 下载弹窗可选：PNG 图片 / SVG 矢量图
  if (!n.mapTree) return ElMessage.warning(tr('ui.21563410'))
  if (dlPrefs.confirm) {
    st.dlgMap.trans = dlPrefs.mapTrans && !!pickMapTranslation(n.translation, ctx.getDisplayLang?.('map'), learnPrefs.nativeLang, actualSecondLang(n))
    st.dlgMap.fmt = dlPrefs.mapFmt
    st.dlgMap.visible = true
    return
  }
  return doDownloadMap(ctx, dlPrefs.mapFmt, dlPrefs.mapTrans)
}

function handleDownloadCmd(ctx: PlayerDownloadsCtx, st: DlState, cmd: string) {
  // 菜单 8 项（#102：字幕 PDF 入口整合进字幕弹窗，不再有独立 pdf 命令）
  if (cmd === 'srt') return handleSrtCmd(ctx, st)
  if (cmd === 'txt') return handleTxtCmd(ctx, st)
  if (cmd === 'article') return handleArticleCmd(ctx, st)
  if (cmd === 'markdown') return handleMarkdownCmd(ctx, st)
  if (cmd === 'quick') return handleQuickCmd(ctx)
  if (cmd === 'audio') return handleAudioCmd(ctx, st)
  if (cmd === 'video') return handleVideoCmd(ctx, st)
  if (cmd === 'map') return handleMapCmd(ctx, st)
}

/**
 * 播放器下载菜单 + 选项弹窗状态（2026-12-25 从 Player.vue 拆出；2026-12-26 #102 拆分函数到阈值内）：
 * 文稿/文章/字幕/总结/导图/视频/音频/随记 的下载入口与弹窗确认；
 * 字幕 PDF 入口已整合进「字幕」弹窗：弹窗底部「导出 PDF…」关闭字幕弹窗并打开 ExportPdfDialog；
 * 弹窗内选项默认取 dlPrefs（设置→下载设置），确认后写回并下载。
 */
function summaryTransOf(ctx: PlayerDownloadsCtx) {
  return computed(() =>
    pickSummaryTranslation(ctx.note.value?.translation, ctx.getDisplayLang?.('summary'), learnPrefs.nativeLang, actualSecondLang(ctx.note.value)),
  )
}

function mapTransOf(ctx: PlayerDownloadsCtx) {
  return computed(() =>
    pickMapTranslation(ctx.note.value?.translation, ctx.getDisplayLang?.('map'), learnPrefs.nativeLang, actualSecondLang(ctx.note.value)),
  )
}

export function usePlayerDownloads(ctx: PlayerDownloadsCtx) {
  const st = createDownloadState()
  const sumDlTrans = summaryTransOf(ctx)
  const mapDlTrans = mapTransOf(ctx)
  return {
    dlgTxt: st.dlgTxt,
    dlgArticle: st.dlgArticle,
    dlgSrt: st.dlgSrt,
    dlgMd: st.dlgMd,
    dlgMap: st.dlgMap,
    dlgVideo: st.dlgVideo,
    dlgAudio: st.dlgAudio,
    pdfVisible: st.pdfVisible,
    dlMultiSpk: dlMultiSpkOf(ctx),
    sumDlTrans,
    mapDlTrans,
    /** 双语提示（弹窗提示行）：文稿是否逐句附带译文行 */
    dlTxtDual: computed(() => !!txtSecLangFor(ctx)),
    confirmTxt: () => confirmTxt(ctx, st),
    confirmArticle: () => confirmArticle(ctx, st),
    confirmSrt: () => confirmSrt(ctx, st),
    openSrtPdf: () => openSrtPdf(ctx, st),
    confirmMd: () => confirmMd(ctx, st),
    confirmMap: () => confirmMap(ctx, st),
    confirmVideo: () => confirmVideo(ctx, st),
    confirmAudio: () => confirmAudio(ctx, st),
    onDownload: (cmd: string) => handleDownloadCmd(ctx, st, cmd),
  }
}

export type PlayerDownloadsApi = ReturnType<typeof usePlayerDownloads>

export const PLAYER_DOWNLOADS_KEY: InjectionKey<PlayerDownloadsApi> = Symbol('player-downloads')

export function injectPlayerDownloads(): PlayerDownloadsApi {
  const api = inject(PLAYER_DOWNLOADS_KEY, null)
  if (!api) throw new Error(tr('ui.fb43958a'))
  return api
}
