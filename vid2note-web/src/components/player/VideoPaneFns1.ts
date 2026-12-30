import type { VideoPaneCtx } from './VideoPaneTypes'
import { Q_ORIGINAL, autoHeight, buildStreamUrlOf, type QualityTier } from './videoQuality'
import { ElMessage } from 'element-plus'
import { subPrefs, setVideoDual } from '@/stores/subPrefs'
import { startPipKeepalive, stopPipKeepalive, markPipSource, clearPipSource } from '@/composables/pipKeepalive'
import { burnSubtitleBlock } from '@/utils/pipBurn'
import type { PopName } from './VideoPaneTypes'
import { t as tr } from '@/i18n'

export function onMediaError(__v2nCtx: VideoPaneCtx) {
  // 签名流失效/网络断开等：明确报错并可重试，而不是永远停在「加载中…」
  __v2nCtx.mediaError.value = true
  __v2nCtx.buffering.value = false
}

export function mediaRetry(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.mediaError.value = false
  __v2nCtx.buffering.value = true
  __v2nCtx.videoRef.value?.load()
  __v2nCtx.audioRef.value?.load()
}

export function stopCanvasPip(__v2nCtx: VideoPaneCtx, keepWarm = false) {
  // 先退出小窗再停流：离开笔记页/组件卸载时 PiP 窗口必须跟着关闭——只停流不清窗，
  // 小窗会定格在最后一帧悬挂（实测 Edge 中载体元素随页面卸载移除后并不自动退出 PiP）；
  // canvas 流与元素级回退（主视频入 PiP）两条路径都靠这里收口，exitPictureInPicture 对
  // 已在退出的窗口重复调用会被拒，catch 吞掉即可
  if (document.pictureInPictureElement) {
    document.exitPictureInPicture().catch(() => {})
  }
  if (__v2nCtx.pipRafId) {
    cancelAnimationFrame(__v2nCtx.pipRafId)
    __v2nCtx.pipRafId = 0
  }
  if (keepWarm && __v2nCtx.pipCanvas && __v2nCtx.pipStream) {
    const pvw = __v2nCtx.pipVideoRef.value
    pvw?.pause() // 定格预热帧（不要继续 play：暂停态不耗资源，重开时再联动）
    __v2nCtx.pipWarmed = true
    clearPipSource(__v2nCtx.props.taskId ?? null) // 小窗已关：清除「返回标签页回播放器」的来源标记
    __v2nCtx.pip.value = false
    return
  }
  __v2nCtx.pipStream?.getTracks().forEach((t: MediaStreamTrack) => t.stop())
  __v2nCtx.pipStream = null
  clearPipSource(__v2nCtx.props.taskId ?? null)
  const pv = __v2nCtx.pipVideoRef.value
  if (pv) {
    try {
      pv.srcObject = null
    } catch {
      /* ignore */
    }
  }
  __v2nCtx.pipCanvas = null
  __v2nCtx.pipWarmed = false // 流已停：下次开小窗需重新预热
  __v2nCtx.pip.value = false
}

export function onPipLeave(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.stopCanvasPip(true) // 用户关小窗（面板恢复显示）：停绘制但保留预热，下次点击仍走同步路径
}

export function pipMirrorQuiet(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.pipMirrorQuietUntil = performance.now() + 300
}

export function onPipMediaPause(__v2nCtx: VideoPaneCtx) {
  if (__v2nCtx.pip.value && performance.now() >= __v2nCtx.pipMirrorQuietUntil) __v2nCtx.pauseAll()
}

export function onPipMediaPlay(__v2nCtx: VideoPaneCtx) {
  if (__v2nCtx.pip.value && performance.now() >= __v2nCtx.pipMirrorQuietUntil) __v2nCtx.playAll()
}

export function drawPipFrame(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.paintPipFrame()
  __v2nCtx.pipRafId = requestAnimationFrame(__v2nCtx.drawPipFrame)
}

