<script setup lang="ts">
import { ref, watch } from 'vue'
import { learnPrefs } from '@/stores/learnPrefs'

/** 原文/译文两侧都改过时的选边同步弹窗（#105）：显示两边最后修改时间；勾选自动同步=打开设置开关 */
const props = defineProps<{
  sourceUpdatedAt?: string | null
  transUpdatedAt?: string | null
  /** #113：当前操作/冲突的译文语言标签，便于辨认 */
  langLabel?: string | null
}>()
const visible = defineModel<boolean>({ default: false })
const emit = defineEmits<{ (e: 'confirm', payload: { side: 'source' | 'translation'; auto: boolean }): void }>()

const side = ref<'source' | 'translation'>('source')
const auto = ref(false)

watch(visible, (v) => {
  if (!v) return
  side.value = 'source'
  auto.value = learnPrefs.translationAutoSync
})

function fmtAt(v: string | null | undefined): string {
  if (!v) return '—'
  const d = new Date(v)
  if (Number.isNaN(d.getTime())) return '—'
  return d.toLocaleString('zh-CN', { hour12: false })
}

function onConfirm(): void {
  visible.value = false
  emit('confirm', { side: side.value, auto: auto.value })
}
</script>

<template>
  <el-dialog v-model="visible" :title="$t('player.484ef227')" width="460px" :persistent="false" append-to-body>
    <div v-if="props.langLabel" class="sync-conflict-lang">{{ $t('player.syncConflictLang', [props.langLabel]) }}</div>
    <div class="sync-conflict-tip">{{ $t('player.ff529dd9') }}</div>
    <el-radio-group v-model="side" class="sync-conflict-sides">
      <el-radio value="source" class="sync-side-opt">
        <span class="sync-side-title">{{ $t('player.6a91f969') }}</span>
        <span class="sync-side-time">{{ $t('player.50cdf5f9') }}{{ fmtAt(props.sourceUpdatedAt) }}</span>
      </el-radio>
      <el-radio value="translation" class="sync-side-opt">
        <span class="sync-side-title">{{ $t('player.35b693a6') }}</span>
        <span class="sync-side-time">{{ $t('player.f824fee8') }}{{ fmtAt(props.transUpdatedAt) }}</span>
      </el-radio>
    </el-radio-group>
    <el-checkbox v-model="auto" class="sync-auto-check">{{ $t('player.4ebe7859') }}</el-checkbox>
    <div class="sync-conflict-hint">{{ $t('player.4d2be0f6') }}</div>
    <template #footer>
      <el-button @click="visible = false">{{ $t('player.e2700635') }}</el-button>
      <el-button type="primary" @click="onConfirm">{{ $t('player.39c9a66b') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.sync-conflict-lang {
  margin-bottom: 6px;
  font-size: 12px;
  color: var(--v2n-accent, #3a6ff0);
}
.sync-conflict-tip {
  font-size: 13px;
  line-height: 1.6;
  margin-bottom: 10px;
}
.sync-conflict-sides {
  display: flex;
  flex-direction: column;
  gap: 10px;
  width: 100%;
}
.sync-side-opt {
  display: flex;
  align-items: flex-start;
  height: auto;
  margin-right: 0;
  padding: 8px 10px;
  border: 1px solid var(--v2n-border, #e5e7eb);
  border-radius: 8px;
}
.sync-side-title {
  display: block;
  font-size: 13px;
  font-weight: 600;
}
.sync-side-time {
  display: block;
  margin-top: 2px;
  font-size: 12px;
  color: var(--v2n-muted, #8b93a5);
}
.sync-auto-check {
  margin-top: 14px;
}
.sync-conflict-hint {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--v2n-muted, #8b93a5);
}
</style>