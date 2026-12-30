import { t as tr, trMap } from '@/i18n'
/**
 * 素材难度分级展示工具（docs/07，需求池 #2）：
 * 后端 LevelService 对英文任务落 CEFR A1~C2（video_task.lang_level），前端按 uiPrefs.levelDisplay
 * 决定卡片徽标与筛选弹层的展示口径（2026-11-16 三态化：不展示/纯星级/纯人话，默认纯人话；
 * 2026-11-19 加回 cefr=CEFR 原档 A1~C2，C1/C2 不再被星级合并）。
 * 筛选弹层 2026-11-20 #26c 起跟随设置四态（off 隐藏筛选入口；旧「恒星+白话同显」口径废除）；
 * 工作台卡片徽标 2026-11-17 起跟随设置。
 * **等级口径（#26 拆标 2026-11-20）=纯语言难度**：后端时长不参与定级，选时长需求由筛选弹层时长档承接
 * （DUR_FILTER_OPTIONS/durFilterMatch）。chip↔CEFR 映射与徽标口径严格一致：★3 恰=B1 任务（levelStar 与 STAR_LABELS 单点定义）。
 */

/** CEFR 等级序（后端 LevelService.LEVELS 同序） */
export const LEVELS = ['A1', 'A2', 'B1', 'B2', 'C1', 'C2'] as const
export type CeLevel = (typeof LEVELS)[number]

/** 卡片徽标展示口径（与 uiPrefs.levelDisplay 同构）：off=不展示 / star=纯星级 / plain=纯人话（默认）/ cefr=CEFR 原档 */
export type LevelDisplay = 'off' | 'star' | 'plain' | 'cefr'
/** 完整展示模式（LevelStars 组件）：star=纯星 / plain=纯白话 / cefr=CEFR 原档 / full=星+人话（筛选弹层固定口径） */
export type LevelFull = 'star' | 'plain' | 'cefr' | 'full'

/**
 * 旧档迁移：2026-11-16 三态化时一度把历史 'cefr' 落到 'plain'（当时选项砍掉），
 * 2026-11-19 cefr 选项加回，现存的 'cefr' 值按合法值保留；那批已被迁成 plain 的用户维持 plain。
 */
export function migrateLevelDisplay(v: string | null): LevelDisplay {
  if (v === 'star' || v === 'plain' || v === 'cefr' || v === 'off') return v
  return 'plain' // 未设置 / 非法 → 默认纯人话
}

/** 是否 JLPT 档（#38 日语试点：N5..N1） */
export function isJlptLevel(level: string | null | undefined): boolean {
  return !!level && /^N[1-5]$/.test(level)
}

/** 等级 → 星级 1~5（A1→1、A2→2、B1→3、B2→4、C1/C2→5；JLPT N5→1…N1→5；null/非法=未定级） */
export function levelStar(level: string | null | undefined): number | null {
  if (!level) return null
  if (isJlptLevel(level)) return 6 - Number(level.charAt(1))
  const i = (LEVELS as readonly string[]).indexOf(level)
  if (i < 0) return null
  return Math.min(5, i + 1)
}

/** 等级 → 人话标签：CEFR 用考试量级白话；JLPT 标注「估算」（词表覆盖启发式，非官方判定） */
export function levelLabel(level: string | null | undefined): string {
  const s = levelStar(level)
  if (!s) return ''
  return isJlptLevel(level) ? tr('ui.112a9f44', [level]) : STAR_LABELS[s]
}

/** 星级 → 人话档位（对标国内考试量级，±1 档正常，docs/07 §8 粒度声明） */
export const STAR_LABELS: Record<number, string> = trMap({
  1: 'ui.2ab0ee19',
  2: 'ui.430a80f6',
  3: 'ui.7e51ec3d',
  4: 'ui.eca9af8a',
  5: 'ui.7de4c81d',
}) as unknown as Record<number, string>

/** 五槽星字符串（2026-11-16 素材库筛选改版）：实心 n + 空心 5-n，4 级=★★★★☆（星星+纯数字有歧义，完整五槽消除歧义） */
export function starsOf(n: number): string {
  const k = Math.max(0, Math.min(5, n))
  return '★'.repeat(k) + '☆'.repeat(5 - k)
}

/** 分档配色（levelTier）：1-2 绿=入门 / 3 蓝=进阶 / 4 橙=中高 / 5 红=挑战 / null=未分级灰 */
export type LevelTier = 'basic' | 'mid' | 'upper' | 'high' | 'none'
export function levelTier(level: string | null | undefined): LevelTier {
  const s = levelStar(level)
  if (!s) return 'none'
  if (s <= 2) return 'basic'
  if (s === 3) return 'mid'
  if (s === 4) return 'upper'
  return 'high'
}

