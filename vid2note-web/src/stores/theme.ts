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
export type ResolvedTheme = 'light' | 'dark'

const KEY = 'v2n-theme'
/** 供 nginx 按 cookie 选择浅/深色 PWA 清单（非敏感，仅记录当前解析后的主题） */
export const THEME_COOKIE = 'v2n_resolved_theme'

export function themeMetaColor(resolved: ResolvedTheme): string {
  return resolved === 'dark' ? '#171a21' : '#ffffff'
}

/** 清单 theme/background 颜色对齐页面底色：顶部状态栏仍走 meta theme-color（面板色），底部系统栏/启动背景走清单 */
export function themeManifestHref(resolved: ResolvedTheme): string {
  return `/manifest.webmanifest?theme=${resolved}`
}

export function themeCookieText(resolved: ResolvedTheme, secure: boolean): string {
  return `${THEME_COOKIE}=${resolved}; path=/; max-age=31536000; SameSite=Lax${secure ? '; Secure' : ''}`
}

function syncPwaThemeDom(resolved: ResolvedTheme): void {
  const meta = document.querySelector<HTMLMetaElement>('meta[name="theme-color"]')
  if (meta) meta.content = themeMetaColor(resolved)
  // 已安装 Android PWA 的底部系统导航栏颜色取自安装清单（WebAPK snapshot），页面 JS/CSS 无法实时改：
  // 这里把解析主题写入 cookie + 清单链接 query，由 nginx 返回对应浅/深色清单（新安装/壳更新后生效）
  const link = document.querySelector<HTMLLinkElement>('link[rel="manifest"]')
  if (link) {
    const href = themeManifestHref(resolved)
    if (link.getAttribute('href') !== href) link.setAttribute('href', href)
  }
  try {
    document.cookie = themeCookieText(resolved, location.protocol === 'https:')
  } catch {
    /* 禁用 cookie 时忽略：?theme= 参数仍能指定清单 */
  }
}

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
      // uiPrefs 同步远端主题时会直接改 localStorage + html.dark（不走本 store action）：
      // 监听 class 变化后对齐 store 模式，触发 watch/apply 同步 meta、清单链接与 cookie
      if (typeof MutationObserver !== 'undefined') {
        new MutationObserver(() => {
          const stored = readStored()
          if (stored !== this.mode) this.mode = stored
        }).observe(document.documentElement, { attributes: true, attributeFilter: ['class'] })
      }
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
      const resolved = this.resolved
      document.documentElement.classList.toggle('dark', resolved === 'dark')
      syncPwaThemeDom(resolved)
    },
  },
})
