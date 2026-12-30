import { t as tr } from '@/i18n'
/** 第一/第二语言纯逻辑（#105 2026-12-28）：选项映射与碰撞自动互换 */
export type LearnLang = 'zh' | 'en' | 'ja' | 'ko'

export const LEARN_LANG_OPTIONS: Array<{ value: LearnLang; label: string }> = [
  { value: 'zh', get label() { return tr('ui.4825102b') } },
  { value: 'en', label: 'English' },
  { value: 'ja', get label() { return tr('ui.37caf5c9') } },
  { value: 'ko', label: '한국어' },
]

export interface LanguagePair {
  first: LearnLang
  second: LearnLang
}

export function defaultSecondLanguage(first: LearnLang): LearnLang {
  return first === 'en' ? 'zh' : 'en'
}

function isLearnLang(v: string | null | undefined): v is LearnLang {
  return v === 'zh' || v === 'en' || v === 'ja' || v === 'ko'
}

/** 读取归一：非法/缺失回退默认（第一语言 zh、第二语言 en），并保证第一/第二语言不同 */
export function normalizeLanguagePair(native?: string | null, second?: string | null): LanguagePair {
  const first: LearnLang = isLearnLang(native) ? native : 'zh'
  const resolvedSecond: LearnLang =
    isLearnLang(second) && second !== first ? second : defaultSecondLanguage(first)
  return { first, second: resolvedSecond }
}

/** 修改第一语言撞到第二语言时自动互换，保证两者不同 */
export function assignFirstLanguage(pair: LanguagePair, next: LearnLang): LanguagePair {
  if (next === pair.second) return { first: next, second: pair.first }
  return { first: next, second: pair.second }
}

/** 修改第二语言撞到第一语言时自动互换，保证两者不同 */
export function assignSecondLanguage(pair: LanguagePair, next: LearnLang): LanguagePair {
  if (next === pair.first) return { first: pair.second, second: next }
  return { first: pair.first, second: next }
}