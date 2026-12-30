import type {
  MapNode,
  MapTranslationVersion,
  SummaryTranslationVersion,
  TranslateLang,
  TranslationState,
} from '@/api/types'

/**
 * 总结/导图翻译界面纯逻辑（#113 2026-12-29 双按钮 → 2026-12-29 单按钮动态语言对）：
 * - 每资源当前显示语言 = 'source' 或目标语言码，译文版本失效时自动回落原文；
 * - 单按钮语言切换：两端为第一语言与实际第二语言（视频语言既非第一也非第二时由视频语言替代第二语言，
 *   否则仍为配置的第一/第二语言）；点击总切到另一端：目标==源语言直接回原文、有缓存直接展示、否则请求翻译；
 * - 下载译文语言选择：当前查看的译文语言优先，否则第一语言 > 实际第二语言，无译文回退原文；
 * - 无 Vue/IO 依赖，供 PlayerTranslation、下载与单测共用。
 */
export type DisplayLang = 'source' | TranslateLang

const LANG_NAMES: Record<string, string> = { zh: '中文', en: 'English', ja: '日本語', ko: '한국어' }
const LANG_BADGES: Record<string, string> = { zh: '中', en: 'EN', ja: '日', ko: '한' }

/** 语言全名（用于 tooltip/成功提示的 {0}）：未知语言原样返回 */
export function langFullName(lang: string | null | undefined): string {
  if (!lang) return ''
  return LANG_NAMES[lang] ?? lang
}

/** 语言简称徽标：中 / EN / 日 / 한（未知语言大写兜底） */
export function langBadgeOf(lang: string | null | undefined): string {
  if (!lang) return ''
  return LANG_BADGES[lang] ?? lang.toUpperCase()
}

/** 显示语言解析：请求翻译语言但该版本不存在/已失效时回落原文 */
export function resolveDisplayLang<T>(
  requested: DisplayLang,
  versions: Record<string, T> | null | undefined,
): DisplayLang {
  if (requested === 'source') return 'source'
  return versions && versions[requested] ? requested : 'source'
}

function isTranslateLang(lang: string): lang is TranslateLang {
  return lang === 'zh' || lang === 'en' || lang === 'ja' || lang === 'ko'
}

/**
 * 任务实际第二语言：后端 translation.lang 已按视频语言规则算出
 * （视频语言∈{第一,第二} → 配置第二语言；否则 → 视频语言；识别失败 → 配置第二语言）。
 * 非法/等于第一语言时回退配置第二语言。
 */
export function effectiveSecondLang(
  first: TranslateLang,
  configuredSecond: TranslateLang,
  taskSecond: string | null | undefined,
): TranslateLang {
  if (taskSecond && taskSecond !== first && isTranslateLang(taskSecond)) return taskSecond
  return configuredSecond
}

export interface LangToggleState {
  displayLang: DisplayLang
  sourceLang: string | null | undefined
  versions: Record<string, unknown> | null | undefined
  first: TranslateLang
  second: TranslateLang
}

export type LangToggleAction =
  | { kind: 'show'; lang: DisplayLang }
  | { kind: 'translate'; lang: TranslateLang }

/** 单按钮当前展示的语言码：显示译文=该译文语言；显示原文=源语言（未知 null） */
export function toggleShownLangCode(s: LangToggleState): string | null {
  const shown = resolveDisplayLang(s.displayLang, s.versions)
  if (shown !== 'source') return shown
  return s.sourceLang ?? null
}

/** 当前画面落在语言对的哪一侧（源语言是第一→first；其余按 second 侧处理，点击先切到 first） */
export function activeToggleSide(s: LangToggleState): 'first' | 'second' {
  const shown = resolveDisplayLang(s.displayLang, s.versions)
  if (shown !== 'source') return shown === s.first ? 'first' : 'second'
  return s.sourceLang === s.first ? 'first' : 'second'
}

/** 点击单按钮后将切换到的语言（总是另一端） */
export function nextToggleLang(s: LangToggleState): TranslateLang {
  return activeToggleSide(s) === 'first' ? s.second : s.first
}

/**
 * 点击单按钮的纯决策：
 * - 目标语言 == 实际源语言 → 直接显示原文（不请求）；
 * - 已有该语言有效译文缓存 → 直接切换展示（不请求）；
 * - 否则请求翻译成目标语言（后端始终从源内容翻译，不从另一份译文二次转译）。
 */
export function resolveLangToggleClick(s: LangToggleState): LangToggleAction {
  const lang = nextToggleLang(s)
  if (lang === s.sourceLang) return { kind: 'show', lang: 'source' }
  if (s.versions && s.versions[lang]) return { kind: 'show', lang }
  return { kind: 'translate', lang }
}

/** 下载译文语言选择：优先当前查看的译文语言；否则第一语言译文 > 实际第二语言译文；都无返回 null */
export function pickTranslationLang<T>(
  versions: Record<string, T> | null | undefined,
  preferred: DisplayLang | null | undefined,
  first: string,
  second: string,
): string | null {
  if (!versions) return null
  if (preferred && preferred !== 'source' && versions[preferred]) return preferred
  if (versions[first]) return first
  if (versions[second]) return second
  return null
}

export interface PickedSummaryTranslation {
  lang: string
  langLabel: string
  text: string
}

export function pickSummaryTranslation(
  translation: TranslationState | null | undefined,
  preferred: DisplayLang | null | undefined,
  first: string,
  second: string,
): PickedSummaryTranslation | null {
  const versions: Record<string, SummaryTranslationVersion> | undefined = translation?.summaryVersions
  const lang = pickTranslationLang(versions, preferred, first, second)
  const version = lang && versions ? versions[lang] : undefined
  if (!lang || !version) return null
  return { lang, langLabel: version.langLabel || langFullName(lang), text: version.text }
}

export interface PickedMapTranslation {
  lang: string
  langLabel: string
  tree: MapNode
}

export function pickMapTranslation(
  translation: TranslationState | null | undefined,
  preferred: DisplayLang | null | undefined,
  first: string,
  second: string,
): PickedMapTranslation | null {
  const versions: Record<string, MapTranslationVersion> | undefined = translation?.mapVersions
  const lang = pickTranslationLang(versions, preferred, first, second)
  const version = lang && versions ? versions[lang] : undefined
  if (!lang || !version) return null
  return { lang, langLabel: version.langLabel || langFullName(lang), tree: version.tree }
}