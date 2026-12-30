<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getNote, stageBatchArtifacts, buildTaskPdf } from '@/api/tasks'
import { listSentFavs, listSentNotes, getSubtitleI18n, translateSubtitle } from '@/api/learn'
import { dlPrefs, DOWNLOAD_KINDS, type DocFmt, type MapFormat } from '@/stores/dlPrefs'
import { learnPrefs, loadLearnPrefs } from '@/stores/learnPrefs'
import { effectiveSecondLang, pickMapTranslation, pickSummaryTranslation } from '@/utils/translationUi'
import { subPrefs } from '@/stores/subPrefs'
import { speakerHintsOn } from '@/stores/uiPrefs'
import { groupSentences } from '@/utils/transcript'
import type { Sentence } from '@/utils/transcript'
import { buildArticleTxt, buildBilingualSrt, buildNoteMarkdown, buildSentSecMap, buildTranscriptTxt } from '@/utils/downloadContent'
import { markdownToDocxBlob, textLinesToDocxBlob } from '@/utils/downloadDocx'
import { renderMindmapBlob } from '@/utils/mindmapExport'
import { hasMultipleSpeakers } from '@/utils/speaker'
import { withBack } from '@/utils/nav'
import type { Cue, NoteVO, TranslateLang } from '@/api/types'
import ExportPdfDialog from '@/components/player/ExportPdfDialog.vue'

/**
 * 批量下载弹窗（2026-12-05 抽自 Workbench，改为共享组件）。
 *
 * 为什么抽出来：频道页（ChannelTasks）也要支持批量下载，而整套流程（勾产物类型 →
 * 前端逐任务生成文稿/文章/笔记/导图/字幕 PDF → 暂存 → 后端流式打 ZIP）原本写死在
 * Workbench.vue 里约 400 行；复制一份会立刻产生两套口径（比如双语/文档格式的默认值
 * 分叉）。抽成组件后两边共用同一份逻辑，弹窗 UI 与行为完全一致。
 *
 * 约定：
 *  · 入参 tasks 只要 { id, label }（工作台传的是「选中任务卡 + 选中分组内笔记」展开后的结果）；
 *  · 文件夹组织、产物类型等选项读写 dlPrefs（与 设置→下载设置 同一份，改动即落盘）；
 *  · rootGroup 决定 zip 内分组路径的相对根（频道页恒 0=顶层）。
 */
const props = withDefaults(
  defineProps<{
    modelValue: boolean
    tasks: { id: number; label: string }[]
    rootGroup?: number
  }>(),
  { rootGroup: 0 },
)
const emit = defineEmits<{ (e: 'update:modelValue', v: boolean): void; (e: 'done'): void }>()

const router = useRouter()
const route = useRoute()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v),
})

const dlg = reactive({
  kinds: [...dlPrefs.batchKinds] as string[],
  layout: dlPrefs.batchLayout as 'video' | 'kind',
  busy: false,
  progress: '',
})
// 弹窗内勾选/组织方式改动写回下载偏好（下次打开与设置→下载设置同值）
watch(
  () => dlg.kinds,
  (v) => (dlPrefs.batchKinds = [...v]),
  { deep: true },
)
watch(
  () => dlg.layout,
  (v) => (dlPrefs.batchLayout = v),
)
const allSelected = computed(() => dlg.kinds.length === DOWNLOAD_KINDS.length)
const someSelected = computed(() => dlg.kinds.length > 0 && !allSelected.value)

const scopeText = computed(() => {
  const n = props.tasks.length
  return props.rootGroup ? tr('ui.64fc22d1', [n]) : tr('ui.8ab71c47', [n])
})

const layoutHint = computed(() =>
  dlg.layout === 'video'
    ? tr('ui.d9cd0e0c')
    : tr('ui.f824bc4c'),
)
const biHint = computed(
  () =>
    (dlg.kinds.includes('txt') && dlPrefs.biTxt) ||
    (dlg.kinds.includes('article') && dlPrefs.biArticle) ||
    (dlg.kinds.includes('srt') && dlPrefs.biSrt),
)

