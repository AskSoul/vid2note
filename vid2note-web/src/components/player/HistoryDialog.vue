<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getTaskHistory, getTaskHistoryContent, saveTaskSummary } from '@/api/tasks'
import { saveCues } from '@/api/learn'
import { humanSize } from '@/utils/format'
import { renderMd } from '@/utils/markdown'
import {
  isMapTransType,
  isSummaryTransType,
  isTranslationHistoryType,
  translationHistoryMeta,
} from '@/utils/translationHistory'
import { useDialogResize } from '@/composables/useDialogResize'
import DialogMaxBtn from './DialogMaxBtn.vue'
import DialogResizeHandles from './DialogResizeHandles.vue'

/**
 * 历史版本（重新生成 / 总结编辑保存前自动快照，每类型留最近 10 份）：
 * 左侧列表新→旧，点行右侧查看内容（总结渲染 Markdown / 字幕列句子 / 导图树形缩进 / 词汇表列词条）；
 * 内容总结与文稿字幕可一键恢复（恢复总结走 saveSummary 联动重解导图；恢复字幕整表回写并按时间重映射收藏/笔记），
 * 导图与词汇表为派生产物（导图可由总结重解、词汇表随文稿再生），仅支持查看。
 */
const props = defineProps<{ taskId: number }>()
const visible = defineModel<boolean>({ default: false })
const fullPage = ref(false)
/** 拖边缘/四角调整宽高（#22②）：与全屏态互斥——进全屏清自定尺寸、还原回记忆/默认尺寸 */
const dlgEl = ref()
const rz = useDialogResize('history')
watch(fullPage, (v) => (v ? rz.clear() : rz.apply()))
const emit = defineEmits<{ (e: 'restored', what: 'summary' | 'cues', cues?: { s: number; e: number; t: string }[]): void }>()

interface HistItem {
  id: number
  type: string
  createdAt: string
  size: number | null
}
interface HistView {
  type: string
  text: string | null
  cues: { s: number; e: number; t: string }[] | null
  mapTree: { content: string; children?: unknown[] } | null
  vocab: { words?: { word: string; senses?: { pos?: string; def?: string }[] }[] } | null
}

const TYPE_META: Record<string, { label: string; cls: string }> = {
  summary: { get label() { return tr('player.ee74ffad') }, cls: 't-summary' },
  cues: { get label() { return tr('player.8addd842') }, cls: 't-cues' },
  map: { get label() { return tr('player.8c28124f') }, cls: 't-map' },
  vocab: { get label() { return tr('player.35b9624a') }, cls: 't-vocab' },
}
function typeMeta(t: string): { label: string; cls: string } {
  return translationHistoryMeta(t) ?? TYPE_META[t] ?? { label: t, cls: '' }
}
const typeLabel = (t: string) => typeMeta(t).label
const typeClass = (t: string) => typeMeta(t).cls
const restorable = (t: string) => t === 'summary' || t === 'cues'
function readonlyHint(t: string): string {
  if (isTranslationHistoryType(t)) return tr('player.9f5e4240')
  return tr('player.9a97585b')
}

const list = ref<HistItem[]>([])
const loading = ref(false)
const activeId = ref<number | null>(null)
const viewLoading = ref(false)
const view = ref<HistView | null>(null)
const restoring = ref(false)

watch(visible, (v) => {
  if (!v) return
  list.value = []
  activeId.value = null
  view.value = null
  loading.value = true
  void nextTick(() => rz.attach(dlgEl.value)) // 打开挂载（记忆开关开=应用记忆尺寸，关=默认尺寸）
  getTaskHistory(props.taskId)
    .then((r) => (list.value = r))
    .catch((e) => ElMessage.error(e instanceof Error ? e.message : tr('player.de276cfe')))
    .finally(() => (loading.value = false))
})

async function show(it: HistItem) {
  if (activeId.value === it.id) return
  activeId.value = it.id
  view.value = null
  viewLoading.value = true
  try {
    view.value = await getTaskHistoryContent(props.taskId, it.id)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.df585ce2'))
    activeId.value = null
  } finally {
    viewLoading.value = false
  }
}

const histSummaryHtml = computed(() => {
  const t = view.value?.type ?? ''
  if ((t === 'summary' || isSummaryTransType(t)) && view.value?.text) return renderMd(view.value.text)
  return ''
})

/** 导图树形缩进行（防超长截 400 行） */
const mapLines = computed(() => {
  const tree = view.value?.mapTree
  if (!tree) return []
  const out: string[] = []
  const walk = (n: { content: string; children?: unknown[] }, d: number) => {
    out.push('  '.repeat(d) + (d ? '· ' : '') + n.content)
    for (const c of (n.children ?? []) as { content: string; children?: unknown[] }[]) walk(c, d + 1)
  }
  walk(tree, 0)
  return out.slice(0, 400)
})