function pipCanvasSize(v: HTMLVideoElement | undefined, maxH: number): { w: number; h: number } {
  let w = v?.videoWidth || 640
  let h = v?.videoHeight || 360
  if (h > maxH) {
    w = Math.round((w * maxH) / h)
    h = maxH
  }
  return { w, h }
}

function pipBurnTexts(__v2nCtx: VideoPaneCtx): { main: string; sec: string } {
  const on = __v2nCtx.subOn.value
  return {
    main: on ? (__v2nCtx.props.subtitle || '').trim() : '',
    sec: on ? (__v2nCtx.props.subtitleSec || '').trim() : '',
  }
}

export function paintPipFrame(__v2nCtx: VideoPaneCtx) {
  const canvas = __v2nCtx.pipCanvas
  if (!canvas) return
  const v = __v2nCtx.videoRef.value
  const { w, h } = pipCanvasSize(v, __v2nCtx.PIP_MAX_H)
  if (canvas.width !== w || canvas.height !== h) {
    canvas.width = w
    canvas.height = h
  }
  const ctx = canvas.getContext('2d')
  if (!ctx) return
  ctx.fillStyle = '#000'
  ctx.fillRect(0, 0, w, h)
  if (v && v.readyState >= 2) {
    try {
      ctx.drawImage(v, 0, 0, w, h)
    } catch {
      /* 未解码/跨域污染：保留底色即可 */
    }
  }
  // 字幕开关关闭（sel=off）时只烧画面；主/副行文本与页面叠加同源（props.subtitle/subtitleSec）——
  // 绘制逻辑抽 utils/pipBurn（#33 保活会话在组件卸载后继续烧帧，口径共用）
  const { main, sec } = pipBurnTexts(__v2nCtx)
  if (main || sec) burnSubtitleBlock(ctx, w, h, main, sec)
}

export async function warmPipCarrier(__v2nCtx: VideoPaneCtx, ms = 3000): Promise<boolean> {
  const pv = __v2nCtx.pipVideoRef.value
  if (!pv) return false
  if (__v2nCtx.pipWarmed && __v2nCtx.pipStream && pv.srcObject === __v2nCtx.pipStream && pv.readyState >= 1) return true
  if (!__v2nCtx.pipCanvas || !__v2nCtx.pipStream) {
    __v2nCtx.pipCanvas = document.createElement('canvas')
    __v2nCtx.pipCanvas.width = 640
    __v2nCtx.pipCanvas.height = 360
    // 先 getContext 再 captureStream（实测反序偶发零帧）；预填底色保证首帧有像素
    const ctx0 = __v2nCtx.pipCanvas.getContext('2d')
    if (ctx0) {
      ctx0.fillStyle = '#000'
      ctx0.fillRect(0, 0, __v2nCtx.pipCanvas.width, __v2nCtx.pipCanvas.height)
    }
    __v2nCtx.pipStream = __v2nCtx.pipCanvas.captureStream(30)
  }
  if (pv.srcObject !== __v2nCtx.pipStream) pv.srcObject = __v2nCtx.pipStream
  __v2nCtx.paintPipFrame()
  pv.play().catch(() => {}) // muted 载体：播放才会产出帧/进入 have-metadata
  if (pv.readyState >= 1) {
    pv.pause()
    __v2nCtx.pipWarmed = true
    return true
  }
  const ok = await new Promise<boolean>((resolve) => {
    let done = false
    const fin = (v: boolean) => {
      if (done) return
      done = true
      resolve(v)
    }
    pv.addEventListener('loadedmetadata', () => fin(true), { once: true })
    setTimeout(() => fin(pv.readyState >= 1), ms)
  })
  if (ok) {
    pv.pause() // 定格预热帧；真正进 PiP 时再按主视频播放态联动
    __v2nCtx.pipWarmed = true
  }
  return ok
}

