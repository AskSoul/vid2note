import { t as tr } from '@/i18n'
/**
 * 供应商预设（2026-12-21 参考 Mika 整合语言模型 + 语音模型）：
 * 一个供应商可以添加多个模型；同一把 Key/地址能同时服务语言模型与语音模型的供应商（OpenAI / 硅基流动 /
 * 通义千问 / Groq / 自定义 / 火山方舟）合并为一张预设卡，可添加两种类型模型；其余仅支持对应能力。
 * 2026-12-27：火山方舟（Ark）与火山豆包语音合并为一张「火山方舟」卡——Agent Plan 同一把专属 API Key
 * 同时支持方舟语言模型与豆包语音识别（SAUC），Base URL 含 /api/plan 自动走 Plan 端点；预设 key 沿用
 * 历史 'volcano'（组件层按此 key 判定语音引擎/表单能力），存量 'ark' 卡经 PRESET_ALIASES/后端对外归一兼容。
 */
export type ProviderKind = 'llm' | 'asr' | 'chat'
export type ModelKind = 'llm' | 'asr'
export type AsrEngine = 'local' | 'volcano' | 'cloud' | 'bailian'

export interface ProviderPreset {
  key: string
  label: string
  /** 主能力（兼容旧字段/头像/默认模型） */
  kind: ProviderKind
  /** 该预设可添加的模型类型（首个为主类型） */
  kinds: ModelKind[]
  /** 预填 Base URL / 服务端点（火山 ASR 留空 = Plan 专属端点） */
  baseUrl: string
  /** 主类型默认模型（兼容旧字段） */
  model: string
  /** 按模型类型预填的默认模型名 */
  defaultModels: Partial<Record<ModelKind, string>>
  apiKeyRequired: boolean
  /** 卡片头像：底色（低饱和）+ 字符（无官方 logo 时的回退） */
  color: string
  glyph: string
  /** 2026-12-21：官方 logo（本地资源，相对 public 根）；有 logo 时头像/预设卡优先渲染图片 */
  logo?: string
  /** 仅 asr：转写协议 */
  engine?: AsrEngine
  /** 弹窗表单下的说明 */
  hint?: string
}

export const PROVIDER_PRESETS: ProviderPreset[] = [
  {
    key: 'volcano',
    get label() { return tr('ui.9ba80e34') },
    kind: 'llm',
    kinds: ['llm', 'asr'],
    baseUrl: 'https://ark.cn-beijing.volces.com/api/v3',
    model: 'doubao-seed-1-6-flash-250615',
    defaultModels: { llm: 'doubao-seed-1-6-flash-250615', asr: '豆包语音识别' },
    apiKeyRequired: true,
    color: '#f56c6c',
    glyph: "火",
    logo: '/provider-logos/volcengine.png',
    engine: 'volcano',
    get hint() { return tr('ui.03b4db4c') },
  },
  {
    key: 'deepseek',
    label: 'DeepSeek',
    kind: 'llm',
    kinds: ['llm'],
    baseUrl: 'https://api.deepseek.com/v1',
    model: 'deepseek-chat',
    defaultModels: { llm: 'deepseek-chat' },
    apiKeyRequired: true,
    color: '#4d6bfe',
    glyph: 'D',
    logo: '/provider-logos/deepseek.png',
    get hint() { return tr('ui.5e5139e1') },
  },
  {
    key: 'qwen',
    get label() { return tr('ui.26f27916') },
    kind: 'llm',
    kinds: ['llm', 'asr'],
    baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    model: 'qwen-plus',
    defaultModels: { llm: 'qwen-plus', asr: 'qwen-audio-3.1-asr-flash' },
    apiKeyRequired: true,
    color: '#7b5cff',
    glyph: "通",
    logo: '/provider-logos/qwen.svg',
    engine: 'bailian',
    get hint() { return tr('ui.7cdc8731') },
  },
  {
    key: 'zhipu',
    get label() { return tr('ui.08d453aa') },
    kind: 'llm',
    kinds: ['llm'],
    baseUrl: 'https://open.bigmodel.cn/api/paas/v4',
    model: 'glm-4-flash',
    defaultModels: { llm: 'glm-4-flash' },
    apiKeyRequired: true,
    color: '#2f6bff',
    glyph: "智",
    logo: '/provider-logos/zhipu.png',
  },
  {
    key: 'kimi',
    label: 'Kimi',
    kind: 'llm',
    kinds: ['llm'],
    baseUrl: 'https://api.moonshot.cn/v1',
    model: 'moonshot-v1-32k',
    defaultModels: { llm: 'moonshot-v1-32k' },
    apiKeyRequired: true,
    color: '#16191e',
    glyph: 'K',
    logo: '/provider-logos/kimi.png',
  },
  {
    key: 'siliconflow',
    get label() { return tr('ui.3b701ec9') },
    kind: 'llm',
    kinds: ['llm', 'asr'],
    baseUrl: 'https://api.siliconflow.cn/v1',
    model: 'Qwen/Qwen2.5-72B-Instruct',
    defaultModels: { llm: 'Qwen/Qwen2.5-72B-Instruct', asr: 'FunAudioLLM/SenseVoiceSmall' },
    apiKeyRequired: true,
    color: '#7c3aed',
    glyph: "硅",
    logo: '/provider-logos/siliconflow.png',
    engine: 'cloud',
    get hint() { return tr('ui.2784f507') },
  },
  {
    key: 'openai',
    label: 'OpenAI',
    kind: 'llm',
    kinds: ['llm', 'asr'],
    baseUrl: 'https://api.openai.com/v1',
    model: 'gpt-4o-mini',
    defaultModels: { llm: 'gpt-4o-mini', asr: 'whisper-1' },
    apiKeyRequired: true,
    color: '#10a37f',
    glyph: 'O',
    logo: '/provider-logos/openai.png',
    engine: 'cloud',
    get hint() { return tr('ui.da03c9c7') },
  },
  {
    key: 'groq',
    label: 'Groq',
    kind: 'asr',
    kinds: ['llm', 'asr'],
    baseUrl: 'https://api.groq.com/openai/v1',
    model: 'whisper-large-v3',
    defaultModels: { llm: 'llama-3.3-70b-versatile', asr: 'whisper-large-v3' },
    apiKeyRequired: true,
    color: '#f55036',
    glyph: 'G',
    logo: '/provider-logos/groq.png',
    engine: 'cloud',
    get hint() { return tr('ui.87bff0d9') },
  },
  {
    key: 'openrouter',
    label: 'OpenRouter',
    kind: 'llm',
    kinds: ['llm'],
    baseUrl: 'https://openrouter.ai/api/v1',
    model: 'openai/gpt-4o-mini',
    defaultModels: { llm: 'openai/gpt-4o-mini' },
    apiKeyRequired: true,
    color: '#6467f2',
    glyph: 'R',
    logo: '/provider-logos/openrouter.png',
  },
  {
    key: 'ollama',
    get label() { return tr('ui.061a487c') },
    kind: 'llm',
    kinds: ['llm'],
    baseUrl: 'http://localhost:11434/v1',
    model: 'qwen2.5:7b',
    defaultModels: { llm: 'qwen2.5:7b' },
    apiKeyRequired: false,
    color: '#3f4a5a',
    glyph: "骆",
    logo: '/provider-logos/ollama.svg',
  },
  {
    key: 'local',
    get label() { return tr('ui.e47900a9') },
    kind: 'asr',
    kinds: ['asr'],
    baseUrl: '',
    model: 'FunASR',
    defaultModels: { asr: 'FunASR' },
    apiKeyRequired: false,
    color: '#67c23a',
    glyph: "本",
    logo: '/provider-logos/local.svg',
    engine: 'local',
    get hint() { return tr('ui.8aedf779') },
  },
  {
    key: 'custom',
    get label() { return tr('ui.4310c13d') },
    kind: 'llm',
    kinds: ['llm', 'asr'],
    baseUrl: '',
    model: '',
    defaultModels: { llm: '', asr: '' },
    apiKeyRequired: true,
    color: '#909399',
    glyph: '⚙',
    logo: '/provider-logos/custom.svg',
    engine: 'cloud',
    get hint() { return tr('ui.2b8918e2') },
  },
]

