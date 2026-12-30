import type { Component } from 'vue'
import { Box, CopyDocument, Delete, FolderOpened, VideoPlay } from '@element-plus/icons-vue'
import type { TaskVO } from '@/api/types'
import { t as tr } from '@/i18n'

/** 任务右键菜单顶部快捷操作条项（参考 Windows 11 右键菜单顶部图标行） */
export interface QuickAction {
  key: string
  label: string
  icon?: Component
  disabled?: boolean
  title?: string
  action?: () => unknown
}

export interface TaskQuickHandlers {
  open: () => unknown
  remove: () => unknown
  archive: () => unknown
  copySummary: () => unknown
  continue: () => unknown
}

/** 只要字幕生成成功（hasCues）就可以打开笔记：失败任务有字幕也允许打开，不再强制重试 */
export function canOpenTask(task: Pick<TaskVO, 'status' | 'hasCues'>): boolean {
  if (task.status === 'FAILED') return !!task.hasCues
  return true
}

/** 是否显示「继续」快捷图标：仅失败且尚未产出文稿（下载/转写阶段失败）走重试；
 * 已产出文稿后的总结/导图阶段失败或产物缺失直接通过右键「重构」入口重新生成 */
export function needsContinue(task: Pick<TaskVO, 'status' | 'hasCues'>): boolean {
  return task.status === 'FAILED' && !task.hasCues
}

/** 是否显示右键「重构」入口：已完成任务，或失败但已有文稿可基于现有文稿重新生成（总结/导图） */
export function canRegenTask(task: Pick<TaskVO, 'status' | 'hasCues'>): boolean {
  if (task.status === 'DONE') return true
  return task.status === 'FAILED' && !!task.hasCues
}

/** 「继续」动作计划：仅失败且尚未产出文稿时走重试（从失败步骤续跑） */
export function continuePlan(task: Pick<TaskVO, 'status' | 'hasCues'>): 'retry' | null {
  return needsContinue(task) ? 'retry' : null
}

/**
 * 构造任务右键菜单顶部快捷操作（继续(条件，占打开位置) / 打开 / 归档 / 复制内容总结 / 删除）。
 * 2026-12-28 调整：需要「继续」时放到首位（打开原位置）；删除图标与文字颜色与其他项一致（无红色 danger）。
 */
export function buildTaskQuickActions(task: TaskVO, h: TaskQuickHandlers): QuickAction[] {
  const actions: QuickAction[] = []
  if (needsContinue(task)) {
    actions.push({
      key: 'continue',
      label: tr('ui.0983af5d'),
      title: task.status === 'FAILED' ? tr('ui.a4389fa9') : tr('ui.8afc7406'),
      icon: VideoPlay,
      action: h.continue,
    })
  }
  if (canOpenTask(task)) {
    actions.push({ key: 'open', label: tr('ui.536c0db8'), title: tr('ui.95fba67e'), icon: FolderOpened, action: h.open })
  }
  // 快捷条宽度有限：已归档时用短标签「恢复」避免「取消归档」被截断成省略号，完整语义保留在 tooltip/title
  actions.push({
    key: 'archive',
    label: task.archived ? tr('ui.quickActionRestore') : tr('ui.b72691f5'),
    title: task.archived ? tr('ui.c2fbfa4a') : tr('ui.b72691f5'),
    icon: Box,
    action: h.archive,
  })
  actions.push({ key: 'copy', label: tr('ui.edbcc4ec'), title: tr('ui.f7736137'), icon: CopyDocument, action: h.copySummary })
  actions.push({ key: 'delete', label: tr('ui.b67e537d'), title: tr('ui.7b61069b'), icon: Delete, action: h.remove })
  return actions
}
