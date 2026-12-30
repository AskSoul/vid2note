<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, nextTick, onBeforeUnmount, onMounted, provide, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  Close,
  RefreshRight,
} from '@element-plus/icons-vue'
import { getVocab, saveCues, toggleSentFav } from '@/api/learn'
import DictationCard from './DictationCard.vue'
import { regenTask } from '@/api/tasks'
import type { ChunkItem, Cue, VocabWord } from '@/api/types'
import { subPrefs } from '@/stores/subPrefs'
import type { LangCaps, SubLang, VideoLang } from '@/utils/lang'
import { applyPickRange, groupSentences, mergeSentenceText, type Sentence } from '@/utils/transcript'
import { hasMultipleSpeakers } from '@/utils/speaker'
import { uiPrefs, speakerHintsOn } from '@/stores/uiPrefs'
import SentRow, { SENT_PICK_MODE_KEY } from './SentRow.vue'
import SentNoteDialog from './SentNoteDialog.vue'
import ExplainDialog from './ExplainDialog.vue'
import VocabView from './VocabView.vue'
import LearnTools from './LearnTools.vue'
import { useProgressiveList } from '@/composables/useProgressiveList'
import { createScrollFollower } from '@/composables/useScrollFollower'

/**
 * 全屏/网页全屏右侧字幕板块（语言学习模式）：
 * 从视频右侧的控制图标展开（图标显隐跟随控制条），列出全部句子（句号+时间+竖三点菜单+笔记气泡）。
 * 功能栏：自动滚动（跟随播放居中）/ 已收藏句 / AI 讲解 / 词汇 / 编辑。
 * 收藏/笔记由父级下发（与文稿区同一份数据，全屏内改完立即同步，不靠刷新）；词汇独立加载。
 * 点句 emit seek 由 VideoPane 两段式 seek。
 */
const props = defineProps<{
  taskId: number
  cues: Cue[]
  /** 当前播放秒（VideoPane 时钟，用于高亮当前句与自动滚动） */
  cur: number
  /** 文稿双语同步（字幕菜单「文稿双语」，与文稿字幕始终同状态）：句行副字幕文本（sentIdx → 译文，null=不显示） */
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
  /** 句子笔记（sentIdx → 内容）：文稿区与全屏板块共用，父级（Player）持有唯一数据源 */
  notes?: Map<number, string>
  /** 句子收藏句下标集合：同上 */
  favs?: Set<number>
  /** 弹窗挂载目标（VideoPane 根节点——全屏时 body 弹窗不可见），空 = body */
  dialogTeleport?: HTMLElement | null
  /** 单句复读锁定的句下标（sentences 序，-1=未复读）：复读期间播放越过句尾的瞬间位置已指向下一句，
   *  按位置推导的高亮会闪到下一句并触发来回滚动，故钉在复读句上 */
  pinSentIdx?: number
  /** 语言判定（双语按行编辑：译文行写 i18n、原文行改 cue），VideoPane 按 subPrefs 推导下发 */
  videoLang?: VideoLang | null
  mainLang?: VideoLang | null
  secLang?: SubLang | null
  /** 语言能力矩阵（#38）：英语特化件支持面，转发给功能栏 LearnTools 隐藏死开关 */
  caps?: LangCaps
}>()
const emit = defineEmits<{
  (e: 'close'): void
  (e: 'seek', t: number): void
  /** 听写（P1）：播放指定句（父级登记句尾自动暂停） */
  (e: 'dictPlay', sent: { s: number; e: number; startIdx: number }): void
  (e: 'cues', cues: Cue[]): void
  /** 译文行编辑上报（VideoPane 转发 Player：i18n 整表保存） */
  (e: 'editTranslation', sentIdx: number, lang: SubLang, text: string): void
  /** 点词查词：上报 VideoPane → Player 统一弹窗（全屏下内嵌进视频面板，可拖到视频区域上；含暂停/恢复） */
  (e: 'lookup', word: string, ev: MouseEvent, context?: string): void
  /** 句菜单/讲解/笔记弹窗开合上报（父级登记暂停租约：打开暂停视频/全部关闭恢复） */
  (e: 'mediapause', v: boolean, id: string): void
  /** 笔记保存（落库后上报，父级刷新同一份数据 → 文稿区字幕立即同步，无需刷新页面） */
  (e: 'notesaved', sentIdx: number, content: string): void
  /** 收藏切换（落库后上报，父级同步收藏集合） */
  (e: 'favtoggled', sentIdx: number, fav: boolean): void
}>()

