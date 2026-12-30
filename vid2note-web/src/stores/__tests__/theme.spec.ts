import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { nextTick } from 'vue'
import { themeCookieText, themeManifestHref, themeMetaColor, useThemeStore } from '../theme'

function memoryStorage(initial: Record<string, string> = {}) {
  const map = new Map(Object.entries(initial))
  return {
    getItem: (k: string) => (map.has(k) ? map.get(k)! : null),
    setItem: (k: string, v: string) => { map.set(k, String(v)) },
    removeItem: (k: string) => { map.delete(k) },
    clear: () => map.clear(),
  }
}

describe('theme PWA 主题同步', () => {
  beforeEach(() => {
    vi.stubGlobal('localStorage', memoryStorage())
    vi.stubGlobal('MutationObserver', undefined)
    vi.stubGlobal('location', { protocol: 'https:' })
    setActivePinia(createPinia())
  })
  afterEach(() => vi.unstubAllGlobals())

  function stubDom() {
    const classes = new Set(['dark'])
    const meta = { content: '#0f1115' }
    const link = {
      href: '/manifest.webmanifest',
      getAttribute: (k: string) => (k === 'href' ? link.href : null),
      setAttribute: (k: string, v: string) => { if (k === 'href') link.href = v },
    }
    const document = {
      documentElement: {
        classList: {
          toggle: (name: string, force: boolean) => {
            if (force) classes.add(name)
            else classes.delete(name)
          },
          contains: (name: string) => classes.has(name),
        },
      },
      querySelector: (sel: string) => (sel.includes('theme-color') ? meta : link),
      cookie: '',
    }
    vi.stubGlobal('document', document)
    vi.stubGlobal('window', {
      matchMedia: () => ({ matches: false, addEventListener: vi.fn() }),
    })
    return { document, meta, link, classes }
  }

  it('纯函数：颜色、清单链接与 cookie 文本', () => {
    expect(themeMetaColor('light')).toBe('#ffffff')
    expect(themeMetaColor('dark')).toBe('#171a21')
    expect(themeManifestHref('light')).toBe('/manifest.webmanifest?theme=light')
    expect(themeManifestHref('dark')).toBe('/manifest.webmanifest?theme=dark')
    expect(themeCookieText('dark', true)).toBe('v2n_resolved_theme=dark; path=/; max-age=31536000; SameSite=Lax; Secure')
    expect(themeCookieText('light', false)).not.toContain('Secure')
  })

  it('apply/setMode 同步 html.dark、meta、manifest 链接与 cookie', async () => {
    const { document, meta, link } = stubDom()
    const theme = useThemeStore()
    theme.init()
    expect(meta.content).toBe('#ffffff')
    expect(link.href).toBe('/manifest.webmanifest?theme=light')
    expect(document.cookie).toContain('v2n_resolved_theme=light')
    expect(document.documentElement.classList.contains('dark')).toBe(false)

    theme.setMode('dark')
    await nextTick()
    expect(meta.content).toBe('#171a21')
    expect(link.href).toBe('/manifest.webmanifest?theme=dark')
    expect(document.cookie).toContain('v2n_resolved_theme=dark;')
    expect(document.documentElement.classList.contains('dark')).toBe(true)
  })
})
