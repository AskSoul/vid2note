import { describe, expect, it } from 'vitest'
import {
  buildRegenTargets,
  defaultRegenAssociations,
  normalizeRegenTemplateId,
  regenAssociationOptions,
  regenConfirmMessage,
  regenIncludesSummary,
  toggleRegenAssociation,
} from '@/utils/regenOptions'

describe('regenOptions', () => {
  it('defaults: nothing linked for all targets', () => {
    expect(defaultRegenAssociations()).toEqual({ linkSummary: false, linkMindmap: false })
    expect(buildRegenTargets('transcript', defaultRegenAssociations())).toEqual(['transcript'])
    expect(buildRegenTargets('summary', defaultRegenAssociations())).toEqual(['summary'])
    expect(buildRegenTargets('mindmap', defaultRegenAssociations())).toEqual(['mindmap'])
  })

  it('transcript: summary-only and summary+mindmap combinations', () => {
    const s = toggleRegenAssociation('transcript', defaultRegenAssociations(), 'linkSummary', true)
    expect(s).toEqual({ linkSummary: true, linkMindmap: false })
    expect(buildRegenTargets('transcript', s)).toEqual(['transcript', 'summary'])
    const sm = toggleRegenAssociation('transcript', s, 'linkMindmap', true)
    expect(sm).toEqual({ linkSummary: true, linkMindmap: true })
    expect(buildRegenTargets('transcript', sm)).toEqual(['transcript', 'summary', 'mindmap'])
  })

  it('transcript: summary and mindmap associations are independent (#107)', () => {
    const m = toggleRegenAssociation('transcript', defaultRegenAssociations(), 'linkMindmap', true)
    expect(m).toEqual({ linkSummary: false, linkMindmap: true })
    expect(buildRegenTargets('transcript', m)).toEqual(['transcript', 'mindmap'])
    const s = toggleRegenAssociation('transcript', defaultRegenAssociations(), 'linkSummary', true)
    expect(s).toEqual({ linkSummary: true, linkMindmap: false })
    expect(buildRegenTargets('transcript', s)).toEqual(['transcript', 'summary'])
    const sm = toggleRegenAssociation('transcript', s, 'linkMindmap', true)
    expect(sm).toEqual({ linkSummary: true, linkMindmap: true })
    expect(buildRegenTargets('transcript', sm)).toEqual(['transcript', 'summary', 'mindmap'])
    // 取消总结不清除导图
    const keepMap = toggleRegenAssociation('transcript', sm, 'linkSummary', false)
    expect(keepMap).toEqual({ linkSummary: false, linkMindmap: true })
  })

  it('summary: optional mindmap link only', () => {
    const on = toggleRegenAssociation('summary', defaultRegenAssociations(), 'linkMindmap', true)
    expect(on).toEqual({ linkSummary: false, linkMindmap: true })
    expect(buildRegenTargets('summary', on)).toEqual(['summary', 'mindmap'])
    expect(regenIncludesSummary('summary', on)).toBe(true)
  })

  it('mindmap: no association options and no summary in targets', () => {
    expect(regenAssociationOptions('mindmap')).toEqual([])
    expect(regenAssociationOptions('transcript').map((o) => o.label)).toEqual(['关联重构总结', '关联重构导图'])
    expect(regenAssociationOptions('summary').map((o) => o.label)).toEqual(['关联重构导图'])
    expect(buildRegenTargets('mindmap', defaultRegenAssociations())).toEqual(['mindmap'])
    expect(regenIncludesSummary('mindmap', defaultRegenAssociations())).toBe(false)
    expect(regenIncludesSummary('transcript', defaultRegenAssociations())).toBe(false)
  })

  it('confirm messages no longer promise automatic downstream sync', () => {
    expect(regenConfirmMessage('transcript')).toContain('默认不会自动更新')
    expect(regenConfirmMessage('summary')).toContain('默认不会自动更新')
    expect(regenConfirmMessage('mindmap')).toContain('失败会在导图页签显示失败原因')
  })

  it('normalizeRegenTemplateId: keeps builtin/custom, falls back to standard when missing', () => {
    const templates = [{ id: 77 }, { id: 88 }]
    expect(normalizeRegenTemplateId(null, templates)).toBe(0)
    expect(normalizeRegenTemplateId(undefined, templates)).toBe(0)
    expect(normalizeRegenTemplateId(0, templates)).toBe(0)
    expect(normalizeRegenTemplateId(-1, templates)).toBe(-1)
    expect(normalizeRegenTemplateId(-2, templates)).toBe(-2)
    expect(normalizeRegenTemplateId(77, templates)).toBe(77)
    expect(normalizeRegenTemplateId(99, templates)).toBe(0)
    expect(normalizeRegenTemplateId(-3, templates)).toBe(0)
  })
})