/** 卡片徽标文本：off=''（调用方不渲染）/ star=`★★★★☆`（纯星）/ plain=`四六级~考研`（纯人话）/ cefr=`B1`（CEFR 原档）；
 *  JLPT 档：plain=`JLPT N3（估算）`、cefr=`JLPT N3`；未定级返回空串 */
export function levelBadge(level: string | null | undefined, mode: LevelDisplay): string {
  const s = levelStar(level)
  if (!s) return ''
  if (mode === 'off') return ''
  if (mode === 'cefr') return isJlptLevel(level) ? `JLPT ${level}` : (level as string)
  if (mode === 'star') return starsOf(s)
  return levelLabel(level)
}

/** 完整徽标文本（筛选弹层固定口径）：`★★★★☆ 四六级~考研`（星+人话同显，不受三态设置影响）；未定级返回空串 */
export function levelFullBadge(level: string | null | undefined): string {
  const s = levelStar(level)
  return s ? `${starsOf(s)} ${levelLabel(level)}` : ''
}

/**
 * 时长筛选档（#26b 2026-11-20，LevelFilterPop 与素材库内联弹层共用）：
 * 等级只算纯语言难度后，选时长需求由筛选承接；max=上限分钟（d4=不限上限 60+）。
 */
export const DUR_FILTER_OPTIONS: { key: string; max: number; label: string }[] = [
  { key: 'd1', max: 10, get label() { return tr('ui.0dc8b1f6') } },
  { key: 'd2', max: 30, get label() { return tr('ui.611f821b') } },
  { key: 'd3', max: 60, get label() { return tr('ui.97ef1594') } },
  { key: 'd4', max: Number.MAX_SAFE_INTEGER, get label() { return tr('ui.40c04d91') } },
]

/** 时长档 key → 谓词（durationSec 秒；null/未知=不命中任何档） */
export function durFilterMatch(key: string, durationSec: number | null | undefined): boolean {
  const d = DUR_FILTER_OPTIONS.find((o) => o.key === key)
  if (!d || durationSec == null || !(durationSec > 0)) return false
  const min = durationSec / 60
  const idx = DUR_FILTER_OPTIONS.findIndex((o) => o.key === key)
  const lower = idx > 0 ? DUR_FILTER_OPTIONS[idx - 1].max : 0
  return min > lower && min <= d.max
}

/* ---------- #16 C 组：难度子维度展示（2026-12-08） ----------
 * 背景（需求池 #16 实测归因）：单项 ★ 会把「词汇简单、但听感难」的素材评低——
 * 988409 就是词汇 B2 却定成 B1。这里把 metrics 拆成三个可解释子维度，
 * 让「词简单听感难」在界面上可见。
 *
 * 数据源 = video_task.level_metrics（LevelService 落库的原始 JSON）：
 *   bands{a1..c2} 词汇频段分布 / wpm 语速 / fillerPct 填充词占比 / avgSent 平均句长 / out
 * 口径尽量保守：只在有指标时才给星级，缺指标返回 null（不猜）。 */

/** level_metrics 的已知字段（后端 JSON，字段缺失=老任务未采集） */
export interface LevelMetrics {
  wpm?: number
  /** 语速可疑（样本太短/静音过多），此时语速星级不可信 */
  wpmSuspicious?: boolean
  avgSent?: number
  sentCount?: number
  fillerPct?: number
  durationMin?: number
  tokens?: number
  /** OOV 词数：超出 CEFR-J/ECDict 词表的词（专名/行话），越高越「有背景知识门槛」 */
  oov?: number
  mattr?: number
  clauseDensity?: number
  bands?: Record<string, number>
  level?: string
}

/** 安全解析：坏 JSON / 空值一律 null（不抛） */
export function parseLevelMetrics(raw: string | null | undefined): LevelMetrics | null {
  if (!raw) return null
  try {
    const o = JSON.parse(raw) as LevelMetrics
    return o && typeof o === 'object' ? o : null
  } catch {
    return null
  }
}

/** 单维度：星级 1~5 + 一句人话（null=该维度无数据，UI 不显示这一项） */
export interface LevelDim {
  star: number
  label: string
  /** hover 用的解释（指标原值，方便对照） */
  detail: string
}

/** bands 是否 JLPT（n5..n1；#38 日语试点） */
function isJlptBands(b: Record<string, number> | undefined): boolean {
  return !!b && ('n5' in b || 'n1' in b)
}

/** 词汇维度：由 bands 的累计覆盖率反推「前 85% 词汇落在哪一档」——与 LevelService 的 base 级同口径。
 *  英语按 a1..c2，日语按 n5..n1（N5 最易）。 */
