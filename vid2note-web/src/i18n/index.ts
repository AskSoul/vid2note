import { computed } from 'vue'
import { createI18n } from 'vue-i18n'
import { pickMessages, type Catalog } from './catalog/types'

export type UiLang = 'zh' | 'en'

export const UI_LANG_KEY = 'v2n_ui_lang'
export const UI_LOCALE_STORAGE_KEY = UI_LANG_KEY

/** 归一合法界面语言（仅 zh/en，其余回退 zh） */
export function normalizeUiLang(raw: unknown): UiLang {
  return typeof raw === 'string' && raw.trim().toLowerCase() === 'en' ? 'en' : 'zh'
}

export function localeTagOf(lang: UiLang): 'zh-CN' | 'en-US' {
  return lang === 'en' ? 'en-US' : 'zh-CN'
}

function readInitialLang(): UiLang {
  try {
    if (typeof localStorage !== 'undefined') return normalizeUiLang(localStorage.getItem(UI_LANG_KEY))
  } catch {
    /* ignore */
  }
  return 'zh'
}

export const i18n = createI18n({
  legacy: false,
  locale: localeTagOf(readInitialLang()),
  fallbackLocale: 'zh-CN',
  messages: { 'zh-CN': {}, 'en-US': {} },
  missingWarn: false,
  fallbackWarn: false,
})

/** 安装文案目录（构建时目录按动态 chunk 懒加载，测试 setup 直接同步安装） */
export function installCatalogs(catalogs: Catalog[]): void {
  i18n.global.setLocaleMessage('zh-CN', pickMessages(catalogs, 0))
  i18n.global.setLocaleMessage('en-US', pickMessages(catalogs, 1))
}

const syncCatalogs = (globalThis as unknown as { __v2nCatalogs?: Catalog[] }).__v2nCatalogs
if (syncCatalogs) installCatalogs(syncCatalogs)

let catalogPromise: Promise<void> | null = null
/** 首次启动前加载中英文字典 chunk（保持 entry 体积预算；只请求一次） */
export function loadCatalogs(): Promise<void> {
  if (!catalogPromise) {
    catalogPromise = import('./catalog').then((mod) => installCatalogs(mod.default))
  }
  return catalogPromise
}

/** 当前界面语言码（zh/en） */
export function getLocale(): UiLang {
  return i18n.global.locale.value === 'en-US' ? 'en' : 'zh'
}

export function applyHtmlLang(lang: UiLang): void {
  if (typeof document !== 'undefined') {
    document.documentElement.lang = lang === 'en' ? 'en' : 'zh-CN'
  }
}

/** 切换界面语言：同步 vue-i18n locale 与 <html lang>（立即生效、响应式） */
export function setLocale(lang: UiLang): void {
  const v = normalizeUiLang(lang)
  i18n.global.locale.value = localeTagOf(v)
  applyHtmlLang(v)
}

/** 供 script/setup 与普通 TS 模块使用的翻译函数（跟随当前响应式 locale） */
export function t(key: string, params?: Record<string, unknown> | unknown[], plural?: number): string {
  if (params === undefined) return i18n.global.t(key)
  if (plural === undefined) return i18n.global.t(key, params as never)
  return (i18n.global.t as unknown as (k: string, p: unknown, n: number) => string)(key, params, plural)
}

/** 响应式当前语言（供组件 computed 使用） */
export function useUiLang() {
  return computed<UiLang>(() => (i18n.global.locale.value === 'en-US' ? 'en' : 'zh'))
}

/** 模块级标签映射 Proxy：每次读取按当前 locale 翻译（值为 i18n key 或原样文本，保持旧用法即响应式） */
export function trMap<T extends Record<string, string>>(keys: T): T {
  return new Proxy(keys, {
    get(target, prop, receiver) {
      if (typeof prop !== 'string') return Reflect.get(target, prop, receiver)
      const v = (target as Record<string, string>)[prop]
      return v === undefined ? undefined : t(v)
    },
  }) as T
}

// 模块初次加载即同步 <html lang>（SSR/测试环境无 document 时跳过）
applyHtmlLang(getLocale())