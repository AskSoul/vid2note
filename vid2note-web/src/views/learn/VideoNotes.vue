<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, onMounted, provide, ref, watch } from 'vue'
import { useProgressiveList } from '@/composables/useProgressiveList'
import { useRoute, useRouter } from 'vue-router'
import { Back, Coin, Download, EditPen, Filter, FullScreen, Monitor, Search } from '@element-plus/icons-vue'
import { getNote } from '@/api/tasks'
import { listSentFavs, listSentNotes } from '@/api/learn'
import type { Cue, VocabData } from '@/api/types'
import { groupSentences, type Sentence } from '@/utils/transcript'
import { hasMultipleSpeakers, speakerColor, speakerLabel } from '@/utils/speaker'
import { speakerHintsOn } from '@/stores/uiPrefs'
import { shortTime } from '@/utils/format'
import { coverSrcFor } from '@/utils/mediaUrl'
import { backLabelOf, readBack, withBack } from '@/utils/nav'
import { QUICK_NOTE_KEY, useQuickNote } from '@/composables/useQuickNote'
import { renderMd } from '@/utils/markdown'
import SentNoteDialog from '@/components/player/SentNoteDialog.vue'
import VocabView from '@/components/player/VocabView.vue'
import ExportPdfDialog from '@/components/player/ExportPdfDialog.vue'
import QuickNotePane from '@/components/player/QuickNotePane.vue'
import MarkdownFuncButtons from '@/components/editor/MarkdownFuncButtons.vue'
import MarkdownOutline from '@/components/editor/MarkdownOutline.vue'
/**
 * 视频笔记详情（首页「笔记」点进单个视频）：
 * - 顶部：封面 + 标题 + notes 数；搜索框（字母/文本包含匹配，大小写不敏感）；
 * - 板块切换：随手笔记（本视频的 Markdown 随记，与播放器总结区「随记」同一份）/ 字幕列表（全部句子，句笔记直接显示在句下）/ 词汇；
 * - 2026-12-15：原独立「字幕笔记」板块已并入字幕列表（列表本就带笔记显示开关），原板块位置改为「随手笔记」；
 * - 底部：字幕词汇、导出 PDF（样式设置 + 预览 + 打印）。
 */
const route = useRoute()
const router = useRouter()
const taskId = Number(route.params.taskId)
/** 2026-12-08「从哪进回哪」：有 ?back= 就回来源页（笔记首页/播放器/频道页…），否则回笔记首页 */
const backTo = readBack(route.query)
const backLabel = backLabelOf(backTo)

/** 随手笔记状态提升到页面级：顶部工具行与 QuickNotePane 共用同一份 useQuickNote 实例 */
const quickNote = useQuickNote(() => taskId)
provide(QUICK_NOTE_KEY, quickNote)
const quickMode = quickNote.mode
const quickOutline = quickNote.outline
const quickHasContent = quickNote.hasContent
const quickOutlineOpen = quickNote.outlineOpen
const quickToolsOpen = quickNote.toolsOpen
const quickPaneRef = ref<{ revealHeading: (index: number) => void; toggleExpanded: () => void; toggleFullscreen: () => void; expanded: boolean } | null>(null)
const quickCycleMode = () => quickNote.cycleMode()
const quickToggleTools = () => {
  quickNote.toolsOpen.value = !quickNote.toolsOpen.value
}
const quickOutlineSelect = (index: number) => quickPaneRef.value?.revealHeading(index)

const title = ref('')
const coverUrl = ref<string | null>(null)
const sourceUrl = ref<string | null>(null)
const vocab = ref<VocabData | null>(null)
const loading = ref(true)
const loadError = ref('')

const sentences = ref<Sentence[]>([])
const rawCues = ref<Cue[]>([])
const favs = ref<Set<number>>(new Set())
const notes = ref<Map<number, string>>(new Map())

const tab = ref<'quick' | 'subs' | 'vocab'>('subs')
/** 从词汇视图返回时回落的板块 */
const lastTab = ref<'quick' | 'subs'>('subs')
const query = ref('')
/** 字幕列表筛选（单选互斥）：全部 / 只看有笔记的句子 / 只看已收藏的句子；不持久化，每次进入回到全部 */
type SentFilter = 'all' | 'note' | 'fav'
const sentFilter = ref<SentFilter>('all')

