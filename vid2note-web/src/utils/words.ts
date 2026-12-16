/**
 * 句子分词（语言学习模式查词/挖空用）：把句子拆成「可点击的词」与「不可点击的其余部分」两类 token，
 * 保留空白与标点原样。
 * - 英文：拉丁词匹配（含撇号 don't 与连字符 state-of-the-art）；
 * - 日语（#38 日语试点 2026-12-15）：浏览器内置 Intl.Segmenter('ja', word) 分词（ICU 词典，无需前端词典依赖）；
 *   助词/助动词/代词等功能词标记为不可查，汉字词/片假名词/较长的平假名词可查。
 * 环境不支持 Intl.Segmenter 时退化为整句一个不可查 token（功能降级但不崩）。
 */
export interface WordToken {
  text: string
  word: boolean
}

const WORD_RE = /[A-Za-z][A-Za-z'’\-]*/g

/** 日语功能词（助词/助动词/指示词/形式名词）：不参与查词与挖空，保留句子结构可读 */
export const JA_FUNCTION_WORDS = new Set([
  'は', 'が', 'を', 'に', 'で', 'と', 'も', 'の', 'へ', 'や', 'か', 'ね', 'よ', 'な', 'ぞ', 'わ',
  'ば', 'ん', 'だ', 'です', 'ます', 'でした', 'ました', 'ません', 'でしょう', 'だろう',
  'ましょ', 'まし', 'ませ',
  'から', 'まで', 'より', 'など', 'って', 'という', 'ている', 'てる', 'た', 'て', 'し', 'れ', 'さ',
  'ない', 'ある', 'いる', 'する', 'こと', 'もの', 'ため', 'よう', 'そう', 'どう',
  'この', 'その', 'あの', 'どの', 'ここ', 'そこ', 'あそこ', 'どこ', 'これ', 'それ', 'あれ', 'どれ',
])

/** 日语文字（假名/汉字） */
const JA_CHAR_RE = /[\u3040-\u30ff\u3400-\u9fff]/

/** 含日语文字 */
export function hasJapanese(s: string | null | undefined): boolean {
  return !!s && JA_CHAR_RE.test(s)
}

interface Seg { segment: string }
type SegmenterCtor = new (locales?: string, options?: { granularity: 'word' }) => {
  segment(input: string): Iterable<Seg>
}

const Segmenter = (Intl as unknown as { Segmenter?: SegmenterCtor }).Segmenter

/** 日语片段是否可查/可挖：汉字词、片假名词、≥2 字且非功能词的平假名词 */
function isJaWord(seg: string): boolean {
  const t = seg.trim()
  if (!t || !JA_CHAR_RE.test(t)) return false
  if (JA_FUNCTION_WORDS.has(t)) return false
  if (/[\u3400-\u9fff\u30a0-\u30ff]/.test(t)) return true // 含汉字或片假名
  return t.length >= 2 // 平假名词：单字多为助词/活用尾
}

/** 句子 → token 数组（word=true 的 token 可作为查词/挖空目标） */
export function splitWords(text: string, lang?: string | null): WordToken[] {
  return lang === 'ja' ? splitJa(text) : splitLatin(text)
}

function splitLatin(text: string): WordToken[] {
  const out: WordToken[] = []
  let last = 0
  for (const m of text.matchAll(WORD_RE)) {
    const i = m.index ?? 0
    if (i > last) out.push({ text: text.slice(last, i), word: false })
    out.push({ text: m[0], word: true })
    last = i + m[0].length
  }
  if (last < text.length) out.push({ text: text.slice(last), word: false })
  return out
}

function splitJa(text: string): WordToken[] {
  if (!Segmenter) return [{ text, word: false }]
  const seg = new Segmenter('ja', { granularity: 'word' })
  const out: WordToken[] = []
  for (const s of seg.segment(text)) {
    const t = s.segment
    if (!t) continue
    // 拉丁词（AI/IT 等）照常可查；日语片段按内容词规则；空白/标点不可查
    const word = isJaWord(t) || (/^[A-Za-z][A-Za-z'’\-]*$/.test(t) && t.length > 1)
    out.push({ text: t, word })
  }
  return out
}

/** token 是否值得查词：英文沿用旧规则；日语按内容词规则（功能词/标点/数字不可查） */
export function isLookupable(token: string, lang?: string | null): boolean {
  if (lang === 'ja') {
    if (!token) return false
    if (/^[A-Za-z][A-Za-z'’\-]*$/.test(token)) return token.length > 1
    return isJaWord(token)
  }
  return /^[A-Za-z][A-Za-z'’\-]*$/.test(token) && token.length > 1
}
