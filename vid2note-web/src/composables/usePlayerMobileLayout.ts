import { computed, onBeforeUnmount, ref, watch, type ComputedRef, type Ref } from 'vue'
import { isLandscapeLow, isLandscapePhone, isNarrow } from '@/composables/useDevice'
import type { PanelKey, SlotKey } from '@/composables/playerTypes'
import { t as tr } from '@/i18n'

export interface PlayerMobileLayoutCtx {
  wideMode: Ref<boolean>
  slots: Ref<Record<SlotKey, PanelKey>>
  panelLabels: Record<PanelKey, string>
  viewportH: Ref<number>
  layoutVars: ComputedRef<Record<string, string>>
  backToWorkbench: () => void
}

/**
 * 播放器手机端布局与 sheet 交互（2026-12-25 从 Player.vue 拆出）：
 * 竖屏板块左右滑切换、竖屏全屏 video-full、视频高度拖动/双击隐藏/显示视频、上滑还原、
 * PiP 收起视频槽（layoutStyle 与桌面布局变量叠加）。
 */
export function usePlayerMobileLayout(ctx: PlayerMobileLayoutCtx) {
  const { wideMode, slots, panelLabels, viewportH, layoutVars, backToWorkbench } = ctx

  /* ---------- 手机端（≤768 纵向）总结/导图与文稿左右滑切换：每屏只显示一个板块 ---------- */
  const mSwipeEl = ref<HTMLElement>()
  const mSlide = ref(0) // 0/1 = 轨道两屏（0=文稿「字幕」在左为默认页，1=总结/导图在右）
  /** sheet 头页签文案：slide0=下排槽位（默认文稿→「字幕」）、slide1=右列槽位（默认总结） */
  function mTabLabel(i: number): string {
    const panel: PanelKey = i === 0 ? slots.value.bottom : slots.value.right
    if (panel === 'transcript') return tr('ui.e86c4f41')
    if (panel === 'summary') return tr('ui.b7293316')
    return panelLabels[panel]
  }
  let mTouch: { x: number; y: number; base: number; horiz: boolean } | null = null
  const MSWIPE_SKIP = '.mindmap-pane, .mm-svg, input, textarea, .el-switch, .el-slider, .el-select, .el-radio-group, button, a, .splitter'
  function setMSlide(i: number, smooth = true) {
    mSlide.value = Math.max(0, Math.min(1, i))
    const el = mSwipeEl.value
    if (!el) return
    el.scrollTo({ left: mSlide.value * el.clientWidth, behavior: smooth ? 'smooth' : 'auto' })
  }
  function onMSwipeStart(e: TouchEvent) {
    // 竖屏窄屏 + 触屏横屏（手机/平板，isLandscapePhone）都启用板块滑动；宽屏模式是三区纵向整页滚动形态，不启用
    if (wideMode.value) return
    if (!isNarrow.value && !isLandscapeLow.value && !isLandscapePhone.value) return
    const t = e.touches[0]
    if (!t) return
    if ((t.target as Element | null)?.closest?.(MSWIPE_SKIP)) return
    mTouch = { x: t.clientX, y: t.clientY, base: mSwipeEl.value?.scrollLeft ?? 0, horiz: false }
  }
  function onMSwipeMove(e: TouchEvent) {
    if (!mTouch) return
    const t = e.touches[0]
    if (!t) return
    const dx = t.clientX - mTouch.x
    const dy = t.clientY - mTouch.y
    if (!mTouch.horiz) {
      if (Math.abs(dx) < 10 && Math.abs(dy) < 10) return
      if (Math.abs(dx) <= Math.abs(dy) * 1.2) {
        // 垂直意图=本手势永久交还面板内滚（mTouch 置 null）
        mTouch = null
        return
      }
      mTouch.horiz = true
    }
    const el = mSwipeEl.value
    if (!el) return
    el.scrollLeft = Math.max(0, Math.min(el.clientWidth, mTouch.base - dx)) // 边界钳制=天然阻尼
    if (e.cancelable) e.preventDefault()
  }
  function onMSwipeEnd() {
    const el = mSwipeEl.value
    if (mTouch?.horiz && el) setMSlide(el.scrollLeft > el.clientWidth / 2 ? 1 : 0)
    mTouch = null
  }
  /** 竖屏↔横屏切换：clientWidth 变了，按当前板块号重设 scrollLeft（无动画），否则转屏后轨道停在旧像素偏移上 */
  watch([isNarrow, isLandscapeLow, isLandscapePhone], () => setMSlide(mSlide.value, false))

  /* ---------- 手机端竖屏全屏（video-full）：B站 App 式 sheet 交互 ----------
   * videoFull=true：视频容器 100dvh 黑底全屏、sheet 收起；手机竖屏 sheet 头把手杆支持上下拖动调高度、
   * 单击切换提示、双击隐藏视频（顶部出现「显示视频」条）；全屏态上滑/点 overlay ⌄ 还原。
   * 横屏触屏：保留旧「sheet 头下拖 80px 进全屏」手势（两列布局下视频高度不可调）。 */
  const videoFull = ref(false)
  /** 本次全屏是否由横屏自动触发（转回竖屏时只还原自动进入的，用户手动进入的保持） */
  const vfAuto = ref(false)
  /** 触屏横屏旧手势拖动中：视频容器跟手增量 px（dragstart 时原始高度记入 vfBaseH） */
  const vfDrag = ref(0)
  const vfDragging = ref(false)
  const panelVideoEl = ref<HTMLElement>()
  let vfBaseH = 0
  const VF_THRESHOLD = 80

  /* 手机竖屏视频高度调整 / 双击隐藏 / 显示视频：高度只存在内存，渲染层按视口重新钳制 */
  const mobilePortrait = computed(() => isNarrow.value && !isLandscapeLow.value)
  const videoHidden = ref(false)
  /** 用户拖出的视频槽高度 px（null=默认按视频比例自适应 + 46dvh 上限） */
  const videoCustomH = ref<number | null>(null)
  /** 开始调矮前的初始（默认）视频高度 px：往下拖可回弹增高，但不能超过这个初始位置 */
  const videoDefaultH = ref<number | null>(null)
  /** 竖屏拖动中的实时高度 px */
  const videoDragH = ref<number | null>(null)
  /** 单击把手杆切换提示文案（默认只显示一条杆；再次单击隐藏）：延迟 360ms 避开双击手势窗口 */
  const videoHintVisible = ref(false)
  let hintToggleTimer: number | undefined
  const HINT_TOGGLE_DELAY = 360
  function clearHintToggle() {
    window.clearTimeout(hintToggleTimer)
    hintToggleTimer = undefined
  }
  function scheduleHintToggle() {
    clearHintToggle()
    hintToggleTimer = window.setTimeout(() => {
      hintToggleTimer = undefined
      videoHintVisible.value = !videoHintVisible.value
    }, HINT_TOGGLE_DELAY)
  }
  function hideVideoHint() {
    clearHintToggle()
    videoHintVisible.value = false
  }
  function videoMinH(): number {
    return Math.max(96, Math.round(viewportH.value * 0.14))
  }
  function videoMaxH(): number {
    return Math.max(videoMinH() + 40, viewportH.value - 44) // 留出 sheet 头（页签行）可点
  }
  function videoRenderH(h: number): number {
    return Math.min(Math.max(h, videoMinH()), videoMaxH())
  }
  const mobileVideoHidden = computed(() => mobilePortrait.value && !wideMode.value && videoHidden.value)
  const mobileVideoResized = computed(
    () =>
      mobilePortrait.value &&
      !wideMode.value &&
      !videoFull.value &&
      !videoHidden.value &&
      (vfDragging.value || videoCustomH.value != null),
  )

  function enterVideoFull(byLand = false) {
    vfAuto.value = byLand
    videoFull.value = true
    vfDrag.value = 0
    vfDragging.value = false
    videoDragH.value = null
  }
  function exitVideoFull() {
    if (!videoFull.value) return
    videoFull.value = false
    vfAuto.value = false
    vfDrag.value = 0
    vfDragging.value = false
    videoDragH.value = null
    clearInlineVfH()
  }
  /** overlay ⌄：全屏态=收起还原，普通态=返回上一页 */
  function onVcBack() {
    if (videoFull.value) exitVideoFull()
    else backToWorkbench()
  }
  function clearInlineVfH() {
    const el = panelVideoEl.value
    if (el) el.style.height = ''
  }
  /* 横屏不再自动进 video-full（手机横屏一律左视频右板块两列布局；全屏由用户 ⛶ 或 sheet 下拖手势主动触发） */
  watch(isLandscapePhone, () => setMSlide(mSlide.value, false))

  /* sheet 头手势（touch 流兜底：Android 系统长按会 pointercancel 指针流） */
  let vfTouch: {
    y0: number
    x0: number
    t0: number
    baseH: number
    wasCustom: boolean
    maxH: number
    mode: 'pending' | 'resize' | 'land'
  } | null = null
  let lastVideoTapAt = 0
  function vfGestureActive(): boolean {
    return !videoFull.value && !wideMode.value && !videoHidden.value && !pipOn.value
  }
  function onVfDragStart(e: TouchEvent) {
    if (!vfGestureActive()) return
    if (!mobilePortrait.value && !isLandscapePhone.value) return
    if ((e.target as Element | null)?.closest?.('.el-dropdown, button, a, input')) return
    const t = e.touches[0]
    if (!t) return
    vfTouch = {
      y0: t.clientY,
      x0: t.clientX,
      t0: performance.now(),
      baseH: panelVideoEl.value?.offsetHeight ?? 0,
      wasCustom: videoCustomH.value != null,
      maxH: 0,
      mode: 'pending',
    }
  }
  function onVfDragMove(e: TouchEvent) {
    if (!vfTouch) return
    const t = e.touches[0]
    if (!t) return
    const dx = t.clientX - vfTouch.x0
    const dy = t.clientY - vfTouch.y0
    if (vfTouch.mode === 'pending') {
      if (Math.abs(dx) < 10 && Math.abs(dy) < 10) return
      if (Math.abs(dx) > Math.abs(dy) * 1.2) {
        vfTouch = null // 横向意图=本手势不作数
        return
      }
      if (mobilePortrait.value) {
        // 初始（默认）高度时往下拖=试图超过初始位置 → 忽略；已调矮时往下拖=回弹增高，但封顶初始高度
        if (!vfTouch.wasCustom) {
          if (dy >= 0) {
            vfTouch = null
            return
          }
          videoDefaultH.value = vfTouch.baseH
          vfTouch.maxH = vfTouch.baseH
        } else {
          vfTouch.maxH = videoDefaultH.value ?? vfTouch.baseH
        }
        vfTouch.mode = 'resize'
        vfDragging.value = true
        vfBaseH = vfTouch.baseH
        hideVideoHint()
      } else if (dy > 0) {
        vfTouch.mode = 'land'
        vfDragging.value = true
        vfBaseH = vfTouch.baseH
      } else {
        vfTouch = null // 横屏旧手势只认向下
        return
      }
    }
    if (vfTouch.mode === 'resize') {
      // 高度范围 [最小高度, 初始位置]：往上拖调矮，往下拖回弹但不越过初始高度
      videoDragH.value = Math.min(Math.max(vfTouch.baseH + dy, videoMinH()), vfTouch.maxH)
    } else if (vfTouch.mode === 'land') {
      vfDrag.value = Math.min(Math.max(dy, 0), window.innerHeight)
    }
    if (e.cancelable) e.preventDefault()
  }
  function onVfDragEnd(e?: TouchEvent) {
    const st = vfTouch
    vfTouch = null
    if (!st) return
    if (st.mode === 'resize') {
      const h = videoDragH.value ?? st.baseH
      vfDragging.value = false
      videoDragH.value = null
      const settled = videoRenderH(h)
      const defaultH = videoDefaultH.value ?? st.baseH
      // 松手回到初始位置附近（±12px）→ 恢复自适应并清掉初始高度记录
      if (Math.abs(settled - defaultH) < 12) {
        videoCustomH.value = null
        videoDefaultH.value = null
      } else {
        videoCustomH.value = settled
      }
      return
    }
    if (st.mode === 'land') {
      if (vfDrag.value >= VF_THRESHOLD) enterVideoFull(false)
      else {
        vfDrag.value = 0
        vfDragging.value = false
        clearInlineVfH()
      }
      return
    }
    // 未移动的短按：手机竖屏下单击把手杆 = 切换提示；350ms 内双击 = 隐藏视频（不触发提示）
    if (mobilePortrait.value && e?.type === 'touchend') {
      const t = e.changedTouches?.[0]
      const dur = performance.now() - st.t0
      if (t && dur < 350 && Math.hypot(t.clientX - st.x0, t.clientY - st.y0) < 10) {
        const now = performance.now()
        if (now - lastVideoTapAt < 350) {
          lastVideoTapAt = 0
          hideVideo() // 内部 hideVideoHint 会清掉第一次单击排队的提示切换定时器 → 双击不闪提示
        } else {
          lastVideoTapAt = now
          scheduleHintToggle()
        }
      }
    }
  }
  function hideVideo() {
    if (!mobilePortrait.value || videoFull.value || wideMode.value) return
    hideVideoHint()
    videoHidden.value = true
    vfDragging.value = false
    videoDragH.value = null
    vfDrag.value = 0
  }
  function showVideo() {
    hideVideoHint()
    videoHidden.value = false
  }
  /** 桌面窄窗（鼠标）：单击把手杆切换提示、双击隐藏视频（触屏走上面的 touch 判定） */
  function onVideoHandleClick() {
    if (!mobilePortrait.value || !vfGestureActive()) return
    scheduleHintToggle()
  }
  function onVideoHandleDblClick() {
    clearHintToggle()
    if (!mobilePortrait.value || !vfGestureActive()) return
    hideVideo()
  }
  /* 离开手机竖屏布局 / 进宽屏：隐藏态、自定义高度与拖动临时态一并复位 */
  watch([mobilePortrait, wideMode], ([mp, wide]) => {
    if (!mp || wide) {
      hideVideoHint()
      videoHidden.value = false
      videoCustomH.value = null
      videoDefaultH.value = null
      vfDragging.value = false
      videoDragH.value = null
      vfDrag.value = 0
      vfTouch = null
    }
  })

  /* 拖动中/自定义高度：视频槽跟手高度；videoFull 态由 CSS 100dvh 接管 */
  const vfPaneStyle = computed(() => {
    if (mobilePortrait.value && !wideMode.value && !videoFull.value && !videoHidden.value) {
      if (vfDragging.value && videoDragH.value != null) return { height: `${videoDragH.value}px` }
      if (videoCustomH.value != null) return { height: `${videoRenderH(videoCustomH.value)}px` }
      return undefined
    }
    // 触屏横屏旧手势（sheet 头下拖进全屏）：拖动中槽位跟手增高
    if (vfDragging.value && vfDrag.value > 0) {
      return { height: `${vfBaseH + vfDrag.value}px` }
    }
    return undefined
  })
  /* 全屏态上滑还原：视频容器 touch 手势（跳过控制条/遮挡板等交互元素） */
  let vfUpTouch: { y0: number } | null = null
  function onVfUpStart(e: TouchEvent) {
    if (!videoFull.value) return
    if ((e.target as Element | null)?.closest?.('.custom-controls, .vc-top, .learn-mask, .mask-stage, .pop-menu, .more-sheet, button, input')) return
    const t = e.touches[0]
    if (!t) return
    vfUpTouch = { y0: t.clientY }
  }
  function onVfUpMove(e: TouchEvent) {
    if (!vfUpTouch) return
    const t = e.touches[0]
    if (!t) return
    const dy = t.clientY - vfUpTouch.y0
    if (dy < -70) {
      vfUpTouch = null // 上滑超阈值：还原普通布局（触发即消费）
      exitVideoFull()
      if (e.cancelable) e.preventDefault()
    }
  }
  function onVfUpEnd() {
    vfUpTouch = null
  }

  /* ---------- 画中画收起视频槽：PiP 开启时视频板块整体让位，剩余两槽占满 ---------- */
  const pipOn = ref(false)
  /** PiP 期间动态网格模板：视频在右槽→上/下垂直栈；视频在上/下槽→剩余槽与右槽左右分栏 */
  const pipLayoutStyle = computed<Record<string, string> | null>(() => {
    if (!pipOn.value) return null
    // 触屏横屏是「左视频 + 右 sheet」两列 MQ 布局：交给 CSS MQ（.player-layout.pip-on → 单列 'sheet'），不输出内联样式
    if (isLandscapePhone.value) return null
    if (slots.value.right === 'video') {
      return {
        gridTemplateColumns: 'minmax(0, 1fr)',
        gridTemplateRows: 'minmax(0, 1fr) 5px minmax(0, 1fr)',
        gridTemplateAreas: "'top' 'hsplit' 'bottom'",
      }
    }
    const leftSlot = slots.value.top === 'video' ? 'bottom' : 'top'
    return {
      gridTemplateColumns: 'minmax(0, 1fr) 5px var(--col-right, minmax(320px, 1fr))',
      gridTemplateRows: 'minmax(0, 1fr)',
      gridTemplateAreas: `'${leftSlot} vsplit right'`,
    }
  })
  const layoutStyle = computed(() => ({ ...layoutVars.value, ...(pipLayoutStyle.value ?? {}) }))

  onBeforeUnmount(() => {
    clearHintToggle()
    vfTouch = null
    vfUpTouch = null
  })

  return {
    mSwipeEl,
    mSlide,
    mTabLabel,
    setMSlide,
    onMSwipeStart,
    onMSwipeMove,
    onMSwipeEnd,
    videoFull,
    vfAuto,
    vfDrag,
    vfDragging,
    panelVideoEl,
    mobilePortrait,
    videoHidden,
    videoCustomH,
    videoDefaultH,
    videoDragH,
    videoHintVisible,
    mobileVideoHidden,
    mobileVideoResized,
    enterVideoFull,
    exitVideoFull,
    onVcBack,
    onVfDragStart,
    onVfDragMove,
    onVfDragEnd,
    hideVideo,
    showVideo,
    onVideoHandleClick,
    onVideoHandleDblClick,
    vfPaneStyle,
    onVfUpStart,
    onVfUpMove,
    onVfUpEnd,
    pipOn,
    pipLayoutStyle,
    layoutStyle,
  }
}

export type PlayerMobileLayoutApi = ReturnType<typeof usePlayerMobileLayout>
