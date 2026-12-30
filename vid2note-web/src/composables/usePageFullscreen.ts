import { onBeforeUnmount, onMounted, ref } from 'vue'

/**
 * 整页全屏状态（#99 2026-12-26，AI 悬浮球「全屏」子球使用）：
 * 与 Player 的整页全屏同一 API/状态（documentElement.requestFullscreen / exitFullscreen），
 * 监听 fullscreenchange 同步 active 与 html.v2n-page-fs（供全屏安全区/布局样式使用）。
 */
export function usePageFullscreen() {
  const active = ref(false)
  function sync() {
    active.value = typeof document !== 'undefined' && document.fullscreenElement != null
    if (typeof document !== 'undefined') {
      document.documentElement.classList.toggle('v2n-page-fs', active.value)
    }
  }
  async function toggle(): Promise<void> {
    try {
      if (document.fullscreenElement) await document.exitFullscreen()
      else await document.documentElement.requestFullscreen()
    } catch {
      /* 内嵌浏览器/系统不允许全屏：静默失败，状态由 fullscreenchange 决定 */
    }
  }
  onMounted(() => {
    sync()
    document.addEventListener('fullscreenchange', sync)
  })
  onBeforeUnmount(() => {
    document.removeEventListener('fullscreenchange', sync)
  })
  return { active, toggle }
}