export function onAudioMeta(__v2nCtx: VideoPaneCtx) {
  const a = __v2nCtx.audioRef.value
  if (!a) return
  a.playbackRate = __v2nCtx.rate.value
  // 进度恢复对齐音轨：音轨元数据晚到且已被 alignTracks 追上时容差跳过，避免回拉
  if (__v2nCtx.restorePos != null) {
    if (Math.abs(a.currentTime - __v2nCtx.restorePos) > 0.5) a.currentTime = __v2nCtx.restorePos
    __v2nCtx.restorePos = null
  }
}

export function setRate(__v2nCtx: VideoPaneCtx, r: number) {
  __v2nCtx.rate.value = r
  __v2nCtx.rateOpen.value = false
}

export function cycleRate(__v2nCtx: VideoPaneCtx) {
  const list = [2, 1.5, 1.25, 1, 0.75, 0.5]
  __v2nCtx.setRate(list[(list.indexOf(__v2nCtx.rate.value) + 1) % list.length])
}

export function applyVolume(__v2nCtx: VideoPaneCtx) {
  const target = __v2nCtx.dual.value ? __v2nCtx.audioRef.value : __v2nCtx.videoRef.value
  if (!target) return
  const vol = __v2nCtx.muted.value ? 0 : __v2nCtx.volume.value
  target.volume = vol / 100
  if (!__v2nCtx.dual.value) (target as HTMLVideoElement).muted = __v2nCtx.muted.value
}

export function onMainVolChange(__v2nCtx: VideoPaneCtx) {
  const v = __v2nCtx.videoRef.value
  if (__v2nCtx.dual.value && v && !v.muted) v.muted = true
}

export function toggleMute(__v2nCtx: VideoPaneCtx) {
  if (__v2nCtx.muted.value || __v2nCtx.volume.value === 0) {
    __v2nCtx.muted.value = false
    if (!__v2nCtx.volume.value) __v2nCtx.volume.value = __v2nCtx.lastVol || 100
  } else {
    __v2nCtx.muted.value = true
  }
}

export function buildStreamUrl(__v2nCtx: VideoPaneCtx, h: number): string | null {
  return buildStreamUrlOf(__v2nCtx.props.streamVideoSrc, h)
}

export function switchQuality(__v2nCtx: VideoPaneCtx, h: number) {
  const url = __v2nCtx.buildStreamUrl(h)
  const v = __v2nCtx.videoRef.value
  if (!url || !v || url === __v2nCtx.streamSrc.value) return
  __v2nCtx.pendingSeek = __v2nCtx.currentTime() // 取有效进度：视频轨卡住/被挂起时以音频轨为准，恢复后不倒退
  __v2nCtx.pendingPlay = !v.paused
  __v2nCtx.suppressUntil = performance.now() + 2000
  __v2nCtx.pauseAll()
  __v2nCtx.buffering.value = true
  __v2nCtx.streamSrc.value = url
}

export function setQuality(__v2nCtx: VideoPaneCtx, pref: number) {
  __v2nCtx.qualityOpen.value = false
  if (pref === __v2nCtx.qualityPref.value) return
  __v2nCtx.qualityPref.value = pref
  if (pref === 0) __v2nCtx.autoH.value = autoHeight()
  __v2nCtx.switchQuality(pref === 0 ? __v2nCtx.autoH.value : pref === Q_ORIGINAL ? 0 : pref)
}

export function clearStallTimer(__v2nCtx: VideoPaneCtx) {
  window.clearTimeout(__v2nCtx.stallTimer)
  __v2nCtx.stallTimer = undefined
}

export function onVideoWaiting(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.buffering.value = true
  if (__v2nCtx.qualityPref.value !== 0 || !__v2nCtx.dual.value) return
  __v2nCtx.clearStallTimer()
  __v2nCtx.stallTimer = window.setTimeout(() => {
    __v2nCtx.stallTimer = undefined
    if (__v2nCtx.qualityPref.value !== 0) return
    const down: QualityTier = __v2nCtx.autoH.value === 1080 ? 720 : __v2nCtx.autoH.value === 720 ? 480 : 360
    if (down < __v2nCtx.autoH.value) {
      __v2nCtx.autoH.value = down
      __v2nCtx.switchQuality(down)
    }
  }, 6000)
}

