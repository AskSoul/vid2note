import { ref, type Ref } from 'vue'

/**
 * 统一设备/断点检测（模块级单例：全应用共享同一组 matchMedia 与监听，随页面常驻）。
 * 口径必须与全局 CSS 断点保持一致：
 * - isNarrow        —— 竖屏窄屏（≤768px），对应 main.css 的 @media (max-width: 768px)
 * - isTouch         —— 触屏设备（无 hover 或粗指针），对应 @media (hover: none), (pointer: coarse)
 * - isLandscapeLow  —— 手机横屏（横向且高度 ≤500px），iPad 等平板横屏（高≥768）不命中，继续走桌面布局
 */
const narrowMQ = window.matchMedia('(max-width: 768px)')
const touchMQ = window.matchMedia('(hover: none), (pointer: coarse)')
const landLowMQ = window.matchMedia('(orientation: landscape) and (max-height: 500px)')
/** 手机/平板横屏（触屏 + 横向）：不限内容高度（真机浏览器横屏内容区常 >500px，2026-11-13 真机反馈
 *  按 max-height:500 判定不到 → 竖屏堆叠布局被拉伸）——触屏横屏一律走「左视频右板块」两列布局 */
const landPhoneMQ = window.matchMedia('(orientation: landscape) and (hover: none), (orientation: landscape) and (pointer: coarse)')

export const isNarrow = ref(narrowMQ.matches)
export const isTouch = ref(touchMQ.matches)
export const isLandscapeLow = ref(landLowMQ.matches)
export const isLandscapePhone = ref(landPhoneMQ.matches)

function bind(mq: MediaQueryList, target: Ref<boolean>) {
  const onChange = (e: MediaQueryListEvent) => {
    target.value = e.matches
  }
  mq.addEventListener('change', onChange)
}
bind(narrowMQ, isNarrow)
bind(touchMQ, isTouch)
bind(landLowMQ, isLandscapeLow)
bind(landPhoneMQ, isLandscapePhone)

export function useDevice() {
  return { isNarrow, isTouch, isLandscapeLow, isLandscapePhone }
}
