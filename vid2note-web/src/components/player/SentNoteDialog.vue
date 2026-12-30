<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Star, StarFilled } from '@element-plus/icons-vue'
import { saveSentNote, toggleSentFav } from '@/api/learn'
import { renderMd } from '@/utils/markdown'
import DialogMaxBtn from './DialogMaxBtn.vue'
import DialogResizeHandles from './DialogResizeHandles.vue'
import { useDialogResize } from '@/composables/useDialogResize'

/**
 * 句子笔记页（对话框）：笔记查看/编辑（支持 Markdown，默认预览、可切编辑）+ 字幕句子展示 + 收藏图标（已收藏变实心，可点击切换）。
 * 明确保存才写入（直接关闭不保存）；保存成功 toast，父级通过 saved/fav 事件同步各自的数据映射。
 * teleportTo：传元素时对话框挂到该元素内（系统全屏时传视频面板根节点——body 下的弹窗在 fullscreen
 * top layer 外不可见、网页全屏时会被 z-index 更高的面板盖住），不传挂 body（与原 append-to-body 等价）。
 * 右上角 ✕ 左侧的「全屏 / 还原」按钮（DialogMaxBtn）：对话框铺满整屏（像软件窗口最大化，正文/预览撑满高度），
 * 关闭后下次打开恢复窗口态。关闭统一走右上角 ✕（底部不放重复的关闭按钮），另有 Esc / 点遮罩关闭。
 */
const props = defineProps<{
  taskId: number
  sentIdx: number
  sentence: string
  timeLabel: string
  /** 句号（1 起始） */
  number: number
  /** 现有笔记内容（父级数据映射） */
  note: string
  /** 当前收藏状态（父级数据） */
  fav: boolean
  /** 弹窗挂载目标（全屏视频面板内显示用），空 = body */
  teleportTo?: HTMLElement | null
}>()
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'saved', sentIdx: number, content: string): void
  (e: 'fav', sentIdx: number, fav: boolean): void
}>()
const model = defineModel<boolean>({ default: false })

const text = ref('')
const saving = ref(false)
const favBusy = ref(false)
const favState = ref(false)
/** 全网页模式（对话框铺满整屏），每次打开重置回窗口态 */
const fullPage = ref(false)
/** 拖边缘/四角调整宽高（#22②）：与全屏态互斥——进全屏清自定尺寸、还原回记忆/默认尺寸 */
const dlgEl = ref()
const rz = useDialogResize('sent-note')
watch(fullPage, (v) => (v ? rz.clear() : rz.apply()))
/** 编辑 / 预览（markdown 渲染）切换，默认落在预览（看渲染效果为主），每次打开重置 */
const mode = ref<'edit' | 'preview'>('preview')
const previewHtml = computed(() => renderMd(text.value))

// immediate：v-if+v-model 同时挂载时首开不触发 watch，需初始化笔记内容与收藏态
watch(
  model,
  (v) => {
    if (v) {
      text.value = props.note
      favState.value = props.fav
      mode.value = 'preview'
      fullPage.value = false
      void nextTick(() => rz.attach(dlgEl.value)) // 打开挂载（记忆开关开=应用记忆尺寸，关=默认尺寸）
    }
  },
  { immediate: true },
)

async function onSave() {
  if (saving.value) return
  saving.value = true
  try {
    const content = text.value.trim()
    await saveSentNote(props.taskId, props.sentIdx, content)
    emit('saved', props.sentIdx, content)
    ElMessage.success(content ? tr('player.8d1b6062') : tr('player.72d0cb49'))
    model.value = false
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.04a52eca'))
  } finally {
    saving.value = false
  }
}

