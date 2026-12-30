<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'; import { t as tr } from '@/i18n'
import type { Cue } from '@/api/types'
import { getSubtitleI18n, translateSubtitle, type SubtitleI18nVO } from '@/api/learn'
import { dlPrefs } from '@/stores/dlPrefs'
import { subPrefs } from '@/stores/subPrefs'
import { renderMd } from '@/utils/markdown'
import { hasMultipleSpeakers, speakerColor, speakerLabel } from '@/utils/speaker'
import { speakerHintsOn } from '@/stores/uiPrefs'
import type { Sentence } from '@/utils/transcript'
import { shortTime } from '@/utils/format'

/**
 * 导出 PDF：A4 分页预览（210×297mm @96dpi = 794×1123px，隐藏测量容器实测行高后贪心装页），
 * 预览框可滚动、按容器宽度缩放；导出走浏览器打印（@page A4 + 每页强制分页，另存为 PDF）。
 * 范围：全部 ↔ 已收藏/已做笔记 互斥自动切换（选其一自动取消全部，选全部自动取消两者，后两者可同选）。
 * 样式开关：显示双语字幕（副字幕译文内联，沿用学习模式副字幕语言偏好，缺译文自动发起翻译+轮询）/
 * 显示笔记 / 显示时间戳 / 说话人提示（独立于设置→常规的显示总开关）。
 * 全部样式与范围选项持久化在 dlPrefs（下载偏好 store）——学习中心 / 播放器 / 批量下载三处入口共享，
 * 改动即存，批量下载按最近一次保存的样式离屏生成（generatePdfBlob，供工作台批量打包调用）。
 * 测量容器必须 height:0 + overflow:hidden 收容——绝对定位容器向下溢出会撑大弹窗遮罩层的
 * 可滚动高度（用户可把整张对话框滚出屏幕，下面全是空白）。
 */
const props = defineProps<{
  taskId: number
  title: string
  coverUrl: string | null
  sourceUrl: string | null
  sentences: Sentence[]
  cues: Cue[]
  favs: Set<number>
  notes: Map<number, string>
}>()
const model = defineModel<boolean>({ default: false })

/** 封面地址：平台封面是跨域 CDN 图（无 CORS 头），html2canvas 栅格化会静默丢弃
 *  → http(s) 封面统一走后端代理转同源；相对地址（本地文件）原样使用 */
const coverSrc = computed(() => {
  const u = props.coverUrl
  if (!u) return ''
  return /^https?:\/\//.test(u) ? `/api/tasks/${props.taskId}/cover-proxy` : u
})

/* A4 @96dpi */
const PAGE_W = 794
const PAD_Y = 48

/* 样式初值取自下载偏好（三处入口共享），落定后写回 */
const mainSize = ref(dlPrefs.pdfMainSize)
const subSize = ref(dlPrefs.pdfSubSize)
const lineGap = ref(dlPrefs.pdfLineGap)
/* 滑条拖动中只更新草稿值（预览零重排），停顿 120ms 后才落到真实值触发一次重排——
   千句级任务每个 input 事件都整树重排 + 重测会卡死拖动 */
const mainSizeDraft = ref(dlPrefs.pdfMainSize)
const subSizeDraft = ref(dlPrefs.pdfSubSize)
const lineGapDraft = ref(dlPrefs.pdfLineGap)
let sizeTimer: number | undefined
watch([mainSizeDraft, subSizeDraft, lineGapDraft], () => {
  if (sizeTimer) clearTimeout(sizeTimer)
  sizeTimer = window.setTimeout(() => {
    mainSize.value = mainSizeDraft.value
    subSize.value = subSizeDraft.value
    lineGap.value = lineGapDraft.value
  }, 120)
})
watch(mainSize, (v) => (dlPrefs.pdfMainSize = v))
watch(subSize, (v) => (dlPrefs.pdfSubSize = v))
watch(lineGap, (v) => (dlPrefs.pdfLineGap = v))
const showNo = ref(dlPrefs.pdfShowNo)
const showTime = ref(dlPrefs.pdfShowTime)
const showNotes = ref(dlPrefs.pdfShowNotes)
const bilingual = ref(dlPrefs.pdfBilingual)
watch(showNo, (v) => (dlPrefs.pdfShowNo = v))
watch(showTime, (v) => (dlPrefs.pdfShowTime = v))
watch(showNotes, (v) => (dlPrefs.pdfShowNotes = v))
watch(bilingual, (v) => (dlPrefs.pdfBilingual = v))
/** 说话人提示（2026-11-04）：独立于设置→常规显示总开关（PDF 单独设置），持久化在 dlPrefs（旧 key 沿用） */
const showSpk = ref(dlPrefs.pdfShowSpk)
watch(showSpk, (v) => (dlPrefs.pdfShowSpk = v))
/** 多说话人才显示提示（单说话人每行都挂「说话人1」无信息量） */
const pdfSpkActive = computed(() => speakerHintsOn() && hasMultipleSpeakers(props.sentences))
function spkStyle(spk: number) {
  const c = speakerColor(spk)
  return { background: c.bg, color: c.fg }
}
const rangeAll = ref(!dlPrefs.pdfRangeFav && !dlPrefs.pdfRangeNoted)
const rangeFav = ref(dlPrefs.pdfRangeFav)
const rangeNoted = ref(dlPrefs.pdfRangeNoted)

