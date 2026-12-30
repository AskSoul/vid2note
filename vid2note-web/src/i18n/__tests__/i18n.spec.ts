import { afterEach, describe, expect, it } from 'vitest'
import { computed } from 'vue'
import catalogs from '../catalog'
import { pickMessages } from '../catalog/types'
import { getLocale, loadCatalogs, normalizeUiLang, setLocale, t, trMap } from '../index'

afterEach(() => setLocale('zh'))

describe('i18n 文案目录', () => {
  it('zh/en 键集合一致且每条双语非空', () => {
    const zh = pickMessages(catalogs, 0)
    const en = pickMessages(catalogs, 1)
    expect(Object.keys(zh).sort()).toEqual(Object.keys(en).sort())
    for (const cat of catalogs) {
      for (const [key, pair] of Object.entries(cat)) {
        expect(pair[0].trim().length, `${key}.zh`).toBeGreaterThan(0)
        expect(pair[1].trim().length, `${key}.en`).toBeGreaterThan(0)
      }
    }
  })

  it('归一界面语言：仅 zh/en，其余默认 zh', () => {
    expect(normalizeUiLang('en')).toBe('en')
    expect(normalizeUiLang(' EN ')).toBe('en')
    expect(normalizeUiLang('zh')).toBe('zh')
    expect(normalizeUiLang('fr')).toBe('zh')
    expect(normalizeUiLang(null)).toBe('zh')
    expect(normalizeUiLang(undefined)).toBe('zh')
  })

  it('setLocale 切换翻译与插值/复数', () => {
    expect(getLocale()).toBe('zh')
    expect(t('common.confirm')).toBe('确定')
    expect(t('common.nodeCount', { n: 1 }, 1)).toBe('1 个节点')
    setLocale('en')
    expect(getLocale()).toBe('en')
    expect(t('common.confirm')).toBe('OK')
    expect(t('common.nodeCount', { n: 1 }, 1)).toBe('1 node')
    expect(t('common.nodeCount', { n: 2 }, 2)).toBe('2 nodes')
    expect(t('common.totalCount', { n: 3 }, 3)).toBe('3 items')
    setLocale('zh')
    expect(t('common.confirm')).toBe('确定')
  })

  it('全部文案在 zh/en 下均可编译渲染（防 { } @ | 等特殊字符转义错误）', () => {
    for (const lang of ['zh', 'en'] as const) {
      setLocale(lang)
      for (const cat of catalogs) {
        for (const key of Object.keys(cat)) {
          expect(() => t(key), `${lang}:${key}`).not.toThrow()
        }
      }
    }
    setLocale('zh')
  })

  it('loadCatalogs 懒加载入口可重复调用且 trMap/computed 随 locale 响应', async () => {
    await loadCatalogs()
    const labels = trMap({ ok: 'common.confirm' } as const)
    const title = computed(() => labels.ok)
    expect(title.value).toBe('确定')
    setLocale('en')
    expect(title.value).toBe('OK')
  })
})