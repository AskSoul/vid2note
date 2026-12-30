import { describe, expect, it } from 'vitest'
import type { TaskVO } from '@/api/types'
import {
  buildTaskQuickActions,
  canOpenTask,
  canRegenTask,
  continuePlan,
  needsContinue,
} from '@/utils/taskQuickActions'

function task(patch: Partial<TaskVO> = {}): TaskVO {
  return {
    id: 1,
    title: 't',
    status: 'DONE',
    archived: false,
    hasCues: true,
    hasSummary: true,
    hasMap: true,
    ...patch,
  } as TaskVO
}

const noopHandlers = {
  open: () => undefined,
  remove: () => undefined,
  archive: () => undefined,
  copySummary: () => undefined,
  continue: () => undefined,
}

describe('taskQuickActions', () => {
  it('canOpenTask: failed task openable only with cues; non-failed keeps openable', () => {
    expect(canOpenTask({ status: 'DONE', hasCues: false })).toBe(true)
    expect(canOpenTask({ status: 'FAILED', hasCues: true })).toBe(true)
    expect(canOpenTask({ status: 'FAILED', hasCues: false })).toBe(false)
  })

  it('needsContinue: only FAILED without cues (pre-transcript failures) shows 继续', () => {
    expect(needsContinue({ status: 'FAILED', hasCues: false })).toBe(true)
    expect(needsContinue({ status: 'FAILED', hasCues: true })).toBe(false)
    expect(needsContinue({ status: 'DONE', hasCues: true })).toBe(false)
    expect(needsContinue({ status: 'SUMMARIZING', hasCues: false })).toBe(false)
  })

  it('canRegenTask: DONE or FAILED with cues; early failed tasks cannot regen', () => {
    expect(canRegenTask({ status: 'DONE', hasCues: false })).toBe(true)
    expect(canRegenTask({ status: 'FAILED', hasCues: true })).toBe(true)
    expect(canRegenTask({ status: 'FAILED', hasCues: false })).toBe(false)
    expect(canRegenTask({ status: 'PENDING', hasCues: true })).toBe(false)
  })

  it('continuePlan: retry only for FAILED without cues', () => {
    expect(continuePlan({ status: 'FAILED', hasCues: false })).toBe('retry')
    expect(continuePlan({ status: 'FAILED', hasCues: true })).toBeNull()
    expect(continuePlan({ status: 'DONE', hasCues: true })).toBeNull()
  })

  it('builds quick actions order and conditional entries', () => {
    const normal = buildTaskQuickActions(task(), noopHandlers).map((a) => a.key)
    expect(normal).toEqual(['open', 'archive', 'copy', 'delete'])

    const archived = buildTaskQuickActions(task({ archived: true }), noopHandlers)
    const archiveAction = archived.find((a) => a.key === 'archive')
    expect(archiveAction?.label).toBe('恢复')
    expect(archiveAction?.title).toBe('取消归档')

    const failedWithCues = buildTaskQuickActions(
      task({ status: 'FAILED', hasCues: true, hasSummary: false, hasMap: false }),
      noopHandlers,
    ).map((a) => a.key)
    // 总结/导图阶段失败（已有文稿）不再显示继续，改走右键「重构」入口
    expect(failedWithCues).toEqual(['open', 'archive', 'copy', 'delete'])

    const failedNoCues = buildTaskQuickActions(
      task({ status: 'FAILED', hasCues: false, hasSummary: false, hasMap: false }),
      noopHandlers,
    ).map((a) => a.key)
    expect(failedNoCues).toEqual(['continue', 'archive', 'copy', 'delete'])

    const incomplete = buildTaskQuickActions(
      task({ status: 'DONE', hasSummary: true, hasMap: false }),
      noopHandlers,
    ).map((a) => a.key)
    // DONE 缺产物由右键「重构」重新生成，不再显示继续
    expect(incomplete).toEqual(['open', 'archive', 'copy', 'delete'])

    // 删除不再使用 danger 红色标记（颜色与其他项对齐）
    const deleteAction = buildTaskQuickActions(task(), noopHandlers).find((a) => a.key === 'delete')
    expect(deleteAction).toBeTruthy()
    expect('danger' in (deleteAction ?? {})).toBe(false)
  })
})