/* ---------- 双语字幕：副字幕语言沿用学习模式偏好，与视频语言相同时自动取另一语言 ---------- */
const i18n = ref<SubtitleI18nVO | null>(null)
const secLang = computed<'zh' | 'en' | null>(() => {
  const pref = subPrefs.sec === 'en' ? 'en' : 'zh'
  const videoLang = i18n.value?.videoLang
  if (videoLang && pref === videoLang) return pref === 'zh' ? 'en' : 'zh'
  return pref
})
const secCues = computed<Cue[] | null>(() => {
  if (secLang.value === 'zh') return i18n.value?.zh ?? null
  if (secLang.value === 'en') return i18n.value?.en ?? null
  return null
})
const secTranslating = computed(() =>
  secLang.value === 'zh' ? !!i18n.value?.translatingZh : secLang.value === 'en' ? !!i18n.value?.translatingEn : false,
)
const secLangLabel = computed(() => (secLang.value === 'zh' ? tr('player.75b68401') : tr('player.9cf91d55')))

async function refreshI18n() {
  if (!props.taskId) return
  try {
    i18n.value = await getSubtitleI18n(props.taskId)
  } catch {
    /* 状态获取失败静默（副字幕行不显示） */
  }
}

let pollTimer: number | undefined
function stopPoll() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = undefined
  }
}
/** 开启双语且译文缺失 → 发起翻译（幂等）并轮询状态，就绪/失败后停止 */
async function ensureSecTranslation() {
  const lang = secLang.value
  if (!lang || !model.value) return
  await refreshI18n()
  const ready = lang === 'zh' ? i18n.value?.zh : i18n.value?.en
  if (ready || !model.value || secLang.value !== lang) return
  try {
    await translateSubtitle(props.taskId, lang)
  } catch {
    return
  }
  stopPoll()
  pollTimer = window.setInterval(async () => {
    if (!model.value) return stopPoll()
    await refreshI18n()
    const done = lang === 'zh' ? i18n.value?.zh : i18n.value?.en
    const busy = lang === 'zh' ? i18n.value?.translatingZh : i18n.value?.translatingEn
    if (done || (!busy && i18n.value?.error)) stopPoll()
  }, 3000)
}

watch(model, (v) => {
  stopPoll()
  stopStabilize()
  if (v) refreshI18n()
  if (v) startStabilize()
  // el-dialog 懒渲染：onMounted 时预览容器还不存在，RO 建不起来 → zoom 永远停在初始 0.6
  // （桌面框宽≈500 时 0.6 碰巧接近正确值，手机 347px 宽需 0.407 → 预览横向溢出需左右拖，
  //  2026-11-04 真机反馈）——每次打开后等 DOM 渲染完再挂 RO（幂等，RO 首帧回调即修正 zoom）
  if (v) nextTick(observeWrap)
})
watch(bilingual, (v) => {
  if (v && model.value) ensureSecTranslation()
  else stopPoll()
})
onBeforeUnmount(() => {
  stopPoll()
  stopStabilize()
  if (sizeTimer) clearTimeout(sizeTimer)
  measureRef.value?.removeEventListener('load', queueRepaginate, true)
})

const bilingualTip = computed(() => {
  if (!bilingual.value) return ''
  if (secCues.value) return '' // 就绪后不提示（用户反馈常显提示多余），行直接进预览
  if (secTranslating.value) return tr('player.afa34fff', [secLangLabel.value])
  if (i18n.value?.error) return tr('player.4b46c7a6', [i18n.value.error])
  return ''
})