export function onBufferDone(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.buffering.value = false
  __v2nCtx.mediaError.value = false // 数据成功到达=错误自愈（如网络恢复后重试成功）
  __v2nCtx.clearStallTimer()
}

export function pickSub(__v2nCtx: VideoPaneCtx, sel: 'off' | 'zh' | 'en' | 'auto') {
  if (sel === 'off' && subPrefs.dual) setVideoDual(false, __v2nCtx.props.videoLang ?? undefined)
  subPrefs.sel = sel
}

export function onDualToggle(__v2nCtx: VideoPaneCtx, ev: Event) {
  setVideoDual((ev.target as HTMLInputElement).checked, __v2nCtx.props.videoLang ?? undefined)
}

export function toggleCcSub(__v2nCtx: VideoPaneCtx) {
  // 用户手动动字幕开关：置 dualTouched（此后买家默认双语不再强开，见 subPrefs.applySessionDualDefault）
  subPrefs.dualTouched = true
  subPrefs.dualDefaultApplied = false
  if (subPrefs.sel === 'off') {
    // #38：sel 是目标档位（off/zh/en/auto），ja/ko 不落具体档 → auto（mainLang 回落视频语言显示原文）
    const vl = __v2nCtx.props.videoLang
    subPrefs.sel = vl === 'zh' || vl === 'en' ? vl : vl === 'ja' || vl === 'ko' ? 'auto' : 'en'
    if (subPrefs.dual) subPrefs.dual = false
  } else {
    subPrefs.sel = 'off'
  }
}

export function onSyncScrollToggle(__v2nCtx: VideoPaneCtx, ev: Event) {
  __v2nCtx.emit('update:syncScroll', (ev.target as HTMLInputElement).checked)
}

export function popToggle(__v2nCtx: VideoPaneCtx, n: PopName, e?: Event) {
  if (e && !e.isTrusted) return
  const now = performance.now()
  if (__v2nCtx.lastPopToggle.name === n && now - __v2nCtx.lastPopToggle.t < 350) return
  __v2nCtx.lastPopToggle = { name: n, t: now }
  const next = !__v2nCtx.popRefs[n].value
  __v2nCtx.closeAllPops()
  __v2nCtx.popRefs[n].value = next
  __v2nCtx.showControls() // 点开后重新计时，菜单打开期间 anyPopOpen 守卫阻止自动隐藏
}

export function closeAllPops(__v2nCtx: VideoPaneCtx, except?: PopName) {
  for (const k of Object.keys(__v2nCtx.popRefs) as PopName[]) {
    if (k !== except) __v2nCtx.popRefs[k].value = false
  }
}

export function onDocClick(__v2nCtx: VideoPaneCtx, e: MouseEvent) {
  const t = e.target
  if (!(t instanceof Element) || !t.closest('.pop-wrap')) __v2nCtx.closeAllPops()
}

export function onProgress(__v2nCtx: VideoPaneCtx) {
  const v = __v2nCtx.videoRef.value
  if (!v || !v.duration || !v.buffered.length) return
  __v2nCtx.bufferedPct.value = Math.min(100, (v.buffered.end(v.buffered.length - 1) / v.duration) * 100)
}

export function seekPos(__v2nCtx: VideoPaneCtx, e: MouseEvent): { t: number; x: number } {
  const el = __v2nCtx.seekWrapEl.value
  if (!el) return { t: 0, x: 0 }
  const r = el.getBoundingClientRect()
  const x = Math.min(Math.max(e.clientX - r.left, 0), r.width)
  return { t: (x / r.width) * __v2nCtx.total.value, x }
}

export function onSeekHover(__v2nCtx: VideoPaneCtx, e: MouseEvent) {
  const p = __v2nCtx.seekPos(e)
  __v2nCtx.hoverT.value = p.t
  __v2nCtx.hoverX.value = p.x
}

