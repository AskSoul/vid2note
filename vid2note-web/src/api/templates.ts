import { http } from './http'
import type { SummaryTemplateVO } from './types'

/**
 * 总结模板 CRUD（创建任务时选用）。
 * 内置模板两种：标准总结(0) / 灵活总结(-1)（2026-12-25 下线内容总结 -2），可在设置→总结模板中查看修改
 * （builtin=1 时列表附带）：updateTemplate 保存结构文案覆盖，deleteTemplate 对内置 id = 清除覆盖恢复内置文案；
 * 模板下拉（TemplateSelect/重新生成）仍只拉自定义列表，内置两项由组件硬编码（顺序见各组件注释）。
 */
export const listTemplates = (includeBuiltin = false) =>
  http.get<SummaryTemplateVO[]>(includeBuiltin ? '/templates?builtin=1' : '/templates')

export const createTemplate = (name: string, content: string) =>
  http.post<SummaryTemplateVO>('/templates', { name, content })

export const updateTemplate = (id: number, name: string, content: string) =>
  http.put<SummaryTemplateVO>(`/templates/${id}`, { name, content })

/** 删除自定义模板；id=0/-1（内置模板）时语义为「恢复内置默认文案」 */
export const deleteTemplate = (id: number) => http.delete<void>(`/templates/${id}`)

/** 卡片拖拽排序：ids 为自定义模板全量显示顺序（内置模板固定在前不参与） */
export const reorderTemplates = (ids: number[]) => http.put<void>('/templates/order', { ids })
