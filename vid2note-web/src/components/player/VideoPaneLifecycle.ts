import { nextTick } from 'vue'
import { markPipSource } from '@/composables/pipKeepalive'
import type { VideoPaneCtx } from './VideoPaneTypes'

/**
 * VideoPane 卸载收口（T6 从单文件拆出，行为不变）：
 * - 清理全局监听/定时器/ResizeObserver 与进度落盘
 * - #33 画中画常驻/离开自动开启：卸载时按场景停流或移交保活会话
 * - #69 内存专项：未移交保活时下一拍释放媒体元素解码器与缓冲
 */
function ensurePipCanvas(ctx: VideoPaneCtx) {
  ctx.pipCanvas = document.createElement('canvas')
  ctx.pipCanvas.width = 640
  ctx.pipCanvas.height = 360
  const ctx0 = ctx.pipCanvas.getContext('2d')
  if (ctx0) {
    ctx0.fillStyle = '#000'
    ctx0.fillRect(0, 0, ctx.pipCanvas.width, ctx.pipCanvas.height)
  }
  ctx.pipStream = ctx.pipCanvas.captureStream(30)
}

function autoOpenPipOnLeave(ctx: VideoPaneCtx) {
  const pv = ctx.pipVideoRef.value
  if (!pv) {
    ctx.stopCanvasPip()
    return
  }
  // 优先复用预热好的画布/流（未预热时才现场建）
  if (!ctx.pipCanvas || !ctx.pipStream) ensurePipCanvas(ctx)
  if (pv.srcObject !== ctx.pipStream) pv.srcObject = ctx.pipStream
  ctx.pip.value = true
  markPipSource(ctx.props.taskId ?? null) // 保活交接前登记来源：返回标签页时回到本播放器
  ctx.drawPipFrame()
  pv.play().catch(() => {})
  ctx.handoffKeepalive(true)
}

function cleanupPipOnUnmount(ctx: VideoPaneCtx) {
  // ① 常驻+PiP 开：移交保活会话（烧帧/流/媒体元素引用保活，小窗与播放继续，用户关窗自收口）
  if (ctx.isWkPipEnv) {
    ctx.stopCanvasPip()
    return
  }
  if (ctx.pip.value && ctx.pipStay.value) {
    ctx.handoffKeepalive()
    return
  }
  if (!ctx.pip.value && ctx.pipStay.value && ctx.pipAutoLeave.value && ctx.props.src) {
    // ② 离开自动开启：canvas 流在卸载前同步建好并移交（容器保活媒体），PiP 请求由会话在容器落位后
    // 补发（卸载前发会被拒——元素随即脱离文档；手势取路由点击窗口，过期被拒=静默不开照常离开）
    autoOpenPipOnLeave(ctx)
    return
  }
  ctx.stopCanvasPip() // ③ iPhone webkit 通道等其余场景：卸载即关，避免残留冻结流
}

function releaseMediaElements(ctx: VideoPaneCtx) {
  // 前提：不能与 PiP 保活冲突——保活会话要继续用这些元素播放（元素已移入保活容器），
  // 释放会打断小窗播放，故仅在「未发生保活交接」时释放。
  if (ctx.keepaliveHandedOff) return
  const vEl = ctx.videoRef.value
  const aEl = ctx.audioRef.value
  nextTick(() => {
    for (const el of [vEl, aEl]) {
      if (!el) continue
      try {
        el.pause()
        el.removeAttribute('src')
        el.load() // 重置媒体元素：释放解码器与缓冲区
      } catch {
        /* 元素已销毁等异常忽略 */
      }
    }
  })
}

export function unmountCleanup(ctx: VideoPaneCtx) {
  ctx.onPageHide() // 路由离开（组件卸载不触发 pagehide）：进度落盘
  document.removeEventListener('click', ctx.onDocClick)
  window.removeEventListener('keydown', ctx.onKeydown)
  window.removeEventListener('pagehide', ctx.onPageHide)
  document.removeEventListener('fullscreenchange', ctx.onFsChange)
  ctx.paneRo?.disconnect()
  window.clearTimeout(ctx.hideTimer)
  ctx.clearStallTimer()
  cleanupPipOnUnmount(ctx)
  releaseMediaElements(ctx)
}
