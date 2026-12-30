<script lang="ts">
import { t as tr } from '@/i18n'
import type { InjectionKey, Ref } from 'vue'
/** 讲解选句模式（TranscriptPane/LearnPanel provide，句行 inject）：true=点击句行切换选中打勾而非跳转。
 *  走 inject 而非 prop：模式开关只被点击处理器读取、不参与渲染，切换不触发行重渲（千行列表防卡死） */
export const SENT_PICK_MODE_KEY: InjectionKey<Ref<boolean>> = Symbol('sentRowPickMode')
</script>

<script setup lang="ts">
import { computed, inject, ref, watch } from 'vue'
import { ChatDotRound, Check, Close, EditPen, StarFilled } from '@element-plus/icons-vue'
import type { Sentence } from '@/utils/transcript'
import type { SubLang, VideoLang } from '@/utils/lang'
import { shortTime } from '@/utils/format'
import { splitWords, isLookupable, type WordToken } from '@/utils/words'
import { shouldMask } from '@/utils/cloze'
import { renderMd } from '@/utils/markdown'
import type { ChunkItem } from '@/api/types'
import { speakerColor, speakerLabel } from '@/utils/speaker'
import SentMenu from './SentMenu.vue'

/** 买家（含用户场景 imp 会话）只读：句子编辑走 PUT /api/tasks/**（员工专属），笔形图标隐藏 */

/**
 * 学习模式字幕句行（主文稿 / 全屏右侧字幕板块共用）：
 * - 行首竖三点菜单（SentMenu 共享）：AI讲解 / 收藏 / 笔记 / 复制；
 * - 行内元信息：句号（纯数字）+ 起始时间 + 收藏星标（已收藏常显）；
 * - 副字幕行（双语字幕同步，sec 非空时）：句子文本下、笔记预览上，字号略小亮度略暗；
 * - 笔记指示（句子文本下方）：默认展开显示笔记的 markdown 渲染预览（限高 1 行，超出末尾省略号，左侧关闭图标收起回对话气泡图标），
 *   点击预览进入该句笔记页（emit action 'note'）；没笔记/笔记为空不显示；
 * - 编辑模式：hover 行尾出现编辑笔（CSS 驱动——容器加 .edit-mode 类控显，editMode 变化不触发行重渲，
 *   大列表千行场景点「编辑」不再全量重渲卡死），行内 textarea 改写整句（多 cue 句合并为单 cue，由父级处理）；
 * - 讲解选句：容器 .pick-mode 时点击句行切换右侧选中勾（emit pick，inject 模式态零行重渲）。
 */
const props = withDefaults(
  defineProps<{
    sent: Sentence
    /** 句号（1 起始显示） */
    number: number
    active?: boolean
    fav?: boolean
    note?: string
    /** 副字幕行（双语字幕同步）：主字幕下、笔记预览上；空=不显示 */
    sec?: string
    /** 整句 IPA（P1，设置→学习模式开启）：逐词音标行（缺词省略）；空=不显示 */
    ipa?: string
    /** 挖空模式（P1）：主行强制原文并按词遮蔽（点击揭示），译文副行隐藏防抄答案 */
    cloze?: boolean
    /** 视频词频（vocab.json count，挖空加权：≥3 的高频词不遮）；null=纯 stopword 表判定 */
    vocabFreq?: Map<string, number> | null
    /** 词块高亮（P1）：本句值得学习的短语（w=短语原文 lv=1|2|3）；渲染端按词序列匹配上色 */
    chunkItems?: ChunkItem[] | null
    /** 主行译文覆盖（主字幕语言≠视频语言时整句替换显示；空=用原文。编辑模式始终编辑原文） */
    main?: string
    /** 讲解选句：本句已选中（勾标高亮；仅选中/取消的那一行重渲） */
    picked?: boolean
    /** 深色主题（全屏视频面板内） */
    dark?: boolean
    /** 说话人提示总开关（uiPrefs.speakerHints && 多说话人）：false=本行不显示说话人徽标 */
    spkActive?: boolean
    /** 语言判定（双语按行编辑：译文行写 i18n、原文行改 cue；#38 四向 ja/ko 只作原文标记） */
    videoLang?: VideoLang | null
    /** 主行语言（字幕菜单主字幕语言） */
    mainLang?: VideoLang | null
    /** 副行语言（「文稿双语」驱动；null=无双语行） */
    secLang?: SubLang | null
  }>(),
  { active: false, fav: false, note: '', sec: '', main: '', cloze: false, vocabFreq: null, chunkItems: null, picked: false, dark: false, spkActive: false, videoLang: null, mainLang: null, secLang: null },
)
const emit = defineEmits<{
  (e: 'select', sent: Sentence): void
  (e: 'lookup', word: string, ev: MouseEvent, context: string): void
  (e: 'action', name: 'explain' | 'fav' | 'note' | 'copy', sentIdx: number): void
  (e: 'editSave', sentIdx: number, text: string): void
  /** 编辑译文行（主/副行是译文时）：lang 是该行语言、text 整句译文（空=撤销人工译文） */
  (e: 'editTranslation', sentIdx: number, lang: SubLang, text: string): void
  /** 讲解选句模式下点击句行（父级切换选中态；普通模式不发） */
  (e: 'pick', sent: Sentence): void
  /** 竖三点菜单开合上报（父级登记暂停租约：打开暂停视频/关闭恢复） */
  (e: 'menuopen', v: boolean): void
}>()