/** 父级未传数据时的空集（避免模板里到处判空） */
const EMPTY_NOTES: Map<number, string> = new Map()
const EMPTY_FAVS: Set<number> = new Set()

const sentences = computed(() => groupSentences(props.cues))
/** 说话人提示总开关：设置→常规开关 + 多说话人才显示（与文稿面板同口径） */
const spkActive = computed(() => speakerHintsOn() && hasMultipleSpeakers(props.cues))

/* ---------- 播放位置 → 当前句（单句复读时钉在复读句，见 pinSentIdx 注释） ---------- */
const activeSentIdx = computed(() => {
  const pin = props.pinSentIdx ?? -1
  if (pin >= 0 && pin < sentences.value.length) return pin
  const list = sentences.value
  let idx = -1
  for (let i = 0; i < list.length; i++) {
    if (list[i].s <= props.cur + 0.001) idx = i
    else break
  }
  return idx
})

/* ---------- 数据：收藏 / 笔记（父级下发） / 词汇（自持） ---------- */
const noteMap = computed(() => props.notes ?? EMPTY_NOTES)
const favSet = computed(() => props.favs ?? EMPTY_FAVS)
const vocabWords = ref<VocabWord[] | null>(null)
const vocabLoading = ref(false)

async function loadVocab() {
  vocabLoading.value = true
  try {
    const v = await getVocab(props.taskId)
    vocabWords.value = v?.words ?? null
  } catch {
    vocabWords.value = null
  } finally {
    vocabLoading.value = false
  }
}