async function onToggleFav() {
  if (favBusy.value) return
  favBusy.value = true
  try {
    const fav = await toggleSentFav(props.taskId, props.sentIdx)
    favState.value = fav
    emit('fav', props.sentIdx, fav)
    ElMessage.success(fav ? tr('player.7f1402f3') : tr('player.070d25b5'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.e63294c6'))
  } finally {
    favBusy.value = false
  }
}
</script>

<template>
  <Teleport :to="teleportTo ?? 'body'">
    <el-dialog
      :persistent="false"
      ref="dlgEl"
      v-model="model"
      :title="$t('player.ea426e2a')"
      :width="fullPage ? '100%' : '560px'"
      :fullscreen="fullPage"
      class="sent-note-dialog"
    >
    <!-- 右上角关闭 ✕ 左边：全屏 / 还原（窗口最大化式），标题保持与默认标题同款排版 -->
    <template #header>
      <span class="el-dialog__title" role="heading" aria-level="2">{{ $t('player.ea426e2a') }}</span>
      <DialogMaxBtn :full="fullPage" @toggle="fullPage = !fullPage" />
    </template>
    <!-- 拖边缘/四角调整宽高（#22②）：全屏态不渲染（互斥） -->
    <DialogResizeHandles v-if="model && !fullPage" @start="rz.start" />
    <div class="sn-quote">
      <div class="sn-quote-meta">{{ number }} · {{ timeLabel }}</div>
      <div class="sn-quote-text">{{ sentence }}</div>
    </div>
    <div class="sn-mode-bar">
      <div class="sn-mode">
        <button type="button" :class="{ on: mode === 'edit' }" @click="mode = 'edit'">{{ $t('player.7f5cbad9') }}</button>
        <button type="button" :class="{ on: mode === 'preview' }" @click="mode = 'preview'">{{ $t('player.2d0438bd') }}</button>
      </div>
    </div>
    <el-input
      v-if="mode === 'edit'"
      v-model="text"
      type="textarea"
      :rows="8"
      maxlength="20000"
      :resize="fullPage ? 'none' : 'vertical'"
      :placeholder="$t('player.e197b370')"
    />
    <div v-else-if="previewHtml" class="sn-preview summary-prose" v-html="previewHtml" />
    <div v-else class="sn-preview sn-preview-empty">{{ $t('player.27614789') }}</div>
    <template #footer>
      <div class="sn-footer">
        <button
          class="sn-fav"
          :class="{ on: favState }"
          :title="favState ? $t('player.5aab9f73') : $t('player.56d4e717')"
          @click="onToggleFav"
        >
          <el-icon :size="18"><StarFilled v-if="favState" /><Star v-else /></el-icon>
          <span>{{ favState ? $t('player.346b1ea7') : $t('player.18ebd318') }}</span>
        </button>
        <span style="flex: 1" />
        <el-button type="primary" :loading="saving" @click="onSave">{{ $t('player.4c092f5a') }}</el-button>
      </div>
    </template>
    </el-dialog>
  </Teleport>
</template>

<style scoped>
.sn-quote {
  background: var(--v2n-panel-2, #f5f7fa);
  border-radius: 8px;
  padding: 10px 12px;
  margin-bottom: 12px;
}
.sn-quote-meta {
  font-size: 12px;
  color: var(--v2n-accent, #3b82f6);
  font-variant-numeric: tabular-nums;
  margin-bottom: 4px;
  font-weight: 600;
}
.sn-quote-text {
  font-size: 14px;
  line-height: 1.6;
  color: var(--v2n-text, #303133);
  word-break: break-word;
}
/* ---------- 编辑/预览切换 ---------- */
.sn-mode-bar {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 6px;
}
.sn-mode {
  display: inline-flex;
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 6px;
  overflow: hidden;
}
.sn-mode button {
  border: none;
  background: none;
  padding: 3px 14px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--v2n-text-dim, #909399);
  cursor: pointer;
}
.sn-mode button + button {
  border-left: 1px solid var(--v2n-border, #e4e7ed);
}
.sn-mode button.on {
  background: var(--v2n-accent, #3b82f6);
  color: #fff;
}
.sn-preview {
  min-height: 170px;
  max-height: 280px;
  overflow: auto;
  border: 1px solid var(--v2n-border, #e4e7ed);
  border-radius: 4px;
  padding: 5px 11px;
  font-size: 13px;
}
/* ---------- #22① 关键词汇表（AI 生成的 Markdown 表格）可读性：表头强调+斑马纹+词条列加粗+行距收紧，
   与 ExplainDialog 统一；accent 微底色在白/灰两种气泡底上都可读，不用 panel-2（会与灰底重合） ---------- */
.sn-preview :deep(table) {
  border-collapse: collapse;
  margin: 8px 0;
  font-size: 12.5px;
  width: 100%;
}
.sn-preview :deep(th) {
  background: rgba(91, 140, 255, 0.1);
  font-weight: 600;
  color: var(--v2n-heading, #1f2329);
}
.sn-preview :deep(th),
.sn-preview :deep(td) {
  border: 1px solid var(--v2n-border, #e4e7ed);
  padding: 4px 9px;
  line-height: 1.5;
  text-align: left;
  vertical-align: top;
}
.sn-preview :deep(tbody tr:nth-child(2n)) {
  background: rgba(91, 140, 255, 0.06);
}
.sn-preview :deep(td:first-child) {
  font-weight: 600;
  color: var(--v2n-heading, #1f2329);
}
.sn-preview :deep(ul),
.sn-preview :deep(ol) {
  padding-left: 18px;
}
.sn-preview-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--v2n-text-dim, #909399);
  font-size: 12px;
}
.sn-footer {
  display: flex;
  align-items: center;
  width: 100%;
}
.sn-fav {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: 1px solid var(--v2n-border, #e4e7ed);
  background: none;
  color: var(--v2n-text-dim, #909399);
  border-radius: 16px;
  padding: 5px 14px;
  cursor: pointer;
  font-size: 13px;
  transition: all 0.15s;
}
.sn-fav:hover {
  color: #f59e0b;
  border-color: #f59e0b;
}
.sn-fav.on {
  color: #f59e0b;
  border-color: #f59e0b;
  background: rgba(245, 158, 11, 0.08);
}
</style>
