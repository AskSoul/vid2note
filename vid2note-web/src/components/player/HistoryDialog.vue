<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getTaskHistory, getTaskHistoryContent, saveTaskSummary } from '@/api/tasks'
import { saveCues } from '@/api/learn'
import { humanSize } from '@/utils/format'
import { renderMd } from '@/utils/markdown'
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
  summary: { label: '内容总结', cls: 't-summary' },
  cues: { label: '文稿字幕', cls: 't-cues' },
  map: { label: '思维导图', cls: 't-map' },
  vocab: { label: '词汇表', cls: 't-vocab' },
}
const typeLabel = (t: string) => TYPE_META[t]?.label ?? t
const restorable = (t: string) => t === 'summary' || t === 'cues'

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
    .catch((e) => ElMessage.error(e instanceof Error ? e.message : '加载历史失败'))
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
    ElMessage.error(e instanceof Error ? e.message : '读取历史内容失败')
    activeId.value = null
  } finally {
    viewLoading.value = false
  }
}

const histSummaryHtml = computed(() =>
  view.value?.type === 'summary' && view.value.text ? renderMd(view.value.text) : '',
)

/** 导图树形缩进行（防超长截 400 行） */
const mapLines = computed(() => {
  const tree = view.value?.mapTree
  if (!tree) return []
  const out: string[] = []
  const walk = (n: { content: string; children?: unknown[] }, d: number) => {
    out.push('　'.repeat(d) + (d ? '· ' : '') + n.content)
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
    .join('；')

async function restore(it: HistItem) {
  if (!view.value || restoring.value) return
  const what = it.type === 'summary' ? '内容总结' : '文稿字幕'
  try {
    await ElMessageBox.confirm(`将当前${what}替换为该历史版本？`, '恢复历史版本', {
      confirmButtonText: '恢复',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  restoring.value = true
  try {
    if (it.type === 'summary') {
      const md = view.value.text ?? ''
      if (!md.trim()) throw new Error('该快照内容为空')
      await saveTaskSummary(props.taskId, md)
      ElMessage.success('总结已恢复，思维导图已同步更新')
      emit('restored', 'summary')
    } else {
      const cues = view.value.cues ?? []
      if (!cues.length) throw new Error('该快照内容为空')
      await saveCues(props.taskId, cues)
      ElMessage.success('文稿字幕已恢复，收藏与笔记已按时间就近重映射')
      emit('restored', 'cues', cues)
    }
    visible.value = false
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '恢复失败')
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
      title="历史版本"
      :width="fullPage ? '100%' : '860px'"
      :fullscreen="fullPage"
      class="hist-dialog"
    >
      <template #header>
        <span class="el-dialog__title" role="heading" aria-level="2">历史版本</span>
        <DialogMaxBtn :full="fullPage" @toggle="fullPage = !fullPage" />
      </template>
      <!-- 拖边缘/四角调整宽高（#22②）：全屏态不渲染（互斥） -->
      <DialogResizeHandles v-if="visible && !fullPage" @start="rz.start" />
      <div class="hist-body" v-loading="loading">
        <div class="hist-list">
          <el-empty
            v-if="!loading && !list.length"
            description="暂无历史版本（重构或编辑保存时自动快照）"
            :image-size="70"
          />
          <div
            v-for="it in list"
            :key="it.id"
            class="hist-row"
            :class="{ active: activeId === it.id }"
            @click="show(it)"
          >
            <span class="hist-type" :class="TYPE_META[it.type]?.cls">{{ typeLabel(it.type) }}</span>
            <span class="hist-time">{{ new Date(it.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</span>
            <span class="hist-size">{{ it.size != null ? humanSize(it.size) : '' }}</span>
          </div>
        </div>
        <div class="hist-view" v-loading="viewLoading">
          <el-empty v-if="!view" description="点左侧条目查看内容" :image-size="70" />
          <template v-else>
            <div class="hist-view-head">
              <span class="hist-type" :class="TYPE_META[view.type]?.cls">{{ typeLabel(view.type) }}</span>
              <el-button
                v-if="restorable(view.type)"
                type="primary"
                size="small"
                :loading="restoring"
                @click="restore(list.find((x) => x.id === activeId)!)"
              >恢复此版本</el-button>
              <span v-else class="muted" style="font-size: 12px">派生产物仅支持查看：导图可由总结重解、词汇表随文稿再生</span>
            </div>
            <!-- 内容总结：Markdown 渲染 -->
            <div v-if="view.type === 'summary'" class="summary-prose hist-prose" v-html="histSummaryHtml" />
            <!-- 文稿字幕：句子列表 -->
            <div v-else-if="view.type === 'cues'" class="hist-scroll">
              <div class="muted" style="margin-bottom: 6px">共 {{ view.cues?.length ?? 0 }} 句</div>
              <div v-for="(c, i) in (view.cues ?? []).slice(0, 200)" :key="i" class="hist-cue">
                <span class="muted">{{ fmtCueTime(c.s) }}</span>{{ c.t }}
              </div>
              <div v-if="(view.cues?.length ?? 0) > 200" class="muted">…仅显示前 200 句（恢复时不截断）</div>
            </div>
            <!-- 思维导图：树形缩进 -->
            <div v-else-if="view.type === 'map'" class="hist-scroll">
              <div v-for="(l, i) in mapLines" :key="i" class="hist-map-line">{{ l }}</div>
            </div>
            <!-- 词汇表：词条列表 -->
            <div v-else-if="view.type === 'vocab'" class="hist-scroll">
              <div class="muted" style="margin-bottom: 6px">共 {{ view.vocab?.words?.length ?? 0 }} 词</div>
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