onMounted(async () => {
  try {
    const note = await getNote(taskId)
    title.value = note.title || tr('learn.753efac9')
    coverUrl.value = note.coverUrl
    sourceUrl.value = note.sourceUrl
    vocab.value = note.vocab
    sentences.value = groupSentences(note.cues)
    rawCues.value = note.cues ?? []
    document.title = tr('learn.deab86b5', [title.value])
    const [favRows, noteRows] = await Promise.all([listSentFavs(taskId), listSentNotes(taskId)])
    favs.value = new Set(favRows.map((f) => f.sentIdx))
    notes.value = new Map(noteRows.map((n) => [n.sentIdx, n.content]))
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : tr('learn.d1eed79d')
  } finally {
    loading.value = false
  }
})

const noteCount = computed(() => notes.value.size)

/** 列表内笔记内容的显示开关（字幕笔记/字幕列表通用），记忆到 localStorage */
const SHOW_NOTES_KEY = 'v2n_videonotes_show_notes'
const showNotes = ref(localStorage.getItem(SHOW_NOTES_KEY) !== '0')
watch(showNotes, (v) => localStorage.setItem(SHOW_NOTES_KEY, v ? '1' : '0'))

/** 筛选器入口按钮：展示当前生效的句子筛选与笔记显隐状态 */
const filterActive = computed(() => sentFilter.value !== 'all' || !showNotes.value)
const filterLabel = computed(() => {
  const parts: string[] = []
  if (sentFilter.value === 'note') parts.push(tr('learn.ecd13bc6'))
  else if (sentFilter.value === 'fav') parts.push(tr('learn.0648fd83'))
  if (!showNotes.value) parts.push(tr('learn.9f549f9f'))
  return parts.length ? tr('learn.fb5ce373', [parts.join(' · ')]) : tr('learn.9e0a5809')
})
function resetFilters() {
  sentFilter.value = 'all'
  showNotes.value = true
}

/** 笔记 markdown 渲染结果（与句笔记弹窗「预览」同款效果），sentIdx → html */
const noteHtmls = computed(() => {
  const m = new Map<number, string>()
  notes.value.forEach((content, idx) => m.set(idx, renderMd(content)))
  return m
})

/** 字母/文本包含匹配（大小写不敏感）：无输入返回全部 */
function hit(text: string): boolean {
  const q = query.value.trim().toLowerCase()
  if (!q) return true
  return text.toLowerCase().includes(q)
}

/** 搜索命中分段：命中子串高亮显示 */
interface HlSeg {
  t: string
  hit: boolean
}
function hl(text: string): HlSeg[] {
  const q = query.value.trim()
  if (!q) return [{ t: text, hit: false }]
  const lower = text.toLowerCase()
  const lq = q.toLowerCase()
  const out: HlSeg[] = []
  let i = 0
  while (i <= text.length) {
    const idx = lower.indexOf(lq, i)
    if (idx < 0) {
      if (i < text.length) out.push({ t: text.slice(i), hit: false })
      break
    }
    if (idx > i) out.push({ t: text.slice(i, idx), hit: false })
    out.push({ t: text.slice(idx, idx + q.length), hit: true })
    i = idx + q.length
  }
  return out
}

/** 搜索匹配文本：句子原文 + 笔记内容（笔记为 markdown 预览不再逐字高亮，但命中仍会带出卡片） */
function matchText(s: Sentence): string {
  return `${s.text}\n${notes.value.get(s.startIdx) ?? ''}`
}

/** 说话人提示开关：设置→常规总开关 + 多说话人（与播放器文稿同口径） */
const spkActive = computed(() => speakerHintsOn() && hasMultipleSpeakers(sentences.value))
function spkStyle(spk: number) {
  const c = speakerColor(spk)
  return { background: c.bg, color: c.fg }
}
/** 字幕列表筛选后的基础集合（不含搜索关键词）：全部 / 有笔记 / 已收藏 */
const baseSents = computed(() => {
  if (sentFilter.value === 'note') return sentences.value.filter((s) => notes.value.has(s.startIdx))
  if (sentFilter.value === 'fav') return sentences.value.filter((s) => favs.value.has(s.startIdx))
  return sentences.value
})
/** 字幕列表空态文案：区分「该视频没有这类句子」与「筛选/搜索无匹配」 */
const emptyText = computed(() => {
  if (sentFilter.value === 'note' && !baseSents.value.length) return tr('learn.237b1f62')
  if (sentFilter.value === 'fav' && !baseSents.value.length) return tr('learn.8bd596f3')
  return tr('learn.59f6dd3e')
})
/** 字幕列表板块：筛选后的句子再按查询过滤（筛选与关键词 AND）。长视频千句级一次性挂载卡顿（真机反馈：从字幕笔记
 *  切到字幕列表掉帧）——渐进挂载首屏 40 句、每批 40 句补齐（与播放器文稿平铺分支同款） */
