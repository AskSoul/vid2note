<script setup lang="ts">
import { t as tr } from '@/i18n'
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { deleteAbHistory, listAbHistory, saveAbHistory, type AbHistoryVO } from '@/api/learn'
import { shortTime } from '@/utils/format'

/**
 * AB 复读区间选取对话框（2026-12-25 T6 从 Player.vue 拆出；行为不变）：
 * 按句子 / 按时间 / 历史三选法；选取后 emit apply 由父组件写回 ab 状态并 seek。
 */
type AbSentence = { s: number; e: number; text: string }

const props = defineProps<{
  modelValue: boolean
  sentences: AbSentence[]
  taskId: number
  teleportTo: HTMLElement | null
  startIndex?: number
}>()
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'apply', a: number, b: number): void
}>()

const abTab = ref<'sent' | 'time' | 'history'>('sent')
const abSentA = ref(0)
const abSentB = ref(0)
const abTimeA = ref('')
const abTimeB = ref('')
const abHistory = ref<AbHistoryVO[]>([])

watch(
  () => props.modelValue,
  (v) => {
    if (!v) return
    // 默认选中当前句及其后一句（父组件打开时已按播放位置算好 startIndex）
    if (props.sentences.length) {
      const i = Math.max(0, props.startIndex ?? 0)
      abSentA.value = i
      abSentB.value = Math.min(props.sentences.length - 1, i + 1)
    }
    loadAbHistory()
  },
)

async function loadAbHistory() {
  try {
    abHistory.value = await listAbHistory(props.taskId)
  } catch {
    /* 历史加载失败不阻塞选取 */
  }
}

/** 时间文本解析：支持 秒 / mm:ss / h:mm:ss（可带 .x 小数秒） */
function parseTimeInput(s: string): number | null {
  const t = s.trim()
  if (!t) return null
  if (/^\d+(\.\d+)?$/.test(t)) return Number(t)
  const m = t.match(/^(?:(\d+):)?(\d{1,2}):(\d{1,2})(?:\.(\d+))?$/)
  if (!m) return null
  return (m[1] ? Number(m[1]) * 3600 : 0) + Number(m[2]) * 60 + Number(m[3]) + (m[4] ? Number(`0.${m[4]}`) : 0)
}

function sentLabel(i: number): string {
  const s = props.sentences[i]
  if (!s) return ''
  return `${i + 1}. [${shortTime(s.s)}] ${s.text.length > 46 ? s.text.slice(0, 46) + '…' : s.text}`
}

/** 应用 AB 区间并开始复读（记入历史，跨会话可从「历史」页签重新选取） */
async function applyAb(a: number, b: number) {
  if (!Number.isFinite(a) || !Number.isFinite(b) || a < 0 || b <= 0) {
    ElMessage.warning(tr('player.89aadcb2'))
    return
  }
  if (b <= a) [a, b] = [b, a]
  const ra = Math.round(a * 10) / 10
  const rb = Math.round(b * 10) / 10
  emit('apply', ra, rb)
  emit('update:modelValue', false)
  try {
    await saveAbHistory(props.taskId, ra, rb)
    loadAbHistory()
  } catch {
    /* 历史保存失败不影响复读 */
  }
}

async function removeAb(h: AbHistoryVO) {
  try {
    await deleteAbHistory(h.id)
    abHistory.value = abHistory.value.filter((x) => x.id !== h.id)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('player.6fa03229'))
  }
}
</script>

<template>
  <el-dialog
    :persistent="false"
    :model-value="modelValue"
    :title="$t('player.248aaef6')"
    width="500px"
    :append-to="teleportTo ?? 'body'"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <el-tabs v-model="abTab" class="ab-tabs">
      <el-tab-pane :label="$t('player.5e277f2b')" name="sent">
        <div class="ab-row">
          <el-select v-model="abSentA" filterable :teleported="false" :placeholder="$t('player.fb42975c')" class="ab-select">
            <el-option v-for="(_, i) in sentences" :key="'a' + i" :label="sentLabel(i)" :value="i" />
          </el-select>
          <span class="ab-arrow">→</span>
          <el-select v-model="abSentB" filterable :teleported="false" :placeholder="$t('player.acd1d7ee')" class="ab-select">
            <el-option v-for="(_, i) in sentences" :key="'b' + i" :label="sentLabel(i)" :value="i" />
          </el-select>
        </div>
        <div class="ab-actions">
          <el-button
            type="primary"
            size="small"
            :disabled="!sentences.length"
            @click="applyAb(sentences[abSentA]?.s ?? NaN, sentences[abSentB]?.e ?? NaN)"
          >{{ $t('player.589ed728') }}</el-button>
          <span v-if="sentences.length" class="muted" style="font-size: 12px">
            {{ shortTime(sentences[abSentA]?.s ?? 0) }} → {{ shortTime(sentences[abSentB]?.e ?? 0) }}
          </span>
        </div>
      </el-tab-pane>
      <el-tab-pane :label="$t('player.a5e98a3b')" name="time">
        <div class="ab-row">
          <el-input v-model="abTimeA" :placeholder="$t('player.42637db3')" clearable />
          <span class="ab-arrow">→</span>
          <el-input v-model="abTimeB" :placeholder="$t('player.2959a60f')" clearable />
        </div>
        <div class="ab-actions">
          <el-button type="primary" size="small" @click="applyAb(parseTimeInput(abTimeA) ?? NaN, parseTimeInput(abTimeB) ?? NaN)">
            {{ $t('player.589ed728') }}
          </el-button>
        </div>
      </el-tab-pane>
      <el-tab-pane :label="$t('player.5ba766de')" name="history">
        <div v-if="!abHistory.length" class="muted" style="padding: 8px 0; font-size: 13px">
          {{ $t('player.e3c40bb5') }}
        </div>
        <div v-for="h in abHistory" :key="h.id" class="ab-hist-row">
          <span class="ab-hist-range">{{ shortTime(h.tStart) }} → {{ shortTime(h.tEnd) }}</span>
          <span class="ab-hist-time">{{ h.createdAt }}</span>
          <el-button text type="primary" size="small" @click="applyAb(h.tStart, h.tEnd)">{{ $t('player.0bd7a065') }}</el-button>
          <el-button text size="small" @click="removeAb(h)">{{ $t('player.c608b563') }}</el-button>
        </div>
      </el-tab-pane>
    </el-tabs>
  </el-dialog>
</template>

<style scoped>
/* 两个句选下拉不 teleport 到 body（真全屏时 body 层在 top layer 外不可见，下拉会点不开），
   改为随对话框内联渲染，故放开 tabs 内容区裁剪 */
.ab-tabs :deep(.el-tabs__content) {
  overflow: visible;
}
.ab-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.ab-select {
  flex: 1;
  min-width: 0;
}
.ab-arrow {
  color: var(--v2n-muted, #8b93a5);
  flex-shrink: 0;
}
.ab-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
}
.ab-hist-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 0;
  font-size: 13px;
}
.ab-hist-row + .ab-hist-row {
  border-top: 1px solid var(--v2n-border, #ebeef5);
}
.ab-hist-range {
  font-variant-numeric: tabular-nums;
  color: var(--v2n-text, #303133);
  min-width: 110px;
}
.ab-hist-time {
  flex: 1;
  font-size: 12px;
  color: var(--v2n-muted, #8b93a5);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
