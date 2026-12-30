import type { ComputedRef, Ref, WritableComputedRef } from 'vue'
import type { SubLang, VideoLang } from '@/utils/lang'
import type { PipSubsSnapshot } from '@/composables/pipKeepalive'
import type { QualityTier } from './videoQuality'

export type PopName = 'quality' | 'rate' | 'vol' | 'set' | 'abmenu'

export interface VideoPaneProps {
  src: string | null
  streamVideoSrc: string | null
  expectedDuration: number | null
  subtitle: string
  subtitleSec?: string
  videoLang?: VideoLang
  learnMode?: boolean
  learnState?: { repeat?: boolean; abActive?: boolean; maskOn?: boolean }
  maskKey?: string | number
  abStart?: number | null
  abEnd?: number | null
  taskId?: number
  learnActive?: { no: number; note: string; fav: boolean } | null
  videoFull?: boolean
}

export interface VideoPaneEmit {
  (e: 'pip', v: boolean): void
  (e: 'update:wide', v: boolean): void
  (e: 'update:syncScroll', v: boolean): void
  (e: 'timeupdate', t: number): void
  (e: 'ended'): void
  (e: 'pause'): void
}

export interface VideoPaneCtx {
  abActive: ComputedRef<boolean>
  abMenuOpen: Ref<boolean, boolean>
  abRangeSet: ComputedRef<boolean>
  abStyle: ComputedRef<{ left?: undefined; width?: undefined; } | { left: string; width: string; }>
  audioRef: Ref<HTMLAudioElement | undefined, HTMLAudioElement | undefined>
  autoH: Ref<QualityTier, QualityTier>
  autoResumeBlockedUntil: number
  autoStart: Ref<boolean, boolean>
  autoTried: boolean
  bgAnchor: { atMs: number; at: number; rate: number } | null
  bufferedPct: Ref<number, number>
  buffering: Ref<boolean, boolean>
  controlsVisible: Ref<boolean, boolean>
  cur: Ref<number, number>
  dragging: Ref<boolean, boolean>
  dragT: Ref<number, number>
  dragWasPlaying: boolean
  dual: ComputedRef<boolean>
  duration: Ref<number, number>
  emit: VideoPaneEmit
  endedState: Ref<boolean, boolean>
  expanded: Ref<boolean, boolean>
  fullscreen: Ref<boolean, boolean>
  hideTimer: number | undefined
  hoverT: Ref<number | null, number | null>
  hoverX: Ref<number, number>
  inImmersive: ComputedRef<boolean | undefined>
  isPlaying: Ref<boolean, boolean>
  isWideAspect: ComputedRef<boolean>
  isWkPipEnv: boolean
  keepaliveHandedOff: boolean
  keepaliveWasPlaying: Ref<boolean, boolean>
  lastPopToggle: { name: string; t: number; }
  lastPosSave: number
  lastTapAt: number
  lastVideoCatchupAt: number
  lastVol: number
  loopOne: Ref<boolean, boolean>
  LP_H_KEY: "v2n-learn-panel-h"
  lpHvh: Ref<number, number>
  lpMainLang: ComputedRef<VideoLang>
  lpSecLang: ComputedRef<SubLang | null>
  maskRect: { x: number; y: number; w: number; h: number; }
  maskStageEl: Ref<HTMLElement | undefined, HTMLElement | undefined>
  maskStageStyle: ComputedRef<{ left: string; top: string; width: string; height: string; } | undefined>
  maskStyle: ComputedRef<{ left: string; top: string; width: string; height: string; }>
  mediaError: Ref<boolean, boolean>
  mirror: Ref<boolean, boolean>
  mobileCtl: ComputedRef<boolean>
  moreOpen: Ref<boolean, boolean>
  moreTarget: ComputedRef<HTMLElement | 'body'>
  muted: Ref<boolean, boolean>
  onFsChange: () => void
  overlayEl: Ref<HTMLElement | undefined, HTMLElement | undefined>
  ovNoteHtml: ComputedRef<string>
  ovNoteOpen: Ref<boolean, boolean>
  paneEl: Ref<HTMLElement | undefined, HTMLElement | undefined>
  panelBottom: ComputedRef<boolean>
  panelEverOpened: Ref<boolean, boolean>
  panelOpen: Ref<boolean, boolean>
  paneRo: ResizeObserver | undefined
  paneSize: Ref<{ w: number; h: number; }, { w: number; h: number; } | { w: number; h: number; }>
  paneVarsStyle: ComputedRef<{ '--sub-text-scale': string; '--lp-h'?: string | undefined; }>
  pendingPlay: boolean
  pendingSeek: number | null
  pip: Ref<boolean, boolean>
  PIP_MAX_H: number
  pipAutoLeave: Ref<boolean, boolean>
  pipCanvas: HTMLCanvasElement | null
  pipMirrorQuietUntil: number
  pipRafId: number
  pipStay: Ref<boolean, boolean>
  pipStream: MediaStream | null
  pipSubsProvider: (() => PipSubsSnapshot | null) | null
  pipVideoRef: Ref<HTMLVideoElement | null, HTMLVideoElement | null>
  pipWarmed: boolean
  playedPct: ComputedRef<number>
  playGen: 0
  popRefs: { quality: Ref<boolean>; rate: Ref<boolean>; vol: Ref<boolean>; set: Ref<boolean>; abmenu: Ref<boolean> }
  POS_SAVE_INTERVAL: 5000
  PREFS_KEY: "v2n-player-prefs-v1"
  props: VideoPaneProps
  qualityLabel: ComputedRef<string>
  qualityOpen: Ref<boolean, boolean>
  qualityPref: Ref<number, number>
  quietMediaUntil: number
  rate: Ref<number, number>
  rateOpen: Ref<boolean, boolean>
  restorePos: number | null
  seekToken: number
  seekWrapEl: Ref<HTMLElement | undefined, HTMLElement | undefined>
  setMoreOpen: Ref<boolean, boolean>
  setOpen: Ref<boolean, boolean>
  shortQualityLabel: ComputedRef<string>
  sliderVol: WritableComputedRef<number, number>
  stallTimer: number | undefined
  streamSrc: Ref<string | null, string | null>
  SUB_POS_KEY: "v2n-sub-drag-pos"
  SUB_Y_LEGACY_KEY: "v2n-sub-drag-y"
  subBottomPct: Ref<number | null, number | null>
  subDrag: { startX: number; startY: number; startBottomPx: number; startDxPx: number; moved: boolean } | null
  subDragGhost: boolean
  subDragging: Ref<boolean, boolean>
  subDxPct: Ref<number | null, number | null>
  subLow: ComputedRef<boolean>
  subOn: ComputedRef<boolean>
  subStyle: ComputedRef<Record<string, string> | undefined>
  suppressUntil: number
  total: ComputedRef<number>
  touchMode: Ref<boolean>
  videoAspect: Ref<number, number>
  videoRef: Ref<HTMLVideoElement | undefined, HTMLVideoElement | undefined>
  vidH: Ref<number, number>
  volOpen: Ref<boolean, boolean>
  volume: Ref<number, number>
  widescreen: Ref<boolean, boolean>
  onMediaError: () => void
  mediaRetry: () => void
  stopCanvasPip: (keepWarm?: boolean) => void
  onPipLeave: () => void
  pipMirrorQuiet: () => void
  onPipMediaPause: () => void
  onPipMediaPlay: () => void
  drawPipFrame: () => void
  paintPipFrame: () => void
  warmPipCarrier: (ms?: number) => Promise<boolean>
  onAudioMeta: () => void
  setRate: (r: number) => void
  cycleRate: () => void
  applyVolume: () => void
  onMainVolChange: () => void
  toggleMute: () => void
  buildStreamUrl: (h: number) => string | null
  switchQuality: (h: number) => void
  setQuality: (pref: number) => void
  clearStallTimer: () => void
  onVideoWaiting: () => void
  onBufferDone: () => void
  pickSub: (sel: "off" | "zh" | "en" | "auto") => void
  onDualToggle: (ev: Event) => void
  toggleCcSub: () => void
  onSyncScrollToggle: (ev: Event) => void
  popToggle: (n: PopName, e?: Event | undefined) => void
  closeAllPops: (except?: PopName | undefined) => void
  onDocClick: (e: MouseEvent) => void
  onProgress: () => void
  seekPos: (e: MouseEvent) => { t: number; x: number; }
  onSeekHover: (e: MouseEvent) => void
  onSeekLeave: () => void
  startSeekDrag: (e: PointerEvent) => void
  blockAutoResume: (ms?: number) => void
  canAutoResume: () => boolean
  showControls: () => void
  onPaneHover: () => void
  onPaneLeave: () => void
  anyPopOpen: () => boolean
  armHide: () => void
  hideNow: (delay?: number) => void
  toggleFullscreen: () => Promise<void>
  requestElPip: (el: HTMLVideoElement) => Promise<void>
  onWkPipMode: (e: Event) => void
  togglePip: () => Promise<void>
  openCanvasPip: () => Promise<boolean>
  handoffKeepalive: (autoRequest?: boolean) => void
  onSubPointerDown: (e: PointerEvent) => void
  onSubPointerMove: (e: PointerEvent) => void
  onSubPointerUp: (e: PointerEvent) => void
  onSubClickCapture: (e: MouseEvent) => void
  persistPanelH: () => void
  startPanelResize: (e: PointerEvent) => void
  toggleLearnPanel: () => void
  dialogOpen: () => boolean
  onKeydown: (e: KeyboardEvent) => void
  isSuppressing: () => boolean
  canLookup: (t: string) => boolean
  maskStorageKey: () => string
  loadMask: () => void
  persistMask: () => void
  clampMask: () => void
  startMaskDrag: (e: PointerEvent) => void
  startMaskResize: (e: PointerEvent) => void
  measurePane: () => void
  resetMask: () => void
  currentTime: () => number
  alignTracks: () => void
  anyPlaying: () => boolean
  isEnded: () => boolean
  noteBackgroundStart: () => boolean
  resumeFromBackground: () => void
  posKey: () => string
  savePos: (force?: boolean) => void
  loadPos: () => { t: number; d: number; }
  clearPos: () => void
  onPageHide: () => void
  playAll: () => void
  pauseAll: (quiet?: boolean) => boolean
  toggle: () => void
  onVideoTap: () => void
  seekTo: (t: number, autoplay?: boolean, opts?: { quiet?: boolean; } | undefined) => void
  nudge: (delta: number) => void
  onMeta: (e: Event) => void
  onCanplay: () => void
  onTimeUpdate: () => void
  onEnded: () => void
  replay: () => void
  onPlayState: () => void
}

declare global {
  interface HTMLVideoElement {
    webkitSetPresentationMode?: (mode: string) => void
    webkitPresentationMode?: string
  }
}
