import { describe, expect, it } from 'vitest'
import {
  baseKeyOf,
  groupHistoryEntries,
  localHistoryEntries,
  mapServerMessages,
  matchServerIndex,
  mergeHistoryEntries,
  mergeStoredSessions,
  normalizeSessionKey,
  parseClearedPages,
  planLocalMissing,
  preserveLocalRichFields,
  serializeSessions,
  type HistoryEntryLike,
  type ServerSnapshot,
} from '../sessionSync'
import type { ChatMsg, Session } from '../types'

function msg(patch: Partial<ChatMsg> = {}): ChatMsg {
  return { role: 'user', content: 'hello', ...patch }
}

function snapshot(messages: ChatMsg[], clearedSeq: number | null = null): ServerSnapshot {
  return { messages, clearedSeq }
}

describe('session keys', () => {
  it('normalizes /home routes and thread keys to /workbench', () => {
    expect(normalizeSessionKey('/home')).toBe('/workbench')
    expect(normalizeSessionKey('/home#t-abc')).toBe('/workbench#t-abc')
    expect(normalizeSessionKey('/workbench#t-abc')).toBe('/workbench#t-abc')
    expect(normalizeSessionKey('note:12')).toBe('note:12')
    expect(baseKeyOf('/workbench#t-abc')).toBe('/workbench')
    expect(baseKeyOf('note:12#t-a')).toBe('note:12')
    expect(baseKeyOf('analytics')).toBe('analytics')
  })
})

describe('mapServerMessages', () => {
  it('maps server fields and filters invalid roles', () => {
    const out = mapServerMessages([
      {
        id: 7,
        role: 'user',
        content: '问题',
        reasoning: null,
        imageUrls: ['data:image/png;base64,x'],
        attachNames: ['a.pdf'],
        clientMsgId: 'c-1',
        createdAt: '2026-12-25T10:30:00',
      },
      { id: 8, role: 'assistant', content: '回答', reasoning: '思考', createdAt: 'bad' },
      { id: 9, role: 'system', content: 'ignored' },
    ])
    expect(out).toHaveLength(2)
    expect(out[0]).toMatchObject({
      role: 'user',
      content: '问题',
      images: ['data:image/png;base64,x'],
      attachments: [{ name: 'a.pdf', chars: 0 }],
      sid: 7,
      cmid: 'c-1',
      doneAt: new Date('2026-12-25T10:30:00').getTime(),
    })
    expect(out[1]).toMatchObject({ role: 'assistant', content: '回答', reasoning: '思考', sid: 8, doneAt: undefined })
    expect(mapServerMessages(null)).toEqual([])
  })
})

describe('matchServerIndex', () => {
  it('prefers cmid, then sid, then role+content', () => {
    const server: ChatMsg[] = [
      msg({ role: 'user', content: 'same', sid: 1, cmid: 'c-1' }),
      msg({ role: 'assistant', content: 'same', sid: 2, cmid: 'c-2' }),
      msg({ role: 'user', content: 'same', sid: 3 }),
    ]
    expect(matchServerIndex(msg({ role: 'user', content: 'diff', cmid: 'c-1' }), server, new Set())).toBe(0)
    expect(matchServerIndex(msg({ role: 'user', content: 'diff', sid: 3 }), server, new Set())).toBe(2)
    expect(matchServerIndex(msg({ role: 'assistant', content: 'same' }), server, new Set())).toBe(1)
    // 已占用的服务端下标不可复用
    expect(matchServerIndex(msg({ role: 'user', content: 'same' }), server, new Set([0, 2]))).toBe(-1)
  })
})

describe('planLocalMissing', () => {
  it('aligns existing, collects missing and keeps steer pending', () => {
    const local: ChatMsg[] = [
      msg({ content: '已在服务端', cmid: 'c-1' }),
      msg({ content: '本地新增', cmid: 'c-2' }),
      msg({ content: '', cmid: 'c-empty' }),
      msg({ content: '待引导', steer: true }),
    ]
    const server = [msg({ content: '已在服务端', sid: 1, cmid: 'c-1' })]
    const { missing, pendingLocal } = planLocalMissing(local, snapshot(server))
    expect(missing.map((m) => m.cmid)).toEqual(['c-2'])
    expect(pendingLocal.map((m) => m.steer)).toEqual([true])
  })

  it('respects clearedSeq tombstone (drops old/no-sid local, keeps newer sid)', () => {
    const local: ChatMsg[] = [
      msg({ content: '清空前无 sid' }),
      msg({ content: '清空前有 sid', sid: 3 }),
      msg({ content: '清空后有 sid', sid: 6 }),
    ]
    const { missing } = planLocalMissing(local, snapshot([], 5))
    expect(missing.map((m) => m.content)).toEqual(['清空后有 sid'])
  })
})

