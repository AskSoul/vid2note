/**
 * 听写校验（P1 商品力，对标竞品听写）：整句播放 → 用户打字 → 与字幕句文本对比。
 * 归一化忽略大小写/标点/撇号变体；含英文的句按词序列对比（错误词整词标红），
 * 纯中文句退化为去标点逐字符对比。长度不齐按位置对齐，缺失位记空。
 */

export interface DictWordResult {
  /** 正确侧的词（或字符） */
  expected: string
  /** 用户输入侧的词（或字符）；缺失为空串 */
  got: string
  ok: boolean
}

export interface DictResult {
  words: DictWordResult[]
  allOk: boolean
}

/** 英文词切分（与 words.ts 同规则） */
const WORD_RE = /[A-Za-z][A-Za-z'’\-]*/g

function normEn(w: string): string {
  return w.toLowerCase().replace(/[’]/g, "'")
}

/** 用户输入侧的词序列：只取英文词形态（标点/纯数字不计入对比） */
function wordsOf(text: string): string[] {
  return (text.match(WORD_RE) ?? []).filter((w) => /[A-Za-z]/.test(w))
}

export function checkDictation(expected: string, typed: string): DictResult {
  const exp = expected ?? ''
  const got = typed ?? ''
  // #38 日语试点：含假名的句子即使夹了 Latin 缩写（AI/IT）也走逐字符对比，
  // 否则会被英文词级分支吃掉（日语无空格，词级对齐必然全错）
  const hasKana = /[\u3040-\u30ff]/.test(exp)
  if (!hasKana && /[a-zA-Z]/.test(exp)) {
    // 词级对比
    const e = wordsOf(exp)
    const g = wordsOf(got)
    const n = Math.max(e.length, g.length)
    const words: DictWordResult[] = []
    let allOk = e.length === g.length
    for (let i = 0; i < n; i++) {
      const ev = e[i] ?? ''
      const gv = g[i] ?? ''
      const ok = !!ev && !!gv && normEn(ev) === normEn(gv)
      if (!ok) allOk = false
      words.push({ expected: ev, got: gv, ok })
    }
    return { words, allOk }
  }
  // 纯中文句：去空白与标点后逐字符对比
  const strip = (s: string) => (s.match(/[\u4E00-\u9FFF\u3040-\u30FF\uAC00-\uD7AF]/g) ?? [])
  const e = strip(exp)
  const g = strip(got)
  const n = Math.max(e.length, g.length)
  const words: DictWordResult[] = []
  let allOk = e.length === g.length
  for (let i = 0; i < n; i++) {
    const ev = e[i] ?? ''
    const gv = g[i] ?? ''
    const ok = !!ev && ev === gv
    if (!ok) allOk = false
    words.push({ expected: ev, got: gv, ok })
  }
  return { words, allOk }
}