export function onSeekLeave(__v2nCtx: VideoPaneCtx) {
  if (!__v2nCtx.dragging.value) __v2nCtx.hoverT.value = null
}

export function startSeekDrag(__v2nCtx: VideoPaneCtx, e: PointerEvent) {
  const v = __v2nCtx.videoRef.value
  if (!v || !__v2nCtx.total.value) return
  const p = __v2nCtx.seekPos(e)
  __v2nCtx.dragT.value = p.t
  __v2nCtx.hoverT.value = p.t
  __v2nCtx.hoverX.value = p.x
  __v2nCtx.dragging.value = true
  __v2nCtx.dragWasPlaying = !v.paused
  __v2nCtx.pauseAll()
  const move = (ev: PointerEvent) => {
    const q = __v2nCtx.seekPos(ev)
    __v2nCtx.dragT.value = q.t
    __v2nCtx.hoverT.value = q.t
    __v2nCtx.hoverX.value = q.x
  }
  const up = () => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    __v2nCtx.dragging.value = false
    __v2nCtx.hoverT.value = null
    __v2nCtx.seekTo(__v2nCtx.dragT.value, __v2nCtx.dragWasPlaying)
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}

export function blockAutoResume(__v2nCtx: VideoPaneCtx, ms = 3000) {
  __v2nCtx.autoResumeBlockedUntil = performance.now() + ms
}

export function canAutoResume(__v2nCtx: VideoPaneCtx): boolean {
  return performance.now() >= __v2nCtx.autoResumeBlockedUntil
}

export function showControls(__v2nCtx: VideoPaneCtx) {
  __v2nCtx.controlsVisible.value = true
  __v2nCtx.armHide()
}

export function onPaneHover(__v2nCtx: VideoPaneCtx) {
  if (__v2nCtx.touchMode.value) return
  __v2nCtx.showControls()
}

export function onPaneLeave(__v2nCtx: VideoPaneCtx) {
  if (__v2nCtx.touchMode.value) return
  __v2nCtx.hideNow()
}

export function anyPopOpen(__v2nCtx: VideoPaneCtx): boolean {
  return __v2nCtx.rateOpen.value || __v2nCtx.volOpen.value || __v2nCtx.setOpen.value || __v2nCtx.qualityOpen.value || __v2nCtx.abMenuOpen.value || __v2nCtx.moreOpen.value || __v2nCtx.dragging.value
}

export function armHide(__v2nCtx: VideoPaneCtx) {
  window.clearTimeout(__v2nCtx.hideTimer)
  __v2nCtx.hideTimer = window.setTimeout(() => {
    if (__v2nCtx.anyPopOpen()) {
      __v2nCtx.armHide()
      return
    }
    __v2nCtx.controlsVisible.value = false
  }, __v2nCtx.touchMode.value ? 7000 : 2000)
}

export function hideNow(__v2nCtx: VideoPaneCtx, delay = 800) {
  window.clearTimeout(__v2nCtx.hideTimer)
  __v2nCtx.hideTimer = window.setTimeout(() => {
    if (__v2nCtx.anyPopOpen()) return
    __v2nCtx.controlsVisible.value = false
  }, delay)
}

export async function toggleFullscreen(__v2nCtx: VideoPaneCtx) {
  const el = __v2nCtx.paneEl.value
  if (!el) return
  try {
    if (document.fullscreenElement) await document.exitFullscreen()
    else await el.requestFullscreen()
  } catch {
    // 内嵌环境可能不支持全屏
  }
  __v2nCtx.showControls()
}

export async function requestElPip(__v2nCtx: VideoPaneCtx, el: HTMLVideoElement): Promise<void> {
  const wk = el as HTMLVideoElement & { webkitSetPresentationMode?: (m: string) => void }
  if (typeof wk.webkitSetPresentationMode === 'function') {
    wk.webkitSetPresentationMode('picture-in-picture')
    return
  }
  await el.requestPictureInPicture()
}

