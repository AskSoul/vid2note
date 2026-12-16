import { burnSubtitleBlock } from '@/utils/pipBurn'
import type { InjectionKey } from 'vue'

/**
 * #33 画中画保活会话（2026-11-23 用户需求「画中画常驻」+「离开自动开启」双开关）：
 * 常驻开启时 VideoPane 卸载不再关 PiP——把烧帧画布/媒体流/载体与媒体元素引用移交给本模块（脱离 DOM
 * +引用保活，实测 Edge：载体脱离 DOM 不退窗且 captureStream 帧率正常推进），PiP 小窗与播放继续。
 *
 * 会话自持数据源：烧帧从 source（脱离 DOM 仍继续播放的主视频）取帧，字幕按快照 cue 表 + currentTime
 * 自查（组件卸载后 props 已死，必须换保活侧数据源）；⏯ 由 PiP 系统控件作用于 source 本体（元素级回退路径）
 * 或忽略（canvas 路径小窗无声，声音仍由脱离 DOM 的主视频/音轨继续）。
 *
 * 收口：用户点 PiP 窗关闭钮（leavepictureinpicture，保活侧自挂监听——组件卸载已摘模板监听）/换另一视频
 * 挂载（防两路叠加）/同任务返回页面接管，三处都走 cleanupSession：进度按 v2n-play-pos 口径落盘后续播。
 */
export interface PipSubCue {
  start: number
  end: number
  main: string
  sec: string
}
export interface PipSubsSnapshot {
  subOn: boolean
  cues: PipSubCue[]
}
export interface PipKeepaliveHandoff {
  taskId: number
  /** PiP 载体（canvas 流路径=组件烧帧载体 video；元素级回退路径=主 video 本体） */
  carrier: HTMLVideoElement
  /** 烧帧画布（元素级回退路径=null：小窗由载体自身渲染，无需烧帧循环） */
  canvas: HTMLCanvasElement | null
  stream: MediaStream | null
  /** 帧与声音来源（主视频，脱离 DOM 后继续播放） */
  source: HTMLVideoElement
  /** 双流任务的本地音轨（脱离 DOM 后继续播放） */
  audio: HTMLAudioElement | null
  subs: PipSubsSnapshot | null
  maxH: number
}

/** Player 提供的字幕快照构建器（卸载移交时按当前语言配置逐 cue 取文本） */
export const PIP_SUBS_PROVIDER: InjectionKey<() => PipSubsSnapshot | null> = Symbol('pipSubsProvider')

interface Session extends PipKeepaliveHandoff {
  rafId: number
  resumePlaying: boolean
}

let session: Session | null = null
let container: HTMLDivElement | null = null

/** 文档内隐藏容器：媒体元素保活必须留在 DOM 里（实测脱离 DOM 会被 Chrome 立即暂停——视频/音频
 *  currentTime 全冻结），offscreen 1px 容器不占布局不挡交互 */
function ensureContainer(): HTMLDivElement {
  if (!container || !container.isConnected) {
    container = document.createElement('div')
    container.id = 'v2n-pip-keepalive'
    container.style.cssText = 'position:fixed;left:-9999px;top:0;width:2px;height:2px;overflow:hidden;opacity:0;pointer-events:none'
    document.body.appendChild(container)
  }
  return container
}

/** 二分找当前 cue（cue 表按 start 升序、区间不重叠口径；交叠/空洞容忍：找不到=不烧字幕） */
function findCue(cues: PipSubCue[], t: number): PipSubCue | null {
  let lo = 0
  let hi = cues.length - 1
  while (lo <= hi) {
    const mid = (lo + hi) >> 1
    const c = cues[mid]
    if (t < c.start) hi = mid - 1
    else if (t > c.end) lo = mid + 1
    else return c
  }
  return null
}

/** 保活结束落盘进度（与 VideoPane.savePos 同键同格式）：关窗/回页面后从大窗续播 */
function saveProgress(s: Session) {
  const t = s.source.currentTime
  const d = s.source.duration || 0
  if (!d || t < 0.5 || t >= d - 0.5) return
  try {
    localStorage.setItem(`v2n-play-pos-${s.taskId}`, JSON.stringify({ t, d, at: Date.now() }))
  } catch {
    /* ignore */
  }
}

function cleanupSession() {
  const s = session
  if (!s) return
  session = null
  saveProgress(s)
  if (s.rafId) cancelAnimationFrame(s.rafId)
  s.carrier.removeEventListener('leavepictureinpicture', onCarrierLeave)
  if (document.pictureInPictureElement) document.exitPictureInPicture().catch(() => {})
  if (s.canvas && s.stream) {
    s.stream.getTracks().forEach((t) => t.stop())
    try {
      s.carrier.srcObject = null
    } catch {
      /* ignore */
    }
  }
  s.source.pause()
  s.audio?.pause()
  // 从保活容器移除（元素引用由调用方持有至 GC；容器留待下次复用）
  try {
    s.carrier.remove()
    s.source.remove()
    s.audio?.remove()
  } catch {
    /* ignore */
  }
}

function onCarrierLeave() {
  cleanupSession() // 用户点 PiP 窗关闭钮：收口（进度落盘+媒体暂停）
}