export function vocabDim(m: LevelMetrics | null): LevelDim | null {
  const b = m?.bands
  if (!b) return null
  const jlpt = isJlptBands(b)
  const order = (jlpt ? ['n5', 'n4', 'n3', 'n2', 'n1'] : ['a1', 'a2', 'b1', 'b2', 'c1', 'c2']) as readonly string[]
  const total = order.reduce((s, k) => s + (b[k] ?? 0), 0)
  if (!total) return null
  let acc = 0
  let base = order[0]
  for (const k of order) {
    acc += b[k] ?? 0
    if (acc / total >= 0.85) {
      base = k
      break
    }
    base = k
  }
  const star = order.indexOf(base) + 1
  return {
    star: Math.min(5, star),
    label: jlpt ? `JLPT ${base.toUpperCase()}` : STAR_LABELS[star] ?? '',
    detail: jlpt
      ? tr('ui.26ff4422', [base.toUpperCase(), total])
      : tr('ui.65940af8', [base.toUpperCase(), total]),
  }
}

/** 语速维度：按 wpm 分档（慢→快）；wpmSuspicious 时返回 null（样本不可信，不误导）。
 *  日语（#38）：单位是内容词（形态素）/分，阈值单独标定；英语沿用 word/min 阈值。 */
export function speedDim(m: LevelMetrics | null, ja = false): LevelDim | null {
  if (!m || m.wpmSuspicious || typeof m.wpm !== 'number' || !(m.wpm > 0)) return null
  const w = m.wpm
  let star: number
  if (ja) {
    if (w < 180) star = 1
    else if (w < 240) star = 2
    else if (w < 300) star = 3
    else if (w < 360) star = 4
    else star = 5
  } else {
    if (w < 100) star = 1
    else if (w < 130) star = 2
    else if (w < 160) star = 3
    else if (w < 200) star = 4
    else star = 5
  }
  return {
    star,
    label: star <= 2 ? tr('ui.7158ec02') : star === 3 ? tr('ui.ac83ede9') : star === 4 ? tr('ui.6218def1') : tr('ui.a409cbcc'),
    detail: ja ? tr('ui.5c795901', [Math.round(w)]) : tr('ui.f17632f0', [Math.round(w)]),
  }
}

/**
 * 听力难度维度（=「听懂要跨过的坎」）：综合语速、填充词密度、句长、OOV 行话量。
 * 这是「词简单但听感难」的具体体现——词汇 ★3 而听力 ★5 就是这类素材。
 * 任一关键指标缺失则不计算（避免用半套数据给结论）。
 */
export function listeningDim(m: LevelMetrics | null): LevelDim | null {
  if (!m) return null
  const has = (v: unknown) => typeof v === 'number' && Number.isFinite(v as number)
  if (!has(m.wpm) || m.wpmSuspicious) return null
  let score = 0
  // 语速（权重最高：听不懂最直接的原因）
  const w = m.wpm as number
  score += w < 100 ? 0 : w < 130 ? 0.6 : w < 160 ? 1.2 : w < 200 ? 1.9 : 2.6
  // 填充词密度（口语化、连读吞音多）
  if (has(m.fillerPct)) {
    const f = m.fillerPct as number
    score += f < 0.03 ? 0 : f < 0.06 ? 0.6 : f < 0.09 ? 1.2 : 1.8
  }
  // 平均句长（长句=结构难跟）
  if (has(m.avgSent)) {
    const a = m.avgSent as number
    score += a < 10 ? 0 : a < 15 ? 0.5 : a < 22 ? 1.0 : 1.6
  }
  // OOV 行话/专名（占比越高越需要背景知识）
  if (has(m.oov) && has(m.tokens) && (m.tokens as number) > 0) {
    const r = (m.oov as number) / (m.tokens as number)
    score += r < 0.01 ? 0 : r < 0.03 ? 0.5 : r < 0.06 ? 1.0 : 1.5
  }
  const star = Math.max(1, Math.min(5, Math.round(score)))
  return {
    star,
    label: star <= 2 ? tr('ui.53f09e40') : star === 3 ? tr('ui.9e90c434') : star === 4 ? tr('ui.9abe8c73') : tr('ui.ef5cc36b'),
    detail: tr('ui.c9a70e40', [Math.round(w), has(m.fillerPct) ? tr('ui.a7b0decd', [(Number(m.fillerPct) * 100).toFixed(1)]) : '', has(m.avgSent) ? tr('ui.8679a24f', [Math.round(Number(m.avgSent))]) : '']),
  }
}

/** 三维一起取（任一为 null 时 UI 跳过该项）；日语只给词汇/语速两维（听力维度阈值是英语口径，不硬套） */
export function levelDims(m: LevelMetrics | null): { key: string; name: string; dim: LevelDim }[] {
  const out: { key: string; name: string; dim: LevelDim }[] = []
  const ja = isJlptBands(m?.bands)
  const v = vocabDim(m)
  const s = speedDim(m, ja)
  const l = ja ? null : listeningDim(m)
  if (v) out.push({ key: 'vocab', name: tr('ui.3bd05d45'), dim: v })
  if (s) out.push({ key: 'speed', name: tr('ui.baeac4af'), dim: s })
  if (l) out.push({ key: 'listen', name: tr('ui.a46b187a'), dim: l })
  return out
}
