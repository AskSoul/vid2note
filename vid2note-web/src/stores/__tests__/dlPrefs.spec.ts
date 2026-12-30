import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'

function memoryStorage(initial: Record<string, string> = {}) {
  const map = new Map(Object.entries(initial))
  return {
    map,
    getItem: (k: string) => (map.has(k) ? map.get(k)! : null),
    setItem: (k: string, v: string) => { map.set(k, String(v)) },
    removeItem: (k: string) => { map.delete(k) },
    clear: () => map.clear(),
    key: (i: number) => [...map.keys()][i] ?? null,
    get length() { return map.size },
  }
}

describe('dlPrefs', () => {
  beforeEach(() => vi.resetModules())
  afterEach(() => vi.unstubAllGlobals())

  it('默认值：confirm 开、audioFmt source、batchKinds 兜底三项', async () => {
    const storage = memoryStorage()
    vi.stubGlobal('localStorage', storage)
    const { dlPrefs } = await import('../dlPrefs')
    expect(dlPrefs.confirm).toBe(true)
    expect(dlPrefs.audioFmt).toBe('source')
    expect(dlPrefs.batchKinds).toEqual(['txt', 'srt', 'md'])
    expect(dlPrefs.batchLayout).toBe('video')
    expect(dlPrefs.videoQ).toBe(720)
    expect(dlPrefs.mdTrans).toBe(false)
    expect(dlPrefs.mapTrans).toBe(false)
  })

  it('旧值迁移：m4a→source；旧双语单开关作为各双语类型默认', async () => {
    const storage = memoryStorage({ v2n_dl_audio_fmt: 'm4a', v2n_dl_bilingual: '1', 'v2n_dl_batch_kinds': '["bad","txt","txt","srt"]' })
    vi.stubGlobal('localStorage', storage)
    const { dlPrefs } = await import('../dlPrefs')
    expect(dlPrefs.audioFmt).toBe('source')
    expect(storage.getItem('v2n_dl_audio_fmt')).toBe('source')
    expect(dlPrefs.biTxt).toBe(true)
    expect(dlPrefs.biArticle).toBe(true)
    expect(dlPrefs.biSrt).toBe(true)
    // 非法项被过滤，但当前实现不主动去重（保留用户/旧数据原顺序）
    expect(dlPrefs.batchKinds).toEqual(['txt', 'txt', 'srt'])
  })

  it('非法值回退默认并忽略越界数字', async () => {
    const storage = memoryStorage({ v2n_dl_map_fmt: 'gif', v2n_dl_video_fmt: 'avi', v2n_dl_video_q: 'abc', v2n_dl_batch_layout: 'other' })
    vi.stubGlobal('localStorage', storage)
    const { dlPrefs } = await import('../dlPrefs')
    expect(dlPrefs.mapFmt).toBe('png')
    expect(dlPrefs.videoFmt).toBe('mp4')
    expect(dlPrefs.videoQ).toBe(720)
    expect(dlPrefs.batchLayout).toBe('video')
  })

  it('修改响应式字段会持久化到 localStorage（watch）', async () => {
    const storage = memoryStorage()
    vi.stubGlobal('localStorage', storage)
    const { dlPrefs } = await import('../dlPrefs')
    dlPrefs.confirm = false
    dlPrefs.videoQ = 1080
    dlPrefs.audioFmt = 'mp3'
    dlPrefs.mdTrans = true
    dlPrefs.mapTrans = true
    dlPrefs.batchKinds = ['txt', 'md']
    await nextTick()
    expect(storage.getItem('v2n_dl_confirm')).toBe('0')
    expect(storage.getItem('v2n_dl_video_q')).toBe('1080')
    expect(storage.getItem('v2n_dl_audio_fmt')).toBe('mp3')
    expect(storage.getItem('v2n_dl_md_trans')).toBe('1')
    expect(storage.getItem('v2n_dl_map_trans')).toBe('1')
    expect(storage.getItem('v2n_dl_batch_kinds')).toBe('["txt","md"]')
  })
})