/** 旧预设 key → 新统一预设 key（存量供应商兼容；ark 已合并进 volcano/火山方舟） */
const PRESET_ALIASES: Record<string, string> = {
  openai_whisper: 'openai',
  siliconflow_asr: 'siliconflow',
  bailian: 'qwen',
  ark: 'volcano',
}

/** 按 key 找预设（自动兼容存量别名 openai_whisper/siliconflow_asr/bailian） */
export function findPreset(preset: string | null | undefined): ProviderPreset | undefined {
  if (!preset) return undefined
  const key = PRESET_ALIASES[preset] ?? preset
  return PROVIDER_PRESETS.find((x) => x.key === key)
}

export const presetsOfKind = (kind: ProviderKind): ProviderPreset[] => {
  const k = kind === 'chat' ? 'llm' : kind
  return PROVIDER_PRESETS.filter((p) => p.kinds.includes(k as ModelKind))
}

export function presetOf(kind: ProviderKind, preset: string | null | undefined): ProviderPreset | undefined {
  if (!preset) return undefined
  const key = PRESET_ALIASES[preset] ?? preset
  const p = PROVIDER_PRESETS.find((x) => x.key === key)
  if (p) return p
  return PROVIDER_PRESETS.find((x) => x.key === 'custom')
}

/** 预设是否支持某类型模型（兼容旧 key） */
export function presetSupportsKind(preset: string | null | undefined, kind: ModelKind): boolean {
  if (!preset) return false
  // 2026-12-21：旧 bailian key 与 qwen 同能力（语言模型 + 语音模型），经 PRESET_ALIASES 映射到 qwen 预设
  const key = PRESET_ALIASES[preset] ?? preset
  const p = PROVIDER_PRESETS.find((x) => x.key === key)
  return !!p && p.kinds.includes(kind)
}

/** 预设某类型的默认模型名 */
export function defaultModelFor(preset: string | null | undefined, kind: ModelKind): string {
  if (!preset) return ''
  const key = PRESET_ALIASES[preset] ?? preset
  const p = PROVIDER_PRESETS.find((x) => x.key === key)
  return p?.defaultModels[kind] ?? ''
}

/** 2026-12-21：预设官方 logo 路径（无/未知返回空串，调用方回退字符头像） */
export function presetLogo(preset: string | null | undefined): string {
  if (!preset) return ''
  const key = PRESET_ALIASES[preset] ?? preset
  const p = PROVIDER_PRESETS.find((x) => x.key === key)
  return p?.logo ?? ''
}

/** 列表卡片头像：预设用品牌元信息；自定义/未知预设取名称首字符 */
export function avatarOf(kind: ProviderKind, preset: string | null | undefined, name: string) {
  const p = presetOf(kind, preset)
  const canonical = preset ? (PRESET_ALIASES[preset] ?? preset) : ''
  if (p && canonical !== 'custom') return { color: p.color, glyph: p.glyph }
  const ch = (name || '').trim().charAt(0)
  return { color: p?.color ?? '#909399', glyph: ch || '⚙' }
}
