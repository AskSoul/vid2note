import { watch } from 'vue'
import { defineStore } from 'pinia'

/**
 * 昼夜主题（F 需求：默认跟随系统，可固定白天/夜晚）：
 * - mode 持久化在 localStorage；
 * - resolved 为最终生效主题：system 模式下跟随 prefers-color-scheme，实时响应系统切换；
 * - 生效方式：给 <html> 加/去 .dark 类（Element Plus 暗色变量 + 自有变量均挂在该类下）。
 * - mode 的任何写入路径（setMode / 设置页 v-model 直改）统一由 init() 里的 watch 落盘+应用。
 */
export type ThemeMode = 'system' | 'light' | 'dark'

const KEY = 'v2n-theme'

function readStored(): ThemeMode {
  const v = localStorage.getItem(KEY)
  return v === 'light' || v === 'dark' || v === 'system' ? v : 'system'
}

export const useThemeStore = defineStore('theme', {
  state: () => ({
    mode: readStored(),
    systemDark: window.matchMedia('(prefers-color-scheme: dark)').matches,
  }),
  getters: {
    resolved(): 'light' | 'dark' {
      if (this.mode === 'system') return this.systemDark ? 'dark' : 'light'
      return this.mode
    },
  },
  actions: {
    init() {
      window
        .matchMedia('(prefers-color-scheme: dark)')
        .addEventListener('change', (e) => {
          this.systemDark = e.matches
          this.apply()
        })
      // 设置页 v-model 直改 mode 时同样落盘+应用（此前只在 setMode 里做，直改导致「选了但没生效」）
      watch(
        () => this.mode,
        (mode) => {
          try {
            localStorage.setItem(KEY, mode)
          } catch {
            /* ignore */
          }
          this.apply()
          // 2026-12-06：主题也纳入账号级同步（手机端与电脑端一致）。
          // 走 uiPrefs store 的统一上报通道（防抖 + 只在该账号已登录并完成首次拉取后才上报）。
          void import('./uiPrefs').then(({ pushUiPref }) => pushUiPref(KEY, mode)).catch(() => {})
        },
      )
      this.apply()
    },
    setMode(mode: ThemeMode) {
      this.mode = mode
      localStorage.setItem(KEY, mode)
      this.apply()
    },
    apply() {
      document.documentElement.classList.toggle('dark', this.resolved === 'dark')
      // 同步 PWA 主题色（浏览器地址栏 / 安装到桌面后的状态栏区域）：跟随顶栏面板色
      const meta = document.querySelector<HTMLMetaElement>('meta[name="theme-color"]')
      if (meta) meta.content = this.resolved === 'dark' ? '#171a21' : '#ffffff'
    },
  },
})
