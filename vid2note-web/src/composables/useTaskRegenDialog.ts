import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { regenTask } from '@/api/tasks'
import { listTemplates } from '@/api/templates'
import type { RegenTarget, SummaryTemplateVO, TaskVO } from '@/api/types'
import { normalizeRegenTemplateId, regenConfirmMessage, type RegenDialogTarget } from '@/utils/regenOptions'
import { t as tr } from '@/i18n'

/** 工作台/合集共用的重构确认面板状态（2026-12-28 解耦后对齐播放器：可选关联下游，默认不关联） */
export function useTaskRegenDialog(onDone: () => unknown | Promise<unknown>) {
  const regenDialog = reactive<{ visible: boolean; task: TaskVO | null; target: RegenDialogTarget }>({
    visible: false,
    task: null,
    target: 'summary',
  })
  const regenDialogMessage = computed(() => regenConfirmMessage(regenDialog.target))
  const regenTemplates = ref<SummaryTemplateVO[]>([])
  const regenTemplateId = ref(0)
  let templatesLoaded = false

  async function openRegenDialog(task: TaskVO, target: RegenDialogTarget) {
    regenDialog.task = task
    regenDialog.target = target
    regenTemplateId.value = task.templateId ?? 0
    regenDialog.visible = true
    if (!templatesLoaded) {
      templatesLoaded = true
      try {
        regenTemplates.value = await listTemplates()
        regenTemplateId.value = normalizeRegenTemplateId(regenTemplateId.value, regenTemplates.value)
      } catch {
        regenTemplates.value = [] // 模板列表加载失败不阻塞重新生成
      }
    } else {
      regenTemplateId.value = normalizeRegenTemplateId(regenTemplateId.value, regenTemplates.value)
    }
  }

  async function confirmRegenDialog(payload: { targets: RegenTarget[]; templateId?: number }) {
    const task = regenDialog.task
    regenDialog.visible = false
    if (!task) return
    try {
      await regenTask(task.id, payload.targets, payload.templateId)
      ElMessage.success(tr('ui.1b34c88a'))
      await onDone()
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : tr('ui.9bc20c02'))
    }
  }

  return { regenDialog, regenDialogMessage, regenTemplates, regenTemplateId, openRegenDialog, confirmRegenDialog }
}