/** 副字幕整句文本：译文按 cue 起始时间对齐，句内逐 cue 拼接（ASCII 结尾+ASCII 开头补空格），全句回退原文时不显示 */
const secTexts = computed<Map<number, string> | null>(() => {
  if (!bilingual.value || !secCues.value) return null
  const trans = new Map(secCues.value.map((c) => [c.s, c.t]))
  const out = new Map<number, string>()
  for (const sent of props.sentences) {
    let t = ''
    for (let i = sent.startIdx; i <= sent.endIdx && i < props.cues.length; i++) {
      const cue = props.cues[i]
      if (!cue) continue
      const p = (trans.get(cue.s) ?? cue.t).trim()
      if (!p) continue
      if (t) {
        const last = t.charCodeAt(t.length - 1)
        const first = p.charCodeAt(0)
        const needSpace =
          Number.isFinite(last) && last < 128 && last !== 32 && Number.isFinite(first) && first >= 48 && first < 128
        t += (needSpace ? ' ' : '') + p
      } else {
        t = p
      }
    }
    if (t && t !== sent.text.trim()) out.set(sent.startIdx, t)
  }
  return out
})

/* 范围互斥：自动取消另一侧（无禁用态）；改动写回下载偏好（批量下载按最近范围生成） */
watch(rangeAll, (v) => {
  if (v) {
    rangeFav.value = false
    rangeNoted.value = false
  }
})
watch([rangeFav, rangeNoted], () => {
  if (rangeFav.value || rangeNoted.value) rangeAll.value = false
  else rangeAll.value = true
  dlPrefs.pdfRangeFav = rangeFav.value
  dlPrefs.pdfRangeNoted = rangeNoted.value
})

/** 笔记 markdown 渲染（与视频笔记页列表/句笔记弹窗「预览」同款），sentIdx → html */
const noteHtmls = computed(() => {
  const m = new Map<number, string>()
  props.notes.forEach((content, idx) => m.set(idx, renderMd(content)))
  return m
})

/** 句号查表：exported.indexOf 是 O(n²) 全表扫描（千句级每次渲染上百万次比较），必须查表 */
const sentNumbers = computed(() => {
  const m = new Map<number, number>()
  exported.value.forEach((s, i) => m.set(s.startIdx, i + 1))
  return m
})

const exported = computed<Sentence[]>(() => {
  if (rangeAll.value) return props.sentences
  const out: Sentence[] = []
  for (const s of props.sentences) {
    const idx = s.startIdx
    if ((rangeFav.value && props.favs.has(idx)) || (rangeNoted.value && props.notes.has(idx))) out.push(s)
  }
  return out
})

/* ---------- A4 分页：隐藏测量容器实测每块高度，贪心装页 ----------
   句子拆成「主行块 + 笔记逐顶层元素块」两类原子块参与装页：短句的视觉与整块相同；
   超长笔记（整页的 AI 讲解）按块跨页流动，不再被 .a4-page overflow:hidden 裁掉内容 */
interface PdfItem {
  kind: 'sent' | 'part'
  sent: Sentence
  /** kind=part：该块的 markdown html（笔记的一个顶层元素） */
  html?: string
  /** kind=part：是否笔记首块 */
  first?: boolean
  /** 是否句末块（无笔记的主行块 / 笔记末块），下方留台词间距 */
  end?: boolean
}
interface PdfPage {
  cover: boolean
  items: PdfItem[]
}

/** 把渲染后的 markdown 按顶层元素拆成 html 片段 */
function splitTopLevel(html: string): string[] {
  if (!html) return []
  const box = document.createElement('div')
  box.innerHTML = html
  return Array.from(box.children).map((c) => (c as HTMLElement).outerHTML)
}

const items = computed<PdfItem[]>(() => {
  const out: PdfItem[] = []
  for (const s of exported.value) {
    const parts = showNotes.value ? splitTopLevel(noteHtmls.value.get(s.startIdx) ?? '') : []
    out.push({ kind: 'sent', sent: s, end: !parts.length })
    parts.forEach((h, i) =>
      out.push({ kind: 'part', sent: s, html: h, first: i === 0, end: i === parts.length - 1 }),
    )
  }
  return out
})

const pages = ref<PdfPage[]>([])
const measureRef = ref<HTMLElement>()
const pagesWrap = ref<HTMLElement>()
const zoom = ref(0.6)
let ro: ResizeObserver | undefined

function measureHeights(): number[] {
  const el = measureRef.value
  if (!el) return []
  return Array.from(el.children).map((b) => {
    const mb = parseFloat(getComputedStyle(b as HTMLElement).marginBottom || '0') || 0
    return (b as HTMLElement).offsetHeight + mb
  })
}

function repaginate() {
  const hs = measureHeights()
  const list = items.value
  if (!hs.length || !list.length || hs.length !== list.length + 1) {
    pages.value = []
    return
  }
  /* 打印页高 296mm=1119px（297mm 会被浏览器挤成双页）；再留 8px 余量——Chrome zoom 次像素取整
     让个别块在预览（zoom 0.6）与打印（zoom 1）下高度差 2-3px，零冗余装页会在边界页裁掉几像素 */
  const contentH = 1119 - PAD_Y * 2 - 8
  const out: PdfPage[] = [{ cover: true, items: [] }]
  let used = hs[0] // 封面块占第 1 页
  for (let i = 1; i < hs.length; i++) {
    if (used + hs[i] > contentH) {
      out.push({ cover: false, items: [] })
      used = 0
    }
    out[out.length - 1].items.push(list[i - 1])
    used += hs[i]
  }
  pages.value = out
}

