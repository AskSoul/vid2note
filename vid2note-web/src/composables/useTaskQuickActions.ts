import { ElMessage } from 'element-plus'
import { getNote, retryTask } from '@/api/tasks'
import type { TaskVO } from '@/api/types'
import { copyText } from '@/utils/clipboard'
import { continuePlan } from '@/utils/taskQuickActions'
import { t as tr } from '@/i18n'

/** 右键快捷操作「复制」：拉取当前任务笔记并复制内容总结（summaryMd 原文）到剪贴板 */
export async function copyTaskSummary(taskId: number): Promise<void> {
  try {
    const note = await getNote(taskId)
    const md = note?.summaryMd
    if (!md || !md.trim()) {
      ElMessage.warning(tr('ui.fab4073f'))
      return
    }
    const ok = await copyText(md)
    if (ok) ElMessage.success(tr('ui.114dc5a2'))
    else ElMessage.error(tr('ui.1e5963a4'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('ui.1dc2df25'))
  }
}

/**
 * 右键快捷操作「继续」：仅失败且尚未产出文稿的任务走重试（从失败步骤续跑）；
 * 已有文稿后的总结/导图失败或缺失使用右键「重构」入口。
 * @returns 是否已发起请求（调用方成功后刷新列表）
 */
export async function continueTask(task: TaskVO): Promise<boolean> {
  const plan = continuePlan(task)
  if (plan !== 'retry') return false
  try {
    await retryTask(task.id)
    ElMessage.success(tr('ui.56857887'))
    return true
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('ui.e8abd0bc'))
    return false
  }
}