function toggleAll(v: boolean | string | number) {
  dlg.kinds = v ? DOWNLOAD_KINDS.map((k) => k.key) : []
}

/** Blob → 纯 base64（剥 data: 前缀，后端 Base64 MIME 解码） */
function blobToBase64(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const r = new FileReader()
    r.onload = () => resolve(String(r.result).slice(String(r.result).indexOf(',') + 1))
    r.onerror = () => reject(new Error(tr('ui.baa7520c')))
    r.readAsDataURL(blob)
  })
}

/* ---------- 批量字幕 PDF：隐藏 ExportPdfDialog 实例离屏生成（样式/范围取 dlPrefs 最近保存值） ---------- */
const pdfExportRef = ref<InstanceType<typeof ExportPdfDialog> | null>(null)
const pdfGen = reactive({
  taskId: 0,
  title: '',
  coverUrl: null as string | null,
  sourceUrl: null as string | null,
  sentences: [] as Sentence[],
  cues: [] as NoteVO['cues'],
  favs: new Set<number>(),
  notes: new Map<number, string>(),
})

/** 确保副字幕译文就绪（双语输出/双语 PDF 共用）：语言=偏好语言与视频语言相同时自动取另一语言；
 *  未翻译则触发在线翻译并 3s 轮询（最长约 5 分钟），失败/超时返回 trans=null（调用方回退单语不打断） */
async function ensureTranslation(taskId: number): Promise<{ lang: 'zh' | 'en'; trans: Cue[] | null }> {
  const st = await getSubtitleI18n(taskId)
  const pref = subPrefs.sec === 'en' ? 'en' : 'zh'
  const lang = st.videoLang && pref === st.videoLang ? (pref === 'zh' ? 'en' : 'zh') : pref
  const ready = lang === 'zh' ? st.zh : st.en
  if (ready) return { lang, trans: ready }
  try {
    await translateSubtitle(taskId, lang)
  } catch {
    return { lang, trans: null }
  }
  for (let i = 0; i < 100; i++) {
    await new Promise((r) => setTimeout(r, 3000))
    const s2 = await getSubtitleI18n(taskId)
    const t = lang === 'zh' ? s2.zh : s2.en
    const busy = lang === 'zh' ? s2.translatingZh : s2.translatingEn
    if (t) return { lang, trans: t }
    if (!busy && s2.error) return { lang, trans: null }
  }
  return { lang, trans: null }
}

/** 单个任务的字幕 PDF Blob：组装导出预览同口径 payload → 后端 openhtmltopdf 渲染矢量 PDF */
async function generateTaskPdf(note: NoteVO): Promise<Blob> {
  if (dlPrefs.pdfRangeFav || dlPrefs.pdfRangeNoted) {
    const [favRows, noteRows] = await Promise.all([listSentFavs(note.taskId), listSentNotes(note.taskId)])
    pdfGen.favs = new Set(favRows.map((f) => f.sentIdx))
    pdfGen.notes = new Map(noteRows.map((n) => [n.sentIdx, n.content]))
  } else {
    pdfGen.favs = new Set()
    pdfGen.notes = new Map()
  }
  if (dlPrefs.pdfBilingual) await ensureTranslation(note.taskId)
  pdfGen.taskId = note.taskId
  pdfGen.title = note.title || tr('ui.cec2706e')
  pdfGen.coverUrl = note.coverUrl
  pdfGen.sourceUrl = note.sourceUrl
  pdfGen.sentences = groupSentences(note.cues)
  pdfGen.cues = note.cues
  await new Promise((r) => setTimeout(r, 0))
  const payload = await pdfExportRef.value!.buildPdfPayload()
  return await buildTaskPdf(note.taskId, payload)
}