watch(
  () => [
    model.value,
    mainSize.value,
    subSize.value,
    lineGap.value,
    showNo.value,
    showTime.value,
    showSpk.value,
    items.value,
  ],
  () => nextTick(repaginate),
  { deep: false },
)

function observeWrap() {
  const el = pagesWrap.value
  if (!el) return
  ro?.disconnect()
  ro = new ResizeObserver(() => {
    zoom.value = Math.min(1, Math.max(0.3, (el.clientWidth - 24) / PAGE_W))
  })
  ro.observe(el)
}

/** 晚就绪资源（封面图/笔记图片/网页字体）会让首次装页实测偏矮、打印逐页超界——就绪后再校一次分页 */
function queueRepaginate() {
  if (model.value) nextTick(repaginate)
}

/* 缓存图片可能在 load 监听挂上之前就完成，事件会丢——打开后定时重测总高，
   连续两轮不变（或超时）即认为测量稳定，期间高度有变就重排 */
let stabilizeTimer: number | undefined
function stopStabilize() {
  if (stabilizeTimer) {
    clearInterval(stabilizeTimer)
    stabilizeTimer = undefined
  }
}
function startStabilize() {
  stopStabilize()
  let lastTotal = -1
  let stableRounds = 0
  let tries = 0
  stabilizeTimer = window.setInterval(() => {
    if (!model.value) return stopStabilize()
    const total = measureHeights().reduce((a, b) => a + b, 0)
    tries++
    const changed = Math.abs(total - lastTotal) >= 1
    // 首轮也强制重排：挂载时建页用的 heights 与首轮探测之间可能已变化（如缓存图片秒加载）
    if (changed) nextTick(repaginate)
    stableRounds = changed ? 0 : stableRounds + 1
    lastTotal = total
    if ((!changed && stableRounds >= 2) || tries > 14) stopStabilize()
  }, 700)
}

onMounted(() => {
  observeWrap()
  // img 的 load 不冒泡，用捕获监听测量容器内所有图片（含笔记 markdown 里的）
  measureRef.value?.addEventListener('load', queueRepaginate, true)
  document.fonts?.ready.then(queueRepaginate).catch(() => {})
})
onBeforeUnmount(() => ro?.disconnect())

/** 打印：body 打标记 → @media print 只显示分页预览（每页 210×297mm 强制分页） */
function doExport() {
  document.body.classList.add('printing-pdf')
  const clean = () => {
    document.body.classList.remove('printing-pdf')
    window.removeEventListener('afterprint', clean)
  }
  window.addEventListener('afterprint', clean)
  window.print()
  // afterprint 在部分浏览器不触发（取消打印），兜底延时清理
  window.setTimeout(clean, 2000)
}

/* ---------- 批量下载：组装矢量 PDF 数据 payload（后端 openhtmltopdf 渲染） ----------
   不做前端栅格化：句级数据（编号/时间戳/说话人/译文/笔记 Markdown）按导出预览同口径
   序列化为 payload，后端 SummaryPdfService 内嵌中文字体渲染矢量 PDF——文字可选中、清晰、体积小。 */

/** 组装字幕 PDF 数据 payload（调用方=工作台批量下载：先设 props 数据并确保译文就绪，无需打开弹窗） */
async function buildPdfPayload(): Promise<Record<string, unknown>> {
  stopPoll()
  if (props.taskId) {
    await refreshI18n().catch(() => {})
  }
  const options = {
    mainSize: mainSize.value,
    subSize: subSize.value,
    lineGap: lineGap.value,
    showNo: showNo.value,
    showTime: showTime.value,
    showSpk: showSpk.value,
  }
  const items: Record<string, unknown>[] = []
  for (const s of exported.value) {
    const it: Record<string, unknown> = { type: 'sent', text: s.text }
    if (showNo.value) it.no = sentNumbers.value.get(s.startIdx)
    if (showTime.value) it.time = shortTime(s.s)
    if (showSpk.value && pdfSpkActive.value && s.spk !== undefined) it.spk = s.spk
    const sec = secTexts.value?.get(s.startIdx)
    if (sec) it.sec = sec
    items.push(it)
    if (showNotes.value) {
      const md = props.notes.get(s.startIdx)
      if (md?.trim()) items.push({ type: 'note', md })
    }
  }
  return { title: props.title, sourceUrl: props.sourceUrl ?? '', options, items }
}

