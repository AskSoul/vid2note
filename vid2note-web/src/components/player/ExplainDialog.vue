<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { ChatDotRound, Promotion, Search } from '@element-plus/icons-vue'
import { explainSentence, saveSentNote, type ExplainTurn } from '@/api/learn'
import type { Sentence } from '@/utils/transcript'
import { shortTime } from '@/utils/format'
import { useProgressiveList } from '@/composables/useProgressiveList'
import { useDialogResize } from '@/composables/useDialogResize'
import DialogMaxBtn from './DialogMaxBtn.vue'
import DialogResizeHandles from './DialogResizeHandles.vue'
import AiTextIcon from './AiTextIcon.vue'
import { marked } from 'marked'
import { escapeSingleTildes } from '@/utils/markdown'

/**
 * AI 讲解对话框：
 * - 选择阶段：勾选一/多句字幕（可搜索过滤、全选当次过滤结果/清空），句菜单进入时预选触发句；
 * - 讲解阶段：对话式（问题靠右、AI 回答靠左的聊天气泡，输入框在底部；选中句子收成一行上下文，可展开/重新选择）；
 *   每条 AI 回复下方自带「保存为笔记」（只存这一条问答，已有笔记追加）；
 * - 保存为笔记：写入所有已选句子的笔记（已有笔记追加在末尾；同样内容不重复写入）。
 * 底部按钮条只在选择阶段出现（开始讲解）——关闭统一走右上角 ✕，不再放重复的关闭按钮；
 * 右上角 ✕ 左侧的「全屏 / 还原」按钮（DialogMaxBtn 共享组件）：对话框铺满整屏，
 * 句列表 / 问答区撑满剩余高度（各自内滚动），关闭后下次打开恢复窗口态。
 */
const props = withDefaults(
  defineProps<{
    taskId: number
    /** 全部句子（供选择，序号按数组顺序） */
    sentences: Sentence[]
    /** 初始选中句 startIdx（句菜单进入时预选触发句） */
    initial?: number[]
    /** 打开即自动开讲（句菜单进入） */
    autostart?: boolean
    /** 各句现有笔记（保存为笔记时合并） */
    notes?: Map<number, string>
    /** 弹窗挂载目标（全屏视频面板内显示用——body 下弹窗在 fullscreen top layer 外不可见、网页全屏时被面板盖住），空 = body */
    teleportTo?: HTMLElement | null
  }>(),
  { initial: () => [], autostart: false },
)
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'saved', sentIdx: number, content: string): void
}>()
const model = defineModel<boolean>({ default: false })

interface Turn extends ExplainTurn {
  a: string
  failed?: boolean
}

const phase = ref<'select' | 'chat'>('select')
/** 全屏模式（对话框铺满整屏），每次打开重置回窗口态 */
const fullPage = ref(false)
/** 拖边缘/四角调整宽高（#22②）：与全屏态互斥——进全屏清自定尺寸、还原回记忆/默认尺寸 */
const dlgEl = ref()
const rz = useDialogResize('explain')
watch(fullPage, (v) => (v ? rz.clear() : rz.apply()))
/** 对话里选中句子上文是否展开（默认收起成一行，点一下看全） */
const ctxOpen = ref(false)
const selected = ref<Set<number>>(new Set())
const query = ref('')
const turns = ref<Turn[]>([])
const input = ref('')
const loading = ref(false)
/** 正在保存为笔记的那条回复下标（-1 = 空闲） */
const savingIdx = ref(-1)
const bodyEl = ref<HTMLElement>()

const filteredSents = computed(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return props.sentences
  return props.sentences.filter((s) => s.text.toLowerCase().includes(q))
})
/** 已选句（按视频顺序展示） */
const selSents = computed(() => props.sentences.filter((s) => selected.value.has(s.startIdx)))