const allSents = computed(() => baseSents.value.filter((s) => hit(matchText(s))))
// 不依赖 tab：页面加载后即后台分批补齐（subs 分支未挂载时 limit 涨不产生渲染成本），切回字幕列表时已就绪
const { limit: subsLimit } = useProgressiveList(computed(() => allSents.value.length), 40, 40)

function sentIndexOf(startIdx: number): number {
  return sentences.value.findIndex((s) => s.startIdx === startIdx)
}

/** 板块切换：随手笔记/字幕列表；词汇视图由底部「字幕词汇」进入，此处点击任一板块即返回 */
function closeQuickOverlays() {
  quickOutlineOpen.value = false
  quickToolsOpen.value = false
}
function switchTab(t: 'quick' | 'subs') {
  tab.value = t
  lastTab.value = t
  if (t !== 'quick') closeQuickOverlays()
}
function toggleVocab() {
  if (tab.value === 'vocab') tab.value = lastTab.value
  else {
    tab.value = 'vocab'
    closeQuickOverlays()
  }
}

/* ---------- 句笔记对话框 ---------- */
const dialogOpen = ref(false)
const dialogIdx = ref(-1)
const dialogSent = computed(() => sentences.value.find((s) => s.startIdx === dialogIdx.value))
const dialogNo = computed(() => sentIndexOf(dialogIdx.value) + 1)

function openNote(sentIdx: number) {
  dialogIdx.value = sentIdx
  dialogOpen.value = true
}

function onNoteSaved(sentIdx: number, content: string) {
  const next = new Map(notes.value)
  if (content) next.set(sentIdx, content)
  else next.delete(sentIdx)
  notes.value = next
}

async function onFavToggled(sentIdx: number, fav: boolean) {
  // SentNoteDialog 已调过 API，这里同步本地集合
  const next = new Set(favs.value)
  if (fav) next.add(sentIdx)
  else next.delete(sentIdx)
  favs.value = next
}

/** 词汇视图点击例句 → 打开该句笔记页 */
function onVocabSent(sentIdx: number) {
  openNote(sentIdx)
}

/* ---------- 导出 PDF ---------- */
const exportOpen = ref(false)
</script>