/** 前端生成后暂存的类型（后端无句级重组/说话人/双语/排版渲染逻辑，统一按下载设置在前端生成） */
const FRONT_STAGED_KINDS = ['txt', 'md', 'article', 'map', 'mapSvg', 'pdf']
/** 文档类四 kind（docFmt=docx 时全部前端生成暂存，zip 条目扩展 .docx） */
const DOC_KINDS = ['txt', 'article', 'srt', 'md']

async function confirm() {
  const targets = props.tasks
  const kinds = [...dlg.kinds]
  if (!targets.length || !kinds.length || dlg.busy) return
  if (targets.length > 500) {
    ElMessage.warning(tr('ui.997cac2e'))
    return
  }
  const docFmt = dlPrefs.docFmt
  const biTxt = dlPrefs.biTxt && kinds.includes('txt')
  const biArticle = dlPrefs.biArticle && kinds.includes('article')
  const biSrt = dlPrefs.biSrt && kinds.includes('srt')
  const stageSrt = biSrt || (docFmt === 'docx' && kinds.includes('srt'))
  const stagedKinds = stageSrt ? [...FRONT_STAGED_KINDS, 'srt'] : FRONT_STAGED_KINDS
  dlg.busy = true
  dlg.progress = ''
  try {
    if (kinds.some((k) => stagedKinds.includes(k))) {
      const mapFmt = dlPrefs.mapFmt
      const items: { taskId: number; kind: string; data: string; fmt?: string }[] = []
      const failed: string[] = []
      for (let i = 0; i < targets.length; i++) {
        dlg.progress = tr('ui.fa016146', [i + 1, targets.length])
        try {
          const note = await getNote(targets[i].id)
          const sents = groupSentences(note.cues)
          let secMap: Map<number, string> | null = null
          let trans: Cue[] | null = null
          if (biTxt || biArticle || biSrt) {
            dlg.progress = tr('ui.30bdddd7', [i + 1, targets.length])
            const r = await ensureTranslation(note.taskId)
            trans = r.trans
            if (trans) secMap = buildSentSecMap(note.cues, sents, trans)
          }
          if (kinds.includes('txt')) {
            const text = buildTranscriptTxt(sents, {
              ts: dlPrefs.txtTs,
              spk: dlPrefs.txtSpk && speakerHintsOn() && hasMultipleSpeakers(note.cues),
              secMap: biTxt ? secMap : null,
            })
            if (text.trim()) {
              const blob = docFmt === 'docx'
                ? await textLinesToDocxBlob(note.title || '', text)
                : new Blob([text], { type: 'text/plain;charset=utf-8' })
              items.push({ taskId: note.taskId, kind: 'txt', data: await blobToBase64(blob), fmt: docFmt === 'docx' ? 'docx' : undefined })
            }
          }
          if (kinds.includes('md')) {
            const it = await mdItemFor(note, docFmt)
            if (it) items.push(it)
          }
          if (kinds.includes('article')) {
            const text = buildArticleTxt(note.cues, {
              spkHints: speakerHintsOn(),
              secMap: biArticle ? secMap : null,
              sentences: sents,
            })
            if (text.trim()) {
              const blob = docFmt === 'docx'
                ? await textLinesToDocxBlob(note.title || '', text)
                : new Blob([text], { type: 'text/plain;charset=utf-8' })
              items.push({ taskId: note.taskId, kind: 'article', data: await blobToBase64(blob), fmt: docFmt === 'docx' ? 'docx' : undefined })
            }
          }
          if (kinds.includes('srt') && (biSrt || docFmt === 'docx') && note.cues.length) {
            const text = buildBilingualSrt(note.cues, biSrt ? trans : null)
            const blob = docFmt === 'docx'
              ? await textLinesToDocxBlob(note.title || '', text)
              : new Blob([text], { type: 'text/plain;charset=utf-8' })
            items.push({ taskId: note.taskId, kind: 'srt', data: await blobToBase64(blob), fmt: docFmt === 'docx' ? 'docx' : undefined })
          }
          if (kinds.includes('map')) {
            const it = await mapItemFor(note, mapFmt)
            if (it) items.push(it)
          }
          if (kinds.includes('pdf')) {
            dlg.progress = tr('ui.373e7ebb', [i + 1, targets.length])
            items.push({ taskId: note.taskId, kind: 'pdf', data: await blobToBase64(await generateTaskPdf(note)) })
          }
        } catch (e) {
          console.warn('批量下载产物生成失败，已跳过:', targets[i].label, e)
          failed.push(targets[i].label)
        }
      }
      dlg.progress = ''
      if (items.length) await stageBatchArtifacts(items)
      if (failed.length) ElMessage.warning(tr('ui.7454e9b3', [failed.length, failed.join(tr('common.listSep'))]))
      const backendOnly = stageSrt && docFmt !== 'docx' ? ['srt'] : []
      if (!items.length && kinds.every((k) => stagedKinds.includes(k) && !backendOnly.includes(k))) return
    }
    // 下载直链（开源单用户版无鉴权，无需 access_token）
    const a = document.createElement('a')
    const videoParams = kinds.includes('video') ? `&videoQ=${dlPrefs.videoQ}&videoFmt=${dlPrefs.videoFmt}` : ''
    const audioParams = kinds.includes('audio') ? `&audioFmt=${dlPrefs.audioFmt}` : ''
    const docParams = kinds.some((k) => DOC_KINDS.includes(k)) ? `&docFmt=${dlPrefs.docFmt}` : ''
    a.href = `/api/tasks/batch-download?ids=${targets.map((n) => n.id).join(',')}&kinds=${kinds.join(',')}&layout=${dlg.layout}&rootGroup=${props.rootGroup}${videoParams}${audioParams}${docParams}`
    a.click()
    visible.value = false
    emit('done')
    ElMessage.success(tr('ui.5a07aaf1', [targets.length]))
  } finally {
    dlg.busy = false
  }
}

