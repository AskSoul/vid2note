import { isLookupable } from '@/utils/words'
import { decideTrackSync, explicitSeekPlan } from './trackSync'
import type { VideoPaneCtx } from './VideoPaneTypes'

export function onSubPointerMove(__v2nCtx: VideoPaneCtx, e: PointerEvent) {
  const d = __v2nCtx.subDrag
  const el = __v2nCtx.overlayEl.value
  const pane = __v2nCtx.paneEl.value
  if (!d || !el || !pane) return
  const dx = e.clientX - d.startX
  const dy = e.clientY - d.startY
  if (!d.moved && Math.hypot(dx, dy) < 5) return
  if (!d.moved) {
    d.moved = true
    __v2nCtx.subDragging.value = true
    // 拖动真正开始的这一刻才捕获指针（此刻指针仍压在气泡上，不会丢事件）
    try {
      el.setPointerCapture(e.pointerId)
    } catch {
      /* ignore */
    }
  }
  const paneRect = pane.getBoundingClientRect()
  const rect = el.getBoundingClientRect()
  // Y：控制条上方（功能区排出，贴底也钉在控制条顶）；底部抽屉打开时再抬到抽屉上缘（--lp-h 为 vh，换算回 px）
  const drawerPx = __v2nCtx.panelOpen.value && __v2nCtx.panelBottom.value ? (window.innerHeight * __v2nCtx.lpHvh.value) / 100 : 0
  const minPx = drawerPx + 46
  const maxPx = Math.max(minPx, paneRect.height - rect.height - 10)
  const bottomPx = Math.min(maxPx, Math.max(minPx, d.startBottomPx - dy))
  // X：气泡按居中定位后整体平移，钳制在面板内（左右各留 4px 防贴边出界）
  const maxDx = Math.max(0, (paneRect.width - rect.width) / 2 - 4)
  const dxPx = Math.min(maxDx, Math.max(-maxDx, d.startDxPx + dx))
  __v2nCtx.subBottomPct.value = bottomPx / paneRect.height
  __v2nCtx.subDxPct.value = dxPx / paneRect.width
}

export function onSubPointerUp(__v2nCtx: VideoPaneCtx, e: PointerEvent) {
  const d = __v2nCtx.subDrag
  __v2nCtx.subDrag = null
  try {
    __v2nCtx.overlayEl.value?.releasePointerCapture(e.pointerId)
  } catch {
    /* ignore */
  }
  if (!d) return
  if (d.moved) {
    __v2nCtx.subDragging.value = false
    __v2nCtx.subDragGhost = true
    setTimeout(() => {
      __v2nCtx.subDragGhost = false
    }, 0)
    try {
      localStorage.setItem(
        __v2nCtx.SUB_POS_KEY,
        JSON.stringify({ x: __v2nCtx.subDxPct.value ?? 0, y: __v2nCtx.subBottomPct.value ?? 0 }),
      )
    } catch {
      /* ignore */
    }
  }
}

export function onSubClickCapture(__v2nCtx: VideoPaneCtx, e: MouseEvent) {
  if (__v2nCtx.subDragGhost) {
    e.stopPropagation()
    e.preventDefault()
    __v2nCtx.subDragGhost = false
  }
}

export function persistPanelH(__v2nCtx: VideoPaneCtx) {
  try {
    localStorage.setItem(__v2nCtx.LP_H_KEY, String(__v2nCtx.lpHvh.value))
  } catch {
    /* ignore */
  }
}

