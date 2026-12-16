<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useProgressiveList } from '@/composables/useProgressiveList'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Back, Coin, Download, EditPen, Search } from '@element-plus/icons-vue'
import { getNote } from '@/api/tasks'
import { listSentFavs, listSentNotes } from '@/api/learn'
import type { Cue, VocabData } from '@/api/types'
import { groupSentences, type Sentence } from '@/utils/transcript'
import { hasMultipleSpeakers, speakerColor, speakerLabel } from '@/utils/speaker'
import { uiPrefs, speakerHintsOn } from '@/stores/uiPrefs'
import { shortTime } from '@/utils/format'
import { backLabelOf, readBack, withBack } from '@/utils/nav'
import { renderMd } from '@/utils/markdown'
import SentNoteDialog from '@/components/player/SentNoteDialog.vue'
import VocabView from '@/components/player/VocabView.vue'
import ExportPdfDialog from '@/components/player/ExportPdfDialog.vue'
import QuickNotePane from '@/components/player/QuickNotePane.vue'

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

onMounted(async () => {
  try {
    const note = await getNote(taskId)
    title.value = note.title || '视频笔记'
    coverUrl.value = note.coverUrl
    sourceUrl.value = note.sourceUrl
    vocab.value = note.vocab
    sentences.value = groupSentences(note.cues)
    rawCues.value = note.cues ?? []
    document.title = `${title.value} · 笔记 · Vid2Note`
    const [favRows, noteRows] = await Promise.all([listSentFavs(taskId), listSentNotes(taskId)])
    favs.value = new Set(favRows.map((f) => f.sentIdx))
    notes.value = new Map(noteRows.map((n) => [n.sentIdx, n.content]))
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
})

const noteCount = computed(() => notes.value.size)

/** 列表内笔记内容的显示开关（字幕笔记/字幕列表通用），记忆到 localStorage */
const SHOW_NOTES_KEY = 'v2n_videonotes_show_notes'
const showNotes = ref(localStorage.getItem(SHOW_NOTES_KEY) !== '0')
watch(showNotes, (v) => localStorage.setItem(SHOW_NOTES_KEY, v ? '1' : '0'))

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
/** 字幕列表板块：全部句子（按查询过滤）。长视频千句级一次性挂载卡顿（真机反馈：从字幕笔记
 *  切到字幕列表掉帧）——渐进挂载首屏 40 句、每批 40 句补齐（与播放器文稿平铺分支同款） */
const allSents = computed(() => sentences.value.filter((s) => hit(matchText(s))))
// 不依赖 tab：页面加载后即后台分批补齐（subs 分支未挂载时 limit 涨不产生渲染成本），切回字幕列表时已就绪
const { limit: subsLimit } = useProgressiveList(computed(() => allSents.value.length), 40, 40)

function sentIndexOf(startIdx: number): number {
  return sentences.value.findIndex((s) => s.startIdx === startIdx)
}

/** 板块切换：随手笔记/字幕列表；词汇视图由底部「字幕词汇」进入，此处点击任一板块即返回 */
function switchTab(t: 'quick' | 'subs') {
  tab.value = t
  lastTab.value = t
}
function toggleVocab() {
  if (tab.value === 'vocab') tab.value = lastTab.value
  else tab.value = 'vocab'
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
      <el-button text :icon="Back" @click="router.push(backTo || '/notes')">{{ backLabel || '笔记' }}</el-button>
      <div class="head-card" v-if="title">
        <img
          v-if="coverUrl"
          :src="coverUrl"
          referrerpolicy="no-referrer"
          class="head-cover clickable"
          title="打开视频播放器"
          alt=""
          @click="router.push(withBack(`/player/${taskId}`, route.fullPath))"
          @error="(e: Event) => ((e.target as HTMLImageElement).style.display = 'none')"
        />
        <div class="head-meta">
          <div class="head-title">{{ title }}</div>
          <div class="head-sub">{{ sentences.length }} 句 · {{ noteCount }} 条笔记 · {{ favs.size }} 句已收藏</div>
        </div>
      </div>
      <div style="flex: 1" />
    </div>

    <div class="page-scroll">
      <div class="page">
        <div v-if="loading" class="state-box"><el-skeleton style="width: 100%" :rows="8" animated /></div>
        <div v-else-if="loadError" class="state-box"><el-empty :description="loadError" /></div>
        <el-empty v-else-if="!sentences.length" description="该视频还没有字幕" />

        <template v-else>
          <!-- 搜索框（仅字幕列表；随手笔记用 Markdown 编辑器自带内容，词汇板块用 VocabView 内搜索） -->
          <div v-if="tab === 'subs'" class="search-bar">
            <el-input v-model="query" :prefix-icon="Search" clearable placeholder="搜索字母/文本，精确包含匹配（大小写不敏感）" />
          </div>

          <!-- 板块切换导航（词汇不入页签：由底部「字幕词汇」进入）；右侧为字幕列表的笔记显示开关 -->
          <div class="tab-bar">
            <button class="tab-btn" :class="{ on: tab === 'quick' }" @click="switchTab('quick')">
              <el-icon :size="14"><EditPen /></el-icon>随手笔记
            </button>
            <button class="tab-btn" :class="{ on: tab === 'subs' }" @click="switchTab('subs')">
              字幕列表<span class="tab-cnt">{{ sentences.length }}</span>
            </button>
            <label v-if="tab === 'subs'" class="note-toggle" title="在列表中显示 / 隐藏句笔记内容">
              显示笔记
              <el-switch v-model="showNotes" size="small" />
            </label>
          </div>

          <!-- 随手笔记（与播放器总结区「随记」同一份 Markdown；非空时本视频出现在笔记首页） -->
          <div v-show="tab === 'quick'" class="quick-box">
            <QuickNotePane :task-id="taskId" />
          </div>

          <!-- 字幕列表板块（2026-12-15：原「字幕笔记」板块已并入这里，句笔记直接显示在句下） -->
          <div v-show="tab === 'subs'" class="sent-list">
            <el-empty v-if="!allSents.length" description="没有匹配的字幕" />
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
                  :title="'该句发言人：' + speakerLabel(s.spk)"
                >{{ speakerLabel(s.spk) }}</span>
                <span style="flex: 1" />
                <span v-if="favs.has(s.startIdx)" class="fav-tag on" title="已收藏">★</span>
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
            <el-empty v-else description="词汇表尚未生成（仅英文视频，转写完成后自动生成）" />
          </div>

          <!-- 底部：字幕词汇（进入/返回词汇板块）/ 导出 PDF -->
          <div class="bottom-bar">
            <el-button :icon="Coin" :type="tab === 'vocab' ? 'primary' : 'default'" @click="toggleVocab">
              {{ tab === 'vocab' ? '返回字幕' : '字幕词汇' }}
            </el-button>
            <el-button type="primary" :icon="Download" @click="exportOpen = true">导出 PDF</el-button>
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

<style scoped>
.view-root {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.topbar {
  min-height: 52px;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 18px;
  background: var(--v2n-panel);
  border-bottom: 1px solid var(--v2n-border);
}
.head-card {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.head-cover {
  width: 72px;
  height: 42px;
  border-radius: 6px;
  object-fit: cover;
}
.head-cover.clickable {
  cursor: pointer;
}
.head-cover.clickable:hover {
  box-shadow: 0 0 0 2px var(--v2n-accent);
}
/* 搜索命中高亮 */
.hl {
  background: rgba(245, 158, 11, 0.35);
  color: inherit;
  border-radius: 2px;
  padding: 0 1px;
}
.head-title {
  font-weight: 600;
  color: var(--v2n-heading);
  font-size: 14px;
  max-width: 52vw;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.head-sub {
  font-size: 12px;
  color: var(--v2n-text-dim);
}
.page-scroll {
  flex: 1;
  overflow-y: auto;
}
.page {
  max-width: 860px;
  margin: 0 auto;
  padding: 16px 18px 80px;
}
.state-box {
  padding: 20px 0;
}
.search-bar {
  margin-bottom: 12px;
}
.tab-bar {
  display: flex;
  gap: 6px;
  margin-bottom: 14px;
  border-bottom: 1px solid var(--v2n-border);
  padding-bottom: 8px;
}
.tab-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: 1px solid var(--v2n-border);
  background: var(--v2n-panel);
  color: var(--v2n-text-dim);
  font-size: 13px;
  padding: 6px 14px;
  border-radius: 18px;
  cursor: pointer;
  font-family: inherit;
}
.tab-btn:hover {
  color: var(--v2n-accent);
  border-color: var(--v2n-accent);
}
.tab-btn.on {
  color: #fff;
  background: var(--v2n-accent);
  border-color: var(--v2n-accent);
}
.tab-cnt {
  font-size: 11px;
  opacity: 0.85;
  font-variant-numeric: tabular-nums;
}
.sent-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.sent-card {
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  border-radius: 10px;
  padding: 10px 14px;
  cursor: pointer;
  transition: box-shadow 0.15s;
}
.sent-card:hover {
  box-shadow: 0 4px 14px rgba(0, 0, 0, 0.08);
}
.sent-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}
.sent-no {
  font-size: 12px;
  font-weight: 700;
  color: var(--v2n-accent);
  font-variant-numeric: tabular-nums;
}
.sent-time {
  font-size: 12px;
  color: var(--v2n-text-dim);
  font-variant-numeric: tabular-nums;
}
/* 说话人徽标（说话人分离转写）：句号/时间后的小色块，颜色按编号确定性映射（utils/speaker） */
.spk-badge {
  font-size: 10px;
  line-height: 1;
  padding: 2px 5px;
  border-radius: 6px;
  font-weight: 600;
  white-space: nowrap;
  flex-shrink: 0;
}
.fav-tag {
  border: none;
  background: none;
  font-size: 12px;
  color: #f59e0b;
  cursor: pointer;
  padding: 0;
  font-family: inherit;
}
.fav-tag:not(.on) {
  color: var(--v2n-text-dim);
  cursor: pointer;
}
.sent-text {
  font-size: 13.5px;
  line-height: 1.6;
  color: var(--v2n-text);
  word-break: break-word;
}
.sent-note {
  margin-top: 8px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--v2n-text);
  background: var(--v2n-panel-2);
  border-left: 3px solid var(--v2n-accent);
  border-radius: 6px;
  padding: 8px 12px;
  word-break: break-word;
}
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
.note-toggle {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--v2n-text-dim);
  cursor: pointer;
  user-select: none;
}
.quick-box {
  height: 66vh;
  min-height: 420px;
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  border-radius: 10px;
  padding: 0;
  overflow: hidden;
}
.vocab-box {
  height: 66vh;
  min-height: 420px;
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  border-radius: 10px;
  padding: 4px 12px;
  overflow: hidden;
}
.bottom-bar {
  position: fixed;
  left: 50%;
  transform: translateX(-50%);
  bottom: 22px;
  display: flex;
  gap: 10px;
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  border-radius: 28px;
  padding: 8px 16px;
  box-shadow: 0 8px 30px rgba(0, 0, 0, 0.14);
  z-index: 10;
}

/* ---------- 手机端：顶栏长标题/统计不再撑溢出，词汇盒放低最小高度 ---------- */
@media (max-width: 768px) {
  .topbar {
    gap: 8px;
    padding: 8px 12px;
  }
  .head-card {
    flex: 1; /* 占据返回按钮以外整行，内部自行收缩 */
  }
  .head-meta {
    min-width: 0; /* 缺失时长标题把顶栏撑出视口 */
  }
  .head-title {
    max-width: none;
  }
  .head-sub {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .page {
    padding: 12px 12px 76px;
  }
  .tab-btn {
    padding: 6px 10px;
  }
  .vocab-box {
    height: 60vh;
    min-height: 320px;
  }
  .quick-box {
    height: 60vh;
    min-height: 320px;
  }
  .bottom-bar {
    bottom: 14px;
    max-width: calc(100vw - 20px);
  }
}
</style>