function batchSecondLang(note: NoteVO): string {
  return effectiveSecondLang(
    learnPrefs.nativeLang as TranslateLang,
    learnPrefs.secondLang as TranslateLang,
    note.translation?.lang,
  )
}

/** 单任务总结 Markdown 产物（#105/#113：批量无单任务视图上下文，译文优先第一语言 > 实际第二语言，无译文回退原文） */
async function mdItemFor(note: NoteVO, docFmt: DocFmt) {
  if (!learnPrefs.loaded) await loadLearnPrefs()
  const picked = dlPrefs.mdTrans
    ? pickSummaryTranslation(note.translation, undefined, learnPrefs.nativeLang, batchSecondLang(note))
    : null
  const mdSrc = picked ? picked.text : (note.summaryMd || '')
  const md = buildNoteMarkdown(note.title || '', mdSrc, dlPrefs.mdKeepTs)
  if (!md.trim()) return null
  const blob = docFmt === 'docx'
    ? await markdownToDocxBlob(md)
    : new Blob([md], { type: 'text/markdown;charset=utf-8' })
  return { taskId: note.taskId, kind: 'md', data: await blobToBase64(blob), fmt: docFmt === 'docx' ? 'docx' : undefined }
}

async function mapItemFor(note: NoteVO, mapFmt: MapFormat) {
  if (!learnPrefs.loaded) await loadLearnPrefs()
  const picked = dlPrefs.mapTrans
    ? pickMapTranslation(note.translation, undefined, learnPrefs.nativeLang, batchSecondLang(note))
    : null
  const tree = picked ? picked.tree : note.mapTree
  if (!tree) return null
  return {
    taskId: note.taskId,
    kind: mapFmt === 'png' ? 'map' : 'mapSvg',
    data: await blobToBase64(await renderMindmapBlob(tree, mapFmt)),
  }
}

/** 批量下载弹窗 → 设置→下载设置（勾选类型/组织方式/各类型默认值都在那里）
 *  2026-12-08「从哪进回哪」：带 back=当前浏览页完整路径，设置页返回时回到原处（不丢筛选/频道身份） */
function openDlSettings() {
  visible.value = false
  router.push(withBack('/settings?tab=download', route.fullPath))
}
</script>

