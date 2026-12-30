/**
 * 双流在线播放音画同步策略纯函数（#100 2026-12-26）：
 *
 * 以**音频为主时钟（audio as master）**：正常播放期间的漂移校正绝不写 audio.currentTime，
 * 避免手机/蓝牙场景下音频轨反复 seek→重缓冲→断音；视频轨（静音）负责追齐音频。
 * - 音频领先视频 > AUDIO_AHEAD_EPS（视频被后台挂起/代理流卡住）→ 节流 seek 视频追到音频；
 * - 视频领先音频 > VIDEO_AHEAD_EPS（蓝牙/音频解码延迟或音频轨短暂卡顿）→ 节流 seek 视频回追到音频；
 * - 片头冷启动竞态（videoTime < 1.5 且 audioTime < 8）音频领先 → 允许一次把音频同步回视频（保留旧口径）；
 * - 任一轨 seeking / 漂移在阈值内 / 节流窗口（4s）内 → none。
 *
 * 显式用户 seek / 切清晰度 / 重播 / 后台恢复的同步由调用方显式设置两轨（见 explicitSeekPlan 与 seekTo）。
 */
export const AUDIO_AHEAD_EPS = 0.5
export const VIDEO_AHEAD_EPS = 0.4
export const VIDEO_CATCHUP_COOLDOWN_MS = 4000
export const CATCHUP_SUPPRESS_MS = 600
export const COLD_START_VIDEO_MAX = 1.5
export const COLD_START_AUDIO_MAX = 8

export interface TrackSyncInput {
  audioTime: number
  videoTime: number
  audioSeeking: boolean
  videoSeeking: boolean
  now: number
  /** 上次校正视频轨的时间（performance.now 口径；0=尚未校正过） */
  lastVideoSyncAt: number
}

export type TrackSyncAction = 'none' | 'seek-video-catchup' | 'seek-video-back' | 'sync-audio-cold-start'

export interface TrackSyncDecision {
  action: TrackSyncAction
  /** seek 目标时间（action !== 'none' 时有效） */
  targetTime: number
  /** 是否记录本次视频轨校正时间（参与 4s 节流） */
  markVideoSync: boolean
  /** 视频追帧后屏蔽高亮/校准的时间戳（仅向前追帧需要，保持旧口径） */
  suppressUntil: number | null
}

const NONE: TrackSyncDecision = { action: 'none', targetTime: 0, markVideoSync: false, suppressUntil: null }

function decideVideoAhead(input: TrackSyncInput, throttled: boolean): TrackSyncDecision {
  if (throttled) return NONE
  // 视频领先音频：以音频为准把视频回追（不写 audio.currentTime）
  return { action: 'seek-video-back', targetTime: input.audioTime, markVideoSync: true, suppressUntil: null }
}

export function decideTrackSync(input: TrackSyncInput): TrackSyncDecision {
  if (input.audioSeeking || input.videoSeeking) return NONE
  const dv = input.audioTime - input.videoTime
  const throttled = input.lastVideoSyncAt > 0 && input.now - input.lastVideoSyncAt < VIDEO_CATCHUP_COOLDOWN_MS
  if (dv > AUDIO_AHEAD_EPS) {
    if (input.videoTime < COLD_START_VIDEO_MAX && input.audioTime < COLD_START_AUDIO_MAX) {
      return { action: 'sync-audio-cold-start', targetTime: input.videoTime, markVideoSync: false, suppressUntil: null }
    }
    if (throttled) return NONE
    return {
      action: 'seek-video-catchup',
      targetTime: input.audioTime,
      markVideoSync: true,
      suppressUntil: input.now + CATCHUP_SUPPRESS_MS,
    }
  }
  if (dv < -VIDEO_AHEAD_EPS) return decideVideoAhead(input, throttled)
  return NONE
}

/** 显式 seek（用户拖动/切清晰度/重播/单句&AB复读/后台恢复补时）：两轨一起跳到目标时间 */
export function explicitSeekPlan(target: number, hasAudio: boolean): { videoTime: number; audioTime: number | null } {
  const t = Number.isFinite(target) ? Math.max(0, target) : 0
  return { videoTime: t, audioTime: hasAudio ? t : null }
}