const pickMode = inject(SENT_PICK_MODE_KEY, ref(false))

/** 展示用主行文本：主字幕语言≠视频语言时为该语言整句译文（查词 token 同步按显示文本分词）；
 *  挖空模式强制用原文（遮英文实义词才有意义，主行译文覆盖忽略） */
const displayText = computed(() =>
  props.cloze ? props.sent.text : props.main && props.main.trim() ? props.main : props.sent.text,
)
/** 主行显示文本的语言（#38 日语分词依据）：挖空永远看原文；有译文覆盖时看译文语言 */
const tokenLang = computed<VideoLang | null>(() => {
  if (props.cloze) return props.videoLang
  return props.main && props.main.trim() ? props.mainLang : props.videoLang
})

/* ---------- 挖空模式（P1） ---------- */
/** 本句已揭示 token 序号：组件内存态（列表复用组件，切句重置防串句；刷新重置不持久化） */
const revealed = ref<Set<number>>(new Set())
watch(
  () => props.sent.startIdx,
  () => {
    revealed.value = new Set()
  },
)
function isMaskedTk(tk: WordToken, ti: number): boolean {
  // tk.word 是「可查词」布尔标记，词文本在 tk.text（shouldMask 内部排除标点/数字 token）
  return !!props.cloze && tk.word && !revealed.value.has(ti) && shouldMask(tk.text, props.vocabFreq)
}
function revealTk(ti: number) {
  revealed.value.add(ti)
}

/* ---------- 词块级高亮（P1）：短语原文在句词序列中顺序匹配上色 ----------
 * 匹配不到自然不着色——对字幕编辑/译文覆盖/normalize 漂移免疫；挖空态不上色（遮罩优先）。 */
