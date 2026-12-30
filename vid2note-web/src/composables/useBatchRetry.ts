import { computed, type ComputedRef, type Ref } from 'vue'
import { ElMessage } from 'element-plus'
import { retryTask } from '@/api/tasks'
import type { CardItem } from '@/composables/workbenchTypes'
import { t as tr } from '@/i18n'

/**
 * 工作台/频道页任务批量条「继续创建」（2026-12-26）：
 * 选中失败/中断（FAILED）任务重新入队，流水线从断点继续（已完成步骤自动跳过）。
 * 独立 composable 避免改动已超阈值的 useTaskSelection 大函数。
 */
export interface BatchRetryOptions {
  batchSelNotes: ComputedRef<CardItem[]>
  batchBusy: Ref<boolean>
  refresh: () => Promise<void>
  exitBatch: () => void
}

export function useBatchRetry(opts: BatchRetryOptions) {
  const { batchSelNotes, batchBusy, refresh, exitBatch } = opts
  const batchRetryableNotes = computed(() => batchSelNotes.value.filter((it) => it.task?.status === 'FAILED'))

  async function onBatchRetry() {
    const notes = batchRetryableNotes.value
    if (!notes.length || batchBusy.value) return
    batchBusy.value = true
    const failed: string[] = []
    let ok = 0
    for (const it of notes) {
      try {
        await retryTask(it.id)
        ok++
      } catch {
        failed.push(it.label)
      }
    }
    await refresh()
    exitBatch()
    batchBusy.value = false
    if (failed.length) ElMessage.warning(tr('ui.ddd7fe0d', [ok, failed.length, failed.join(tr('common.listSep'))]))
    else ElMessage.success(tr('ui.e4c4f897', [ok]))
  }

  return { batchRetryableNotes, onBatchRetry }
}
