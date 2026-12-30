import type { Cue } from '@/api/types'
import { t as tr } from '@/i18n'

/**
 * 文稿句子重组：后端规整保证句末标点（。！？…，可带收尾引号）只出现在 cue 结尾，
 * 据此把 cue 流重组为完整句子——字幕列表一行一句、文章模式一段多句共用。
 * 无标点来源（个别平台字幕）按宽度上限在 cue 边界截断兜底。
 */

/** 一句：覆盖 [startIdx..endIdx] 区间的 cue，s/e 为首尾时间，text 为拼接文本；
 *  spk=说话人编号（取句首 cue，说话人分离转写时显示徽标；undefined=无说话人信息） */
export interface Sentence {
  startIdx: number
  endIdx: number
  s: number
  e: number
  text: string
  spk?: number
}

/** 显示宽度：CJK/全角记 1、半角记 0.5（与后端 TranscribeStep.width 同口径） */
function width(text: string): number {
  let w = 0
  for (const ch of text) {
    const c = ch.codePointAt(0) ?? 0
    const full = (c >= 0x2e80 && c <= 0x9fff) || (c >= 0xac00 && c <= 0xd7af) || (c >= 0xff00 && c <= 0xffef)
    w += full ? 1 : 0.5
  }
  return w
}

/** 拼接空格判定（joinText 与前缀宽度计算共用，两处口径必须一致）：
 *  前段 ASCII 结尾且后段 ASCII 字母/数字开头时补空格（英文句子直接相连会糊成一词）；
 *  小数续接（前段以 "数字." 结尾、后段以数字开头，ASR 把 "0.01" 劈成两条 cue）不补空格 */
function needJoinSpace(prevLast: number, nextFirst: number): boolean {
  if (!Number.isFinite(prevLast) || prevLast >= 128 || prevLast === 32) return false
  if (!Number.isFinite(nextFirst) || nextFirst < 48 || nextFirst >= 128) return false
  if (prevLast === 46 && nextFirst >= 48 && nextFirst <= 57) return false
  return true
}

function joinText(prev: string, next: string): string {
  const last = prev.length ? prev.charCodeAt(prev.length - 1) : NaN
  const first = next.length ? next.charCodeAt(0) : NaN
  return prev + (needJoinSpace(last, first) ? ' ' : '') + next
}