function keepDraw() {
  const s = session
  if (!s || !s.canvas) return
  const canvas = s.canvas
  const v = s.source
  let w = v.videoWidth || 640
  let h = v.videoHeight || 360
  if (h > s.maxH) {
    w = Math.round((w * s.maxH) / h)
    h = s.maxH
  }
  if (canvas.width !== w || canvas.height !== h) {
    canvas.width = w
    canvas.height = h
  }
  const ctx = canvas.getContext('2d')
  if (ctx) {
    ctx.drawImage(v, 0, 0, w, h)
    if (s.subs?.subOn && s.subs.cues.length) {
      const c = findCue(s.subs.cues, v.currentTime)
      if (c && (c.main || c.sec)) burnSubtitleBlock(ctx, w, h, c.main, c.sec)
    }
  }
  s.rafId = requestAnimationFrame(keepDraw)
}

export function pipKeepaliveTaskId(): number | null {
  return session ? session.taskId : null
}

/** 画中画当前是否在跑（含保活会话与普通元素级 PiP）：供「返回标签页自动回播放器」判定 */
export function isPipActive(): boolean {
  return !!session || !!document.pictureInPictureElement
}

/** 运行中 PiP 所属任务（保活会话取 session；普通 PiP 由调用方传 taskId 兜底） */
export function pipActiveTaskId(): number | null {
  return session ? session.taskId : null
}

/* ---------- 「画中画来源任务」记录（2026-12-05 用户需求：PiP 时返回标签页自动回播放器） ----------
 * 场景：用户在播放器开小窗 → 切去别的标签页/应用 → 切回来。若小窗还在，人回来就是要继续在播放器里看，
 * 应直接落到那段视频的播放器页。
 * 为什么不能只看保活会话：保活只在「画中画常驻」开启时跨页存活，默认关；而「切走标签页」本身
 * 不卸载组件（页面还在，PiP 与组件状态都活着），这种情况也必须能回。故独立记录「哪个任务开着 PiP」，
 * 组件卸载/PiP 关闭时清除。 */
let pipSourceTaskId: number | null = null
/** 标记「该任务当前有 PiP」（PiP 建立成功时调用） */
export function markPipSource(taskId: number | null) {
  pipSourceTaskId = taskId ?? null
}
/** 清除来源标记（PiP 关闭/组件卸载且未保活时调用） */
export function clearPipSource(taskId?: number | null) {
  if (taskId == null || pipSourceTaskId === taskId) pipSourceTaskId = null
}
/** 当前存在 PiP 的任务 id（优先取实时 PiP 元素 / 保活会话，其次取来源标记） */
export function currentPipTaskId(): number | null {
  if (session) return session.taskId
  if (document.pictureInPictureElement && pipSourceTaskId != null) return pipSourceTaskId
  return null
}

/** 常驻移交：接管组件的画布/流/载体与媒体元素。调用方（VideoPane 卸载钩子）先取消自己的烧帧循环。
 *  opts.requestGrant=true（#33 离开自动开启）：媒体落位容器后补发 PiP 请求（卸载前发会被拒——
 *  元素随即脱离文档；容器内元素在文档中且路由点击手势窗仍存活），失败=静默不开照常离开 */
export function startPipKeepalive(h: PipKeepaliveHandoff, opts: { requestGrant?: boolean } = {}): void {
  if (session) cleanupSession()
  const resumePlaying = !h.source.paused && !h.source.ended
  session = { ...h, rafId: 0, resumePlaying }
  h.carrier.addEventListener('leavepictureinpicture', onCarrierLeave)
  if (h.canvas) session.rafId = requestAnimationFrame(keepDraw)
  // Vue 卸载会在当前 flush（微任务）里同步移除元素（实测脱离 DOM 即暂停）——排宏任务在其后把媒体
  // 搬进文档内隐藏容器并续播：PiP 小窗与「边走边看/听」由此继续
  setTimeout(() => {
    const s = session
    if (!s) return
    const box = ensureContainer()
    try {
      box.appendChild(s.carrier)
      box.appendChild(s.source)
      if (s.audio) box.appendChild(s.audio)
    } catch {
      /* ignore */
    }
    if (s.resumePlaying) {
      s.source.play().catch(() => {})
      s.audio?.play().catch(() => {})
    }
    if (opts.requestGrant && !document.pictureInPictureElement) {
      // 等载体元数据就绪再请求（流刚挂载可能还没有首帧元数据，提前发会被拒；800ms 兜底）
      const grant = () => {
        const cur = session
        if (!cur || cur !== s) return
        s.carrier.requestPictureInPicture().catch(() => cleanupSession()) // 手势过期/环境不支持=静默不开
      }
      if (s.carrier.readyState >= 1) grant()
      else {
        const to = setTimeout(grant, 800)
        s.carrier.addEventListener('loadedmetadata', () => { clearTimeout(to); grant() }, { once: true })
      }
    }
  }, 0)
}

/** 关闭会话（换视频/组件接管走 takeOverOnMount，这里供显式收口） */
export function stopPipKeepalive(): void {
  cleanupSession()
}

/** 组件挂载时判定：异任务=自动关（防两路叠加，进另一个视频自动关语义）；同任务=抓进度快照后关闭
 *  （进度已落盘，页面媒体按既有恢复流程续播）。返回同任务快照（null=无会话/异任务已关） */
export function takeOverOnMount(taskId: number): { time: number; playing: boolean } | null {
  if (!session) return null
  if (session.taskId !== taskId) {
    cleanupSession()
    return null
  }
  const snap = { time: session.source.currentTime, playing: !session.source.paused && !session.source.ended }
  cleanupSession()
  return snap
}
