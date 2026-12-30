import { describe, expect, it } from 'vitest'
import {
  AUDIO_AHEAD_EPS,
  VIDEO_AHEAD_EPS,
  decideTrackSync,
  explicitSeekPlan,
  type TrackSyncInput,
} from '../trackSync'
import { alignTracks } from '../VideoPaneFns2'
import type { VideoPaneCtx } from '../VideoPaneTypes'

const base = (over: Partial<TrackSyncInput> = {}): TrackSyncInput => ({
  audioTime: 10,
  videoTime: 10,
  audioSeeking: false,
  videoSeeking: false,
  now: 10000,
  lastVideoSyncAt: 0,
  ...over,
})

type TestTrackCtx = VideoPaneCtx & {
  dual: { value: boolean }
  videoRef: { value: { seeking: boolean; currentTime: number } }
  audioRef: { value: { seeking: boolean; currentTime: number } }
  vWrites: number[]
  aWrites: number[]
}

function fakeTracks(videoTime: number, audioTime: number, dual = true) {
  let vt = videoTime
  let at = audioTime
  const vWrites: number[] = []
  const aWrites: number[] = []
  const video = {
    seeking: false,
    get currentTime() { return vt },
    set currentTime(x: number) { vWrites.push(x); vt = x },
  }
  const audio = {
    seeking: false,
    get currentTime() { return at },
    set currentTime(x: number) { aWrites.push(x); at = x },
  }
  const ctx = {
    dual: { value: dual },
    videoRef: { value: video },
    audioRef: { value: audio },
    lastVideoCatchupAt: 0,
    suppressUntil: 0,
    vWrites,
    aWrites,
  }
  return ctx as unknown as TestTrackCtx
}

describe('decideTrackSync (#100 音画漂移策略)', () => {
  it('音频领先 > 阈值 → 节流 seek 视频追到音频（不往回拉音频）', () => {
    const d = decideTrackSync(base({ videoTime: 10, audioTime: 12 }))
    expect(d.action).toBe('seek-video-catchup')
    expect(d.targetTime).toBe(12)
    expect(d.markVideoSync).toBe(true)
    expect(d.suppressUntil).toBe(10600)
  })

  it('视频领先 > 阈值 → 节流 seek 视频回追到音频（不写 audio.currentTime）', () => {
    const d = decideTrackSync(base({ videoTime: 12, audioTime: 10 }))
    expect(d.action).toBe('seek-video-back')
    expect(d.targetTime).toBe(10)
    expect(d.markVideoSync).toBe(true)
    expect(d.suppressUntil).toBeNull()
  })

  it('漂移在阈值内 / 任一轨 seeking → none', () => {
    expect(decideTrackSync(base({ audioTime: 10 + AUDIO_AHEAD_EPS - 0.01 })).action).toBe('none')
    expect(decideTrackSync(base({ videoTime: 10 + VIDEO_AHEAD_EPS - 0.01 })).action).toBe('none')
    expect(decideTrackSync(base({ audioTime: 20, audioSeeking: true })).action).toBe('none')
    expect(decideTrackSync(base({ audioTime: 1, videoTime: 5, videoSeeking: true })).action).toBe('none')
  })

  it('片头冷启动竞态（video<1.5 且 audio<8 音频领先）→ 允许一次把音频同步回视频', () => {
    const d = decideTrackSync(base({ videoTime: 0.4, audioTime: 2 }))
    expect(d.action).toBe('sync-audio-cold-start')
    expect(d.targetTime).toBe(0.4)
    expect(d.markVideoSync).toBe(false)
    // 超出冷启动窗口后不再回拉音频
    const later = decideTrackSync(base({ videoTime: 2, audioTime: 3.5 }))
    expect(later.action).toBe('seek-video-catchup')
  })

  it('节流窗口（4s）内不重复校正，窗口外恢复', () => {
    expect(decideTrackSync(base({ videoTime: 10, audioTime: 12, now: 5000, lastVideoSyncAt: 3000 })).action).toBe('none')
    expect(decideTrackSync(base({ videoTime: 12, audioTime: 10, now: 5000, lastVideoSyncAt: 3000 })).action).toBe('none')
    expect(decideTrackSync(base({ videoTime: 10, audioTime: 12, now: 7000, lastVideoSyncAt: 3000 })).action).toBe('seek-video-catchup')
    expect(decideTrackSync(base({ videoTime: 12, audioTime: 10, now: 7000, lastVideoSyncAt: 3000 })).action).toBe('seek-video-back')
  })

  it('显式 seek：两轨一起跳到目标（双流/单流）', () => {
    expect(explicitSeekPlan(42.5, true)).toEqual({ videoTime: 42.5, audioTime: 42.5 })
    expect(explicitSeekPlan(42.5, false)).toEqual({ videoTime: 42.5, audioTime: null })
    expect(explicitSeekPlan(-3, true)).toEqual({ videoTime: 0, audioTime: 0 })
    expect(explicitSeekPlan(Number.NaN, true)).toEqual({ videoTime: 0, audioTime: 0 })
  })
})

describe('alignTracks 集成（#100 确保漂移校正不修改 audio.currentTime）', () => {
  it('音频领先：seek 视频到音频，音频写入次数 0；4s 节流内不重复 seek', () => {
    const ctx = fakeTracks(10, 12)
    alignTracks(ctx)
    expect(ctx.aWrites).toEqual([])
    expect(ctx.vWrites).toEqual([12])
    expect(ctx.lastVideoCatchupAt).toBeGreaterThan(0)
    // 紧接着再次触发：仍在节流窗口内 → 不重复 seek
    alignTracks(ctx)
    expect(ctx.aWrites).toEqual([])
    expect(ctx.vWrites).toEqual([12])
  })

  it('视频领先（蓝牙/音频延迟场景）：seek 视频回追音频，音频写入次数 0 且节流', () => {
    const ctx = fakeTracks(15, 12)
    alignTracks(ctx)
    alignTracks(ctx)
    alignTracks(ctx)
    expect(ctx.aWrites).toEqual([])
    expect(ctx.vWrites).toEqual([12])
  })

  it('冷启动竞态例外：允许音频同步回视频一次', () => {
    const ctx = fakeTracks(0.4, 2.2)
    alignTracks(ctx)
    expect(ctx.vWrites).toEqual([])
    expect(ctx.aWrites).toEqual([0.4])
  })

  it('显式 seek 后两轨时间一致：alignTracks 不再触发任何校正', () => {
    const ctx = fakeTracks(30, 30)
    alignTracks(ctx)
    expect(ctx.vWrites).toEqual([])
    expect(ctx.aWrites).toEqual([])
  })

  it('任一轨 seeking 时跳过；单流模式跳过', () => {
    const ctx = fakeTracks(10, 12)
    ctx.videoRef.value.seeking = true
    alignTracks(ctx)
    ctx.videoRef.value.seeking = false
    expect(ctx.vWrites).toEqual([])
    const single = fakeTracks(10, 12, false)
    alignTracks(single)
    expect(single.vWrites).toEqual([])
    expect(single.aWrites).toEqual([])
  })
})