const chunkLvMap = computed<Map<number, number> | null>(() => {
  const items = props.chunkItems
  if (!items || !items.length || props.cloze) return null
  const toks = tokensOf(displayText.value)
  const wordToks: { ti: number; w: string }[] = []
  toks.forEach((tk, ti) => {
    if (tk.word) wordToks.push({ ti, w: tk.text.toLowerCase() })
  })
  if (!wordToks.length) return null
  const m = new Map<number, number>()
  for (const it of items) {
    const parts = (it.w ?? '').toLowerCase().match(/[a-z][a-z'’-]*/g)
    if (!parts || !parts.length) continue
    for (let s = 0; s <= wordToks.length - parts.length; s++) {
      let ok = true
      for (let k = 0; k < parts.length; k++) {
        if (wordToks[s + k].w !== parts[k]) {
          ok = false
          break
        }
      }
      if (ok) {
        for (let k = 0; k < parts.length; k++) {
          if (!m.has(wordToks[s + k].ti)) m.set(wordToks[s + k].ti, it.lv)
        }
        s += parts.length - 1
        break
      }
    }
  }
  return m.size ? m : null
})
function chunkLvOf(ti: number): number {
  return chunkLvMap.value?.get(ti) ?? 0
}

const noteOpen = ref(true)
const menuOpen = ref(false)
const editing = ref(false)
const editText = ref('')
/** 副行编辑框（双语时与主行同屏编辑：右上角一支笔开两个输入框，各自保存到各自目标） */
const editSecText = ref('')

const timeLabel = computed(() => shortTime(props.sent.s))

watch(
  () => props.note,
  (n) => {
    // 新笔记出现默认展开；笔记清空收起
    noteOpen.value = !!n
  },
)

/** 笔记预览：markdown 渲染后展示（与 AI 讲解同款渲染），限高由样式裁剪 */
const noteHtml = computed(() => renderMd(props.note))

/** 某行的编辑目标：行语言=视频语言 → 原文（cue 改写）；否则 → 该语言译文（i18n 覆盖） */
function lineTarget(which: 'main' | 'sec'): { kind: 'orig' } | { kind: 'i18n'; lang: SubLang } {
  const vl = props.videoLang
  if (which === 'main') {
    // #38：ja/ko 是原文语言标记（必然 === videoLang 走 orig），译文目标档只有 zh/en，此处收窄
    if (props.mainLang && vl && props.mainLang !== vl) {
      return { kind: 'i18n', lang: props.mainLang as SubLang }
    }
    return { kind: 'orig' }
  }
  return props.secLang && vl && props.secLang !== vl ? { kind: 'i18n', lang: props.secLang } : { kind: 'orig' }
}
/** 编辑器行标签（主行/副行 + 原文/中文译文/英文译文） */
function lineLabelText(which: 'main' | 'sec'): string {
  const tg = lineTarget(which)
  const lang = tg.kind === 'orig' ? tr('player.ff8195a9') : tg.lang === 'zh' ? tr('player.9b3c28de') : tr('player.bcd782ba')
  return `${which === 'main' ? tr('player.9d84cd71') : tr('player.9182223b')} · ${lang}`
}

function startEdit() {
  // 编辑初始文本用「未挖空」的正常显示文本（挖空态只影响渲染遮罩，编辑目标判定不变）
  editText.value = props.main && props.main.trim() ? props.main : props.sent.text
  editSecText.value = props.cloze ? '' : props.sec
  editing.value = true
}
function saveEdit() {
  editing.value = false
  // 主行：与显示文本比较，变化才提交（原文行=editSave 改 cue；译文行=editTranslation 写 i18n，换行折叠、清空=撤销人工译文）
  if (editText.value.trim() !== displayText.value.trim()) {
    const tg = lineTarget('main')
    if (tg.kind === 'orig') emit('editSave', props.sent.startIdx, editText.value)
    else emit('editTranslation', props.sent.startIdx, tg.lang, editText.value.replace(/\s*\n\s*/g, ' ').trim())
  }
  // 副行（双语时显示）：同样按语言判定提交
  if (props.sec && editSecText.value.trim() !== props.sec.trim()) {
    const tg = lineTarget('sec')
    if (tg.kind === 'orig') emit('editSave', props.sent.startIdx, editSecText.value)
    else emit('editTranslation', props.sent.startIdx, tg.lang, editSecText.value.replace(/\s*\n\s*/g, ' ').trim())
  }
}

/* 分词缓存（与 TranscriptPane 同策略，行组件内按句缓存）；#38 日语按语言分别缓存 */
const tokenCache = new Map<string, WordToken[]>()
function tokensOf(text: string): WordToken[] {
  const lang = tokenLang.value
  const key = (lang ?? '') + '|' + text
  let toks = tokenCache.get(key)
  if (!toks) {
    toks = splitWords(text, lang)
    if (tokenCache.size > 2000) tokenCache.clear()
    tokenCache.set(key, toks)
  }
  return toks
}
function canLookup(t: string): boolean {
  return isLookupable(t, tokenLang.value)
}

/** 拖选文字后松手会派发 click（mousedown 时选区未建立、mouseup 时非空）——有非空选区时不跳句/查词防误触发；
 *  下一次普通点击 mousedown 先收起选区，行为恢复（Player.onSelect 同款守卫兜另一侧） */
function hasTextSelection() {
  return (window.getSelection()?.toString().length ?? 0) > 0
}

/** 讲解选句模式下句行/词点击 = 切换选中（inject 读取不参与渲染，模式切换零行重渲） */
function onBodyClick() {
  if (hasTextSelection()) return
  if (pickMode.value) {
    emit('pick', props.sent)
    return
  }
  emit('select', props.sent)
}
function onTokenClick(tk: WordToken, ev: MouseEvent) {
  if (hasTextSelection()) return
  if (pickMode.value) {
    emit('pick', props.sent)
    return
  }
  if (canLookup(tk.text)) emit('lookup', tk.text, ev, props.sent.text)
  else emit('select', props.sent)
}
</script>

<template>
  <div class="sent-row" :class="{ active, fav, dark, 'menu-open': menuOpen, editing }" :data-idx="sent.startIdx">
    <div class="row-main">
      <SentMenu
        auto-close
        up
        :dark="dark"
        :fav="fav"
        @open="(v) => { menuOpen = v; emit('menuopen', v) }"
        @action="(n) => emit('action', n, props.sent.startIdx)"
      />

      <div class="sent-body" @click.stop="onBodyClick">
        <div class="sent-meta">
          <span class="sent-no">{{ number }}</span>
          <span class="sent-time">{{ timeLabel }}</span>
          <span
            v-if="spkActive && sent.spk !== undefined"
            class="spk-badge"
            :style="{ background: speakerColor(sent.spk).bg, color: speakerColor(sent.spk).fg }"
            :title="$t('player.2279fd45') + speakerLabel(sent.spk)"
          >{{ speakerLabel(sent.spk) }}</span>
          <el-icon v-if="fav" class="fav-star" :size="12" :title="$t('player.346b1ea7')"><StarFilled /></el-icon>
        </div>
        <div v-if="editing" class="sent-edit" @click.stop>
          <template v-if="sec">
            <div class="sent-edit-label">{{ lineLabelText('main') }}</div>
            <textarea v-model="editText" rows="2" @keydown.enter.ctrl.prevent="saveEdit" @keydown.esc="editing = false" />
            <div class="sent-edit-label">{{ lineLabelText('sec') }}</div>
            <textarea v-model="editSecText" rows="2" @keydown.enter.ctrl.prevent="saveEdit" @keydown.esc="editing = false" />
          </template>
          <textarea v-else v-model="editText" rows="2" @keydown.enter.ctrl.prevent="saveEdit" @keydown.esc="editing = false" />
          <div class="sent-edit-bar">
            <span class="edit-hint">{{ sec ? $t('player.8dadfbc8') : $t('player.5e4a37f2') }}</span>
            <el-button size="small" text @click="editing = false">{{ $t('player.e2700635') }}</el-button>
            <el-button size="small" type="primary" @click="saveEdit">
              <el-icon style="margin-right: 2px"><Check /></el-icon>{{ $t('player.4c092f5a') }}
            </el-button>
          </div>
        </div>
        <div v-else class="sent-text">
          <template v-for="(tk, ti) in tokensOf(displayText)" :key="ti">
            <!-- 挖空遮罩（P1）：文字透明+底色色块（宽度自然保留），点击揭示 -->
            <span
              v-if="isMaskedTk(tk, ti)"
              class="cloze-mask"
              :title="$t('player.f1b93529')"
              @click.stop="revealTk(ti)"
            >{{ tk.text }}</span>
            <span
              v-else
              :class="{
                'w-token': canLookup(tk.text),
                'chunk-1': chunkLvOf(ti) === 1,
                'chunk-2': chunkLvOf(ti) === 2,
                'chunk-3': chunkLvOf(ti) === 3,
              }"
              @click.stop="onTokenClick(tk, $event)"
            >{{ tk.text }}</span>
          </template>
        </div>
        <!-- 整句 IPA（设置→学习模式开启）：逐词音标行（缺词省略不硬拼），主行下、译文行上 -->
        <div v-if="ipa" class="sent-ipa">{{ ipa }}</div>
        <!-- 副字幕行（双语字幕同步）：主字幕下、笔记预览上；挖空模式隐藏（防看译文抄答案） -->
        <div v-if="sec && !cloze" class="sent-sec">{{ sec }}</div>
        <!-- 编辑笔（右上角唯一）：双语时点开主/副行同屏编辑，原文行改 cue、译文行写人工译文 -->
        <button v-if="!editing" class="edit-btn" :title="$t('player.59abc55d')" @click.stop="startEdit">
          <el-icon :size="13"><EditPen /></el-icon>
        </button>
        <!-- 讲解选句勾：常挂 DOM，由容器 .pick-mode 类 + picked 状态控显 -->
        <span v-if="!editing" class="pick-check" :class="{ picked }" :title="$t('player.abf6c9e0')">
          <el-icon :size="14"><Check /></el-icon>
        </span>
      </div>
    </div>

    <!-- 笔记指示（句子文本下方）：默认展开部分笔记，× 收起回对话气泡图标 -->
    <div v-if="note" class="note-line">
      <template v-if="!noteOpen">
        <button class="note-chip" :title="$t('player.3cd3bc5d')" @click.stop="noteOpen = true">
          <el-icon :size="13"><ChatDotRound /></el-icon>
        </button>
      </template>
      <template v-else>
        <button class="note-close" :title="$t('player.24c7a24a')" @click.stop="noteOpen = false">
          <el-icon :size="12"><Close /></el-icon>
        </button>
        <div class="note-part" :title="$t('player.7c4db9f5')" @click.stop="emit('action', 'note', props.sent.startIdx)">
          <div class="note-md" v-html="noteHtml" />
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.sent-row {
  padding: 6px 10px 6px 6px;
  border-radius: 8px;
  border-left: 2px solid transparent;
  cursor: default;
}
/* 菜单/编辑器展开的行：去掉 content-visibility 的 paint 裁剪（否则溢出内容被切）并提到最上层（显式类替代 :has()） */
.sent-row.menu-open,
.sent-row.editing {
  content-visibility: visible;
  position: relative;
  z-index: 40;
}
.sent-row:hover {
  background: var(--v2n-panel-2, #f5f7fa);
}
.sent-row.active {
  background: rgba(91, 140, 255, 0.14);
  border-left-color: var(--v2n-accent, #3b82f6);
}
.row-main {
  display: flex;
  align-items: flex-start;
  gap: 4px;
}
.menu-anchor {
  padding-top: 2px;
}
.sent-body {
  flex: 1;
  min-width: 0;
  position: relative;
}
.sent-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11px;
  color: var(--v2n-text-dim, #909399);
  font-variant-numeric: tabular-nums;
  line-height: 1.4;
}
.sent-no {
  color: var(--v2n-accent, #3b82f6);
  font-weight: 600;
  opacity: 0.8;
}
.fav-star {
  color: #f59e0b;
}
/* 说话人徽标（说话人分离转写）：句号/时间后的小色块，颜色按编号确定性映射 */
.spk-badge {
  font-size: 10px;
  line-height: 1;
  padding: 2px 5px;
  border-radius: 6px;
  font-weight: 600;
  flex-shrink: 0;
}
.sent-text {
  font-size: calc(13.5px * var(--tx-text-scale, 1));
  line-height: 1.55;
  color: var(--v2n-text, #303133);
  word-break: break-word;
  cursor: pointer;
}
.sent-row.active .sent-text {
  color: var(--v2n-accent, #3b82f6);
  font-weight: 600;
}
/* 副字幕行（双语字幕同步）：主字幕下方，字号略小、亮度略暗 */
.sent-sec {
  font-size: calc(12.5px * var(--tx-text-scale, 1));
  line-height: 1.45;
  color: var(--v2n-text-dim, #909399);
  margin-top: 1px;
  word-break: break-word;
}
/* 整句 IPA（P1）：等宽小字音标行，主行与译文行之间 */
.sent-ipa {
  font-family: ui-monospace, Consolas, 'Segoe UI', monospace;
  font-size: 12px;
  line-height: 1.5;
  color: var(--v2n-accent, #5b8cff);
  opacity: 0.85;
  margin-top: 2px;
  word-break: break-word;
  user-select: text;
}
/* 挖空遮罩（P1）：文字透明+底色色块（宽度自然保留），点击揭示 */
.cloze-mask {
  background: rgba(91, 140, 255, 0.32);
  color: transparent;
  border-radius: 4px;
  cursor: pointer;
  text-shadow: none;
  user-select: none;
  transition: background 0.12s;
}
.cloze-mask:hover {
  background: rgba(91, 140, 255, 0.5);
}
.sent-row.dark .cloze-mask {
  background: rgba(126, 166, 255, 0.35);
}
.sent-row.dark .cloze-mask:hover {
  background: rgba(126, 166, 255, 0.55);
}
/* 词块级高亮（P1）：按短语级别分色（底色淡色+圆角），与查词 hover 底色叠加可读 */
.chunk-1 {
  background: rgba(91, 140, 255, 0.16);
  border-radius: 4px;
}
.chunk-2 {
  background: rgba(103, 194, 58, 0.2);
  border-radius: 4px;
}
.chunk-3 {
  background: rgba(230, 90, 90, 0.2);
  border-radius: 4px;
}
.sent-row.dark .chunk-1 {
  background: rgba(126, 166, 255, 0.18);
}
.sent-row.dark .chunk-2 {
  background: rgba(130, 200, 90, 0.2);
}
.sent-row.dark .chunk-3 {
  background: rgba(235, 110, 110, 0.22);
}
.sent-row.active .sent-sec {
  color: var(--v2n-text-dim, #909399);
  font-weight: 400;
}
/* ---------- 笔记指示（句下，默认展开） ---------- */
.note-line {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 3px 0 0 22px;
}
.note-chip {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  background: rgba(91, 140, 255, 0.14);
  color: var(--v2n-accent, #3b82f6);
  border-radius: 7px;
  padding: 3px 5px;
  cursor: pointer;
  line-height: 1;
}
.note-chip:hover {
  background: rgba(91, 140, 255, 0.28);
}
.note-close {
  border: none;
  background: none;
  color: var(--v2n-text-dim, #909399);
  cursor: pointer;
  padding: 2px;
  border-radius: 4px;
  display: inline-flex;
  flex-shrink: 0;
}
.note-close:hover {
  color: var(--el-color-danger, #f56c6c);
  background: var(--v2n-panel-2, #f5f7fa);
}
.note-part {
  font-size: 12px;
  line-height: 1.5;
  color: var(--v2n-text-dim, #909399);
  background: var(--v2n-panel-2, #f5f7fa);
  border-radius: 6px;
  padding: 3px 8px;
  cursor: pointer;
  max-width: calc(100% - 30px);
}
.note-part:hover {
  color: var(--v2n-accent, #3b82f6);
}
/* markdown 渲染内容限高 1 行，超出末尾省略号（-webkit-line-clamp 兼容块级子元素） */
.note-md {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 1;
  overflow: hidden;
}
/* markdown 渲染内容的紧凑排版（v-html 子元素需 :deep） */
.note-part :deep(p) {
  margin: 0;
}
.note-part :deep(ul),
.note-part :deep(ol) {
  margin: 0;
  padding-left: 16px;
}
.note-part :deep(h1),
.note-part :deep(h2),
.note-part :deep(h3),
.note-part :deep(h4) {
  font-size: 12px;
  font-weight: 600;
  color: inherit;
  margin: 2px 0 0;
}
.note-part :deep(blockquote) {
  margin: 2px 0;
  padding: 0 6px;
  border-left: 2px solid var(--v2n-accent, #3b82f6);
}
.note-part :deep(code) {
  background: rgba(0, 0, 0, 0.06);
  border-radius: 3px;
  padding: 0 4px;
  font-size: 11px;
}
.note-part :deep(pre) {
  margin: 2px 0;
  padding: 4px 6px;
  border-radius: 4px;
  background: rgba(0, 0, 0, 0.06);
  overflow: hidden;
}
.note-part :deep(pre code) {
  background: none;
  padding: 0;
}
.note-part :deep(a) {
  color: var(--v2n-accent, #3b82f6);
  text-decoration: none;
  pointer-events: none; /* 气泡点击统一进笔记页，避免链接跳走 */
}
.note-part :deep(img) {
  max-width: 100%;
}
.note-part :deep(hr) {
  border: none;
  border-top: 1px solid var(--v2n-border, #e4e7ed);
  margin: 3px 0;
}
/* ---------- 编辑 ---------- */
.edit-btn {
  position: absolute;
  right: 0;
  top: -2px;
  border: none;
  background: var(--v2n-panel, #fff);
  color: var(--v2n-text-dim, #909399);
  cursor: pointer;
  padding: 3px;
  border-radius: 6px;
  display: none;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.12);
}
/* 双语编辑器的行标签（主行/副行 · 原文/译文） */
/* 编辑笔显隐由列表容器 .edit-mode 类驱动（editMode 变化不触发本组件重渲） */
.edit-mode .sent-body:hover .edit-btn {
  display: inline-flex;
}
/* 触屏无 hover：编辑模式下编辑笔常显，否则编辑入口不可发现 */
@media (hover: none), (pointer: coarse) {
  .edit-mode .edit-btn {
    display: inline-flex;
  }
}
/* 讲解选句勾：容器 .pick-mode 类控显（模式切换零行重渲），只显示对勾图案（无底色） */
.pick-check {
  display: none;
  position: absolute;
  right: 6px;
  top: 3px;
  color: var(--v2n-accent, #3b82f6);
  pointer-events: none;
  line-height: 1;
}
.pick-mode .pick-check.picked {
  display: inline-flex;
}
.edit-btn:hover {
  color: var(--v2n-accent, #3b82f6);
}
/* 双语编辑器的行标签（主行/副行 · 原文/译文） */
.sent-edit-label {
  font-size: 11px;
  color: var(--v2n-muted, #8b93a5);
  margin: 4px 0 2px;
}
.sent-edit textarea {
  width: 100%;
  box-sizing: border-box;
  font: inherit;
  font-size: 13px;
  line-height: 1.5;
  padding: 6px 8px;
  border-radius: 6px;
  border: 1px solid var(--v2n-accent, #3b82f6);
  background: var(--v2n-panel, #fff);
  color: var(--v2n-text, #303133);
  resize: vertical;
}
.sent-edit-bar {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
  margin-top: 4px;
}
.edit-hint {
  flex: 1;
  font-size: 11px;
  color: var(--v2n-text-dim, #909399);
}
/* ---------- 可查词单词 ---------- */
.w-token {
  cursor: pointer;
  border-radius: 2px;
  transition: background 0.12s;
}
.w-token:hover {
  background: rgba(91, 140, 255, 0.25);
  color: var(--v2n-accent, #3b82f6);
}
/* ---------- 深色主题（全屏视频面板内） ---------- */
.sent-row.dark:hover {
  background: rgba(255, 255, 255, 0.08);
}
.sent-row.dark.active {
  background: rgba(91, 140, 255, 0.25);
}
.sent-row.dark .sent-text {
  color: #e6e9f2;
}
.sent-row.dark.active .sent-text {
  color: #7ea6ff;
}
.sent-row.dark .sent-meta {
  color: #8b93a5;
}
.sent-row.dark .sent-sec {
  color: #9aa3b5;
}
.sent-row.dark .note-chip {
  background: rgba(126, 166, 255, 0.22);
  color: #7ea6ff;
}
.sent-row.dark .note-part {
  color: #b6bcc9;
  background: rgba(255, 255, 255, 0.08);
}
.sent-row.dark .note-part:hover {
  color: #7ea6ff;
}
.sent-row.dark .note-part :deep(code),
.sent-row.dark .note-part :deep(pre) {
  background: rgba(255, 255, 255, 0.1);
}
.sent-row.dark .note-close {
  color: #8b93a5;
}
.sent-row.dark .note-close:hover {
  color: #ff7d7d;
  background: rgba(255, 255, 255, 0.08);
}
.sent-row.dark .sent-edit textarea {
  background: #1d2130;
  color: #e6e9f2;
  border-color: #7ea6ff;
}
.sent-row.dark .edit-btn {
  background: #23273a;
  color: #9aa3b5;
}
</style>
