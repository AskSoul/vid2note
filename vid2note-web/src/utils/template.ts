/**
 * 工作台左侧「总结模板」选择器的当前值（2026-12-09 用户口径）。
 *
 * 「生成时选择总结模板」开关（设置→常规）关闭时，订阅页「动态」与频道页「回填历史视频」的
 * 生成/批量生成**沿用工作台左侧已选的模板**，而不是硬用标准总结——用户在工作台选好的模板
 * 是账号级意图，跨页面应当一致。
 *
 * 值语义与 TemplateSelect 一致：0=标准总结，-1=灵活总结，>0=自定义模板 id（-2 内容总结已下线）。
 * TemplateSelect 每次变更都写 localStorage（v2n-template-id），所以这里读到的就是「左侧当前选项」；
 * 未选过/值非法时回落 0（标准总结）。
 */
const STORAGE_KEY = 'v2n-template-id'

/** 工作台当前选中的总结模板 id（0=标准总结） */
export function workbenchTemplateId(): number {
  const n = Number(localStorage.getItem(STORAGE_KEY))
  return Number.isFinite(n) ? n : 0
}