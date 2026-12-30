import { shortTime } from '@/utils/format'
import { tsFindRe } from '@/utils/timestamp'
import { speakerLabel } from '@/utils/speaker'
import { groupParagraphs, groupSentences, groupTurns } from '@/utils/transcript'
import { hasMultipleSpeakers } from '@/utils/speaker'
import type { Sentence } from '@/utils/transcript'
import type { Cue } from '@/api/types'
import { t as i18nT } from '@/i18n'

/**
 * 下载内容生成（播放器下载菜单与工作台批量下载共用，保证两处产物口径一致）：
 * 批量下载时由前端按「下载设置」生成后暂存后端打包（后端无句级重组/说话人/双语排版逻辑）。
 */

/** 总结定位时间戳剥除（#56 2026-12-04 收敛到 utils/timestamp 单一真源，【】与 [] 双兼容）。
 *  「保留时间戳」关闭时导出的笔记 Markdown 不带时间戳（格式本身由生成时的「总结定位时间戳格式」
 *  设置决定，导出不改写时间戳格式） */
export function stripSummaryTs(md: string): string {
  return md.replace(tsFindRe(), '')
}

/** 文稿 TXT 选项 */
export interface TranscriptTxtOpts {
  /** 行首带 [m:ss] 时间戳 */
  ts?: boolean
  /** 句首加「说话人N：」前缀（仅多说话人视频有意义，调用方负责判断） */
  spk?: boolean
  /** 文稿双语：句 → 译文行（译文缺失该句回退单语不打断） */
  secMap?: Map<number, string> | null
}

/** 文稿 TXT 纯文本：逐句一行，双语时原句/译文行交替，时间戳加在该句第一行行首 */
export function buildTranscriptTxt(sentences: Sentence[], opts: TranscriptTxtOpts = {}): string {
  const lines: string[] = []
  for (const sn of sentences) {
    const prefix = opts.spk && sn.spk !== undefined ? `${speakerLabel(sn.spk)}${i18nT('common.punct.colon')}` : ''
    lines.push(`${opts.ts ? `[${shortTime(sn.s)}] ` : ''}${prefix}${sn.text}`)
    const sec = opts.secMap?.get(sn.startIdx)
    if (sec) lines.push(sec)
  }
  return lines.join('\n')
}

/** 笔记 Markdown：标题 + 内容总结（keepTs=false 剥除要点时间戳） */
export function buildNoteMarkdown(title: string, summaryMd: string, keepTs: boolean): string {
  const out: string[] = [`# ${title || i18nT('ui.cec2706e')}`, '']
  const summary = (summaryMd || '').trim()
  if (summary) {
    out.push(keepTs ? summary : stripSummaryTs(summary), '')
  }
  return out.join('\n')
}

/* ================= 双语输出（dlPrefs.biTxt/biArticle/biSrt 按类型独立：文稿/文章/SRT 下载逐句附带译文） ================= */

/** 译文整表（cues-i18n 的 zh/en Cue[]，与 cues 等长同序；按 cue.s 起始时间对齐更稳——字幕编辑合并
 *  cue 后索引会移位，时间戳键不变）→ 句级译文 Map（key=sent.startIdx，与文稿 secMap/导出 PDF secTexts
 *  同一契约）：句内逐 cue 拼接（前段 ASCII 结尾且后段 ASCII 字母数字开头补空格，同播放器 joinSentTexts
 *  规则），译文缺失的 cue 回退原文；整句与原文相同的条目不收录（回退态无信息量）。 */
export function buildSentSecMap(
  cues: Cue[],
  sentences: Sentence[],
  trans: Cue[] | null | undefined,
): Map<number, string> {
  const out = new Map<number, string>()
  if (!trans?.length) return out
  const transMap = new Map(trans.map((c) => [c.s, c.t]))
  for (const sent of sentences) {
    let t = ''
    for (let i = sent.startIdx; i <= sent.endIdx; i++) {
      const cue = cues[i]
      if (!cue) continue
      const tr = transMap.get(cue.s)
      const p = (tr && tr.trim()) || cue.t.trim()
      if (!p) continue
      if (t) {
        const last = t.charCodeAt(t.length - 1)
        const first = p.charCodeAt(0)
        const needSpace =
          Number.isFinite(last) && last < 128 && last !== 32 &&
          Number.isFinite(first) && first >= 48 && first < 128
        t += (needSpace ? ' ' : '') + p
      } else {
        t = p
      }
    }
    const text = t.trim()
    if (text && text !== sent.text.trim()) out.set(sent.startIdx, text)
  }
  return out
}

/** 双语 SRT 字符串：每条 cue 主行原文 + 副行译文两行（与播放器画面双语顺序一致）；
 *  译文缺失/为空/与原文相同的条目回退单语不打断。trans=译文整表（按 cue.s 对齐）。 */
export function buildBilingualSrt(cues: Cue[], trans: Cue[] | null | undefined): string {
  const transMap = new Map((trans ?? []).map((c) => [c.s, c.t]))
  const pad = (v: number, w: number) => String(v).padStart(w, '0')
  const fmt = (t: number) =>
    `${pad(Math.floor(t / 3600), 2)}:${pad(Math.floor((t % 3600) / 60), 2)}:${pad(Math.floor(t % 60), 2)},${pad(Math.floor((t % 1) * 1000), 3)}`
  const blocks = cues.map((c, i) => {
    const sec = transMap.get(c.s)?.trim()
    const text = sec && sec !== c.t.trim() ? `${c.t}\n${sec}` : c.t
    return `${i + 1}\n${fmt(c.s)} --> ${fmt(c.e)}\n${text}`
  })
  return blocks.join('\n\n') + '\n'
}

/** 文章 TXT 选项 */
export interface ArticleTxtOpts {
  /** 多说话人=按对话轮次分段（groupTurns），否则按句间停顿分段（groupParagraphs） */
  spkHints?: boolean
  /** 双语：句级译文 Map（每段原文后空一行跟整段译文；段内缺失句回退原文，整段无译文则不附加） */
  secMap?: Map<number, string> | null
  /** 预先算好的句子（批量侧已 groupSentences，传入复用省一次重算；缺省内部重算） */
  sentences?: Sentence[]
}

/** 文章 TXT 纯文本：阅读形态分段（无时间戳，段内句子直接相连）；双语时每段原文后跟整段译文 */
export function buildArticleTxt(cues: Cue[], opts: ArticleTxtOpts = {}): string {
  const sentences = opts.sentences ?? groupSentences(cues)
  const paras =
    opts.spkHints && hasMultipleSpeakers(cues) ? groupTurns(sentences) : groupParagraphs(cues, sentences)
  const sm = opts.secMap
  const blocks: string[] = []
  for (const p of paras) {
    const main = p.map((s) => s.text).join('')
    blocks.push(main)
    if (sm) {
      const sec = p.map((s) => sm.get(s.startIdx) ?? s.text).join('')
      if (sec.trim() && sec !== main) blocks.push(sec)
    }
  }
  return blocks.join('\n\n')
}