defineExpose({ buildPdfPayload })
</script>

<template>
  <el-dialog
    :persistent="false"
    v-model="model"
    :title="$t('player.c35e4718')"
    width="860px"
    :append-to-body="true"
    top="4vh"
    class="export-pdf-dialog"
  >
    <div class="ep-layout">
      <div class="ep-settings">
        <div class="ep-group">
          <div class="ep-group-title">{{ $t('player.b8c5beac') }}</div>
          <label class="ep-row">
            <span>{{ $t('player.1d2332f4') }}</span>
            <el-slider v-model="mainSizeDraft" :min="10" :max="22" :step="1" style="flex: 1" />
            <b class="ep-val">{{ mainSizeDraft }}px</b>
          </label>
          <label class="ep-row">
            <span>{{ $t('player.d65ba2b5') }}</span>
            <el-slider v-model="subSizeDraft" :min="9" :max="18" :step="1" style="flex: 1" />
            <b class="ep-val">{{ subSizeDraft }}px</b>
          </label>
          <label class="ep-row">
            <span>{{ $t('player.ff7312bb') }}</span>
            <el-slider v-model="lineGapDraft" :min="4" :max="24" :step="1" style="flex: 1" />
            <b class="ep-val">{{ lineGapDraft }}px</b>
          </label>
          <div class="ep-row ep-checks">
            <el-checkbox v-model="showNo">{{ $t('player.5b521576') }}</el-checkbox>
            <el-checkbox v-model="showTime">{{ $t('player.a9b05e98') }}</el-checkbox>
            <el-checkbox v-model="showNotes">{{ $t('player.46a6afac') }}</el-checkbox>
            <el-checkbox v-model="bilingual">{{ $t('player.9b6d4e9a') }}</el-checkbox>
            <el-checkbox v-model="showSpk" class="span2">{{ $t('player.3f80f1d8') }}</el-checkbox>
          </div>
          <div v-if="bilingualTip" class="ep-bi-tip">{{ bilingualTip }}</div>
        </div>
        <div class="ep-group">
          <div class="ep-group-title">{{ $t('player.09b0a3f8') }}</div>
          <label class="ep-row ep-check"><el-checkbox v-model="rangeAll">{{ $t('player.e772cf60') }}</el-checkbox></label>
          <label class="ep-row ep-check">
            <el-checkbox v-model="rangeFav">{{ $t('player.4a221e13') }}{{ favs.size }} {{ $t('player.5d137737') }}</el-checkbox>
          </label>
          <label class="ep-row ep-check">
            <el-checkbox v-model="rangeNoted">{{ $t('player.b0608a0d') }}{{ notes.size }} {{ $t('player.5d137737') }}</el-checkbox>
          </label>
        </div>
        <el-button type="primary" style="width: 100%" @click="doExport">{{ $t('player.5b91f59b') }}</el-button>
      </div>
      <div class="ep-preview-wrap">
        <div class="ep-preview-label">{{ $t('player.aac860f0') }} {{ exported.length }} {{ $t('player.b459a3e9') }} {{ pages.length }} {{ $t('player.9d511423') }}</div>
        <div ref="pagesWrap" class="ep-pages-wrap">
          <div id="pdf-print-area" class="ep-pages-zoom" :style="{ zoom }">
            <div v-for="(pg, pi) in pages" :key="pi" class="a4-page">
              <div v-if="pg.cover" class="ep-cover">
                <img
                  v-if="coverUrl"
                  :src="coverSrc"
                  referrerpolicy="no-referrer"
                  :alt="$t('player.f8a63a41')"
                  @error="(e: Event) => ((e.target as HTMLImageElement).style.display = 'none')"
                />
                <h1>{{ title }}</h1>
                <div v-if="sourceUrl" class="ep-source">{{ $t('player.feb258a4') }}{{ sourceUrl }}</div>
              </div>
              <template v-for="(it, ii) in pg.items" :key="ii">
                <div v-if="it.kind === 'sent'" class="ep-line" :style="it.end ? { marginBottom: lineGap + 'px' } : undefined">
                  <div class="ep-main" :style="{ fontSize: mainSize + 'px' }">
                    <span v-if="showNo" class="ep-no">{{ sentNumbers.get(it.sent.startIdx) }}.</span>
                    <span v-if="showTime" class="ep-time">{{ shortTime(it.sent.s) }}</span>
                    <span
                      v-if="showSpk && pdfSpkActive && it.sent.spk !== undefined"
                      class="ep-spk"
                      :style="spkStyle(it.sent.spk)"
                    >{{ speakerLabel(it.sent.spk) }}</span>
                    <span>{{ it.sent.text }}</span>
                  </div>
                  <div
                    v-if="secTexts?.get(it.sent.startIdx)"
                    class="ep-sec"
                    :style="{ fontSize: subSize + 'px', display: 'inline', marginLeft: '8px' }"
                  >{{ secTexts.get(it.sent.startIdx) }}</div>
                </div>
                <!-- 笔记块（markdown 渲染的一个顶层元素，末块下方留台词间距） -->
                <div
                  v-else
                  class="ep-note-part"
                  :class="{ first: it.first }"
                  :style="{ fontSize: subSize + 'px', marginBottom: it.end ? lineGap + 'px' : undefined }"
                  v-html="it.html"
                />
              </template>
            </div>
            <div v-if="!pages.length" class="ep-empty">{{ $t('player.728e2fef') }}</div>
          </div>
        </div>
      </div>
    </div>

    <!-- 隐藏测量容器：与页面内容同宽同款样式（按分页原子块渲染），用于实测装页高度 -->
    <div ref="measureRef" class="ep-measure" aria-hidden="true">
      <div class="ep-cover">
        <img v-if="coverUrl" :src="coverSrc" referrerpolicy="no-referrer" alt="" />
        <h1>{{ title }}</h1>
        <div v-if="sourceUrl" class="ep-source">{{ $t('player.feb258a4') }}{{ sourceUrl }}</div>
      </div>
      <template v-for="(it, ii) in items" :key="'m' + ii">
        <div v-if="it.kind === 'sent'" class="ep-line" :style="it.end ? { marginBottom: lineGap + 'px' } : undefined">
          <div class="ep-main" :style="{ fontSize: mainSize + 'px' }">
            <span v-if="showNo" class="ep-no">{{ sentNumbers.get(it.sent.startIdx) }}.</span>
            <span v-if="showTime" class="ep-time">{{ shortTime(it.sent.s) }}</span>
            <span
              v-if="showSpk && pdfSpkActive && it.sent.spk !== undefined"
              class="ep-spk"
              :style="spkStyle(it.sent.spk)"
            >{{ speakerLabel(it.sent.spk) }}</span>
            <span>{{ it.sent.text }}</span>
          </div>
          <div
            v-if="secTexts?.get(it.sent.startIdx)"
            class="ep-sec"
            :style="{ fontSize: subSize + 'px', display: 'inline', marginLeft: '8px' }"
          >{{ secTexts.get(it.sent.startIdx) }}</div>
        </div>
        <div
          v-else
          class="ep-note-part"
          :class="{ first: it.first }"
          :style="{ fontSize: subSize + 'px', marginBottom: it.end ? lineGap + 'px' : undefined }"
          v-html="it.html"
        />
      </template>
    </div>
  </el-dialog>
