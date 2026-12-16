/**
 * 供应商预设（技术文档 §5.4 + 云端 ASR 适配）：添加供应商弹窗的候选卡片与列表头像元信息。
 * 大模型统一 OpenAI 兼容 chat/completions；语音识别按 engine 分协议。
 */
export type ProviderKind = 'llm' | 'asr' | 'chat'
export type AsrEngine = 'local' | 'volcano' | 'cloud' | 'bailian'

export interface ProviderPreset {
  key: string
  label: string
  kind: ProviderKind
  /** 预填 Base URL / 服务端点（火山 ASR 留空 = Plan 专属端点） */
  baseUrl: string
  model: string
  apiKeyRequired: boolean
  /** 卡片头像：底色（低饱和）+ 字符 */
  color: string
  glyph: string
  /** 仅 asr：转写协议 */
  engine?: AsrEngine
  /** 弹窗表单下的说明 */
  hint?: string
}

export const PROVIDER_PRESETS: ProviderPreset[] = [
  // ---- 大模型（OpenAI 兼容）----
  {
    key: 'ark',
    label: '火山方舟',
    kind: 'llm',
    baseUrl: 'https://ark.cn-beijing.volces.com/api/v3',
    model: 'doubao-seed-1-6-flash-250615',
    apiKeyRequired: true,
    color: '#f56c6c',
    glyph: '火',
    hint: '方舟「API Key 管理」创建 Key；模型名填具体模型 ID 或 ep-xx 推理接入点 ID',
  },
  {
    key: 'deepseek',
    label: 'DeepSeek',
    kind: 'llm',
    baseUrl: 'https://api.deepseek.com/v1',
    model: 'deepseek-chat',
    apiKeyRequired: true,
    color: '#4d6bfe',
    glyph: 'D',
  },
  {
    key: 'qwen',
    label: '通义千问',
    kind: 'llm',
    baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    model: 'qwen-plus',
    apiKeyRequired: true,
    color: '#7b5cff',
    glyph: '通',
  },
  {
    key: 'zhipu',
    label: '智谱 GLM',
    kind: 'llm',
    baseUrl: 'https://open.bigmodel.cn/api/paas/v4',
    model: 'glm-4-flash',
    apiKeyRequired: true,
    color: '#2f6bff',
    glyph: '智',
  },
  {
    key: 'kimi',
    label: 'Kimi',
    kind: 'llm',
    baseUrl: 'https://api.moonshot.cn/v1',
    model: 'moonshot-v1-32k',
    apiKeyRequired: true,
    color: '#16191e',
    glyph: 'K',
  },
  {
    key: 'siliconflow',
    label: '硅基流动',
    kind: 'llm',
    baseUrl: 'https://api.siliconflow.cn/v1',
    model: 'Qwen/Qwen2.5-72B-Instruct',
    apiKeyRequired: true,
    color: '#7c3aed',
    glyph: '硅',
  },
  {
    key: 'openai',
    label: 'OpenAI',
    kind: 'llm',
    baseUrl: 'https://api.openai.com/v1',
    model: 'gpt-4o-mini',
    apiKeyRequired: true,
    color: '#10a37f',
    glyph: 'O',
  },
  {
    key: 'openrouter',
    label: 'OpenRouter',
    kind: 'llm',
    baseUrl: 'https://openrouter.ai/api/v1',
    model: 'openai/gpt-4o-mini',
    apiKeyRequired: true,
    color: '#6467f2',
    glyph: 'R',
  },
  {
    key: 'ollama',
    label: 'Ollama（本地）',
    kind: 'llm',
    baseUrl: 'http://localhost:11434/v1',
    model: 'qwen2.5:7b',
    apiKeyRequired: false,
    color: '#3f4a5a',
    glyph: '骆驼',
  },
  {
    key: 'custom',
    label: '自定义',
    kind: 'llm',
    baseUrl: '',
    model: '',
    apiKeyRequired: true,
    color: '#909399',
    glyph: '⚙',
    hint: '任意 OpenAI 兼容接口（/chat/completions），填 Base URL + 模型名 + API Key',
  },

  // ---- 语音识别 ----
  {
    key: 'local',
    label: '内置 FunASR',
    kind: 'asr',
    baseUrl: '',
    model: '',
    apiKeyRequired: false,
    color: '#67c23a',
    glyph: '本',
    engine: 'local',
    hint: '视频音频在本地服务器识别，免费、无需任何配置；长视频耗时较长',
  },
  {
    key: 'volcano',
    label: '火山豆包',
    kind: 'asr',
    baseUrl: '',
    model: '',
    apiKeyRequired: true,
    color: '#f56c6c',
    glyph: '豆',
    engine: 'volcano',
    hint: '方舟「API Key 管理」创建 API Key 即可（新版单 Key 鉴权）；旧版语音控制台应用再填 App ID',
  },
  {
    key: 'groq',
    label: 'Groq',
    kind: 'asr',
    baseUrl: 'https://api.groq.com/openai/v1',
    model: 'whisper-large-v3',
    apiKeyRequired: true,
    color: '#f55036',
    glyph: 'G',
    engine: 'cloud',
  },
  {
    key: 'openai_whisper',
    label: 'OpenAI Whisper',
    kind: 'asr',
    baseUrl: 'https://api.openai.com/v1',
    model: 'whisper-1',
    apiKeyRequired: true,
    color: '#10a37f',
    glyph: 'O',
    engine: 'cloud',
  },
  {
    key: 'siliconflow_asr',
    label: '硅基流动',
    kind: 'asr',
    baseUrl: 'https://api.siliconflow.cn/v1',
    model: 'FunAudioLLM/SenseVoiceSmall',
    apiKeyRequired: true,
    color: '#7c3aed',
    glyph: '硅',
    engine: 'cloud',
  },
  {
    key: 'bailian',
    label: '阿里百炼',
    kind: 'asr',
    baseUrl: 'https://dashscope.aliyuncs.com',
    model: 'qwen-audio-3.1-asr-flash',
    apiKeyRequired: true,
    color: '#ff6a00',
    glyph: '阿',
    engine: 'bailian',
    hint: '百炼语音模型走原生接口（不是 OpenAI /audio/transcriptions）。填工作空间域名（控制台 API 地址去掉 /compatible-mode/v1，如 https://llm-xxxx.cn-beijing.maas.aliyuncs.com）或公网 https://dashscope.aliyuncs.com；长音频后端自动切片拼接时间轴。',
  },
  {
    key: 'custom',
    label: '自定义',
    kind: 'asr',
    baseUrl: '',
    model: '',
    apiKeyRequired: true,
    color: '#909399',
    glyph: '⚙',
    engine: 'cloud',
    hint: '任意 OpenAI 兼容 /audio/transcriptions 服务（自建 whisper server、faster-whisper 等同协议服务）',
  },
]