<template>
  <div class="view-root">
    <div class="topbar">
      <el-button text :icon="Back" @click="router.push(backTo || '/notes')">{{ backLabel || $t('learn.e27869b2') }}</el-button>
      <div class="head-card" v-if="title">
        <img
          v-if="coverUrl"
          :src="coverSrcFor(coverUrl, taskId)!"
          referrerpolicy="no-referrer"
          class="head-cover clickable"
          :title="$t('learn.292c0422')"
          alt=""
          @click="router.push(withBack(`/player/${taskId}`, route.fullPath))"
          @error="(e: Event) => ((e.target as HTMLImageElement).style.display = 'none')"
        />
        <div class="head-meta">
          <div class="head-title">{{ title }}</div>
          <div class="head-sub">{{ sentences.length }} {{ $t('learn.7fcaf56c') }} {{ noteCount }} {{ $t('learn.8e4aa6d3') }} {{ favs.size }} {{ $t('learn.998e7879') }}</div>
        </div>
      </div>
      <div style="flex: 1" />
    </div>

    <div class="page-scroll">
      <div class="page">
        <div v-if="loading" class="state-box"><el-skeleton style="width: 100%" :rows="8" animated /></div>
        <div v-else-if="loadError" class="state-box"><el-empty :description="loadError" /></div>
        <el-empty v-else-if="!sentences.length" :description="$t('learn.9a985109')" />

        <template v-else>
          <!-- 板块切换导航 + 搜索框 + 筛选器同一工具行（词汇不入页签：由底部「字幕词汇」进入）。
               搜索/筛选仅字幕列表显示（随手笔记用 Markdown 编辑器自带内容，词汇板块用 VocabView 内搜索）。
               筛选器弹层内统一收口「句子筛选（全部 / 有笔记 / 已收藏）」与「显示笔记」开关；
               手机端搜索框换到下一行占满，页签与筛选按钮同行。 -->
          <div class="tab-bar">
            <button class="tab-btn" :class="{ on: tab === 'quick' }" @click="switchTab('quick')">
              <el-icon :size="14"><EditPen /></el-icon>{{ $t('learn.de6495bc') }}
            </button>
            <button class="tab-btn" :class="{ on: tab === 'subs' }" @click="switchTab('subs')">
              {{ $t('learn.1974c7f4') }}<span class="tab-cnt">{{ sentences.length }}</span>
            </button>
            <div v-if="tab === 'subs'" class="search-bar">
              <el-input v-model="query" :prefix-icon="Search" clearable :placeholder="$t('learn.00b6b082')" />
            </div>
            <el-popover v-if="tab === 'subs'" placement="bottom-end" :width="286" trigger="click">
              <template #reference>
                <button class="filter-btn" :class="{ active: filterActive }" type="button" :title="$t('learn.ba756b97')">
                  <el-icon :size="14"><Filter /></el-icon>
                  <span class="filter-label">{{ filterLabel }}</span>
                  <span v-if="filterActive" class="filter-x" :title="$t('learn.d693f0ee')" @click.stop="resetFilters">×</span>
                </button>
              </template>
              <div class="sent-filter-pop">
                <div class="sf-section">
                  <div class="sf-label">{{ $t('learn.a8c16138') }}</div>
                  <div class="sf-opts">
                    <button
                      type="button"
                      class="sf-opt"
                      :class="{ on: sentFilter === 'all' }"
                      data-filter="all"
                      @click="sentFilter = 'all'"
                    >{{ $t('learn.116578f7') }}</button>
                    <button
                      type="button"
                      class="sf-opt"
                      :class="{ on: sentFilter === 'note' }"
                      data-filter="note"
                      :title="$t('learn.7088e30c')"
                      @click="sentFilter = 'note'"
                    >{{ $t('learn.3a260d2f') }}{{ noteCount }})</button>
                    <button
                      type="button"
                      class="sf-opt"
                      :class="{ on: sentFilter === 'fav' }"
                      data-filter="fav"
                      :title="$t('learn.eda34096')"
                      @click="sentFilter = 'fav'"
                    >{{ $t('learn.67147cd7') }}{{ favs.size }})</button>
                  </div>
                </div>
                <label class="note-toggle sf-note-row" :title="$t('learn.cf37e0c9')">
                  <span class="sf-label">{{ $t('learn.2b3dd59e') }}</span>
                  <el-switch v-model="showNotes" size="small" />
                </label>
              </div>
            </el-popover>
            <div v-if="tab === 'quick'" class="quick-func-bar">
              <MarkdownFuncButtons
                :mode="quickMode"
                :outline-available="quickHasContent"
                :tools-available="quickMode !== 'read'"
                :tools-open="quickToolsOpen"
                :outline-open="quickOutlineOpen"
                @cycle-mode="quickCycleMode()"
                @open-outline="quickOutlineOpen = !quickOutlineOpen"
                @toggle-tools="quickToggleTools()"
              />
              <el-button text size="small" :icon="Monitor" :title="quickPaneRef?.expanded ? $t('player.e7294624') : $t('player.f0823f2e')" @click="quickPaneRef?.toggleExpanded()">{{ quickPaneRef?.expanded ? $t('player.e7294624') : $t('player.f0823f2e') }}</el-button>
              <el-button text size="small" :icon="FullScreen" :title="$t('player.9ebc5039')" @click="quickPaneRef?.toggleFullscreen()">{{ $t('player.9ebc5039') }}</el-button>
            </div>
            <MarkdownOutline
              v-if="tab === 'quick'"
              :open="quickOutlineOpen"
              :headings="quickOutline"
              class="vn-outline"
              @update:open="quickOutlineOpen = $event"
              @select="quickOutlineSelect"
            />
          </div>

          <!-- 随手笔记（与播放器总结区「随记」同一份 Markdown；非空时本视频出现在笔记首页） -->
          <div v-show="tab === 'quick'" class="quick-box">
            <QuickNotePane ref="quickPaneRef" :task-id="taskId" :external-controls="true" :page-flow="true" />
          </div>

          <!-- 字幕列表板块（2026-12-15：原「字幕笔记」板块已并入这里，句笔记直接显示在句下） -->
          <div v-show="tab === 'subs'" class="sent-list">
            <el-empty v-if="!allSents.length" :description="emptyText" />
            <div
              v-for="s in allSents.slice(0, subsLimit)"
              :key="s.startIdx"
              class="sent-card plain"
              @click="openNote(s.startIdx)"
            >
              <div class="sent-meta">
                <span class="sent-no">{{ sentIndexOf(s.startIdx) + 1 }}</span>
                <span class="sent-time">{{ shortTime(s.s) }}</span>
                <span
                  v-if="spkActive && s.spk !== undefined"
                  class="spk-badge"
                  :style="spkStyle(s.spk)"
                  :title="$t('learn.f8f6d174') + speakerLabel(s.spk)"
                >{{ speakerLabel(s.spk) }}</span>
                <span style="flex: 1" />
                <span v-if="favs.has(s.startIdx)" class="fav-tag on" :title="$t('learn.0648fd83')">★</span>
              </div>
              <div class="sent-text"><template v-for="(seg, si) in hl(s.text)" :key="si"><mark v-if="seg.hit" class="hl">{{ seg.t }}</mark><template v-else>{{ seg.t }}</template></template></div>
              <div v-if="showNotes && noteHtmls.get(s.startIdx)" class="sent-note md" v-html="noteHtmls.get(s.startIdx)" />
            </div>
          </div>

          <!-- 词汇板块（字母分组） -->
          <div v-show="tab === 'vocab'" class="vocab-box">
            <template v-if="vocab && vocab.words.length">
              <VocabView :words="vocab.words" :sentences="sentences" :task-id="taskId" @sent="onVocabSent" />
            </template>
            <el-empty v-else :description="$t('learn.885e5972')" />
          </div>

          <!-- 底部：字幕词汇（进入/返回词汇板块）/ 导出 PDF -->
          <div class="bottom-bar">
            <el-button :icon="Coin" :type="tab === 'vocab' ? 'primary' : 'default'" @click="toggleVocab">
              {{ tab === 'vocab' ? $t('learn.c9566ae6') : $t('learn.cd6614a9') }}
            </el-button>
            <el-button type="primary" :icon="Download" @click="exportOpen = true">{{ $t('learn.f45052b0') }}</el-button>
          </div>
        </template>
      </div>
    </div>

    <!-- 句笔记页（对话框） -->
    <SentNoteDialog
      v-if="dialogSent"
      v-model="dialogOpen"
      :task-id="taskId"
      :sent-idx="dialogIdx"
      :sentence="dialogSent.text"
      :time-label="shortTime(dialogSent.s)"
      :number="dialogNo"
      :note="notes.get(dialogIdx) ?? ''"
      :fav="favs.has(dialogIdx)"
      @saved="onNoteSaved"
      @fav="onFavToggled"
    />

    <!-- 导出 PDF（设置 + 预览 + 打印） -->
    <ExportPdfDialog
      v-model="exportOpen"
      :task-id="taskId"
      :title="title"
      :cover-url="coverUrl"
      :source-url="sourceUrl"
      :sentences="sentences"
      :cues="rawCues"
      :favs="favs"
      :notes="notes"
    />
  </div>
