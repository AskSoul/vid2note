import { beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn() } }))
vi.mock('@/api/tasks', () => ({ regenTask: vi.fn().mockResolvedValue(undefined) }))
vi.mock('@/api/templates', () => ({ listTemplates: vi.fn().mockResolvedValue([{ id: 77, name: '自定义模板' }]) }))

import { regenTask } from '@/api/tasks'
import { listTemplates } from '@/api/templates'
import type { TaskVO } from '@/api/types'
import { useTaskRegenDialog } from '../useTaskRegenDialog'

const task = (id: number, templateId: number | null): TaskVO => ({ id, templateId } as TaskVO)

describe('useTaskRegenDialog', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('opens dialog, loads templates once and initializes templateId from task', async () => {
    const dlg = useTaskRegenDialog(() => undefined)
    await dlg.openRegenDialog(task(1, 77), 'summary')
    expect(listTemplates).toHaveBeenCalledTimes(1)
    expect(dlg.regenTemplates.value).toHaveLength(1)
    expect(dlg.regenTemplateId.value).toBe(77)

    // 已删自定义模板回退标准总结；模板列表不重复请求
    await dlg.openRegenDialog(task(2, 999), 'summary')
    expect(dlg.regenTemplateId.value).toBe(0)
    expect(listTemplates).toHaveBeenCalledTimes(1)
  })

  it('confirm forwards selected templateId to regenTask', async () => {
    const onDone = vi.fn()
    const dlg = useTaskRegenDialog(onDone)
    await dlg.openRegenDialog(task(3, 0), 'summary')
    await dlg.confirmRegenDialog({ targets: ['summary', 'mindmap'], templateId: 77 })
    expect(regenTask).toHaveBeenCalledWith(3, ['summary', 'mindmap'], 77)
    expect(dlg.regenDialog.visible).toBe(false)
    expect(onDone).toHaveBeenCalledTimes(1)
  })

  it('confirm without templateId passes undefined (non-summary targets)', async () => {
    const dlg = useTaskRegenDialog(() => undefined)
    await dlg.openRegenDialog(task(4, 0), 'mindmap')
    await dlg.confirmRegenDialog({ targets: ['mindmap'], templateId: undefined })
    expect(regenTask).toHaveBeenCalledWith(4, ['mindmap'], undefined)
  })

  it('无打开任务时确认直接关闭；保存失败提示错误且不触发 onDone', async () => {
    const onDone = vi.fn()
    const dlg = useTaskRegenDialog(onDone)
    dlg.regenDialog.visible = true
    await dlg.confirmRegenDialog({ targets: ['summary'] })
    expect(dlg.regenDialog.visible).toBe(false)
    expect(regenTask).not.toHaveBeenCalled()

    const { ElMessage } = await import('element-plus')
    vi.mocked(regenTask).mockRejectedValueOnce(new Error('regen fail'))
    await dlg.openRegenDialog(task(5, 0), 'summary')
    await dlg.confirmRegenDialog({ targets: ['summary'], templateId: 0 })
    expect(ElMessage.error).toHaveBeenCalledWith('regen fail')
    expect(onDone).not.toHaveBeenCalled()
    expect(dlg.regenDialog.visible).toBe(false)
  })

  it('模板列表加载失败不阻塞打开弹窗', async () => {
    vi.mocked(listTemplates).mockRejectedValueOnce(new Error('tpl fail'))
    const dlg = useTaskRegenDialog(() => undefined)
    await dlg.openRegenDialog(task(6, 77), 'summary')
    expect(dlg.regenDialog.visible).toBe(true)
    expect(dlg.regenTemplates.value).toEqual([])
    await dlg.confirmRegenDialog({ targets: ['summary'], templateId: 77 })
    expect(regenTask).toHaveBeenCalledWith(6, ['summary'], 77)
  })
})