/** 选择列表渐进渲染（长视频 1700+ 行一次性挂载会卡） */
const { limit: selLimit } = useProgressiveList(computed(() => (model.value && phase.value === 'select') ? props.sentences.length : 0))

function noOf(startIdx: number): number {
  const i = props.sentences.findIndex((s) => s.startIdx === startIdx)
  return i + 1
}

function toggle(startIdx: number) {
  const next = new Set(selected.value)
  if (next.has(startIdx)) next.delete(startIdx)
  else next.add(startIdx)
  selected.value = next
}
function selectAllFiltered() {
  const next = new Set(selected.value)
  filteredSents.value.forEach((s) => next.add(s.startIdx))
  selected.value = next
}
function clearSel() {
  selected.value = new Set()
}

/** 开始讲解：进入讲解阶段并自动开讲 */
function start() {
  if (!selected.value.size) return
  phase.value = 'chat'
  turns.value = []
  input.value = ''
  void ask('')
}

// immediate：v-if+v-model 同时挂载时首开不触发 watch，需初始化选择并按需自动开讲
watch(
  model,
  (v) => {
    if (v) {
      selected.value = new Set(props.initial ?? [])
      turns.value = []
      input.value = ''
      query.value = ''
      fullPage.value = false
      void nextTick(() => rz.attach(dlgEl.value)) // 打开挂载（记忆开关开=应用记忆尺寸，关=默认尺寸）
      if (props.autostart && selected.value.size) {
        phase.value = 'chat'
        void ask('')
      } else {
        phase.value = 'select'
      }
    } else {
      // 请求在途中关闭再打开：复位 loading（旧请求的写入按轮次归属判，见 ask 的 finally）
      loading.value = false
    }
  },
  { immediate: true },
)

async function ask(preset: string) {
  const q = (preset || input.value).trim()
  if (loading.value) return
  loading.value = true
  input.value = ''
  const turn: Turn = { q: q || (selected.value.size > 1 ? tr('player.528be3e5') : tr('player.da994911')), a: '' }
  turns.value.push(turn)
  scrollBottom()
  try {
    const history = turns.value.slice(0, -1).map((t) => ({ q: t.q, a: t.a }))
    const answer = await explainSentence(props.taskId, {
      sentences: selSents.value.map((s) => s.text),
      question: q || undefined,
      history,
    })
    turn.a = answer
  } catch (e) {
    turn.a = tr('player.b5bff6a7', [humanizeExplainError(e)])
    turn.failed = true
    turn.failed = true
  } finally {
    // 该轮已不属于当前会话（关窗被清空）时不抢 loading：新会话的请求可能正在途中
    if (turns.value.includes(turn)) loading.value = false
    scrollBottom()
  }
}

function scrollBottom() {
  void nextTick(() => {
    bodyEl.value?.scrollTo({ top: bodyEl.value.scrollHeight, behavior: 'smooth' })
  })
}

/**
 * 讲解错误人性化：额度/限流类（429/AccountQuota）解析出重置时间给明确指引，其余原文截断展示
 */