export function onWkPipMode(__v2nCtx: VideoPaneCtx, e: Event) {
  const el = e.target as HTMLVideoElement & { webkitPresentationMode?: string }
  if (el.webkitPresentationMode === 'picture-in-picture') __v2nCtx.pip.value = true
  else if (el === __v2nCtx.videoRef.value) __v2nCtx.pip.value = false
}

export async function togglePip(__v2nCtx: VideoPaneCtx) {
  // 已在画中画：关闭小窗（leavepictureinpicture 回调会停绘制、恢复主文档显示）
  if (__v2nCtx.pip.value) {
    try {
      if (document.pictureInPictureElement) await document.exitPictureInPicture()
      else __v2nCtx.videoRef.value?.webkitSetPresentationMode?.('inline')
    } catch {
      /* ignore */
    }
    __v2nCtx.stopCanvasPip(true) // 保留预热：再次点击小窗时无需重新等 metadata
    return
  }
  stopPipKeepalive() // #33 保活会话仍在时先收口（挂载接管已关，防御性兜底防双烧帧/双声）
  await __v2nCtx.openCanvasPip()
}

function pipPrepareCarrier(pv: HTMLVideoElement, __v2nCtx: VideoPaneCtx) {
  // 让载体有实时帧（预热阶段是暂停定格帧，小窗里必须是动态画面）
  __v2nCtx.drawPipFrame()
  __v2nCtx.pipMirrorQuiet()
  pv.play().catch(() => {})
  if (!__v2nCtx.isPlaying.value) {
    __v2nCtx.pipMirrorQuiet()
    pv.pause() // 主视频本就暂停：载体定格当前帧，PiP 的 ⏯ 按钮直接显示播放态
  }
}

async function pipRequestCanvas(pv: HTMLVideoElement, __v2nCtx: VideoPaneCtx): Promise<void> {
  pipPrepareCarrier(pv, __v2nCtx)
  // 载体已预热到 readyState≥1 且流持续供帧：此处不再有 await，请求全程在手势窗口内
  await __v2nCtx.requestElPip(pv)
  markPipSource(__v2nCtx.props.taskId ?? null) // 记录来源：切走标签页再回来时自动落回本播放器
  __v2nCtx.pip.value = true // PiP 已建立，此时再把状态同步给父组件（父组件收槽位 → 界面切换为「小窗中」）
}

async function pipRetryAfterWarm(pv: HTMLVideoElement, __v2nCtx: VideoPaneCtx): Promise<boolean> {
  try {
    const ok2 = await __v2nCtx.warmPipCarrier(1500)
    if (!ok2) return false
    await pipRequestCanvas(pv, __v2nCtx)
    return true
  } catch {
    return false /* 落到下方失败收口 */
  }
}

async function pipFallbackElement(v: HTMLVideoElement, __v2nCtx: VideoPaneCtx): Promise<boolean> {
  // canvas 方案失败（极老环境）→ 回退元素级 PiP（仅画面）。
  // 双流不回退（2026-11-13 重音修复）：主 video 是代理流，进系统小窗后控件/iOS 可能解除
  // muted——muxed 直链平台会与本地音轨双声；宁可不开小窗也不引入重音风险
  if (__v2nCtx.dual.value) return false
  try {
    if (document.pictureInPictureElement) await document.exitPictureInPicture()
    else await __v2nCtx.requestElPip(v)
    markPipSource(__v2nCtx.props.taskId ?? null)
    __v2nCtx.pip.value = true
    return true
  } catch {
    return false // 内嵌环境可能不支持画中画
  }
}

function notifyPipFailure(name: string) {
  // 失败分类提示（原来一律静默，用户只看到「点了没反应」）
  if (name === 'NotAllowedError') ElMessage.warning(tr('player.cded0e77'))
  else if (name === 'NotSupportedError') ElMessage.error(tr('player.bfc4a12c'))
}

