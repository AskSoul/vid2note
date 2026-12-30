import { describe, expect, it } from 'vitest'
import { PROVIDER_PRESETS, defaultModelFor, findPreset, presetSupportsKind } from '../providers'

describe('providers presets（火山方舟 + 豆包语音合并）', () => {
  it('目录中只有一张火山方舟卡，同时支持语言模型与语音模型', () => {
    const volc = PROVIDER_PRESETS.filter((p) => p.label.includes('火山'))
    expect(volc).toHaveLength(1)
    expect(volc[0].key).toBe('volcano')
    expect(volc[0].label).toBe('火山方舟')
    expect(volc[0].kinds).toEqual(['llm', 'asr'])
    expect(volc[0].baseUrl).toBe('https://ark.cn-beijing.volces.com/api/v3')
    expect(PROVIDER_PRESETS.some((p) => p.label.includes('火山豆包语音'))).toBe(false)
  })

  it('火山方舟默认模型与别名兼容', () => {
    expect(defaultModelFor('volcano', 'llm')).toBe('doubao-seed-1-6-flash-250615')
    expect(defaultModelFor('volcano', 'asr')).toBe('豆包语音识别')
    expect(presetSupportsKind('volcano', 'llm')).toBe(true)
    expect(presetSupportsKind('volcano', 'asr')).toBe(true)
    // 存量 ark 卡 / openai_whisper / bailian 等旧 key 兼容
    expect(findPreset('ark')?.key).toBe('volcano')
    expect(presetSupportsKind('ark', 'asr')).toBe(true)
    expect(findPreset('bailian')?.key).toBe('qwen')
  })
})
