import type { ProviderDetailVO, ProviderModelVO, ProviderRole } from '@/api/providers'
import { t as tr } from '@/i18n'

/** 供应商用途元数据（文本生成 / 助手对话 / 语音识别；getter 读取时按当前语言翻译，切换即时生效） */
export const ROLE_META: { role: ProviderRole; title: string; desc: string }[] = [
  { role: 'llm', get title() { return tr('ui.f953bd8d') }, get desc() { return tr('ui.5985b22f') } },
  { role: 'chat', get title() { return tr('ui.e07efddb') }, get desc() { return tr('ui.3ff85acb') } },
  { role: 'asr', get title() { return tr('ui.84ca6799') }, get desc() { return tr('ui.e4693a8f') } },
]

/** 模型展示名：模型名优先，缺省按预设回退本地/豆包语音/默认模型 */
export function modelText(m: ProviderModelVO, p: ProviderDetailVO): string {
  if (m.model) return m.model
  if (p.preset === 'local') return tr('ui.46e5e99b')
  if (p.preset === 'volcano') return tr('ui.c5951182')
  return tr('ui.ca650a08')
}