</template>

<style scoped src="./video-notes.css"></style>

<style scoped>
/* markdown 预览排版（v-html 子元素需 :deep），观感对齐句笔记弹窗「预览」 */
.sent-note.md :deep(p) {
  margin: 0 0 6px;
}
.sent-note.md :deep(p:last-child) {
  margin-bottom: 0;
}
.sent-note.md :deep(h1),
.sent-note.md :deep(h2),
.sent-note.md :deep(h3),
.sent-note.md :deep(h4) {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-heading);
  margin: 12px 0 6px;
  padding-bottom: 4px;
  border-bottom: 1px solid var(--v2n-border);
}
.sent-note.md :deep(h1:first-child),
.sent-note.md :deep(h2:first-child),
.sent-note.md :deep(h3:first-child),
.sent-note.md :deep(h4:first-child) {
  margin-top: 0;
}
.sent-note.md :deep(ul),
.sent-note.md :deep(ol) {
  margin: 4px 0 8px;
  padding-left: 20px;
}
.sent-note.md :deep(li) {
  margin: 3px 0;
}
.sent-note.md :deep(li:last-child) {
  margin-bottom: 0;
}
.sent-note.md :deep(blockquote) {
  margin: 6px 0;
  padding: 4px 10px;
  border-left: 3px solid var(--v2n-accent);
  color: var(--v2n-text-dim);
}
.sent-note.md :deep(code) {
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  padding: 0 5px;
  border-radius: 4px;
  font-size: 12px;
}
.sent-note.md :deep(pre) {
  margin: 6px 0;
  padding: 6px 10px;
  border-radius: 6px;
  background: var(--v2n-panel);
  /* 长代码行就地折行，不出横向滚动（与 summary-prose pre 同口径，2026-11-15） */
  overflow-x: hidden;
  white-space: pre-wrap;
  word-break: break-word;
}
.sent-note.md :deep(pre code) {
  background: none;
  border: none;
  padding: 0;
}
.sent-note.md :deep(a) {
  color: var(--v2n-accent);
  text-decoration: none;
}
.sent-note.md :deep(img) {
  max-width: 100%;
}
.sent-note.md :deep(hr) {
  border: none;
  border-top: 1px solid var(--v2n-border);
  margin: 8px 0;
}
</style>
