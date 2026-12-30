import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { fmtHistoryTime, fmtMsgTime, parseServerTime } from '../time'
import { healthDetailOf, healthLabelOf, healthStateOf } from '../model'
import { hasWorkToolBody, toolNoteText, workToolLabel, workToolSummary } from '../work'
import { estTokens, fmtTok } from '../usage'
import type { ChatModelOption } from '../types'

function model(patch: Partial<ChatModelOption>): ChatModelOption {
  return {
    id: 1,
    providerId: 1,
    providerName: 'P',
    providerPreset: 'custom',
    model: 'm',
    vision: false,
    webSearch: false,
    healthOk: null,
    healthMsg: '',
    healthCheckedAt: null,
    healthRetryAt: null,
    checking: false,
    ...patch,
  }
}

describe('time helpers', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-12-25T12:00:00'))
  })
  afterEach(() => vi.useRealTimers())

  it('formats history time relative to today/yesterday', () => {
    expect(fmtHistoryTime('2026-12-25T09:05:00')).toBe('今天 09:05')
    expect(fmtHistoryTime('2026-12-24T23:59:00')).toBe('昨天 23:59')
    expect(fmtHistoryTime('2026-12-01T08:00:00')).toBe('12月1日 08:00')
    expect(fmtHistoryTime(null)).toBe('')
  })

  it('parses server time and formats message completion time', () => {
    expect(parseServerTime('2026-12-25T10:30:00')).toBe(new Date('2026-12-25T10:30:00').getTime())
    expect(parseServerTime('bad')).toBeUndefined()
    expect(fmtMsgTime(new Date('2026-12-25T08:07:00').getTime())).toBe('08:07')
    expect(fmtMsgTime(new Date('2026-12-24T08:07:00').getTime())).toBe('昨天 08:07')
    expect(fmtMsgTime(null)).toBe('')
  })
})

describe('model health helpers', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-12-25T12:00:00'))
  })
  afterEach(() => vi.useRealTimers())

  it('maps health state and labels', () => {
    expect(healthStateOf(model({ checking: true }))).toBe('checking')
    expect(healthStateOf(model({ healthOk: true }))).toBe('ok')
    expect(healthStateOf(model({ healthOk: false }))).toBe('fail')
    expect(healthStateOf(model({}))).toBe('unknown')
    expect(healthLabelOf('ok')).toBe('可用')
    expect(healthLabelOf('fail')).toBe('不可用')
    expect(healthLabelOf('unknown')).toBe('未检测')
    expect(healthLabelOf('checking')).toBe('检测中')
  })

  it('builds health detail with retry time and truncation', () => {
    const retryAt = Date.now() + 3600_000
    expect(healthDetailOf(model({ checking: true }))).toBe('')
    expect(healthDetailOf(model({ healthOk: true }))).toBe('')
    expect(healthDetailOf(model({ healthOk: false, healthRetryAt: retryAt }))).toContain('配额耗尽，预计')
    expect(healthDetailOf(model({ healthOk: false, healthMsg: 'x'.repeat(100) }))).toBe('x'.repeat(80) + '…')
  })
})

describe('work timeline helpers', () => {
  it('formats tool notes and labels', () => {
    expect(toolNoteText('正在检索文稿 1~2…')).toBe('已检索文稿 1~2')
    expect(workToolLabel({ kind: 'tool', text: '检索文稿', tool: 'get_transcript', status: 'running' })).toBe('正在检索文稿…')
    expect(workToolLabel({ kind: 'tool', text: '检索文稿', tool: 'get_transcript', status: 'done' })).toBe('已检索文稿')
    expect(workToolLabel({ kind: 'tool', text: '正在检索文稿 1~2...', status: 'done' })).toBe('已检索文稿 1~2')
    expect(workToolSummary({ kind: 'tool', text: 't', status: 'running', summary: 'x' })).toBe('')
    expect(workToolSummary({ kind: 'tool', text: 't', status: 'done', summary: '命中 2 条' })).toBe('命中 2 条')
    expect(hasWorkToolBody({ kind: 'tool', text: 't', status: 'running' })).toBe(true)
    expect(hasWorkToolBody({ kind: 'tool', text: 't', status: 'done' })).toBe(false)
    expect(hasWorkToolBody({ kind: 'tool', text: 't', status: 'done', detail: '参数' })).toBe(true)
    expect(hasWorkToolBody({ kind: 'tool', text: 't', status: 'done', result: '结果' })).toBe(true)
  })
})

describe('usage helpers', () => {
  it('estimates tokens and formats numbers', () => {
    expect(estTokens('')).toBe(0)
    expect(estTokens('你好')).toBe(2)
    expect(estTokens('abcd')).toBe(1)
    expect(fmtTok(999)).toBe('999')
    expect(fmtTok(1500)).toBe('1.5K')
    expect(fmtTok(2_000_000)).toBe('2.0M')
  })
})
