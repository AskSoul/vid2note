/** 文案目录条目：[中文, English]，键按模块分层（如 settings.systemLang.title） */
export type CatalogEntry = readonly [zh: string, en: string]

export type Catalog = Record<string, CatalogEntry>

export function pickMessages(catalogs: Catalog[], index: 0 | 1): Record<string, string> {
  const out: Record<string, string> = {}
  for (const cat of catalogs) {
    for (const [key, pair] of Object.entries(cat)) out[key] = pair[index]
  }
  return out
}