function humanizeExplainError(e: unknown): string {
  const raw = e instanceof Error ? e.message : String(e)
  if (/429|quota|AccountQuota/i.test(raw)) {
    const m = raw.match(/reset at ([^"]+?)\s*(?:We recommend|Request id|\.)/i)
    const when = m ? tr('player.0b3bcecc', [m[1].trim()]) : tr('player.cb3fdd4b')
    return tr('player.acf8a16b', [when]) +
      tr('player.fe09f73d')
  }
  const clean = raw.replace(/\s+/g, ' ').trim()
  return clean.length > 200 ? clean.slice(0, 200) + '…' : clean
}

function md(s: string): string {
  return marked.parse(escapeSingleTildes(s), { async: false }) as string
}

/** 是否可保存：有正文且不是失败提示 */
function saveable(t: Turn): boolean {
  return !!t.a && !t.failed
}

/**
 * 把某一条问答保存为笔记：写入所有已选句子的笔记（已有笔记追加）。
 * 已经含这段内容（同一条重复点）的句子跳过，避免重复堆叠。
 */
async function saveTurn(i: number) {
  const t = turns.value[i]
  if (!t || !saveable(t) || savingIdx.value >= 0 || !selected.value.size) return
  // trim：模型回答常以换行结尾，服务端落库会 trim，比较/写入都用同一份归一内容
  const content = tr('player.271bb783', [t.q, t.a]).trim()
  savingIdx.value = i
  try {
    let saved = 0
    let skipped = 0
    for (const s of selSents.value) {
      const existing = (props.notes?.get(s.startIdx) ?? '').trim()
      if (existing.includes(content)) {
        skipped++
        continue
      }
      const merged = existing ? `${existing}\n\n${content}` : content
      await saveSentNote(props.taskId, s.startIdx, merged)
      emit('saved', s.startIdx, merged)
      saved++
    }
    if (saved) ElMessage.success(tr('player.0b612666', [saved, skipped ? tr('player.0aba79f7', [skipped]) : '']))
    else ElMessage.info(tr('player.0f64928b'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.04a52eca'))
  } finally {
    savingIdx.value = -1
  }
}
</script>

<template>
  <Teleport :to="teleportTo ?? 'body'">
    <el-dialog
      :persistent="false"
      ref="dlgEl"
      v-model="model"
      :title="phase === 'select' ? $t('player.1256b574') : $t('player.5a64b1e3')"
      :width="fullPage ? '100%' : '640px'"
      :fullscreen="fullPage"
      :top="fullPage ? '0' : '6vh'"
      class="explain-dialog"
    >
    <!-- 右上角关闭 ✕ 左边：全屏 / 还原（窗口最大化式），标题保持与默认标题同款排版 -->
    <template #header>
      <span class="el-dialog__title" role="heading" aria-level="2">
        {{ phase === 'select' ? $t('player.1256b574') : $t('player.5a64b1e3') }}
      </span>
      <DialogMaxBtn :full="fullPage" @toggle="fullPage = !fullPage" />
    </template>
    <!-- 拖边缘/四角调整宽高（#22②）：全屏态不渲染（互斥） -->
    <DialogResizeHandles v-if="model && !fullPage" @start="rz.start" />
    <!-- 选择阶段：勾选一/多句字幕 -->
    <template v-if="phase === 'select'">
      <div class="ex-sel-head">
        <el-input v-model="query" :prefix-icon="Search" clearable :placeholder="$t('player.28d5038d')" />
        <el-button size="small" @click="selectAllFiltered">{{ $t('player.3969acc3') }}</el-button>
        <el-button size="small" :disabled="!selected.size" @click="clearSel">{{ $t('player.0b93ad2e') }}</el-button>
        <span class="ex-sel-cnt" :class="{ on: selected.size }">{{ $t('player.680bfb22') }} {{ selected.size }} {{ $t('player.cb8b3f28') }}</span>
      </div>
      <div class="ex-sel-list">
        <label
          v-for="s in filteredSents.slice(0, selLimit)"
          :key="s.startIdx"
          class="ex-sel-row"
          :class="{ on: selected.has(s.startIdx) }"
        >
          <input type="checkbox" :checked="selected.has(s.startIdx)" @change="toggle(s.startIdx)" />
          <span class="ex-sel-no">{{ noOf(s.startIdx) }}</span>
          <span class="ex-sel-time">{{ shortTime(s.s) }}</span>
          <span class="ex-sel-text">{{ s.text }}</span>
        </label>
        <div v-if="!filteredSents.length" class="ex-empty">{{ $t('player.d65bd226') }}</div>
      </div>
    </template>

    <!-- 讲解阶段：对话式（上下文一行可展开 + 右我 / 左 AI 气泡 + 底部输入框；每条 AI 回复下自带「保存为笔记」） -->
    <template v-else>
      <div class="ex-ctx">
        <button
          class="ex-ctx-main"
          :title="ctxOpen ? $t('player.d764b50d') : $t('player.52381f3b')"
          @click="ctxOpen = !ctxOpen"
        >
          <span class="ex-ctx-label">{{ $t('player.680bfb22') }} {{ selected.size }} {{ $t('player.cb8b3f28') }}</span>
          <span class="ex-ctx-preview">{{ selSents.map((s) => s.text).join(' ｜ ') }}</span>
          <span class="ex-ctx-caret" :class="{ open: ctxOpen }">▾</span>
        </button>
        <button class="ex-resel" @click="phase = 'select'">{{ $t('player.0c6a56e4') }}</button>
      </div>
      <div v-if="ctxOpen" class="ex-ctx-list">
        <div v-for="s in selSents" :key="s.startIdx" class="ex-quote-line">
          <b>{{ noOf(s.startIdx) }}</b>{{ shortTime(s.s) }}　{{ s.text }}
        </div>
      </div>
      <div ref="bodyEl" class="ex-body">
        <div v-for="(t, i) in turns" :key="i" class="ex-turn">
          <div class="ex-row me">
            <div class="ex-bubble">{{ t.q }}</div>
            <span class="ex-ava me">{{ $t('player.a60ba692') }}</span>
          </div>
          <div class="ex-row ai">
            <span class="ex-ava ai"><AiTextIcon size="22px" /></span>
            <div class="ex-ai-col">
              <div v-if="t.a" class="ex-bubble md-body" v-html="md(t.a)" />
              <div v-else class="ex-bubble ex-loading">{{ $t('player.b4ae0227') }}</div>
              <div v-if="saveable(t)" class="ex-acts">
                <button
                  class="ex-save-note"
                  :disabled="savingIdx >= 0"
                  :title="$t('player.0f18e3d6', [selected.size])"
                  @click="saveTurn(i)"
                >
                  <el-icon :size="13"><ChatDotRound /></el-icon>
                  {{ savingIdx === i ? $t('player.18d241c0') : $t('player.e3a03502') }}
                </button>
              </div>
            </div>
          </div>
        </div>
        <div v-if="!turns.length" class="ex-empty">{{ $t('player.19d76533') }}</div>
      </div>
      <div class="ex-composer">
        <el-input
          v-model="input"
          type="textarea"
          :rows="2"
          resize="none"
          :placeholder="$t('player.6c2e3125')"
          @keydown.enter.exact.prevent="ask('')"
        />
        <el-button class="ex-send" type="primary" :icon="Promotion" :loading="loading" @click="ask('')">{{ $t('player.6e3a4c75') }}</el-button>
      </div>
    </template>

    <!-- 底部按钮条只在选择阶段出现（开始讲解）；关闭统一走右上角 ✕，不再放重复的关闭按钮。
         v-if 挂在 slot 本身上：讲解阶段整个 footer 插槽不提供，Element Plus 也不会渲染空 footer 条 -->
    <template v-if="phase === 'select'" #footer>
      <div class="ex-footer">
        <span class="ex-hint">{{ $t('player.10f006db') }}</span>
        <el-button type="primary" :disabled="!selected.size" @click="start">{{ $t('player.1b808ba2') }}</el-button>
      </div>
    </template>
  </el-dialog>
  </Teleport>
</template>

<style scoped>
/* ---------- 选择阶段 ---------- */
.ex-sel-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}
.ex-sel-head .el-input {
  flex: 1;
}
.ex-sel-cnt {
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
  flex-shrink: 0;
  min-width: 56px;
  text-align: right;
}
.ex-sel-cnt.on {
  color: var(--v2n-accent, #3b82f6);
  font-weight: 600;
}
.ex-sel-list {
  height: 46vh;
  overflow-y: auto;
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 8px;
  padding: 4px;
}
.ex-sel-row {
  content-visibility: auto;
  contain-intrinsic-size: auto 34px;
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 6px 8px;
  border-radius: 6px;
  cursor: pointer;
  font-size: 13px;
  line-height: 1.55;
}
.ex-sel-row:hover {
  background: var(--v2n-panel-2, #f5f7fa);
}
.ex-sel-row.on {
  background: rgba(91, 140, 255, 0.12);
}
.ex-sel-row input {
  margin-top: 3px;
  flex-shrink: 0;
}
.ex-sel-no {
  color: var(--v2n-accent, #3b82f6);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
  min-width: 20px;
}
.ex-sel-time {
  color: var(--v2n-text-dim, #909399);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
  font-size: 12px;
  margin-top: 1px;
}
.ex-sel-text {
  color: var(--v2n-text, #303133);
  word-break: break-word;
}
/* ---------- 讲解阶段（对话式） ---------- */
/* 上下文：已选句子收成一行（点开可看全），右侧「重新选择」 */
.ex-ctx {
  display: flex;
  align-items: center;
  gap: 4px;
  background: var(--v2n-panel-2, #f5f7fa);
  border-radius: 8px;
  padding-right: 8px;
  margin-bottom: 10px;
}
.ex-ctx-main {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 6px;
  border: none;
  background: none;
  padding: 7px 10px;
  cursor: pointer;
  font-family: inherit;
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
  text-align: left;
}
.ex-ctx-label {
  flex-shrink: 0;
  font-weight: 600;
  color: var(--v2n-accent, #3b82f6);
}
.ex-ctx-preview {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ex-ctx-caret {
  flex-shrink: 0;
  font-size: 10px;
  display: inline-block;
  transition: transform 0.15s;
}
.ex-ctx-caret.open {
  transform: rotate(180deg);
}
.ex-ctx-list {
  max-height: 130px;
  overflow-y: auto;
  background: var(--v2n-panel-2, #f5f7fa);
  border-radius: 8px;
  padding: 8px 12px;
  margin: -4px 0 10px;
}
.ex-resel {
  flex-shrink: 0;
  border: none;
  background: none;
  color: var(--v2n-accent, #3b82f6);
  cursor: pointer;
  font-size: 12px;
  padding: 0;
  font-family: inherit;
}
.ex-resel:hover {
  text-decoration: underline;
}
.ex-quote-line {
  font-size: 13px;
  line-height: 1.6;
  color: var(--v2n-text, #303133);
  word-break: break-word;
}
.ex-quote-line b {
  color: var(--v2n-accent, #3b82f6);
  margin-right: 6px;
  font-variant-numeric: tabular-nums;
}
/* 消息行：我靠右 / AI 靠左 */
.ex-body {
  height: 320px;
  overflow-y: auto;
  padding: 4px 2px;
}
.ex-turn {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.ex-turn + .ex-turn {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px dashed var(--v2n-border, #e4e7ed);
}
.ex-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
}
.ex-row.me {
  justify-content: flex-end;
}
.ex-ava {
  width: 26px;
  height: 26px;
  flex-shrink: 0;
  margin-top: 2px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  font-size: 12px;
  line-height: 1;
}
.ex-ava.me {
  background: var(--v2n-panel-2, #f5f7fa);
  border: 1px solid var(--v2n-border, #e4e7ed);
  color: var(--v2n-text-dim, #909399);
}
.ex-ava.ai {
  color: var(--v2n-accent, #3b82f6);
}
.ex-bubble {
  max-width: 78%;
  padding: 8px 12px;
  font-size: 13.5px;
  line-height: 1.7;
  color: var(--v2n-text, #303133);
  background: var(--v2n-panel-2, #f5f7fa);
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 12px 12px 12px 3px;
  word-break: break-word;
}
.ex-row.me .ex-bubble {
  background: var(--v2n-accent, #3b82f6);
  border-color: var(--v2n-accent, #3b82f6);
  color: #fff;
  border-radius: 12px 12px 3px 12px;
}
/* AI 回复列：气泡 + 气泡下方动作条 */
.ex-ai-col {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  min-width: 0;
  max-width: 78%;
}
.ex-ai-col .ex-bubble {
  max-width: 100%;
}
.ex-acts {
  display: flex;
  align-items: center;
  gap: 10px;
}
.ex-save-note {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 1px solid var(--v2n-border, #e4e7ed);
  background: none;
  color: var(--v2n-text-dim, #909399);
  border-radius: 14px;
  padding: 3px 10px;
  font-size: 12px;
  font-family: inherit;
  cursor: pointer;
  transition: color 0.15s, border-color 0.15s, background 0.15s;
}
.ex-save-note:hover:not(:disabled) {
  color: var(--v2n-accent, #3b82f6);
  border-color: var(--v2n-accent, #3b82f6);
  background: rgba(91, 140, 255, 0.08);
}
.ex-save-note:disabled {
  opacity: 0.55;
  cursor: default;
}
.ex-loading {
  color: var(--v2n-text-dim, #909399);
}
.ex-empty {
  color: var(--v2n-text-dim, #909399);
  font-size: 13px;
  text-align: center;
  padding: 50px 0;
}
/* 底部输入区：圆角输入条 + 发送按钮（对话式输入框） */
.ex-composer {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  margin-top: 10px;
  padding: 6px 8px 6px 10px;
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 12px;
  background: var(--v2n-panel, #fff);
  transition: border-color 0.15s;
}
.ex-composer:focus-within {
  border-color: var(--v2n-accent, #3b82f6);
}
.ex-composer :deep(.el-textarea__inner) {
  border: none;
  box-shadow: none;
  background: transparent;
  padding: 4px 0;
  font-size: 13.5px;
}
.ex-composer .ex-send {
  flex-shrink: 0;
  margin-bottom: 1px;
}
.ex-footer {
  display: flex;
  align-items: center;
  width: 100%;
}
.ex-hint {
  flex: 1;
  font-size: 12px;
  color: var(--v2n-text-dim, #909399);
}
/* 讲解 Markdown 排版 */
.md-body :deep(h1),
.md-body :deep(h2),
.md-body :deep(h3) {
  font-size: 14px;
  margin: 10px 0 6px;
}
.md-body :deep(p) {
  margin: 0 0 6px;
}
.md-body :deep(ul),
.md-body :deep(ol) {
  margin: 0 0 6px;
  padding-left: 20px;
}
.md-body :deep(blockquote) {
  margin: 0 0 6px;
  padding: 4px 10px;
  border-left: 3px solid var(--v2n-accent, #3b82f6);
  color: var(--v2n-text-dim, #909399);
  background: var(--v2n-panel, #fff);
  border-radius: 4px;
}
.md-body :deep(code) {
  background: var(--v2n-panel, #fff);
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 12.5px;
}
/* #22① 关键词汇表表格可读性（与 SentNoteDialog 统一）：表头强调+斑马纹+词条列加粗+行距收紧；
   气泡底是 panel-2 灰，斑马纹用 accent 微底色（panel-2 会与灰底重合不可见） */
.md-body :deep(table) {
  border-collapse: collapse;
  margin: 6px 0;
  font-size: 12.5px;
  width: 100%;
}
.md-body :deep(th) {
  background: rgba(91, 140, 255, 0.1);
  font-weight: 600;
  color: var(--v2n-heading, #1f2329);
}
.md-body :deep(th),
.md-body :deep(td) {
  border: 1px solid var(--v2n-border, #e4e7ed);
  padding: 4px 9px;
  line-height: 1.5;
  text-align: left;
  vertical-align: top;
}
.md-body :deep(tbody tr:nth-child(2n)) {
  background: rgba(91, 140, 255, 0.06);
}
.md-body :deep(td:first-child) {
  font-weight: 600;
  color: var(--v2n-heading, #1f2329);
}
</style>
