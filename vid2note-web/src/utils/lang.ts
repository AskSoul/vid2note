import { trMap } from '@/i18n'
/**
 * 字幕语言工具：视频语言检测（字幕「自动」档与双语副字幕的缺省依据）+ 语言能力矩阵（#38）。
 * 四向判定 zh/en/ja/ko：Han 占比高判中文；假名占比 ≥0.1 判日文（汉字+假名混排，假名是判别性
 * 特征，优先于 Han 判定）；谚文占比 ≥0.1 判韩文；否则英文。阈值与后端
 * SubtitleI18nService.detectLang 保持一致（2026-11-28 同步四向化：旧口径 ja/ko 误判成 en，
 * 会跑 CEFR 判级出垃圾等级 + 副字幕语言假设错乱）。
 * SubLang（zh/en）= 双语字幕的翻译目标语言档位，与 VideoLang（视频源语言）是两个概念。
 */
export type SubLang = 'zh' | 'en'
export type VideoLang = 'zh' | 'en' | 'ja' | 'ko'

export const SUB_LANG_LABEL: Record<SubLang, string> = trMap({ zh: 'ui.4825102b', en: 'ui.945099c9' })

/** 从字幕文本检测视频语言（抽样前 400 句，阈值与后端 SubtitleI18nService.detectLang 保持一致） */
export function detectVideoLang(cues: { t: string }[] | null | undefined): VideoLang {
  if (!cues || !cues.length) return 'en'
  let han = 0
  let kana = 0
  let hangul = 0
  let total = 0
  const sample = cues.slice(0, 400)
  for (const cue of sample) {
    const t = cue.t || ''
    for (let i = 0; i < t.length; ) {
      const cp = t.codePointAt(i)!
      i += cp > 0xffff ? 2 : 1
      if (/\s/.test(String.fromCodePoint(cp))) continue
      total++
      if ((cp >= 0x4e00 && cp <= 0x9fff) || (cp >= 0x3400 && cp <= 0x4dbf)) han++
      else if ((cp >= 0x3040 && cp <= 0x30ff) || (cp >= 0xff66 && cp <= 0xff9d)) kana++
      else if (cp >= 0xac00 && cp <= 0xd7af) hangul++
    }
  }
  if (total <= 0) return 'en'
  if (kana / total >= 0.1) return 'ja'
  if (hangul / total >= 0.1) return 'ko'
  return han / total >= 0.3 ? 'zh' : 'en'
}

/**
 * 语言能力矩阵（#38 首期框架，2026-11-28）：英语特化学习件按语种声明支持面，
 * 不支持的自动隐藏（学习功能栏按钮 + 控制条设置弹层开关），避免非英文视频上出现
 * 死开关（这些功能对非英文文本本就静默空转：Latin-only 词提取/遮罩/音标查无词）。
 * 现状口径（2026-12-15 日语试点）：英语=全支持；**日语=查词/词汇表/挖空/听写**（后端 Kuromoji 分词 +
 * 前端 Intl.Segmenter；词块高亮与整句 IPA 仍隐藏——日文短语匹配/音标数据源未接）；zh/ko=全部隐藏；
 * 通用件照常（转写/总结/AI 讲解/双语字幕/收藏）。
 */
export interface LangCaps {
  /** 词块级高亮（依赖英语词块标注产物） */
  chunkHints: boolean
  /** 整句 IPA（英语音标，他语无对应） */
  sentIpa: boolean
  /** 挖空模式（按空格分词 + Latin 遮罩规则） */
  cloze: boolean
  /** 听写模式（Latin 词级校验） */
  dictation: boolean
  /** 视频词汇表（VocabStep：英文 ECDICT/LLM；日语 Kuromoji+LLM 日汉词条） */
  vocab: boolean
}

const CAPS_EN: LangCaps = { chunkHints: true, sentIpa: true, cloze: true, dictation: true, vocab: true }
const CAPS_NONE: LangCaps = { chunkHints: false, sentIpa: false, cloze: false, dictation: false, vocab: false }
/** 日语试点（#38 2026-12-15）：查词/词汇表/挖空/听写可用；词块高亮与整句 IPA 暂不接 */
const CAPS_JA: LangCaps = { chunkHints: false, sentIpa: false, cloze: true, dictation: true, vocab: true }

/** 语种 → 学习功能支持面：英语全支持、日语试点面、zh/ko 全隐藏；未知（空文稿）按英语渲染兜底（与旧行为一致） */
export function langCapsOf(lang: VideoLang | null | undefined): LangCaps {
  return lang === 'en' ? CAPS_EN : lang === 'ja' ? CAPS_JA : lang === 'zh' || lang === 'ko' ? CAPS_NONE : CAPS_EN
}