describe('preserveLocalRichFields', () => {
  it('keeps local work/toolNotes/memos/doneAt on matched assistant messages', () => {
    const server: ChatMsg[] = [
      msg({ role: 'assistant', content: '回答', cmid: 'a-1', sid: 10 }),
      msg({ role: 'assistant', content: '另一条', cmid: 'a-2' }),
    ]
    const local: ChatMsg[] = [
      msg({
        role: 'assistant',
        content: '回答',
        cmid: 'a-1',
        work: [{ kind: 'reasoning', text: '思考', expanded: true }],
        toolNotes: ['正在检索文稿 0:00~10:00'],
        memos: [{ id: 1, scope: 'global', title: '称呼' }],
        doneAt: 1234,
      }),
    ]
    preserveLocalRichFields(server, local)
    expect(server[0].work).toHaveLength(1)
    expect(server[0].toolNotes).toEqual(['正在检索文稿 0:00~10:00'])
    expect(server[0].memos?.length).toBe(1)
    expect(server[0].doneAt).toBe(1234)
    expect(server[1].work).toBeUndefined()
  })

  it('does not overwrite richer server fields', () => {
    const serverWork = [{ kind: 'tool' as const, text: '已有', status: 'done' as const }]
    const server: ChatMsg[] = [msg({ role: 'assistant', content: 'x', cmid: 'a-1', work: serverWork, doneAt: 9 })]
    const local: ChatMsg[] = [
      msg({
        role: 'assistant',
        content: 'x',
        cmid: 'a-1',
        work: [{ kind: 'reasoning', text: '本地', expanded: true }],
        doneAt: 1,
      }),
    ]
    preserveLocalRichFields(server, local)
    expect(server[0].work).toBe(serverWork)
    expect(server[0].doneAt).toBe(1)
  })
})

describe('serializeSessions', () => {
  it('filters empty/steer, sorts, limits sessions and messages, truncates and marks images', () => {
    const sessions: Record<string, Session> = {
      a: {
        key: 'a',
        updatedAt: 1,
        msgs: [msg({ content: 'old' })],
      },
      b: {
        key: 'b',
        updatedAt: 3,
        msgs: [
          msg({ role: 'user', content: '图', images: ['data:x'], sid: 1, cmid: 'c1', doneAt: 10 }),
          msg({ role: 'assistant', content: 'x'.repeat(9000), reasoning: 'r'.repeat(2500), cmid: 'c2' }),
          msg({ role: 'user', content: '引导中', steer: true }),
        ],
      },
      c: {
        key: 'c',
        updatedAt: 2,
        msgs: [msg({ content: 'ok' })],
      },
      empty: { key: 'empty', updatedAt: 9, msgs: [] },
    }
    const out = serializeSessions(sessions, 2)
    expect(out.map((s) => s.key)).toEqual(['b', 'c'])
    expect(out[0].msgs).toHaveLength(2)
    expect(out[0].msgs[0]).toMatchObject({ content: '图\n[图片]', sid: 1, cmid: 'c1', doneAt: 10 })
    expect(out[0].msgs[1].content).toHaveLength(8000)
    expect(out[0].msgs[1].reasoning).toHaveLength(2000)
    const limited = serializeSessions(sessions, 10, 1)
    expect(limited[0].msgs).toHaveLength(1)
  })
})

describe('mergeStoredSessions', () => {
  it('normalizes /home, merges duplicate keys and filters invalid messages', () => {
    const stored = [
      { key: '/home', updatedAt: 100, msgs: [msg({ content: 'home' }), { role: 'system', content: 'x' }] },
      { key: '/workbench', updatedAt: 200, msgs: [msg({ content: 'workbench' })] },
      { key: '/home#t-1', updatedAt: 300, msgs: [msg({ content: 'thread' })] },
      { key: 'bad', updatedAt: 1, msgs: 'not-array' },
      null,
    ]
    const out = mergeStoredSessions(stored)
    expect(out['/workbench'].updatedAt).toBe(200)
    expect(out['/workbench'].msgs.map((m) => m.content)).toEqual(['workbench', 'home'])
    expect(out['/workbench'].baseKey).toBe('/workbench')
    expect(out['/workbench#t-1'].msgs.map((m) => m.content)).toEqual(['thread'])
    expect(out['bad']).toBeUndefined()
    expect(mergeStoredSessions('nope')).toEqual({})
  })

  it('merges stored messages ahead of existing session state', () => {
    const existing: Record<string, Session> = {
      '/workbench': { key: '/workbench', updatedAt: 500, msgs: [msg({ content: 'current' })] },
    }
    const out = mergeStoredSessions([{ key: '/workbench', updatedAt: 100, msgs: [msg({ content: 'stored' })] }], existing)
    expect(out['/workbench'].updatedAt).toBe(500)
    expect(out['/workbench'].msgs.map((m) => m.content)).toEqual(['stored', 'current'])
  })
})