export function startPanelResize(__v2nCtx: VideoPaneCtx, e: PointerEvent) {
  const bar = e.currentTarget as HTMLElement
  try {
    bar.setPointerCapture(e.pointerId)
  } catch {
    /* 合成事件无有效 pointerId，忽略 */
  }
  const move = (ev: PointerEvent) => {
    const vh = ((window.innerHeight - ev.clientY) / window.innerHeight) * 100
    __v2nCtx.lpHvh.value = Math.min(80, Math.max(30, Math.round(vh * 10) / 10))
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    __v2nCtx.persistPanelH()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}

export function toggleLearnPanel(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.panelOpen.value = !__v2nCtx.panelOpen.value
  if (__v2nCtx.panelOpen.value) __v2nCtx.panelEverOpened.value = true
  __v2nCtx.showControls()
}

export function dialogOpen(__v2nCtx: VideoPaneCtx): boolean {
  // Element Plus 打开的弹窗渲染为可见 .el-overlay（关闭态带 display:none 内联）
  return !!document.querySelector('.el-overlay:not([style*="display: none"]) .el-dialog')
}

export function onKeydown(__v2nCtx: VideoPaneCtx, e: KeyboardEvent) {
  if (e.key === 'Escape') {
    if (__v2nCtx.dialogOpen()) return // 弹窗自身的 Esc 负责关弹窗，不要连带退出网页全屏/宽屏
    if (__v2nCtx.expanded.value) __v2nCtx.expanded.value = false
    else if (__v2nCtx.widescreen.value) {
      __v2nCtx.widescreen.value = false
      __v2nCtx.emit('update:wide', false)
    }
  }
  // F 系统全屏改由设置→快捷键注册表驱动（Player 统一分发，见 stores/shortcuts），此处不再监听
}

export function isSuppressing(__v2nCtx: VideoPaneCtx): boolean {
  return performance.now() < __v2nCtx.suppressUntil
}

export function canLookup(__v2nCtx: VideoPaneCtx, t: string): boolean {
  return isLookupable(t)
}

export function maskStorageKey(__v2nCtx: VideoPaneCtx): string {
  return `v2n-learn-mask-${__v2nCtx.props.maskKey ?? 'default'}`
}

export function loadMask(__v2nCtx: VideoPaneCtx) {
  const fallback = { x: 6, y: 70, w: 88, h: 24 }
  try {
    const o = JSON.parse(localStorage.getItem(__v2nCtx.maskStorageKey()) || 'null')
    if (o && [o.x, o.y, o.w, o.h].every((v) => typeof v === 'number')) {
      Object.assign(__v2nCtx.maskRect, o)
    } else {
      Object.assign(__v2nCtx.maskRect, fallback)
    }
  } catch {
    Object.assign(__v2nCtx.maskRect, fallback)
  }
  __v2nCtx.clampMask()
}

export function persistMask(__v2nCtx: VideoPaneCtx) {
  try {
    localStorage.setItem(__v2nCtx.maskStorageKey(), JSON.stringify({ x: __v2nCtx.maskRect.x, y: __v2nCtx.maskRect.y, w: __v2nCtx.maskRect.w, h: __v2nCtx.maskRect.h }))
  } catch {
    /* ignore */
  }
}

export function clampMask(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.maskRect.w = Math.min(Math.max(__v2nCtx.maskRect.w, 10), 100)
  __v2nCtx.maskRect.h = Math.min(Math.max(__v2nCtx.maskRect.h, 6), 100)
  __v2nCtx.maskRect.x = Math.min(Math.max(__v2nCtx.maskRect.x, 0), 100 - __v2nCtx.maskRect.w)
  __v2nCtx.maskRect.y = Math.min(Math.max(__v2nCtx.maskRect.y, 0), 100 - __v2nCtx.maskRect.h)
}

export function startMaskDrag(__v2nCtx: VideoPaneCtx, e: PointerEvent) {
  const pane = __v2nCtx.maskStageEl.value ?? __v2nCtx.paneEl.value
  if (!pane) return
  try {
    ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  } catch {
    /* 合成事件无有效 pointerId，忽略（自动化测试/部分内嵌环境） */
  }
  const pr = pane.getBoundingClientRect()
  const startX = e.clientX
  const startY = e.clientY
  const ox = __v2nCtx.maskRect.x
  const oy = __v2nCtx.maskRect.y
  const move = (ev: PointerEvent) => {
    __v2nCtx.maskRect.x = ox + ((ev.clientX - startX) / pr.width) * 100
    __v2nCtx.maskRect.y = oy + ((ev.clientY - startY) / pr.height) * 100
    __v2nCtx.clampMask()
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    __v2nCtx.persistMask()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}

export function startMaskResize(__v2nCtx: VideoPaneCtx, e: PointerEvent) {
  const pane = __v2nCtx.maskStageEl.value ?? __v2nCtx.paneEl.value
  if (!pane) return
  try {
    ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  } catch {
    /* 同上 */
  }
  const pr = pane.getBoundingClientRect()
  const startX = e.clientX
  const startY = e.clientY
  const ow = __v2nCtx.maskRect.w
  const oh = __v2nCtx.maskRect.h
  const move = (ev: PointerEvent) => {
    __v2nCtx.maskRect.w = ow + ((ev.clientX - startX) / pr.width) * 100
    __v2nCtx.maskRect.h = oh + ((ev.clientY - startY) / pr.height) * 100
    __v2nCtx.clampMask()
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    __v2nCtx.persistMask()
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}

export function measurePane(__v2nCtx: VideoPaneCtx) {
  const el = __v2nCtx.paneEl.value
  if (el) __v2nCtx.paneSize.value = { w: el.clientWidth, h: el.clientHeight }
}

export function resetMask(__v2nCtx: VideoPaneCtx) {
  Object.assign(__v2nCtx.maskRect, { x: 6, y: 70, w: 88, h: 24 })
  __v2nCtx.persistMask()
}

export function currentTime(__v2nCtx: VideoPaneCtx): number {
  const v = __v2nCtx.videoRef.value
  if (!v) return 0
  const a = __v2nCtx.audioRef.value
  return __v2nCtx.dual.value && a ? Math.max(v.currentTime, a.currentTime) : v.currentTime
}

export function alignTracks(__v2nCtx: VideoPaneCtx) {
  const v = __v2nCtx.videoRef.value
  const a = __v2nCtx.audioRef.value
  if (!__v2nCtx.dual.value || !v || !a) return
  const now = performance.now()
  const d = decideTrackSync({
    audioTime: a.currentTime,
    videoTime: v.currentTime,
    audioSeeking: a.seeking,
    videoSeeking: v.seeking,
    now,
    lastVideoSyncAt: __v2nCtx.lastVideoCatchupAt || 0,
  })
  if (d.action === 'none') return
  if (d.action === 'sync-audio-cold-start') {
    a.currentTime = d.targetTime // 冷启动竞态：从头一起放（唯一允许写音频的漂移分支）
    return
  }
  if (d.markVideoSync) __v2nCtx.lastVideoCatchupAt = now
  if (d.suppressUntil != null) __v2nCtx.suppressUntil = d.suppressUntil
  v.currentTime = d.targetTime // 音频为主时钟：漂移校正只 seek 静音视频轨（向前追/向后回追）
}

export function anyPlaying(__v2nCtx: VideoPaneCtx): boolean {
  const v = __v2nCtx.videoRef.value
  const a = __v2nCtx.audioRef.value
  return (!!v && !v.paused) || (!!a && !a.paused)
}

export function isEnded(__v2nCtx: VideoPaneCtx): boolean {
  const v = __v2nCtx.videoRef.value
  const a = __v2nCtx.audioRef.value
  return (!!v && v.ended) || (!!a && a.ended)
}

export function noteBackgroundStart(__v2nCtx: VideoPaneCtx): boolean {
  const playing = __v2nCtx.anyPlaying()
  __v2nCtx.bgAnchor = playing ? { atMs: Date.now(), at: __v2nCtx.currentTime(), rate: __v2nCtx.rate.value } : null
  return playing
}

export function resumeFromBackground(__v2nCtx: VideoPaneCtx) {
  const v = __v2nCtx.videoRef.value
  if (!v) return
  if (__v2nCtx.isEnded()) return // 后台播完（音轨先到头也算）：保持结束态，不从头重放
  const cur = __v2nCtx.currentTime()
  const anchor = __v2nCtx.bgAnchor
  __v2nCtx.bgAnchor = null
  const wall = anchor ? anchor.at + ((Date.now() - anchor.atMs) / 1000) * anchor.rate : cur
  const dur = v.duration || __v2nCtx.duration.value || 0
  const target = dur ? Math.min(Math.max(cur, wall), Math.max(0, dur - 0.3)) : Math.max(cur, wall)
  if (target - cur > 2) {
    __v2nCtx.seekTo(target) // 两轨都被挂起：按流逝时长补足（等效后台连续播放）
    return
  }
  __v2nCtx.alignTracks() // 音频在后台继续播：视频追上（绝不回拉音频 = 不回退、不重播）
  __v2nCtx.playAll()
}

export function posKey(__v2nCtx: VideoPaneCtx): string {
  return `v2n-play-pos-${__v2nCtx.props.taskId ?? 'default'}`
}

export function savePos(__v2nCtx: VideoPaneCtx, force = false) {
  if (__v2nCtx.endedState.value) return // 播完已清零，不得回写末尾位置
  if (__v2nCtx.props.learnState?.repeat || __v2nCtx.props.learnState?.abActive) return
  const v = __v2nCtx.videoRef.value
  if (!v) return
  const now = performance.now()
  if (!force && now - __v2nCtx.lastPosSave < __v2nCtx.POS_SAVE_INTERVAL) return
  if (!force) __v2nCtx.lastPosSave = now
  const t = __v2nCtx.currentTime()
  const d = v.duration || __v2nCtx.props.expectedDuration || 0
  if (!d) return
  if (t < 0.5 || t >= d - 0.5) {
    __v2nCtx.clearPos() // 拖回开头 / 已到结尾：清零（下次从头）
    return
  }
  try {
    localStorage.setItem(__v2nCtx.posKey(), JSON.stringify({ t, d, at: Date.now() }))
  } catch {
    /* ignore */
  }
}

export function loadPos(__v2nCtx: VideoPaneCtx): { t: number; d: number } {
  try {
    const o = JSON.parse(localStorage.getItem(__v2nCtx.posKey()) || 'null')
    if (o && typeof o.t === 'number' && typeof o.d === 'number') return { t: o.t, d: o.d }
  } catch {
    /* 持久化数据损坏时按无进度处理 */
  }
  return { t: 0, d: 0 }
}

export function clearPos(__v2nCtx: VideoPaneCtx) {
  try {
    localStorage.removeItem(__v2nCtx.posKey())
  } catch {
    /* ignore */
  }
}

export function onPageHide(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.savePos(true)
}

export function playAll(__v2nCtx: VideoPaneCtx) {
  const gen = ++__v2nCtx.playGen
  const v = __v2nCtx.videoRef.value
  if (!v) return
  if (__v2nCtx.isEnded()) {
    // 播完后的重播：两轨显式回零再播（双轨各自 ended，仅靠 play() 的规范回零会错位）
    v.currentTime = 0
    if (__v2nCtx.audioRef.value) __v2nCtx.audioRef.value.currentTime = 0
  }
  __v2nCtx.endedState.value = false
  __v2nCtx.alignTracks()
  v.play().then(() => {
    // play() 成功但仍处暂停（冷启动缓冲竞态）时补一次
    if (gen !== __v2nCtx.playGen) return
    if (v.paused) v.play().catch(() => undefined)
  }).catch(() => {
    if (gen !== __v2nCtx.playGen) return
    // play() 被打断（代理冷启动缓冲较久），间隔重试直至起播
    let tries = 0
    const retry = () => {
      if (gen !== __v2nCtx.playGen || __v2nCtx.videoRef.value !== v || !v.paused || v.ended || tries++ >= 5) return
      v.play().then(() => {
        if (v.paused) retry()
      }).catch(() => window.setTimeout(retry, 800))
    }
    window.setTimeout(retry, 800)
  })
  __v2nCtx.audioRef.value?.play().catch((e: unknown) => {
    // 自动播放策略拦截非静音音频（刷新后 onCanplay 自动开播无用户手势，手机 WebView 必拦；
    // 静音视频轨照播=「有画面没声音」假象，音频被吞）。整场暂停回播放键，
    // 用户下一次点击（真手势）起播即有声（2026-11-12 手机端刷新后无声修复）
    if ((e as DOMException)?.name === 'NotAllowedError' && gen === __v2nCtx.playGen) __v2nCtx.pauseAll()
  })
}

export function pauseAll(__v2nCtx: VideoPaneCtx, quiet = false): boolean {
  __v2nCtx.playGen++ // 使挂起的 playAll 重试失效
  if (quiet) __v2nCtx.quietMediaUntil = performance.now() + 3500
  const v = __v2nCtx.videoRef.value
  const wasPlaying = !!v && !v.paused
  __v2nCtx.videoRef.value?.pause()
  __v2nCtx.audioRef.value?.pause()
  __v2nCtx.savePos(true)
  return wasPlaying
}

export function toggle(__v2nCtx: VideoPaneCtx) {
  const v = __v2nCtx.videoRef.value
  if (!v) return
  if (v.paused) __v2nCtx.playAll()
  else __v2nCtx.pauseAll()
}

export function onVideoTap(__v2nCtx: VideoPaneCtx) {
  if (!__v2nCtx.touchMode.value) {
    __v2nCtx.toggle()
    return
  }
  if (__v2nCtx.controlsVisible.value) {
    window.clearTimeout(__v2nCtx.hideTimer)
    __v2nCtx.controlsVisible.value = false
  } else {
    __v2nCtx.showControls()
  }
  const now = Date.now()
  if (now - __v2nCtx.lastTapAt < 300) {
    __v2nCtx.toggle() // 双击：暂停/继续
    __v2nCtx.showControls()
    __v2nCtx.lastTapAt = 0
    return
  }
  __v2nCtx.lastTapAt = now
}

export function seekTo(__v2nCtx: VideoPaneCtx, t: number, autoplay = true, opts?: { quiet?: boolean }) {
  const v = __v2nCtx.videoRef.value
  if (!v) return
  const my = ++__v2nCtx.seekToken
  __v2nCtx.suppressUntil = performance.now() + 600
  if (opts?.quiet) __v2nCtx.quietMediaUntil = performance.now() + 3500
  if (autoplay) __v2nCtx.pauseAll(opts?.quiet === true)
  const plan = explicitSeekPlan(t, !!__v2nCtx.audioRef.value)
  v.currentTime = plan.videoTime
  if (__v2nCtx.audioRef.value && plan.audioTime != null) __v2nCtx.audioRef.value.currentTime = plan.audioTime
  __v2nCtx.endedState.value = false
  __v2nCtx.savePos(true) // seek 即落盘：seek 后立刻刷新也能从新位置续播

  v.addEventListener(
    'seeked',
    () => {
      if (my !== __v2nCtx.seekToken) return
      if (Math.abs(v.currentTime - t) > 0.25) {
        __v2nCtx.suppressUntil = performance.now() + 600
        v.currentTime = t
        v.addEventListener(
          'seeked',
          () => {
            if (my !== __v2nCtx.seekToken) return
            __v2nCtx.alignTracks()
            if (autoplay && __v2nCtx.canAutoResume()) __v2nCtx.playAll()
          },
          { once: true },
        )
      } else {
        __v2nCtx.alignTracks()
        if (autoplay && __v2nCtx.canAutoResume()) __v2nCtx.playAll()
      }
    },
    { once: true },
  )

  window.setTimeout(() => {
    if (my === __v2nCtx.seekToken && autoplay && __v2nCtx.canAutoResume() && v.paused && !v.seeking) __v2nCtx.playAll()
  }, 1200)
}

export function nudge(__v2nCtx: VideoPaneCtx, delta: number) {
  const v = __v2nCtx.videoRef.value
  if (!v) return
  // 用有效进度（双轨取 max）而不是视频轨：视频轨落后时按其快进会把音频回拉重播
  const t = Math.max(0, __v2nCtx.currentTime() + delta)
  __v2nCtx.seekTo(t, !v.paused) // 播放中保持播放，暂停中保持暂停
}

export function onMeta(__v2nCtx: VideoPaneCtx, e: Event) {
  const v = e.target as HTMLVideoElement
  __v2nCtx.duration.value = v.duration || 0
  if (v.videoWidth && v.videoHeight) {
    __v2nCtx.videoAspect.value = v.videoWidth / v.videoHeight
    __v2nCtx.vidH.value = v.videoHeight
  }
  __v2nCtx.applyVolume()
  if (__v2nCtx.videoRef.value) __v2nCtx.videoRef.value.playbackRate = __v2nCtx.rate.value
  // 上次播放进度恢复（换清晰度的 pendingSeek 优先）：媒体时长对不上=换源，丢弃；
  // 已接近结尾=上次播完，清零从头
  if (__v2nCtx.pendingSeek == null) {
    const saved = __v2nCtx.loadPos()
    const dur = v.duration || 0
    const sameMedia = !saved.d || !dur || Math.abs(saved.d - dur) <= Math.max(5, dur * 0.1)
    if (saved.t >= 1 && sameMedia) {
      if (dur && saved.t >= dur - 3) {
        __v2nCtx.clearPos()
      } else {
        __v2nCtx.restorePos = saved.t
        __v2nCtx.suppressUntil = performance.now() + 1200
        v.currentTime = saved.t
      }
    }
  }
  // 换清晰度载入完成：恢复进度与播放，音轨对齐
  if (__v2nCtx.pendingSeek != null) {
    const t = __v2nCtx.pendingSeek
    __v2nCtx.pendingSeek = null
    v.currentTime = t
    __v2nCtx.alignTracks()
    if (__v2nCtx.pendingPlay) {
      __v2nCtx.pendingPlay = false
      __v2nCtx.playAll()
    }
  }
}

export function onCanplay(__v2nCtx: VideoPaneCtx) {
  if (__v2nCtx.keepaliveWasPlaying.value) {
    __v2nCtx.keepaliveWasPlaying.value = false
    __v2nCtx.playAll() // #33 保活续播：离开时在播，回页面接着播（离开时本就在播，优先于 autoStart 开关）
    return
  }
  if (__v2nCtx.autoTried || !__v2nCtx.autoStart.value) return
  __v2nCtx.autoTried = true
  __v2nCtx.playAll()
}

export function onTimeUpdate(__v2nCtx: VideoPaneCtx) {
  const v = __v2nCtx.videoRef.value
  if (!v) return
  __v2nCtx.cur.value = __v2nCtx.currentTime() // 有效进度（视频轨被挂起时取音频轨，进度条/高亮不倒退）
  __v2nCtx.savePos() // 节流落盘，刷新/关页时最多回退一个间隔
  if (!v.seeking && performance.now() >= __v2nCtx.suppressUntil) {
    // 漂移校准：落后者向前追（音频在前=视频轨被后台挂起/卡流 → 视频追上，绝不回拉音频）
    __v2nCtx.alignTracks()
    if (performance.now() < __v2nCtx.suppressUntil) return // 追帧触发的 seek：本拍不推进高亮，防闪回
    __v2nCtx.emit('timeupdate', __v2nCtx.cur.value)
  }
}

export function onEnded(__v2nCtx: VideoPaneCtx) {
  if (__v2nCtx.loopOne.value) {
    __v2nCtx.seekTo(0, true, { quiet: true }) // 单集循环：回到片头继续播（程序化回跳不唤醒控制条）
    return
  }
  __v2nCtx.isPlaying.value = false
  __v2nCtx.endedState.value = true // 先置播完态再暂停：pauseAll 的落盘被 guard 挡住，不会回写末尾位置
  __v2nCtx.clearPos()
  __v2nCtx.pauseAll()
  __v2nCtx.emit('ended')
  __v2nCtx.showControls()
}

export function replay(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.endedState.value = false
  const v = __v2nCtx.videoRef.value
  if (v) {
    __v2nCtx.suppressUntil = performance.now() + 600
    v.currentTime = 0
    if (__v2nCtx.audioRef.value) __v2nCtx.audioRef.value.currentTime = 0
  }
  __v2nCtx.playAll()
}

export function onPlayState(__v2nCtx: VideoPaneCtx) {
  const v = __v2nCtx.videoRef.value
  const was = __v2nCtx.isPlaying.value
  __v2nCtx.isPlaying.value = !!v && !v.paused
  if (!__v2nCtx.isPlaying.value && was) __v2nCtx.emit('pause') // 真实播放→暂停沿（初始化/seek 不触发；观看历史用）
  // 视频轨被浏览器后台挂起后自动恢复（或被缓存数据唤醒）→ 立即补对齐，不等下一拍 timeupdate
  if (v && !v.paused) __v2nCtx.alignTracks()
  // 程序化循环（单句/AB 复读回跳、单集循环）静默窗内不唤醒控制条——用户鼠标移动仍正常唤出
  if (performance.now() >= __v2nCtx.quietMediaUntil) __v2nCtx.showControls() // 播放/暂停切换时重新显示并重新计时，静止后照常隐藏
}