const fmtCueTime = (sec: number) => {
  const s = Math.floor(sec)
  const p2 = (n: number) => String(n).padStart(2, '0')
  const h = Math.floor(s / 3600)
  return (h ? `${h}:${p2(Math.floor((s % 3600) / 60))}` : `${Math.floor((s % 3600) / 60)}`) + ':' + p2(s % 60)
}

const vocabGloss = (w: { senses?: { pos?: string; def?: string }[] }) =>
  (w.senses ?? [])
    .slice(0, 2)
    .map((x) => `${x.pos ? x.pos + ' ' : ''}${x.def ?? ''}`)
    .join(tr('common.punct.semi'))

async function restore(it: HistItem) {
  if (!view.value || restoring.value) return
  const what = it.type === 'summary' ? tr('player.ee74ffad') : tr('player.8addd842')
  try {
    await ElMessageBox.confirm(tr('player.080445d1', [what]), tr('player.6d451c3b'), {
      confirmButtonText: tr('player.aad79c14'),
      cancelButtonText: tr('player.e2700635'),
      type: 'warning',
    })
  } catch {
    return
  }
  restoring.value = true
  try {
    if (it.type === 'summary') {
      const md = view.value.text ?? ''
      if (!md.trim()) throw new Error(tr('player.d61d60e3'))
      await saveTaskSummary(props.taskId, md)
      ElMessage.success(tr('player.5e3022e9'))
      emit('restored', 'summary')
    } else {
      const cues = view.value.cues ?? []
      if (!cues.length) throw new Error(tr('player.d61d60e3'))
      await saveCues(props.taskId, cues)
      ElMessage.success(tr('player.627adf1f'))
      emit('restored', 'cues', cues)
    }
    visible.value = false
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.3ff813b4'))
  } finally {
    restoring.value = false
  }
}
</script>