export const presetsOfKind = (kind: ProviderKind): ProviderPreset[] =>
  // chat（AI 助手对话卡）复用大模型预设（火山/DeepSeek/智谱快捷填充；仅预设参数，卡本身仍是 chat 槽位）
  kind === 'chat' ? PROVIDER_PRESETS.filter((p) => p.kind === 'llm') : PROVIDER_PRESETS.filter((p) => p.kind === kind)

export function presetOf(kind: ProviderKind, preset: string | null | undefined): ProviderPreset | undefined {
  if (!preset) return undefined
  const p = PROVIDER_PRESETS.find((x) => x.kind === kind && x.key === preset)
    ?? (kind === 'chat' ? PROVIDER_PRESETS.find((x) => x.kind === 'llm' && x.key === preset) : undefined)
  if (p) return p
  return PROVIDER_PRESETS.find((x) => x.kind === kind && x.key === 'custom')
}

/** 列表卡片头像：预设用品牌元信息；自定义/未知预设取名称首字符 */
export function avatarOf(kind: ProviderKind, preset: string | null | undefined, name: string) {
  const p = presetOf(kind, preset)
  if (p && preset !== 'custom') return { color: p.color, glyph: p.glyph }
  const ch = (name || '').trim().charAt(0)
  return { color: p?.color ?? '#909399', glyph: ch || '⚙' }
}