async function genVocab() {
  try {
    await regenTask(props.taskId, ['vocab'])
    ElMessage.success(tr('player.1d5fde72'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.78263482'))
  }
}

onMounted(() => void loadVocab())

/* ---------- 视图：字幕 / 已收藏句 / 词汇 ---------- */
const view = ref<'subs' | 'favs' | 'vocab' | 'dict'>('subs')

/* ---------- 听写视图（P1）：当前句本地推进（与文稿区各自独立） ---------- */
const dictIdx = ref(0)
const dictSent = computed(() => sentences.value[dictIdx.value] ?? null)
function dictNext() {
  if (dictIdx.value < sentences.value.length - 1) dictIdx.value++
}
/** 听写播句：seek 到句首播放（VideoPane）+ 通知 Player 登记句尾自动暂停 */
function playDict() {
  const s = dictSent.value
  if (!s) return
  emit('seek', s.s)
  emit('dictPlay', s)
}
const autoScroll = ref(true)
/** 面板句列表渐进渲染（首屏 120 行） */
// 同 TranscriptPane：SentRow 重型，240/块 ≈200ms+ 长任务，换 60/60 小分块（2026-11-28）
  const { limit: panelLimit } = useProgressiveList(computed(() => (view.value === 'subs') ? sentences.value.length : 0), 60, 60)
const editMode = ref(false)

/* ---------- 讲解选句模式：点击句行打勾，「完成」确认开讲（inject 提供模式态，切换零行重渲） ---------- */
const pickMode = ref(false)
const picked = ref<Set<number>>(new Set())
provide(SENT_PICK_MODE_KEY, pickMode)

function togglePick(idx: number) {
  // 连续区间模型：点远处句自动补齐中间句；点已选句取消它及其后（详见 utils/transcript applyPickRange）
  const r = applyPickRange(picked.value, sentences.value, idx)
  if (!r.ok) {
    if (r.msg) ElMessage.warning(r.msg)
    return
  }
  picked.value = r.next!
}

function exitPick() {
  pickMode.value = false
  picked.value = new Set()
}

function onPickKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape' && pickMode.value) exitPick()
}
onMounted(() => window.addEventListener('keydown', onPickKeydown))
onBeforeUnmount(() => window.removeEventListener('keydown', onPickKeydown))

/** 选句条「完成」：校验相邻与数量后按所选句自动开讲（首点「讲解」进入选句模式，← / Esc 取消）。
 *  进入时词汇视图切回字幕、编辑模式自动取消（已收藏句视图保留，可正常选句） */
function onExplain() {
  if (!pickMode.value) {
    if (view.value === 'vocab') view.value = 'subs'
    editMode.value = false
    pickMode.value = true
    picked.value = new Set()
    return
  }
  if (!picked.value.size) return
  const orders = [...picked.value].map((s) => sentIndexOf(s)).sort((a, b) => a - b)
  if (orders[orders.length - 1] - orders[0] + 1 !== orders.length) {
    ElMessage.warning(tr('player.5a7452bc'))
    return
  }
  explainInitial.value = [...picked.value]
  explainAutostart.value = true
  explainDialog.value = true
  exitPick()
}

const favSents = computed(() => sentences.value.filter((s) => favSet.value.has(s.startIdx)))

/* ---------- 当前句自动滚动居中 ---------- */
const listEl = ref<HTMLElement>()
/** #29（2026-11-20）与主文稿同款跟随器：rAF 指数趋近+长距离瞬时直达，替代 behavior:'smooth' 逐句重启 */
const follower = createScrollFollower(() => listEl.value ?? null)
function onUserScrollCancel() {
  follower.cancel()
}
watch([activeSentIdx, autoScroll, view], async () => {
  if (!autoScroll.value || view.value !== 'subs' || activeSentIdx.value < 0) return
  await nextTick()
  const c = listEl.value
  // 面板 v-show 隐藏时常驻存活：隐藏态跳过自动滚动（offsetParent 为 null）
  if (!c || c.offsetParent === null) return
  const el = c.querySelector<HTMLElement>(`[data-idx="${sentences.value[activeSentIdx.value]?.startIdx}"]`)
  if (!el) return
  const delta = el.getBoundingClientRect().top - c.getBoundingClientRect().top
  follower.followTo(Math.max(0, c.scrollTop + delta - c.clientHeight / 2 + el.offsetHeight / 2))
})

/* ---------- 句操作 ---------- */
const noteDialog = ref(false)
const noteSent = ref<Sentence | null>(null)
const explainDialog = ref(false)
/** 讲解初始选中句（句菜单进入=预选触发句并自动开讲；功能栏进入=空选手动挑句） */
const explainInitial = ref<number[]>([])
const explainAutostart = ref(false)

// 面板内讲解/笔记弹窗开合：与句菜单同一租约池（打开暂停视频、全部关闭恢复）
watch(noteDialog, (v) => emit('mediapause', v, 'panel-note'))
watch(explainDialog, (v) => emit('mediapause', v, 'panel-explain'))
// 编辑模式与外面文稿区同语义：进入暂停视频、退出恢复（2026-11-04 用户反馈）
watch(editMode, (v) => emit('mediapause', v, 'panel-edit'))

function sentIndexOf(startIdx: number): number {
  return sentences.value.findIndex((s) => s.startIdx === startIdx)
}

async function onAction(name: 'explain' | 'fav' | 'note' | 'copy', sentIdx: number) {
  const sent = sentences.value[sentIndexOf(sentIdx)]
  if (!sent) return
  if (name === 'explain') {
    explainInitial.value = [sentIdx]
    explainAutostart.value = true
    explainDialog.value = true
    return
  }
  if (name === 'note') {
    noteSent.value = sent
    noteDialog.value = true
    return
  }
  if (name === 'fav') {
    try {
      const fav = await toggleSentFav(props.taskId, sentIdx)
      emit('favtoggled', sentIdx, fav)
      ElMessage.success(fav ? tr('player.7f1402f3') : tr('player.070d25b5'))
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('player.e63294c6'))
    }
    return
  }
  if (name === 'copy') {
    try {
      await navigator.clipboard.writeText(sent.text)
      ElMessage.success(tr('player.7a81646d'))
    } catch {
      ElMessage.error(tr('player.a1b681e8'))
    }
  }
}