describe('parseClearedPages', () => {
  it('parses string arrays and tolerates bad data', () => {
    expect(parseClearedPages('["a",1,"b"]')).toEqual(['a', 'b'])
    expect(parseClearedPages('{"a":1}')).toEqual([])
    expect(parseClearedPages('not-json')).toEqual([])
    expect(parseClearedPages(null)).toEqual([])
  })
})

describe('history sessions ordering', () => {
  const entry = (
    pageKey: string,
    title: string | null,
    updatedAt: string | null,
    sourceTitle: string | null = null,
  ): HistoryEntryLike => ({ pageKey, title, updatedAt, sourceTitle })

  it('sorts by last chat time desc and ignores local updatedAt inflated by visiting/syncing', () => {
    // 回归：旧任务 12-18 聊过但今天打开/同步过（本地 updatedAt 被刷成 12-28），不能顶到最前
    const remote = [
      entry('note:1', '旧聊天', '2026-12-18T10:00:00'),
      entry('note:2', '新聊天', '2026-12-27T15:24:15'),
    ]
    const local = [
      entry('note:1', '旧聊天', '2026-12-28T01:00:00'),
      entry('note:2', '新聊天', '2026-12-28T01:00:00'),
    ]
    const out = mergeHistoryEntries(remote, local)
    expect(out.map((x) => x.pageKey)).toEqual(['note:2', 'note:1'])
    expect(out.map((x) => x.updatedAt)).toEqual(['2026-12-27T15:24:15', '2026-12-18T10:00:00'])
  })

  it('skips empty-title tombstones and keeps local-only sessions in sort order', () => {
    const remote = [
      entry('note:1', '', '2026-12-27T15:00:00'),
      entry('note:2', '服务端会话', '2026-12-20T10:00:00'),
    ]
    const local = [
      entry('note:1', '已清空', '2026-12-28T01:00:00'),
      entry('/workbench', '本地未归档会话', '2026-12-26T09:00:00'),
    ]
    const out = mergeHistoryEntries(remote, local)
    expect(out.map((x) => x.pageKey)).toEqual(['/workbench', 'note:2'])
  })

  it('derives local-only session time from last message doneAt, not sync-polluted updatedAt', () => {
    const sessions: Record<string, Session> = {
      'note:9': {
        key: 'note:9',
        updatedAt: 999_999_999, // 模拟被切页/同步刷新的访问时间
        msgs: [
          msg({ role: 'user', content: '旧聊天', doneAt: 1000 }),
          msg({ role: 'assistant', content: '旧回复', doneAt: 5000 }),
        ],
      },
      '/login': { key: '/login', updatedAt: 1000, msgs: [msg()] },
      empty: { key: 'empty', updatedAt: 2000, msgs: [] },
    }
    const out = localHistoryEntries(sessions)
    expect(out).toHaveLength(1)
    expect(out[0].pageKey).toBe('note:9')
    expect(out[0].updatedAt).toBe(new Date(5000).toISOString())
  })

  it('groups threads by task key and sorts groups and items by last chat time desc', () => {
    const entries = mergeHistoryEntries(
      [
        entry('note:1#t-a', 'A1', '2026-12-20T10:00:00', '视频一'),
        entry('note:2', 'B1', '2026-12-25T10:00:00', '视频二'),
        entry('note:1', 'A2', '2026-12-27T10:00:00', '视频一'),
      ],
      [],
    )
    const groups = groupHistoryEntries(entries, baseKeyOf, (k) => k)
    expect(groups.map((g) => g.baseKey)).toEqual(['note:1', 'note:2'])
    expect(groups[0].label).toBe('视频一')
    expect(groups[0].items.map((i) => i.pageKey)).toEqual(['note:1', 'note:1#t-a'])
    expect(groups[0].updatedAt).toBe(Date.parse('2026-12-27T10:00:00'))
    expect(groups[0].items.map((i) => i.title)).toEqual(['A2', 'A1'])
  })
})
