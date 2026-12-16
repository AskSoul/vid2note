/**
 * 挖空模式（P1 商品力，对标竞品 cloze）：主行按词遮蔽，点击遮罩揭示。
 * 遮词规则 = 排除通用高频 stopword（功能词不遮，保句子结构可读）
 *          + 排除视频内高频词（vocab.json count≥3，本视频反复出现的词不算「要回忆的词」）。
 * 纯前端判定，无产物依赖（无 vocab 时退化为纯 stopword 表）。
 * #38 日语试点：日语句由 words.ts 的 Intl.Segmenter 分词，功能词已在分词层排除，这里补兜底。
 */
import { JA_FUNCTION_WORDS } from './words'

/** 通用高频功能词表（约 70 词：冠词/介词/代词/助动词/系动词/常用动词）：挖空模式下保留显示 */
const STOPWORDS = new Set([
  'the', 'of', 'and', 'a', 'an', 'to', 'in', 'on', 'at', 'by', 'for', 'with', 'from', 'as', 'or', 'but', 'not', 'no',
  'is', 'was', 'are', 'were', 'be', 'been', 'being', 'am', 'do', 'does', 'did', 'done', 'have', 'has', 'had',
  'will', 'would', 'can', 'could', 'should', 'shall', 'may', 'might', 'must',
  'it', 'its', 'this', 'that', 'these', 'those', 'there', 'here',
  'i', 'me', 'my', 'we', 'us', 'our', 'you', 'your', 'he', 'him', 'his', 'she', 'her', 'they', 'them', 'their',
  'so', 'if', 'then', 'than', 'when', 'what', 'which', 'who', 'how', 'why', 'where',
  'all', 'also', 'just', 'about', 'up', 'out', 'very', 'too',
])

/** 视频内出现 ≥3 次的词不遮（vocab.json count 加权；无 vocab 时此条不生效） */
const FREQ_KEEP_THRESHOLD = 3

/** 该词是否应被遮住：非字母开头（数字/标点）不遮、stopword 不遮、视频高频词不遮。
 *  日语（#38）：调用方只传 word=true 的内容词 token；功能词已在分词层排除，这里再兜底一次。 */
export function shouldMask(word: string | undefined, freq: Map<string, number> | null | undefined): boolean {
  const raw = (word ?? '').trim()
  if (!raw) return false
  // 日语/中文：功能词不遮；其余内容词按视频词频（surface 与词典形可能不同，命中不到就照遮）
  if (/[\u3040-\u30ff\u3400-\u9fff]/.test(raw)) {
    if (JA_FUNCTION_WORDS.has(raw)) return false
    if (freq && (freq.get(raw) ?? 0) >= FREQ_KEEP_THRESHOLD) return false
    return true
  }
  const w = raw.toLowerCase()
  if (!/^[a-z]/.test(w)) return false
  if (STOPWORDS.has(w)) return false
  if (freq && (freq.get(w) ?? 0) >= FREQ_KEEP_THRESHOLD) return false
  return true
}