/** 笔记保存 / 收藏切换：弹窗内已完成落库，这里只上报父级（父级持有的数据是文稿区与全屏板块的唯一数据源） */
function onNoteSaved(sentIdx: number, content: string) {
  emit('notesaved', sentIdx, content)
}

function onFavToggled(sentIdx: number, fav: boolean) {
  emit('favtoggled', sentIdx, fav)
}

/* ---------- 字幕编辑（整句替换合并为单 cue，startIdx 不变） ---------- */
async function onEditSave(sentIdx: number, text: string) {
  const i = sentIndexOf(sentIdx)
  const sent = sentences.value[i]
  if (!sent) return
  const nextCues = mergeSentenceText(props.cues, sent, text)
  try {
    await saveCues(props.taskId, nextCues)
    emit('cues', nextCues)
    ElMessage.success(tr('player.a1f76488'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.88076f99'))
  }
}

/** 译文行编辑：转发 VideoPane → Player（i18n 整表保存，Player 统一处理摊回与刷新） */
function onEditTranslation(sentIdx: number, lang: SubLang, text: string) {
  emit('editTranslation', sentIdx, lang, text)
}

function timeOf(sent: Sentence): string {
  return mmss(sent.s)
}
function mmss(t: number): string {
  const total = Math.floor(t)
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}` : `${m}:${String(s).padStart(2, '0')}`
}
</script>

<script lang="ts">
export default { name: 'LearnPanel' }
</script>

<template>
  <div class="learn-panel" @click.stop :style="{ '--tx-text-scale': String(uiPrefs.textScaleTranscript) }">
    <div class="lp-head">
      <span class="lp-title">{{ $t('player.fc9d61f9') }}</span>
      <span class="lp-sub">{{ sentences.length }} {{ $t('player.cb8b3f28') }}</span>
      <span style="flex: 1" />
      <button class="lp-close" :title="$t('player.8d6f20b3')" @click="emit('close')">
        <el-icon :size="16"><Close /></el-icon>
      </button>
    </div>

    <!-- 功能栏：自动滚动 / 已收藏句 / 讲解 / 词汇 / 编辑（与主文稿头部共享 LearnTools） -->
    <div class="lp-tools">
      <LearnTools
        :auto-scroll="autoScroll"
        :view="view"
        :edit-mode="editMode"
        :dark="true"
        :pick-mode="pickMode"
        :pick-count="picked.size"
        @toggle-auto="autoScroll = !autoScroll"
        @view="(v) => (view = view === v ? 'subs' : v)"
        @explain="onExplain"
        @edit="editMode = !editMode"
        @pick-exit="exitPick"
        :cloze="cloze"
        :caps="caps"
        @toggle-cloze="subPrefs.cloze = !subPrefs.cloze"
      />
    </div>

    <!-- 听写视图（P1）：播放整句 → 打字 → 校验 -->
    <div v-show="view === 'dict'" class="lp-body">
      <DictationCard
        :sent="dictSent"
        :index="dictIdx + 1"
        :total="sentences.length"
        @play="playDict"
        @done="dictNext"
      />
    </div>

    <!-- 字幕列表 -->
    <div v-show="view === 'subs'" class="lp-body">
      <div ref="listEl" class="lp-list" data-select-scope :class="{ 'edit-mode': editMode, 'pick-mode': pickMode }" @wheel.capture="onUserScrollCancel" @touchstart.capture="onUserScrollCancel" @pointerdown.capture="onUserScrollCancel">
        <SentRow
          v-for="(sent, i) in sentences.slice(0, panelLimit)"
          :key="sent.startIdx"
          v-memo="[sent.text, sent.s, sent.e, sent.spk, spkActive, i === activeSentIdx, favSet.has(sent.startIdx), noteMap.get(sent.startIdx) ?? '', secTexts?.get(sent.startIdx) ?? '', mainTexts?.get(sent.startIdx) ?? '', picked.has(sent.startIdx), ipaTexts?.get(sent.startIdx) ?? '', cloze, chunkItems?.get(sent.startIdx) ?? null]"
          :sent="sent"
          :number="i + 1"
          :active="i === activeSentIdx"
          :fav="favSet.has(sent.startIdx)"
          :note="noteMap.get(sent.startIdx) ?? ''"
          :sec="secTexts?.get(sent.startIdx) ?? ''"
          :ipa="ipaTexts?.get(sent.startIdx) ?? ''"
          :cloze="cloze"
          :vocab-freq="vocabFreq"
          :chunk-items="chunkItems?.get(sent.startIdx) ?? null"
          :main="mainTexts?.get(sent.startIdx) ?? ''"
          :picked="picked.has(sent.startIdx)"
          :dark="true"
          :spk-active="spkActive"
          :video-lang="videoLang"
          :main-lang="mainLang"
          :sec-lang="secLang"
          @select="(s) => emit('seek', s.s)"
          @lookup="(w, ev, ctx) => emit('lookup', w, ev, ctx)"
          @action="onAction"
          @edit-save="onEditSave"
          @edit-translation="onEditTranslation"
          @pick="(s) => togglePick(s.startIdx)"
          @menuopen="(v) => emit('mediapause', v, 'panel-menu')"
        />
      </div>
    </div>

    <!-- 已收藏句 -->
    <div v-show="view === 'favs'" class="lp-body">
      <div class="lp-list" data-select-scope :class="{ 'pick-mode': pickMode }">
        <div v-if="!favSents.length" class="lp-empty">{{ $t('player.ae5b0b00') }}</div>
        <SentRow
          v-for="sent in favSents"
          :key="sent.startIdx"
          v-memo="[sent.text, sent.s, sent.e, sent.spk, spkActive, sentIndexOf(sent.startIdx) === activeSentIdx, noteMap.get(sent.startIdx) ?? '', secTexts?.get(sent.startIdx) ?? '', mainTexts?.get(sent.startIdx) ?? '', picked.has(sent.startIdx), ipaTexts?.get(sent.startIdx) ?? '', cloze, chunkItems?.get(sent.startIdx) ?? null]"
          :sent="sent"
          :number="sentIndexOf(sent.startIdx) + 1"
          :active="sentIndexOf(sent.startIdx) === activeSentIdx"
          :fav="true"
          :note="noteMap.get(sent.startIdx) ?? ''"
          :sec="secTexts?.get(sent.startIdx) ?? ''"
          :ipa="ipaTexts?.get(sent.startIdx) ?? ''"
          :cloze="cloze"
          :vocab-freq="vocabFreq"
          :chunk-items="chunkItems?.get(sent.startIdx) ?? null"
          :main="mainTexts?.get(sent.startIdx) ?? ''"
          :picked="picked.has(sent.startIdx)"
          :dark="true"
          :spk-active="spkActive"
          :video-lang="videoLang"
          :main-lang="mainLang"
          :sec-lang="secLang"
          @select="(s) => emit('seek', s.s)"
          @lookup="(w, ev, ctx) => emit('lookup', w, ev, ctx)"
          @action="onAction"
          @edit-save="onEditSave"
          @edit-translation="onEditTranslation"
          @pick="(s) => togglePick(s.startIdx)"
          @menuopen="(v) => emit('mediapause', v, 'panel-menu')"
        />
      </div>
    </div>

    <!-- 词汇 -->
    <div v-show="view === 'vocab'" class="lp-body">
      <div v-if="vocabLoading" class="lp-empty">{{ $t('player.3d5f6a3b') }}</div>
      <template v-else-if="vocabWords && vocabWords.length">
        <VocabView :words="vocabWords" :sentences="sentences" :dark="true" :task-id="taskId" @sent="(idx) => emit('seek', sentences[sentIndexOf(idx)]?.s ?? 0)" />
      </template>
      <div v-else class="lp-empty">
        <p>{{ $t('player.b8a7beac') }}</p>
        <el-button size="small" :icon="RefreshRight" @click="genVocab">{{ $t('player.7bbb37ff') }}</el-button>
      </div>
    </div>

    <!-- 句笔记 / AI 讲解 -->
    <SentNoteDialog
      v-if="noteSent"
      v-model="noteDialog"
      :task-id="taskId"
      :sent-idx="noteSent.startIdx"
      :sentence="noteSent.text"
      :time-label="timeOf(noteSent)"
      :number="sentIndexOf(noteSent.startIdx) + 1"
      :note="noteMap.get(noteSent.startIdx) ?? ''"
      :fav="favSet.has(noteSent.startIdx)"
      :teleport-to="dialogTeleport ?? null"
      @saved="onNoteSaved"
      @fav="onFavToggled"
    />
    <ExplainDialog
      v-model="explainDialog"
      :task-id="taskId"
      :sentences="sentences"
      :initial="explainInitial"
      :autostart="explainAutostart"
      :notes="noteMap"
      :teleport-to="dialogTeleport ?? null"
      @saved="onNoteSaved"
    />
  </div>
</template>

<style scoped>
.learn-panel {
  position: absolute;
  right: 0;
  top: 0;
  bottom: 0;
  /* 与 .video-pane.panel-open 的 --lp-w 一致：视频让位宽度 = 板块宽度 */
  width: var(--lp-w, min(380px, 46%));
  display: flex;
  flex-direction: column;
  background: rgba(13, 16, 28, 0.94);
  backdrop-filter: blur(10px);
  border-left: 1px solid rgba(255, 255, 255, 0.08);
  z-index: 20;
  color: #e6e9f2;
}
.lp-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px 8px;
}
.lp-title {
  font-weight: 700;
  font-size: 14px;
}
.lp-sub {
  font-size: 12px;
  color: #8b93a5;
}
.lp-close {
  border: none;
  background: none;
  color: #9aa3b5;
  cursor: pointer;
  padding: 4px;
  border-radius: 6px;
  display: inline-flex;
}
.lp-close:hover {
  color: #fff;
  background: rgba(255, 255, 255, 0.1);
}
.lp-tools {
  padding: 0 10px 8px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}
.lp-body {
  flex: 1;
  min-height: 0;
  position: relative;
  display: flex;
  flex-direction: column;
}
.lp-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px 6px;
  position: relative;
}
/* 句行渲染裁剪（与主文稿 learn-list 同款）：千行列表只有视口附近行参与布局/绘制，开面板不再整表重排 */
.lp-list > :deep(.sent-row) {
  content-visibility: auto;
  contain-intrinsic-size: auto 72px;
}
/* 菜单/编辑器展开的行去掉 paint 裁剪并置顶，否则弹出层被 containment 切掉 */
.lp-list > :deep(.sent-row.menu-open),
.lp-list > :deep(.sent-row.editing) {
  content-visibility: visible;
  position: relative;
  z-index: 40;
}
.lp-list::-webkit-scrollbar {
  width: 8px;
}
.lp-list::-webkit-scrollbar-thumb {
  background: rgba(255, 255, 255, 0.14);
  border-radius: 4px;
}
.lp-empty {
  text-align: center;
  color: #8b93a5;
  font-size: 13px;
  padding: 40px 16px;
  line-height: 1.8;
}
</style>