const SENTENCE_FINAL_TAIL = /[.。！？!?…]["'”’』」）)]{0,3}$/

/** 称谓/缩写结尾（"Dr." "Mr." "Prof." "Anna L." 前的 "Dr." 这类）：句点属于缩写而非句末，
 *  不收句——否则 "…introducing Dr." + "Anna Lembke." 会被劈成两句。无大小写限制（部分平台字幕全小写）。
 *  只收后接人名/编号的称谓与符号缩写；"etc." 等可自然结句的不入列；"St."（Saint/street 两义）不入列 */
const HONORIFIC_ABBREV_TAIL =
  /\b(?:Dr|Mr|Mrs|Ms|Miss|Prof|Sr|Jr|Rev|Hon|Gen|Col|Sgt|Capt|Lt|Sen|Gov|Pres|Rep|Mt|No|vs|Ave)\.$/i

/** 尾 token 是否首字母缩写（"C." "C.S." "U.S."）：句点属于缩写而非句末，
 *  否则 "C. S. Lewis once described…" 会被收成 C. / S. / Lewis… 三条假句子 */
function endsWithInitials(trim: string): boolean {
  const m = /\S+$/.exec(trim)
  if (!m) return false
  return /^(?:[A-Za-z]\.)+[A-Za-z]?\.?$/.test(m[0])
}

/** 子句级标点结尾（逗号/顿号/分号/冒号，可带收尾引号）——兜底截断优先落在这种边界 */
const CLAUSE_BREAK_TAIL = /[,，;；、：:]["'”’』」）)]{0,3}$/

/** 句子长度软上限（≈字幕列表两行容量）：到达后等不来句末标点就就地收句 */
const MAX_SENTENCE_WIDTH = 40
/** 句子长度硬上限：软上限到达时，若前方句末标点能把句子补全且总宽不超过此值，就等完整句再收
 *  （英文口语长句远超 40 半角宽，40 处硬截会把完整句子拦腰断成两行——本次截断的根因；
 *  96 ≈ 32 个英文词 / 96 汉字，实测最长正常句 84 宽） */
const MAX_SENTENCE_HARD_WIDTH = 96

/** cue 流 → 完整句子（遇到以句末标点结尾的 cue 收句；无标点按宽度兜底） */
export function groupSentences(cues: Cue[]): Sentence[] {
  const out: Sentence[] = []
  let start = 0
  let text = ''
  let w = 0
  const flush = (endIdx: number) => {
    const s = cues[start]
    const e = cues[endIdx]
    out.push({
      startIdx: start,
      endIdx,
      s: s.s,
      e: e.e > s.s ? e.e : s.s,
      text,
      spk: s.spk,
    })
    start = endIdx + 1
    text = ''
    w = 0
  }
  if (!cues.length) return out
  /** cue i 是否真正句末：句末标点结尾，且非小数劈开/称谓缩写（句点另有含义） */
  function isSentenceFinal(i: number): boolean {
    const trim = cues[i].t.trim()
    if (!SENTENCE_FINAL_TAIL.test(trim)) return false
    if (HONORIFIC_ABBREV_TAIL.test(trim)) return false
    // 首字母缩写结尾（"C." "C.S."）：后接 cue 以大写字母开头（人名）时不收句；无后继按句末处理
    if (endsWithInitials(trim)) {
      const nxt = i + 1 < cues.length ? cues[i + 1].t.trim() : ''
      if (nxt && /^[A-Z]/.test(nxt)) return false
    }
    // 小数被 cue 边界劈开（"…就0."+"01…"）：结尾句点是小数点，不收句。
    // 仅限无缝 cue（ASR 劈开小数中间不停顿，gap<0.3s）——"…at 3."+"5 seconds…" 这类
    // 带换气停顿的真句末不误并
    if (/\d\.$/.test(trim) && i + 1 < cues.length && /^\d/.test(cues[i + 1].t.trim()) && cues[i + 1].s - cues[i].e < 0.3) {
      return false
    }
    return true
  }
  // nextFinal[i] / nextBreak[i]：从 cue i 起第一个句末/子句级标点 cue 下标（含 i），无则 -1。
  // 编辑拆行标记（cue.brk=true）视同句末：拆出的行通常无标点，不视同会被宽度兜底并回一句
  const isFinal = (i: number): boolean => isSentenceFinal(i) || cues[i].brk === true
  const nextFinal = new Array<number>(cues.length + 1).fill(-1)
  const nextBreak = new Array<number>(cues.length + 1).fill(-1)
  for (let i = cues.length - 1; i >= 0; i--) {
    nextFinal[i] = isFinal(i) ? i : nextFinal[i + 1]
    nextBreak[i] = CLAUSE_BREAK_TAIL.test(cues[i].t.trim()) ? i : nextBreak[i + 1]
  }
  // 全局前缀宽度（prefixW[i+1] = cue 0..i 拼接文本宽）。拼接空格只依赖相邻 cue 首尾
  // 字符，与拼接起点无关，故任意句内区间宽度 = prefixW 差值，O(1) 查询
  const prefixW = new Array<number>(cues.length + 1).fill(0)
  for (let i = 0; i < cues.length; i++) {
    let add = width(cues[i].t)
    if (i) {
      const last = cues[i - 1].t.length ? cues[i - 1].t.charCodeAt(cues[i - 1].t.length - 1) : NaN
      const first = cues[i].t.length ? cues[i].t.charCodeAt(0) : NaN
      if (needJoinSpace(last, first)) add += 0.5
    }
    prefixW[i + 1] = prefixW[i] + add
  }
  for (let i = 0; i < cues.length; i++) {
    // 说话人变化处强制收句（说话人分离转写）：徽标按句首 cue 取说话人，跨人句会标错人
    const spkStart = cues[start].spk
    if (text && cues[i].spk !== undefined && spkStart !== undefined && cues[i].spk !== spkStart) {
      flush(i - 1)
    }
    const t = cues[i].t
    text = text ? joinText(text, t) : t
    w = width(text)
    if (isSentenceFinal(i)) {
      flush(i)
      continue
    }
    if (w >= MAX_SENTENCE_WIDTH && !completesAhead(i)) {
      // 等不来句末标点：本 cue 是子句边界就地收；否则等最近的子句边界（不超硬上限时），
      // 避免兜底截断落在短语中间；连子句边界也等不到才在当前 cue 边界截断
      if (!CLAUSE_BREAK_TAIL.test(t.trim()) && breaksAhead(i)) {
        continue
      }
      flush(i)
    }
  }
  if (text) flush(cues.length - 1)
  return out

  /** 软上限到达时前方能否在硬上限内等到句末标点（等得到就保完整句，等不到才兜底截断） */
  function completesAhead(i: number): boolean {
    const nf = i + 1 < cues.length ? nextFinal[i + 1] : -1
    if (nf === -1) return false
    return prefixW[nf + 1] - prefixW[start] <= MAX_SENTENCE_HARD_WIDTH
  }

  /** 等不到句末时前方是否有可等的子句边界：不越过下一个句末 cue、补到它不超硬上限 */
  function breaksAhead(i: number): boolean {
    const cb = i + 1 < cues.length ? nextBreak[i + 1] : -1
    if (cb === -1) return false
    const nf = nextFinal[i + 1]
    if (nf !== -1 && cb > nf) return false
    return prefixW[cb + 1] - prefixW[start] <= MAX_SENTENCE_HARD_WIDTH
  }
}

/** 每个 cue 所属句子下标（高亮/滚动映射用） */
export function cueSentenceMap(sentences: Sentence[], cueCount: number): number[] {
  const map = new Array<number>(cueCount).fill(0)
  sentences.forEach((sent, si) => {
    for (let i = sent.startIdx; i <= sent.endIdx; i++) map[i] = si
  })
  return map
}

/**
 * 编辑整句文本：把句子覆盖的多个 cue 合并替换。新语义（编辑器按行编辑）：
 * - 文本含换行 → 按行拆成多条 cue（时间按字符占比在句区间内分配）——一句拆多句；
 * - 整句删空（全空行）→ 删除这句的全部 cue；
 * - 单行 → 与旧逻辑一致，替换为单 cue（s/e 取首尾）。
 * 句首 cue 下标（startIdx）不变 → 收藏/笔记的句子标识保持稳定（删行/拆行后随 cue 流整体重排）。
 */
export function mergeSentenceText(cues: Cue[], sent: Sentence, newText: string): Cue[] {
  const lines = newText
    .split('\n')
    .map((l) => l.trim())
    .filter((l) => l.length > 0)
  const head = cues.slice(0, sent.startIdx)
  const tail = cues.slice(sent.endIdx + 1)
  if (!lines.length) return [...head, ...tail] // 整句删空 = 删除这条字幕
  if (lines.length === 1) {
    return [...head, { s: sent.s, e: cues[sent.endIdx].e, t: lines[0], spk: sent.spk }, ...tail]
  }
  // 多行（换行拆句）：按字符占比在 [sent.s, 句尾] 区间内分配时间；非末行 cue 标 brk=true 强制句边界
  // （拆出的行通常没有句末标点，不标记会被 groupSentences 的宽度兜底并回一句——单句复读/句跳转回不到拆句粒度；
  //  末行保留其自身文本的结尾状态，若它带句末标点自然收句，不带则由后续宽度兜底接管）
  const span = Math.max(cues[sent.endIdx].e - sent.s, 0.2)
  const total = lines.reduce((a, l) => a + Math.max(l.length, 1), 0)
  let t = sent.s
  const made: Cue[] = lines.map((line, i) => {
    const d = i === lines.length - 1 ? cues[sent.endIdx].e - t : (span * Math.max(line.length, 1)) / total
    const cue: Cue = { s: Math.round(t * 100) / 100, e: Math.round((t + d) * 100) / 100, t: line, spk: sent.spk }
    if (i < lines.length - 1) cue.brk = true
    t += d
    return cue
  })
  return [...head, ...made, ...tail]
}

/**
 * 讲解选句点选（连续区间模型，文稿/全屏板块共用）：
 * - 空选时点任意句 → 选中该句；
 * - 点已选区间之外的句子 → 自动补齐中间句（区间向点击侧扩展，如已选第 1 句再点第 5 句 → 1-5 全勾）；
 * - 点已选句 → 该句及其后（列表顺序）的已选句全部取消（点区间首句=清空、点末句=只取消末句）；
 * 一次最多 maxCount 句，超限返回提示语。ok=false 且无 msg 时为无效点击（句子不在列表）。
 */
export function applyPickRange(
  picked: Set<number>,
  sentences: Sentence[],
  sentIdx: number,
  maxCount = 10,
): { ok: boolean; next?: Set<number>; msg?: string } {
  const orderMap = new Map<number, number>()
  sentences.forEach((s, i) => orderMap.set(s.startIdx, i))
  const order = orderMap.get(sentIdx)
  if (order === undefined) return { ok: false }
  // 点已选句：该句及之后全部取消
  if (picked.has(sentIdx)) {
    const next = new Set<number>()
    for (const s of picked) {
      const o = orderMap.get(s)
      if (o !== undefined && o < order) next.add(s)
    }
    return { ok: true, next }
  }
  // 点未选句：把已选区间与点击句之间的缺口全部补上
  let lo = order
  let hi = order
  for (const s of picked) {
    const o = orderMap.get(s)
    if (o === undefined) continue
    if (o < lo) lo = o
    if (o > hi) hi = o
  }
  if (hi - lo + 1 > maxCount) {
    return { ok: false, msg: tr('ui.5f4a9b53', [maxCount]) }
  }
  const next = new Set<number>()
  for (let i = lo; i <= hi; i++) next.add(sentences[i].startIdx)
  return { ok: true, next }
}

/**
 * 文章分段：以句子为单位、按句间停顿（话题换气）划分，不在句子中间断开。
 * 阈值自适应全片语速：强停顿 = max(0.7s, P75×1.5)（只有明显高于日常换气的停顿才强制断段）；
 * 辅以「小换气 + 段落已成形（≥3 句）」和段长兜底（≥8 句，只在句界断）。
 * 阈值经任务 104/112/95 实测数据模拟调优：段落以 2-5 句为主、顶格段 <10%。
 */
export function groupParagraphs(cues: Cue[], sentences: Sentence[]): Sentence[][] {
  if (!sentences.length) return []
  const endOf = (sent: Sentence) => {
    const c = cues[sent.endIdx]
    return c.e > c.s ? c.e : c.s
  }
  const gaps: number[] = []
  for (let i = 1; i < sentences.length; i++) {
    gaps.push(sentences[i].s - endOf(sentences[i - 1]))
  }
  const sorted = [...gaps].sort((a, b) => a - b)
  const p75 = sorted.length ? sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * 0.75))] : 0
  const strongPause = Math.max(0.7, p75 * 1.5)

  const paras: Sentence[][] = []
  let cur: Sentence[] = []
  for (let i = 0; i < sentences.length; i++) {
    if (cur.length) {
      const gap = sentences[i].s - endOf(cur[cur.length - 1])
      const breakPara =
        gap >= strongPause || // 话题级停顿
        (gap >= 0.25 && cur.length >= 3) || // 小换气且段落已成形
        cur.length >= 8 // 无停顿长兜底（只在句界断）
      if (breakPara) {
        paras.push(cur)
        cur = []
      }
    }
    cur.push(sentences[i])
  }
  if (cur.length) paras.push(cur)
  return paras
}

/**
 * 对话轮次分组（文章模式多说话人排版，2026-11-04）：连续同说话人的句子合为一轮，
 * 说话人变化即断轮——不同发言人的话不再堆进同一段；轮首渲染说话人徽标。
 * 无说话人信息的句子（spk undefined）自成断点（避免错并进别人轮次）。
 */
export function groupTurns(sentences: Sentence[]): Sentence[][] {
  const turns: Sentence[][] = []
  let cur: Sentence[] = []
  let curSpk: number | undefined
  for (const s of sentences) {
    if (cur.length && s.spk !== curSpk) {
      turns.push(cur)
      cur = []
    }
    if (!cur.length) curSpk = s.spk
    cur.push(s)
  }
  if (cur.length) turns.push(cur)
  return turns
}
