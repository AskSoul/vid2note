import { Q_ORIGINAL, labelOfTier, tierOfHeight, autoHeight, type QualityTier } from './videoQuality'
import { computed, inject, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { renderMd } from '@/utils/markdown'
import { type SubLang, type VideoLang } from '@/utils/lang'
import { subPrefs } from '@/stores/subPrefs'
import { uiPrefs } from '@/stores/uiPrefs'
import { isTouch, isNarrow, isLandscapeLow, isLandscapePhone } from '@/composables/useDevice'
import { takeOverOnMount, PIP_SUBS_PROVIDER, type PipSubsSnapshot } from '@/composables/pipKeepalive'
import * as fn1 from './VideoPaneFns1'
import * as fn2 from './VideoPaneFns2'
import { unmountCleanup } from './VideoPaneLifecycle'
import type { VideoPaneCtx, VideoPaneEmit, VideoPaneProps } from './VideoPaneTypes'
import { t as tr } from '@/i18n'

function bindFns0(ctx: VideoPaneCtx) {
  ctx.onMediaError = fn1.onMediaError.bind(null, ctx);
  ctx.mediaRetry = fn1.mediaRetry.bind(null, ctx);
  ctx.stopCanvasPip = fn1.stopCanvasPip.bind(null, ctx);
  ctx.onPipLeave = fn1.onPipLeave.bind(null, ctx);
  ctx.pipMirrorQuiet = fn1.pipMirrorQuiet.bind(null, ctx);
  ctx.onPipMediaPause = fn1.onPipMediaPause.bind(null, ctx);
  ctx.onPipMediaPlay = fn1.onPipMediaPlay.bind(null, ctx);
  ctx.drawPipFrame = fn1.drawPipFrame.bind(null, ctx);
  ctx.paintPipFrame = fn1.paintPipFrame.bind(null, ctx);
  ctx.warmPipCarrier = fn1.warmPipCarrier.bind(null, ctx);
  ctx.onAudioMeta = fn1.onAudioMeta.bind(null, ctx);
  ctx.setRate = fn1.setRate.bind(null, ctx);
  ctx.cycleRate = fn1.cycleRate.bind(null, ctx);
  ctx.applyVolume = fn1.applyVolume.bind(null, ctx);
  ctx.onMainVolChange = fn1.onMainVolChange.bind(null, ctx);
  ctx.toggleMute = fn1.toggleMute.bind(null, ctx);
  ctx.buildStreamUrl = fn1.buildStreamUrl.bind(null, ctx);
  ctx.switchQuality = fn1.switchQuality.bind(null, ctx);
  ctx.setQuality = fn1.setQuality.bind(null, ctx);
  ctx.clearStallTimer = fn1.clearStallTimer.bind(null, ctx);
  ctx.onVideoWaiting = fn1.onVideoWaiting.bind(null, ctx);
  ctx.onBufferDone = fn1.onBufferDone.bind(null, ctx);
  ctx.pickSub = fn1.pickSub.bind(null, ctx);
  ctx.onDualToggle = fn1.onDualToggle.bind(null, ctx);
  ctx.toggleCcSub = fn1.toggleCcSub.bind(null, ctx);
  ctx.onSyncScrollToggle = fn1.onSyncScrollToggle.bind(null, ctx);
  ctx.popToggle = fn1.popToggle.bind(null, ctx);
  ctx.closeAllPops = fn1.closeAllPops.bind(null, ctx);
  ctx.onDocClick = fn1.onDocClick.bind(null, ctx);
  ctx.onProgress = fn1.onProgress.bind(null, ctx);
  ctx.seekPos = fn1.seekPos.bind(null, ctx);
  ctx.onSeekHover = fn1.onSeekHover.bind(null, ctx);
  ctx.onSeekLeave = fn1.onSeekLeave.bind(null, ctx);
  ctx.startSeekDrag = fn1.startSeekDrag.bind(null, ctx);
  ctx.blockAutoResume = fn1.blockAutoResume.bind(null, ctx);
  ctx.canAutoResume = fn1.canAutoResume.bind(null, ctx);
  ctx.showControls = fn1.showControls.bind(null, ctx);
  ctx.onPaneHover = fn1.onPaneHover.bind(null, ctx);
  ctx.onPaneLeave = fn1.onPaneLeave.bind(null, ctx);
  ctx.anyPopOpen = fn1.anyPopOpen.bind(null, ctx);
  ctx.armHide = fn1.armHide.bind(null, ctx);
  ctx.hideNow = fn1.hideNow.bind(null, ctx);
  ctx.toggleFullscreen = fn1.toggleFullscreen.bind(null, ctx);
  ctx.requestElPip = fn1.requestElPip.bind(null, ctx);
  ctx.onWkPipMode = fn1.onWkPipMode.bind(null, ctx);
  ctx.togglePip = fn1.togglePip.bind(null, ctx);
  ctx.openCanvasPip = fn1.openCanvasPip.bind(null, ctx);
  ctx.handoffKeepalive = fn1.handoffKeepalive.bind(null, ctx);
  ctx.onSubPointerDown = fn1.onSubPointerDown.bind(null, ctx);
  ctx.onSubPointerMove = fn2.onSubPointerMove.bind(null, ctx);
  ctx.onSubPointerUp = fn2.onSubPointerUp.bind(null, ctx);
  ctx.onSubClickCapture = fn2.onSubClickCapture.bind(null, ctx);
  ctx.persistPanelH = fn2.persistPanelH.bind(null, ctx);
  ctx.startPanelResize = fn2.startPanelResize.bind(null, ctx);
  ctx.toggleLearnPanel = fn2.toggleLearnPanel.bind(null, ctx);
}

function bindFns1(ctx: VideoPaneCtx) {
  ctx.dialogOpen = fn2.dialogOpen.bind(null, ctx);
  ctx.onKeydown = fn2.onKeydown.bind(null, ctx);
  ctx.isSuppressing = fn2.isSuppressing.bind(null, ctx);
  ctx.canLookup = fn2.canLookup.bind(null, ctx);
  ctx.maskStorageKey = fn2.maskStorageKey.bind(null, ctx);
  ctx.loadMask = fn2.loadMask.bind(null, ctx);
  ctx.persistMask = fn2.persistMask.bind(null, ctx);
  ctx.clampMask = fn2.clampMask.bind(null, ctx);
  ctx.startMaskDrag = fn2.startMaskDrag.bind(null, ctx);
  ctx.startMaskResize = fn2.startMaskResize.bind(null, ctx);
  ctx.measurePane = fn2.measurePane.bind(null, ctx);
  ctx.resetMask = fn2.resetMask.bind(null, ctx);
  ctx.currentTime = fn2.currentTime.bind(null, ctx);
  ctx.alignTracks = fn2.alignTracks.bind(null, ctx);
  ctx.anyPlaying = fn2.anyPlaying.bind(null, ctx);
  ctx.isEnded = fn2.isEnded.bind(null, ctx);
  ctx.noteBackgroundStart = fn2.noteBackgroundStart.bind(null, ctx);
  ctx.resumeFromBackground = fn2.resumeFromBackground.bind(null, ctx);
  ctx.posKey = fn2.posKey.bind(null, ctx);
  ctx.savePos = fn2.savePos.bind(null, ctx);
  ctx.loadPos = fn2.loadPos.bind(null, ctx);
  ctx.clearPos = fn2.clearPos.bind(null, ctx);
  ctx.onPageHide = fn2.onPageHide.bind(null, ctx);
  ctx.playAll = fn2.playAll.bind(null, ctx);
  ctx.pauseAll = fn2.pauseAll.bind(null, ctx);
  ctx.toggle = fn2.toggle.bind(null, ctx);
  ctx.onVideoTap = fn2.onVideoTap.bind(null, ctx);
  ctx.seekTo = fn2.seekTo.bind(null, ctx);
  ctx.nudge = fn2.nudge.bind(null, ctx);
  ctx.onMeta = fn2.onMeta.bind(null, ctx);
  ctx.onCanplay = fn2.onCanplay.bind(null, ctx);
  ctx.onTimeUpdate = fn2.onTimeUpdate.bind(null, ctx);
  ctx.onEnded = fn2.onEnded.bind(null, ctx);
  ctx.replay = fn2.replay.bind(null, ctx);
  ctx.onPlayState = fn2.onPlayState.bind(null, ctx);
}

function init0(ctx: VideoPaneCtx) {
ctx.PREFS_KEY = 'v2n-player-prefs-v1';
ctx.dual = computed(() => !!ctx.props.streamVideoSrc && !!ctx.props.src);
ctx.videoRef = ref<HTMLVideoElement>();
ctx.audioRef = ref<HTMLAudioElement>();
ctx.paneEl = ref<HTMLElement>();
ctx.seekWrapEl = ref<HTMLElement>();
ctx.expanded = ref(false);
ctx.widescreen = ref(false);
ctx.isPlaying = ref(false);
ctx.buffering = ref(false);
ctx.mediaError = ref(false);
ctx.endedState = ref(false);
ctx.pip = ref(false);
watch(ctx.pip, (v) => ctx.emit('pip', v))
ctx.pipVideoRef = ref<HTMLVideoElement | null>(null);
ctx.pipCanvas = null;
ctx.pipStream = null;
ctx.pipRafId = 0;
ctx.pipWarmed = false;
ctx.PIP_MAX_H = isTouch.value || isNarrow.value ? 720 : 1080;
ctx.isWkPipEnv = typeof HTMLVideoElement.prototype.webkitSetPresentationMode === 'function';
ctx.pipSubsProvider = inject<(() => PipSubsSnapshot | null) | null>(PIP_SUBS_PROVIDER, null);
ctx.keepaliveWasPlaying = ref(false);
ctx.pipMirrorQuietUntil = 0;
watch(ctx.isPlaying, (playing) => {
  if (!ctx.pip.value) return
  const pv = ctx.pipVideoRef.value
  if (!pv) return
  ctx.pipMirrorQuiet()
  if (playing) pv.play().catch(() => {})
  else pv.pause()
})
ctx.cur = ref(0);
ctx.duration = ref(0);
ctx.vidH = ref(0);
ctx.volume = ref(100);
ctx.muted = ref(false);
ctx.lastVol = 100;
ctx.videoAspect = ref(1.7778);
ctx.isWideAspect = computed(() => (ctx.videoAspect.value || 1.7778) >= 1);
ctx.rate = ref(1);
ctx.subOn = computed(() => subPrefs.sel !== 'off');
ctx.lpMainLang = computed<VideoLang>(() =>
  subPrefs.sel === 'zh' || subPrefs.sel === 'en' ? subPrefs.sel : (ctx.props.videoLang ?? 'en'),
);
ctx.lpSecLang = computed<SubLang | null>(() =>
  subPrefs.transcriptDual && subPrefs.sec !== ctx.lpMainLang.value ? subPrefs.sec : null,
);
ctx.mirror = ref(false);
ctx.loopOne = ref(false);
ctx.autoStart = ref(true);
ctx.pipStay = ref(false);
ctx.pipAutoLeave = ref(false);
ctx.qualityPref = ref(0);
}

function init1(ctx: VideoPaneCtx) {
try {
  const o = JSON.parse(localStorage.getItem(ctx.PREFS_KEY) || '{}')
  if ([0.5, 0.75, 1, 1.25, 1.5, 2].includes(o.rate)) ctx.rate.value = o.rate
  if (typeof o.mirror === 'boolean') ctx.mirror.value = o.mirror
  if (typeof o.loop === 'boolean') ctx.loopOne.value = o.loop
  if (typeof o.auto === 'boolean') ctx.autoStart.value = o.auto
  if (typeof o.pipStay === 'boolean') ctx.pipStay.value = o.pipStay
  if (typeof o.pipAutoLeave === 'boolean') ctx.pipAutoLeave.value = o.pipAutoLeave
  if (o.q === Q_ORIGINAL || o.q === 0 || o.q === 1080 || o.q === 720 || o.q === 480 || o.q === 360) ctx.qualityPref.value = o.q
} catch {
  /* 持久化数据损坏时用默认偏好 */
}
}

function init2(ctx: VideoPaneCtx) {
watch([ctx.rate, ctx.mirror, ctx.loopOne, ctx.autoStart, ctx.pipStay, ctx.pipAutoLeave, ctx.qualityPref], () => {
  try {
    localStorage.setItem(ctx.PREFS_KEY, JSON.stringify({ rate: ctx.rate.value, mirror: ctx.mirror.value, loop: ctx.loopOne.value, auto: ctx.autoStart.value, pipStay: ctx.pipStay.value, pipAutoLeave: ctx.pipAutoLeave.value, q: ctx.qualityPref.value }))
  } catch {
    /* ignore */
  }
})
watch(ctx.pipStay, (v) => {
  if (!v) ctx.pipAutoLeave.value = false // ② 仅①开启时生效：关①联动关②
})
watch(ctx.rate, (r) => {
  if (ctx.videoRef.value) ctx.videoRef.value.playbackRate = r
  if (ctx.audioRef.value) ctx.audioRef.value.playbackRate = r
}, { immediate: true })
watch([ctx.volume, ctx.muted, ctx.dual], ctx.applyVolume)
watch(ctx.volume, (v) => {
  if (v > 0) ctx.lastVol = v
})
ctx.sliderVol = computed<number>({
  get: () => (ctx.muted.value ? 0 : ctx.volume.value),
  set: (v) => {
    ctx.volume.value = v
    if (v > 0) ctx.muted.value = false
  },
});
ctx.qualityOpen = ref(false);
ctx.autoH = ref<QualityTier>(720);
ctx.streamSrc = ref<string | null>(null);
ctx.pendingSeek = null;
ctx.pendingPlay = false;
ctx.stallTimer = undefined;
ctx.qualityLabel = computed(() => {
  if (!ctx.dual.value) {
    const h = ctx.vidH.value
    if (h >= 2000) return tr('player.070d52c8')
    return labelOfTier(tierOfHeight(h))
  }
  if (ctx.qualityPref.value === Q_ORIGINAL) {
    return ctx.vidH.value ? tr('player.75c22b2a', [labelOfTier(tierOfHeight(ctx.vidH.value))]) : tr('player.69dc804a')
  }
  const req = ctx.qualityPref.value === 0 ? ctx.autoH.value : ctx.qualityPref.value
  if (ctx.qualityPref.value === 0) return tr('player.e89b5a70', [labelOfTier(req)])
  return ctx.vidH.value ? labelOfTier(tierOfHeight(ctx.vidH.value)) : labelOfTier(req)
});
ctx.shortQualityLabel = computed(() => {
  const m = /(\d+P|4K)/.exec(ctx.qualityLabel.value)
  const tier = m ? m[1] : ''
  if (!ctx.dual.value) return tier
  if (ctx.qualityPref.value === 0) return tr('player.f8f523b7', [tier])
  return ctx.qualityPref.value === Q_ORIGINAL ? tr('player.b1103f4c', [tier]) : tier
});
ctx.controlsVisible = ref(true);
ctx.rateOpen = ref(false);
ctx.volOpen = ref(false);
ctx.setOpen = ref(false);
}

function init3(ctx: VideoPaneCtx) {
ctx.abMenuOpen = ref(false);
ctx.abRangeSet = computed(() => ctx.props.abStart != null && ctx.props.abEnd != null);
ctx.mobileCtl = computed(() => isNarrow.value || isLandscapeLow.value || isLandscapePhone.value);
ctx.moreOpen = ref(false);
ctx.moreTarget = computed(() =>
  (ctx.fullscreen.value || ctx.expanded.value || ctx.props.videoFull) && ctx.paneEl.value ? ctx.paneEl.value : 'body',
);
ctx.setMoreOpen = ref(false);
watch(ctx.setOpen, (v) => {
  if (!v) ctx.setMoreOpen.value = false
})
ctx.touchMode = isTouch;
ctx.popRefs = { quality: ctx.qualityOpen, rate: ctx.rateOpen, vol: ctx.volOpen, set: ctx.setOpen, abmenu: ctx.abMenuOpen };
ctx.lastPopToggle = { name: '', t: 0 };
ctx.bufferedPct = ref(0);
ctx.hoverT = ref<number | null>(null);
ctx.hoverX = ref(0);
ctx.dragging = ref(false);
ctx.dragT = ref(0);
ctx.dragWasPlaying = false;
ctx.total = computed(() => ctx.duration.value || ctx.props.expectedDuration || 0);
ctx.playedPct = computed(() => {
  if (!ctx.total.value) return 0
  const t = ctx.dragging.value ? ctx.dragT.value : ctx.cur.value
  return Math.min(100, Math.max(0, (t / ctx.total.value) * 100))
});
ctx.seekToken = 0;
ctx.suppressUntil = 0;
ctx.hideTimer = undefined;
ctx.autoTried = false;
ctx.autoResumeBlockedUntil = 0;
ctx.quietMediaUntil = 0;
ctx.fullscreen = ref(false);
ctx.onFsChange = () => {
  // 只认本面板发起的全屏：导图等元素 requestFullscreen 时不得误置面板全屏态
  ctx.fullscreen.value = document.fullscreenElement != null && document.fullscreenElement === ctx.paneEl.value
};
ctx.keepaliveHandedOff = false;
ctx.SUB_POS_KEY = 'v2n-sub-drag-pos';
ctx.SUB_Y_LEGACY_KEY = 'v2n-sub-drag-y';
ctx.overlayEl = ref<HTMLElement>();
ctx.subBottomPct = ref<number | null>(null);
ctx.subDxPct = ref<number | null>(null);
}

function init4(ctx: VideoPaneCtx) {
(() => {
  // y：新键优先；无新键回落旧 v2n-sub-drag-y（升级不丢已拖位置）
  try {
    const o = JSON.parse(localStorage.getItem(ctx.SUB_POS_KEY) || '{}')
    if (Number.isFinite(o.y) && o.y > 0.02 && o.y < 0.9) ctx.subBottomPct.value = o.y
    if (Number.isFinite(o.x) && Math.abs(o.x) < 0.48) ctx.subDxPct.value = o.x
  } catch {
    /* ignore */
  }
  if (ctx.subBottomPct.value == null) {
    const v = parseFloat(localStorage.getItem(ctx.SUB_Y_LEGACY_KEY) || '')
    if (Number.isFinite(v) && v > 0.02 && v < 0.9) ctx.subBottomPct.value = v
  }
})()
ctx.subDragging = ref(false);
ctx.subDrag = null;
ctx.subDragGhost = false;
ctx.subLow = computed(() => {
  const pane = ctx.paneEl.value
  const el = ctx.overlayEl.value
  if (!el || !pane || !ctx.paneSize.value.w) return true
  const bar = pane.querySelector('.custom-controls')
  const barH = bar ? bar.getBoundingClientRect().height : 0
  const em = parseFloat(getComputedStyle(el).fontSize) || 16
  const bottomPx = ctx.subBottomPct.value != null ? ctx.subBottomPct.value * ctx.paneSize.value.h : em * 4
  return bottomPx < barH + em * 3
});
ctx.subStyle = computed(() => {
  if (ctx.subBottomPct.value == null && ctx.subDxPct.value == null) return undefined
  const s: Record<string, string> = {}
  if (ctx.subBottomPct.value != null) s['--sub-bottom'] = `${(ctx.subBottomPct.value * 100).toFixed(2)}%`
  if (ctx.subDxPct.value != null) s['--sub-dx'] = String(Math.round(ctx.subDxPct.value * 10000) / 100)
  if (!ctx.subLow.value) s['--sub-sink'] = '0em'
  return s
});
ctx.ovNoteOpen = ref(true);
watch(
  () => ctx.props.learnActive?.note,
  (n) => {
    ctx.ovNoteOpen.value = !!n
  },
)
ctx.ovNoteHtml = computed(() => renderMd(ctx.props.learnActive?.note ?? ''));
ctx.panelOpen = ref(false);
ctx.panelEverOpened = ref(false);
ctx.inImmersive = computed(() => ctx.fullscreen.value || ctx.expanded.value || ctx.props.videoFull);
ctx.panelBottom = computed(() => isNarrow.value && !isLandscapeLow.value);
ctx.LP_H_KEY = 'v2n-learn-panel-h';
ctx.lpHvh = ref(
  (() => {
    const v = parseFloat(localStorage.getItem(ctx.LP_H_KEY) || '')
    return Number.isFinite(v) ? Math.min(80, Math.max(30, v)) : 45
  })(),
);
}

function init5(ctx: VideoPaneCtx) {
ctx.paneVarsStyle = computed(() => ({
  ...(ctx.panelBottom.value && ctx.panelOpen.value ? { '--lp-h': `${ctx.lpHvh.value}vh` } : null),
  // 字幕文字缩放（设置→常规「文字大小」）：副行 0.85em 相对主行自动联动
  '--sub-text-scale': String(uiPrefs.textScaleSub),
}));
watch(ctx.inImmersive, (v) => {
  if (!v) ctx.panelOpen.value = false
})
watch(
  () => ctx.props.learnMode,
  (v) => {
    if (!v) {
      ctx.panelEverOpened.value = false
      ctx.panelOpen.value = false
    }
  },
)
onMounted(() => {
  // #33 保活会话接管判定：异任务自动关（防两路叠加=「进另一个视频画中画自动关闭」）；
  // 同任务抓进度快照后关——会话期间进度已按 v2n-play-pos 口径落盘（最新位置），页面媒体走既有
  // loadPos 恢复流程从大窗续播，起播状态由 keepaliveWasPlaying 在 onCanplay 接管
  const kaSnap = takeOverOnMount(ctx.props.taskId ?? 0)
  if (kaSnap) ctx.keepaliveWasPlaying.value = kaSnap.playing
  document.addEventListener('click', ctx.onDocClick) // 触屏点外部关闭弹出菜单（无 mouseleave）
  window.addEventListener('keydown', ctx.onKeydown)
  window.addEventListener('pagehide', ctx.onPageHide)
  document.addEventListener('fullscreenchange', ctx.onFsChange)
  if (ctx.paneEl.value) {
    ctx.paneRo = new ResizeObserver(() => ctx.measurePane())
    ctx.paneRo.observe(ctx.paneEl.value)
  }
  // ★2026-12-05：桌面端提前预热画布流载体（手机端不预热：iPhone 走 webkit presentation mode、
  // Android 点击时建流也够快，且移动端 captureStream 逐帧成本高）。预热=建流后播放到 metadata
  // 立即暂停，载体停在 have-metadata 且不耗 CPU；这样点击小窗时无需任何 await，
  // 彻底消除「carrier readyState=0 → InvalidStateError」的竞态（本次真因）。
  if (!ctx.isWkPipEnv && !isTouch.value && ctx.props.src && document.pictureInPictureEnabled) {
    nextTick(() => ctx.warmPipCarrier())
  }
})
}

function init6(ctx: VideoPaneCtx) {
onBeforeUnmount(() => unmountCleanup(ctx))
}

function init7(ctx: VideoPaneCtx) {
ctx.abActive = computed(() => ctx.props.abStart != null && ctx.props.abEnd != null && ctx.props.abEnd > ctx.props.abStart);
ctx.abStyle = computed(() => {
  if (!ctx.abActive.value || !ctx.total.value) return {}
  const a = Math.min(100, Math.max(0, (ctx.props.abStart! / ctx.total.value) * 100))
  const b = Math.min(100, Math.max(0, (ctx.props.abEnd! / ctx.total.value) * 100))
  return { left: a + '%', width: Math.max(0.4, b - a) + '%' }
});
ctx.maskRect = reactive({ x: 6, y: 70, w: 88, h: 24 });
ctx.maskStyle = computed(() => ({
  left: ctx.maskRect.x + '%',
  top: ctx.maskRect.y + '%',
  width: ctx.maskRect.w + '%',
  height: ctx.maskRect.h + '%',
}));
watch(() => ctx.props.maskKey, () => ctx.loadMask(), { immediate: true })
ctx.paneSize = ref({ w: 0, h: 0 });
ctx.maskStageEl = ref<HTMLElement>();
ctx.paneRo = undefined;
watch(ctx.panelOpen, (v) => {
  if (v) ctx.measurePane()
})
ctx.maskStageStyle = computed(() => {
  if (!ctx.panelOpen.value) return undefined
  // paneSize 由 ResizeObserver 维护；兜底读实时尺寸（RO 未触发/刚挂载场景）
  const pw = ctx.paneSize.value.w || ctx.paneEl.value?.clientWidth || 0
  const ph = ctx.paneSize.value.h || ctx.paneEl.value?.clientHeight || 0
  if (!pw || !ph) return undefined
  let boxW: number
  let boxH: number
  if (ctx.panelBottom.value) {
    // 底部抽屉：视频显示区 = 面板去抽屉高度后的上部（--lp-h 为 vh，换算回 px）
    boxW = pw
    boxH = ph - (window.innerHeight * ctx.lpHvh.value) / 100
  } else {
    // 与 .video-pane.panel-open 的 --lp-w 同式：min(380px, 46%)
    const lpPx = Math.min(380, pw * 0.46)
    boxW = pw - lpPx
    boxH = ph
  }
  const a = ctx.videoAspect.value || 1.7778
  const w = Math.min(boxW, boxH * a)
  const h = w / a
  return {
    left: `${(boxW - w) / 2}px`,
    top: `${(boxH - h) / 2}px`,
    width: `${w}px`,
    height: `${h}px`,
  }
});
ctx.lastVideoCatchupAt = 0;
ctx.bgAnchor = null;
ctx.POS_SAVE_INTERVAL = 5000;
ctx.lastPosSave = 0;
}

function init8(ctx: VideoPaneCtx) {
ctx.restorePos = null;
ctx.playGen = 0;
ctx.lastTapAt = 0;
watch(
  () => [ctx.props.src, ctx.props.streamVideoSrc],
  () => {
    ctx.seekToken++
    ctx.isPlaying.value = false
    ctx.cur.value = 0
    ctx.bufferedPct.value = 0
    ctx.autoTried = false
    ctx.pendingSeek = null
    ctx.pendingPlay = false
    ctx.bgAnchor = null
    ctx.restorePos = null
    ctx.endedState.value = false
    ctx.lastVideoCatchupAt = 0
    ctx.clearStallTimer()
    ctx.autoH.value = autoHeight()
    ctx.streamSrc.value = ctx.buildStreamUrl(ctx.qualityPref.value === 0 ? ctx.autoH.value : ctx.qualityPref.value)
  },
  { immediate: true },
)
}

export function createVideoPaneRuntime(props: VideoPaneProps, emit: VideoPaneEmit): VideoPaneCtx {
  const ctx = {} as unknown as VideoPaneCtx;
  ctx.props = props;
  ctx.emit = emit;
  bindFns0(ctx);
  bindFns1(ctx);
  init0(ctx);
  init1(ctx);
  init2(ctx);
  init3(ctx);
  init4(ctx);
  init5(ctx);
  init6(ctx);
  init7(ctx);
  init8(ctx);
  return ctx;
}