<template>
  <Teleport to="body">
    <el-dialog
      :persistent="false"
      ref="dlgEl"
      v-model="visible"
      :title="$t('player.e57c5560')"
      :width="fullPage ? '100%' : '860px'"
      :fullscreen="fullPage"
      class="hist-dialog"
    >
      <template #header>
        <span class="el-dialog__title" role="heading" aria-level="2">{{ $t('player.e57c5560') }}</span>
        <DialogMaxBtn :full="fullPage" @toggle="fullPage = !fullPage" />
      </template>
      <!-- 拖边缘/四角调整宽高（#22②）：全屏态不渲染（互斥） -->
      <DialogResizeHandles v-if="visible && !fullPage" @start="rz.start" />
      <div class="hist-body" v-loading="loading">
        <div class="hist-list">
          <el-empty
            v-if="!loading && !list.length"
            :description="$t('player.7a20e6cb')"
            :image-size="70"
          />
          <div
            v-for="it in list"
            :key="it.id"
            class="hist-row"
            :class="{ active: activeId === it.id }"
            @click="show(it)"
          >
            <span class="hist-type" :class="typeClass(it.type)">{{ typeLabel(it.type) }}</span>
            <span class="hist-time">{{ new Date(it.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</span>
            <span class="hist-size">{{ it.size != null ? humanSize(it.size) : '' }}</span>
          </div>
        </div>
        <div class="hist-view" v-loading="viewLoading">
          <el-empty v-if="!view" :description="$t('player.0f338a20')" :image-size="70" />
          <template v-else>
            <div class="hist-view-head">
              <span class="hist-type" :class="typeClass(view.type)">{{ typeLabel(view.type) }}</span>
              <el-button
                v-if="restorable(view.type)"
                type="primary"
                size="small"
                :loading="restoring"
                @click="restore(list.find((x) => x.id === activeId)!)"
              >{{ $t('player.5756efd3') }}</el-button>
              <span v-else class="muted" style="font-size: 12px">{{ readonlyHint(view.type) }}</span>
            </div>
            <!-- 内容总结 / 总结译文：Markdown 渲染（译文只读） -->
            <div v-if="view.type === 'summary' || isSummaryTransType(view.type)" class="summary-prose hist-prose" v-html="histSummaryHtml" />
            <!-- 文稿字幕：句子列表 -->
            <div v-else-if="view.type === 'cues'" class="hist-scroll">
              <div class="muted" style="margin-bottom: 6px">{{ $t('player.a7ebb888') }} {{ view.cues?.length ?? 0 }} {{ $t('player.cb8b3f28') }}</div>
              <div v-for="(c, i) in (view.cues ?? []).slice(0, 200)" :key="i" class="hist-cue">
                <span class="muted">{{ fmtCueTime(c.s) }}</span>{{ c.t }}
              </div>
              <div v-if="(view.cues?.length ?? 0) > 200" class="muted">{{ $t('player.1dafe487') }}</div>
            </div>
            <!-- 导图 / 导图译文：树形缩进（译文只读） -->
            <div v-else-if="view.type === 'map' || isMapTransType(view.type)" class="hist-scroll">
              <div v-for="(l, i) in mapLines" :key="i" class="hist-map-line">{{ l }}</div>
            </div>
            <!-- 词汇表：词条列表 -->
            <div v-else-if="view.type === 'vocab'" class="hist-scroll">
              <div class="muted" style="margin-bottom: 6px">{{ $t('player.a7ebb888') }} {{ view.vocab?.words?.length ?? 0 }} {{ $t('player.90ce72d4') }}</div>
              <div v-for="(w, i) in (view.vocab?.words ?? []).slice(0, 200)" :key="i" class="hist-cue">
                <b>{{ w.word }}</b> <span class="muted">{{ vocabGloss(w) }}</span>
              </div>
            </div>
          </template>
        </div>
      </div>
    </el-dialog>
  </Teleport>
</template>

<style scoped>
.hist-body {
  display: flex;
  gap: 14px;
  height: 60vh;
}
.hist-dialog.is-fullscreen .hist-body {
  height: auto;
  flex: 1;
  min-height: 0;
}
/* #22② 拖边调尺寸生效中：正文撑满（同全屏口径），列表/内容跟随高度 */
.hist-dialog.v2n-dlg-sized .hist-body {
  height: auto;
  flex: 1;
  min-height: 0;
}
.hist-dialog.is-fullscreen .el-dialog__body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.hist-list {
  width: 300px;
  flex: none;
  overflow-y: auto;
  border: 1px solid var(--v2n-border, #ebeef5);
  border-radius: 8px;
  padding: 4px;
}
.hist-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 10px;
  border-radius: 6px;
  cursor: pointer;
  font-size: 13px;
}
.hist-row:hover {
  background: var(--v2n-panel-2, rgba(127, 127, 127, 0.1));
}
.hist-row.active {
  background: var(--v2n-accent, #3b82f6);
  color: #fff;
}
.hist-row.active .hist-time,
.hist-row.active .hist-size {
  color: rgba(255, 255, 255, 0.85);
}
.hist-type {
  flex: none;
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 12px;
  background: rgba(127, 127, 127, 0.14);
}
.hist-type.t-summary {
  background: rgba(59, 130, 246, 0.16);
  color: var(--v2n-accent, #3b82f6);
}
.hist-type.t-cues {
  background: rgba(34, 197, 94, 0.16);
  color: #16a34a;
}
.hist-type.t-map {
  background: rgba(245, 158, 11, 0.18);
  color: #b45309;
}
.hist-type.t-vocab {
  background: rgba(168, 85, 247, 0.16);
  color: #9333ea;
}
.hist-type.t-summary-trans {
  background: rgba(59, 130, 246, 0.1);
  color: #2563eb;
  box-shadow: inset 0 0 0 1px rgba(59, 130, 246, 0.35);
}
.hist-type.t-map-trans {
  background: rgba(245, 158, 11, 0.1);
  color: #b45309;
  box-shadow: inset 0 0 0 1px rgba(245, 158, 11, 0.4);
}
.hist-time {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--v2n-muted, #8b93a5);
  font-variant-numeric: tabular-nums;
}
.hist-size {
  flex: none;
  font-size: 12px;
  color: var(--v2n-muted, #8b93a5);
}
.hist-view {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  border: 1px solid var(--v2n-border, #ebeef5);
  border-radius: 8px;
  padding: 12px 14px;
}
.hist-view-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.hist-prose {
  line-height: 1.75;
  font-size: 13.5px;
}
.hist-cue {
  padding: 5px 0;
  border-bottom: 1px dashed var(--v2n-border, #ebeef5);
  font-size: 13px;
  line-height: 1.6;
}
.hist-cue .muted {
  margin-right: 8px;
  font-variant-numeric: tabular-nums;
}
.hist-map-line {
  font-size: 13px;
  line-height: 1.9;
  white-space: pre-wrap;
  word-break: break-all;
}
.hist-scroll {
  max-height: calc(60vh - 60px);
  overflow-y: auto;
}
.hist-dialog.is-fullscreen .hist-scroll {
  max-height: none;
  height: 100%;
}

/* ---------- 手机端：弹窗被全局兜底压到 92vw，版本列表改到预览上方（300px 定宽放不下） ---------- */
@media (max-width: 768px) {
  .hist-body {
    flex-direction: column;
    height: 60vh;
  }
  .hist-list {
    width: auto;
    flex: none;
    max-height: 30%;
  }
  .hist-view {
    flex: 1;
    min-height: 0;
  }
  .hist-scroll {
    max-height: calc(60vh - 120px);
  }
}
</style>