</template>

<style scoped>
.ep-layout {
  display: grid;
  grid-template-columns: 250px 1fr;
  gap: 14px;
  height: 72vh;
  min-height: 480px;
}
.ep-settings {
  display: flex;
  flex-direction: column;
  gap: 10px;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding-right: 4px;
}
.ep-group {
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 10px;
  padding: 8px 10px;
}
.ep-group-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-heading, #1f2329);
  margin-bottom: 4px;
}
.ep-row {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
  color: var(--v2n-text, #303133);
  margin: 3px 0;
}
.ep-row > span {
  width: 72px;
  flex-shrink: 0;
}
/* 勾选框统一两列网格：列位置跨行对齐，「主副字幕分行显示」跨两列 */
.ep-checks {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 2px 8px;
}
.ep-checks .el-checkbox {
  margin-right: 0;
  height: 24px;
}
.ep-checks .el-checkbox.span2 {
  grid-column: 1 / -1;
}
.ep-val {
  width: 46px;
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
  font-weight: 400;
}
.ep-tip {
  font-size: 11.5px;
  color: var(--v2n-text-dim, #909399);
  line-height: 1.5;
  margin-top: 4px;
}
.ep-preview-wrap {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}
.ep-preview-label {
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
  margin-bottom: 6px;
  flex-shrink: 0;
}
.ep-bi-tip {
  font-size: 11.5px;
  color: var(--v2n-text-dim, #909399);
  line-height: 1.5;
  margin: -2px 0 4px 24px;
}
/* 预览框：可滚动，A4 页按容器宽度缩放 */
.ep-pages-wrap {
  flex: 1;
  min-height: 0;
  overflow: auto;
  overscroll-behavior: contain;
  background: var(--v2n-panel-2, #f0f2f5);
  border-radius: 8px;
  padding: 12px;
}
.ep-pages-zoom {
  width: 794px;
  margin: 0 auto;
}
/* 手机端：弹窗被全局兜底压到 92vw，250px 设置列 + 预览双栏放不下 → 纵向堆叠。
   行高固定分配（样式区 34vh + 预览吃剩余）让弹窗整体不超屏、无弹窗级上下滚动
   （2026-11-04 真机反馈：预览内容跑框外 + 页面上下滚）；A4 页横向由 zoom 自适应 */
@media (max-width: 768px) {
  .ep-layout {
    grid-template-columns: 1fr;
    grid-template-rows: minmax(0, 34vh) minmax(0, 1fr);
    height: 72vh;
    max-height: none;
  }
  .ep-settings {
    max-height: none;
    overflow-y: auto;
  }
  .ep-pages-wrap {
    min-height: 0;
    max-height: none;
  }
}
.a4-page {
  width: 794px;
  height: 1123px;
  box-sizing: border-box;
  padding: 48px;
  background: #fff;
  color: #1f2329;
  overflow: hidden;
  margin: 0 auto 16px;
  box-shadow: 0 2px 12px rgba(0, 0, 0, 0.14);
  border-radius: 2px;
  /* 屏外页跳过布局与渲染（页高固定，滚动条不受影响）——千句级 50+ 页重排提速的主手段 */
  content-visibility: auto;
  contain-intrinsic-size: auto 1123px;
}
.ep-cover {
  text-align: center;
  border-bottom: 1px solid #ebeef5;
  padding-bottom: 14px;
  margin-bottom: 16px;
}
.ep-cover img {
  max-height: 160px;
  max-width: 70%;
  border-radius: 8px;
  object-fit: cover;
  /* 居中不依赖 text-align（真实打印渲染里对 img 不生效导致贴左）：block + auto margin 三链路兜底 */
  display: block;
  margin-left: auto;
  margin-right: auto;
}
.ep-cover h1 {
  font-size: 20px;
  margin: 12px 0 6px;
}
.ep-source {
  font-size: 12px;
  color: #8b93a5;
  word-break: break-all;
}
.ep-main {
  line-height: 1.6;
  color: #1f2329;
}
.ep-no {
  color: #3b82f6;
  font-weight: 600;
  margin-right: 6px;
}
.ep-time {
  color: #8b93a5;
  font-size: 0.82em;
  margin-right: 8px;
  font-variant-numeric: tabular-nums;
}
/* 说话人提示（2026-11-04）：时间戳后的彩色小标签，配色与播放器徽标同款（utils/speaker 8 色循环） */
.ep-spk {
  font-size: 0.72em;
  line-height: 1;
  padding: 2px 6px;
  border-radius: 5px;
  font-weight: 600;
  margin-right: 6px;
  white-space: nowrap;
}
/* 笔记块：markdown 渲染（v-html 子元素需 :deep；A4 恒为白底，固定打印友好色），整体缩进区分手幕与笔记。
   flow-root 让子元素 margin 计入自身高度——.a4-page 因 content-visibility 带布局包含（margin 不穿透），
   测量容器必须与渲染同规则，否则装页高度系统性偏矮、打印逐页溢出 */
.ep-note-part {
  display: flow-root;
  color: #595f6e;
  line-height: 1.6;
  word-break: break-word;
  padding-left: 22px;
}
.ep-note-part.first {
  padding-top: 4px; /* 与原笔记容器间距一致；用 padding 使测量 offsetHeight 精确包含 */
}
/* 笔记 markdown 排版（v-html 子元素需 :deep；A4 恒为白底，固定打印友好色） */
.ep-note-part :deep(p) {
  margin: 0 0 4px;
}
.ep-note-part :deep(p:last-child) {
  margin-bottom: 0;
}
.ep-note-part :deep(h1),
.ep-note-part :deep(h2),
.ep-note-part :deep(h3),
.ep-note-part :deep(h4) {
  font-size: 1em;
  font-weight: 600;
  color: #1f2329;
  margin: 9px 0 4px;
  padding-bottom: 3px;
  border-bottom: 1px solid #ebeef5;
}
.ep-note-part :deep(h1:first-child),
.ep-note-part :deep(h2:first-child),
.ep-note-part :deep(h3:first-child),
.ep-note-part :deep(h4:first-child) {
  margin-top: 0;
}
.ep-note-part :deep(ul),
.ep-note-part :deep(ol) {
  margin: 2px 0 6px;
  padding-left: 18px;
}
.ep-note-part :deep(li) {
  margin: 2px 0;
}
.ep-note-part :deep(li:last-child) {
  margin-bottom: 0;
}
.ep-note-part :deep(blockquote) {
  margin: 4px 0;
  padding: 2px 8px;
  border-left: 2px solid #93b4f5;
  color: #6b7280;
}
.ep-note-part :deep(code) {
  background: #f2f4f7;
  border: 1px solid #e4e7ed;
  padding: 0 4px;
  border-radius: 3px;
  font-size: 0.9em;
}
.ep-note-part :deep(pre) {
  margin: 4px 0;
  padding: 5px 8px;
  border-radius: 4px;
  background: #f5f7fa;
  white-space: pre-wrap; /* 打印防裁切 */
}
.ep-note-part :deep(pre code) {
  background: none;
  border: none;
  padding: 0;
}
.ep-note-part :deep(a) {
  color: #3b82f6;
  text-decoration: none;
}
.ep-note-part :deep(img) {
  max-width: 100%;
}
.ep-note-part :deep(hr) {
  border: none;
  border-top: 1px solid #ebeef5;
  margin: 6px 0;
}
.ep-note-part :deep(table) {
  border-collapse: collapse;
  margin: 4px 0 6px;
  width: 100%;
  font-size: 0.92em;
}
.ep-note-part :deep(th),
.ep-note-part :deep(td) {
  border: 1px solid #d5d9e0;
  padding: 3px 8px;
  text-align: left;
  vertical-align: top;
}
.ep-note-part :deep(th) {
  background: #f2f4f7;
  font-weight: 600;
}
.ep-sec {
  color: #6b7280;
  line-height: 1.6;
  word-break: break-word;
}
.ep-empty {
  text-align: center;
  color: #8b93a5;
  padding: 40px;
}
/* 隐藏测量容器（与 .a4-page 内容同宽：794 - 2×48）；
   必须 height:0 + overflow:hidden 收容——绝对定位容器向下溢出会撑大弹窗遮罩的可滚动高度，
   用户一滚整张对话框被顶出屏幕、下面全是空白（滚动 bug 根因） */
.ep-measure {
  position: absolute;
  left: -99999px;
  top: 0;
  width: 698px;
  height: 0;
  overflow: hidden;
  visibility: hidden;
  pointer-events: none;
}
</style>

<style>
/* 打印：@page A4 零边距，逐页强制分页，只显示预览区。
   关键：打印时必须把整条弹窗/遮罩链转常规流并解除一切裁切源——
   body 被 lock-scroll 设了 overflow:hidden（裁成 1 页）、.el-overlay-dialog 是
   position:fixed + overflow:auto（内容滚动不跨页）、左侧样式栏占位把 A4 页横向推出纸外。 */
@media print {
  @page {
    size: A4;
    margin: 0;
  }
}
body.printing-pdf {
  overflow: visible !important;
  height: auto !important;
}
/* 应用主体整棵移出布局（不可见但仍占几万 px 高度，会把打印区推到几十页空白之后） */
body.printing-pdf #app {
  display: none !important;
}
body.printing-pdf * {
  visibility: hidden !important;
}
body.printing-pdf #pdf-print-area,
body.printing-pdf #pdf-print-area * {
  visibility: visible !important;
}
/* 遮罩/对话框链转常规流 */
body.printing-pdf .el-overlay,
body.printing-pdf .el-overlay-dialog {
  position: static !important;
  overflow: visible !important;
  height: auto !important;
  max-height: none !important;
  background: none !important;
}
body.printing-pdf .el-dialog {
  position: static !important;
  width: auto !important;
  margin: 0 !important;
  padding: 0 !important; /* 根节点 16px 内边距会把首页推离纸角 */
  box-shadow: none !important;
}
body.printing-pdf .el-dialog__body {
  padding: 0 !important; /* 16px 内边距会把首页推离纸角、页尾超出纸高 */
}
/* 非打印内容（标题栏/底部/设置栏/测量容器）移出布局，A4 页从文档顶开始独占流 */
body.printing-pdf .el-dialog__header,
body.printing-pdf .el-dialog__footer,
body.printing-pdf .ep-settings,
body.printing-pdf .ep-preview-label,
body.printing-pdf .ep-measure {
  display: none !important;
}
body.printing-pdf .ep-layout {
  display: block !important;
  height: auto !important;
  min-height: 0 !important;
}
body.printing-pdf .ep-preview-wrap {
  display: block !important;
  min-height: 0 !important;
}
body.printing-pdf .ep-pages-zoom {
  zoom: 1 !important;
  width: auto !important;
}
body.printing-pdf .ep-pages-wrap {
  position: static !important;
  overflow: visible !important;
  max-height: none !important;
  padding: 0 !important;
  background: none !important;
}
body.printing-pdf .a4-page {
  width: 210mm !important;
  height: 296mm !important;
  margin: 0 !important;
  box-shadow: none !important;
  border-radius: 0 !important;
  page-break-after: always;
  break-after: page;
  content-visibility: visible !important; /* 打印必须整页渲染 */
}
body.printing-pdf .a4-page:last-child {
  page-break-after: auto;
  break-after: auto;
}

</style>