<template>
  <el-dialog v-model="visible" :title="$t('ui.9009e3d3')" width="460px" append-to-body :persistent="false">
    <div style="display: flex; align-items: center; gap: 4px; flex-wrap: wrap">
      <el-checkbox
        style="margin-right: 4px"
        :model-value="allSelected"
        :indeterminate="someSelected"
        @change="toggleAll"
      >{{ $t('ui.98d94301') }}</el-checkbox>
      <el-checkbox-group v-model="dlg.kinds">
        <el-checkbox v-for="k in DOWNLOAD_KINDS" :key="k.key" :value="k.key">{{ k.label }}</el-checkbox>
      </el-checkbox-group>
    </div>
    <div style="display: flex; align-items: center; gap: 10px; margin-top: 12px; flex-wrap: wrap">
      <span class="muted" style="font-size: 12px">{{ $t('ui.92d6c1bb') }}</span>
      <el-radio-group v-model="dlg.layout" size="small">
        <el-radio-button value="video">{{ $t('ui.dd1d0f56') }}</el-radio-button>
        <el-radio-button value="kind">{{ $t('ui.fe26e2e4') }}</el-radio-button>
      </el-radio-group>
    </div>
    <!-- 下载设置折叠面板：与设置→下载设置同一份 dlPrefs（改动即时生效并落盘）；按已勾选类型显示对应设置项 -->
    <el-collapse class="dl-set-collapse">
      <el-collapse-item name="set">
        <template #title><span class="dl-set-title">{{ $t('ui.3770aa32') }}</span></template>
        <template v-if="dlg.kinds.includes('txt')">
          <div class="dl-set-row">
            <span>{{ $t('ui.e83a48c0') }}</span>
            <el-switch v-model="dlPrefs.biTxt" />
          </div>
          <div class="dl-set-row">
            <span>{{ $t('ui.d9caac06') }}</span>
            <el-switch v-model="dlPrefs.txtTs" />
          </div>
          <div class="dl-set-row">
            <span>{{ $t('ui.cde5dfd7') }}</span>
            <el-switch v-model="dlPrefs.txtSpk" />
          </div>
        </template>
        <div v-if="dlg.kinds.includes('article')" class="dl-set-row">
          <span>{{ $t('ui.52294683') }}</span>
          <el-switch v-model="dlPrefs.biArticle" />
        </div>
        <div v-if="dlg.kinds.includes('srt')" class="dl-set-row">
          <span>{{ $t('ui.e693a292') }}</span>
          <el-switch v-model="dlPrefs.biSrt" />
        </div>
        <div v-if="dlg.kinds.includes('md')" class="dl-set-row">
          <span>{{ $t('ui.c8381b10') }}</span>
          <el-switch v-model="dlPrefs.mdKeepTs" />
        </div>
        <div v-if="dlg.kinds.includes('md')" class="dl-set-row">
          <span>{{ $t('ui.9c8cc335') }}</span>
          <el-switch v-model="dlPrefs.mdTrans" />
        </div>
        <div v-if="dlg.kinds.includes('map')" class="dl-set-row">
          <span>{{ $t('ui.8f806af9') }}</span>
          <el-switch v-model="dlPrefs.mapTrans" />
        </div>
        <div v-if="DOC_KINDS.some((k) => dlg.kinds.includes(k))" class="dl-set-row">
          <span>{{ $t('ui.3dedebb5') }}</span>
          <el-radio-group v-model="dlPrefs.docFmt" size="small">
            <el-radio-button value="txt">{{ $t('ui.c4cbfe3f') }}</el-radio-button>
            <el-radio-button value="docx">Word</el-radio-button>
          </el-radio-group>
        </div>
        <div v-if="dlg.kinds.includes('map')" class="dl-set-row">
          <span>{{ $t('ui.1378f5a1') }}</span>
          <el-radio-group v-model="dlPrefs.mapFmt" size="small">
            <el-radio-button value="png">PNG</el-radio-button>
            <el-radio-button value="svg">SVG</el-radio-button>
          </el-radio-group>
        </div>
        <div v-if="dlg.kinds.includes('video')" class="dl-set-row">
          <span>{{ $t('ui.bdd3e47c') }}</span>
          <el-select v-model="dlPrefs.videoQ" size="small" style="width: 96px">
            <el-option label="1080P" :value="1080" />
            <el-option label="720P" :value="720" />
            <el-option label="480P" :value="480" />
            <el-option label="360P" :value="360" />
          </el-select>
        </div>
        <div v-if="dlg.kinds.includes('video')" class="dl-set-row">
          <span>{{ $t('ui.3fa9dd5f') }}</span>
          <el-radio-group v-model="dlPrefs.videoFmt" size="small">
            <el-radio-button value="mp4">MP4</el-radio-button>
            <el-radio-button value="mkv">MKV</el-radio-button>
            <el-radio-button value="ts">TS</el-radio-button>
          </el-radio-group>
        </div>
        <div v-if="dlg.kinds.includes('audio')" class="dl-set-row">
          <span>{{ $t('ui.4d415364') }}</span>
          <el-radio-group v-model="dlPrefs.audioFmt" size="small">
            <el-radio-button value="source">{{ $t('ui.f140981f') }}</el-radio-button>
            <el-radio-button value="m4a">M4A</el-radio-button>
            <el-radio-button value="mp3">MP3</el-radio-button>
            <el-radio-button value="wav">WAV</el-radio-button>
          </el-radio-group>
        </div>
        <div v-if="dlg.kinds.includes('pdf')" class="dl-set-note">
          {{ $t('ui.23b0157a') }}
        </div>
      </el-collapse-item>
    </el-collapse>
    <div class="muted" style="font-size: 12px; line-height: 1.8; margin-top: 8px">
      {{ scopeText }}{{ $t('ui.6a6cfc3c') }}{{ layoutHint }}{{ $t('common.punct.period') }}<template
        v-if="biHint"
      >{{ $t('ui.0836e663') }}</template><template
        v-if="dlg.kinds.includes('video')"
      >{{ $t('ui.748c4764') }}</template><template v-if="dlg.kinds.includes('pdf')"
      >{{ $t('ui.18a6cce9') }}</template><template v-if="dlg.kinds.includes('audio') && dlPrefs.audioFmt === 'mp3'"
      >{{ $t('ui.0f737e17') }}</template><template v-if="DOC_KINDS.some((k) => dlg.kinds.includes(k)) && dlPrefs.docFmt === 'docx'"
      >{{ $t('ui.5210617d') }}</template>
    </div>
    <div v-if="dlg.progress" style="margin-top: 8px; color: var(--el-color-primary); font-size: 13px">
      {{ dlg.progress }}
    </div>
    <template #footer>
      <div style="display: flex; align-items: center; justify-content: space-between; width: 100%">
        <el-button text type="primary" size="small" @click="openDlSettings">{{ $t('ui.cdcd2508') }}</el-button>
        <span>
          <el-button @click="visible = false">{{ $t('ui.f2dd4d01') }}</el-button>
          <el-button type="primary" :loading="dlg.busy" :disabled="!dlg.kinds.length || !tasks.length" @click="confirm">
            {{ $t('ui.5a63f222') }}
          </el-button>
        </span>
      </div>
    </template>

    <!-- 批量字幕 PDF 离屏生成实例（移到视口外，仅用于打包前逐任务产出 PDF Blob；样式/范围取下载设置） -->
    <ExportPdfDialog
      v-if="pdfGen.taskId"
      ref="pdfExportRef"
      :task-id="pdfGen.taskId"
      :title="pdfGen.title"
      :cover-url="pdfGen.coverUrl"
      :source-url="pdfGen.sourceUrl"
      :sentences="pdfGen.sentences"
      :cues="pdfGen.cues"
      :favs="pdfGen.favs"
      :notes="pdfGen.notes"
    />
  </el-dialog>
</template>