export async function openCanvasPip(__v2nCtx: VideoPaneCtx): Promise<boolean> {
  const v = __v2nCtx.videoRef.value
  const pv = __v2nCtx.pipVideoRef.value
  if (!v || !pv) return false
  try {
    if (!__v2nCtx.pipWarmed) {
      // 预热没赶上（挂载就点/预热失败）：现场补一次，最长 300ms
      const ok = await __v2nCtx.warmPipCarrier(300)
      if (!ok) {
        ElMessage.warning(tr('player.0f916721'))
        return false
      }
    }
    await pipRequestCanvas(pv, __v2nCtx)
    return true
  } catch (err) {
    const name = (err as { name?: string })?.name ?? ''
    // 兜底重试：极慢机器上首个流帧也可能撞上「metadata 尚未加载」（InvalidStateError）。
    // 此时手势窗口通常仍有效——等 metadata 就绪后重试一次，而不是直接把失败抛给用户。
    if (name === 'InvalidStateError' && !__v2nCtx.pipWarmed) {
      if (await pipRetryAfterWarm(pv, __v2nCtx)) return true
    }
    __v2nCtx.stopCanvasPip()
    notifyPipFailure(name)
    return pipFallbackElement(v, __v2nCtx)
  }
}

export function handoffKeepalive(__v2nCtx: VideoPaneCtx, autoRequest = false) {
  const v = __v2nCtx.videoRef.value
  const pv = __v2nCtx.pipVideoRef.value
  if (!v || !pv || !__v2nCtx.pip.value) {
    __v2nCtx.stopCanvasPip()
    return
  }
  const common = {
    taskId: __v2nCtx.props.taskId ?? 0,
    source: v,
    audio: __v2nCtx.dual.value ? __v2nCtx.audioRef.value ?? null : null,
    maxH: __v2nCtx.PIP_MAX_H,
    subs: __v2nCtx.pipSubsProvider ? __v2nCtx.pipSubsProvider() : null,
  }
  if (__v2nCtx.pipCanvas && __v2nCtx.pipStream) {
    // canvas 烧字幕路径（含「离开自动开启」：流已建但 PiP 未授，容器落位后由会话补发请求）
    if (__v2nCtx.pipRafId) {
      cancelAnimationFrame(__v2nCtx.pipRafId)
      __v2nCtx.pipRafId = 0
    }
    startPipKeepalive({ ...common, carrier: pv, canvas: __v2nCtx.pipCanvas, stream: __v2nCtx.pipStream }, { requestGrant: autoRequest })
    __v2nCtx.pipCanvas = null
    __v2nCtx.pipStream = null
  } else {
    // 元素级回退（主 video 本体在小窗）：载体=来源本体，无烧帧循环
    startPipKeepalive({ ...common, carrier: v, canvas: null, stream: null })
  }
  __v2nCtx.pip.value = false // 组件状态复位（emit 对已卸载父级无害）；媒体不停——保活侧持有引用
  __v2nCtx.keepaliveHandedOff = true // 供卸载钩子判定：媒体元素已移交保活，不能再释放 src
}

export function onSubPointerDown(__v2nCtx: VideoPaneCtx, e: PointerEvent) {
  const el = __v2nCtx.overlayEl.value
  const pane = __v2nCtx.paneEl.value
  if (!el || !pane || e.button !== 0) return
  const paneRect = pane.getBoundingClientRect()
  const rect = el.getBoundingClientRect()
  __v2nCtx.subDrag = {
    startX: e.clientX,
    startY: e.clientY,
    startBottomPx: paneRect.bottom - rect.bottom,
    startDxPx: rect.left + rect.width / 2 - (paneRect.left + paneRect.width / 2),
    moved: false,
  }
  // 此处不立即 setPointerCapture：捕获会把后续 pointerup/click 重定向到气泡根节点，
  // 单词的 click 永远触发不了 → 点词查词失效；等拖动真正开始（位移过阈值）再捕获
}
