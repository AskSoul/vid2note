package com.vid2note.learn;

import com.atilika.kuromoji.ipadic.Token;
import com.atilika.kuromoji.ipadic.Tokenizer;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/**
 * 日语文本工具（#38 日语试点，2026-12-15）：Kuromoji(IPADIC) 分词 + 内容词过滤 + 假名归一。
 * <p>
 * 用途：VocabStep 日语词频/词表、DictService 日语查词的词形还原、LevelService 的 JLPT 词表覆盖率判级。
 * 词典随 kuromoji-ipadic 依赖内置（IPADIC），不需要外部进程或模型文件；Tokenizer 实例较重，
 * 按线程缓存复用（分词过程无共享可变态，ThreadLocal 避免并发争用）。
 * <p>
 * 术语：surface=原文词形，base=词典形（辞書形，Kuromoji 的 baseForm），reading=片假名读音。
 */
public final class JaText {

    private JaText() {
    }

    /** 分词结果（reading 为片假名，可能为空串；pos1/pos2 为 IPADIC 词性层级） */
    public record Token(String surface, String base, String reading, String pos1, String pos2) {
        /** 是否学习向「内容词」：名词/动词/形容词/副词/连体词（排除助词/助动词/代词/数词/非自立） */
        public boolean content() {
            return isContent(pos1, pos2);
        }
    }

    private static final ThreadLocal<Tokenizer> TOKENIZER = ThreadLocal.withInitial(Tokenizer::new);

    /** 含假名（平/片/半角片）或汉字：仅作日语路由提示；中文也含汉字，任务语言最终以 video_task.lang 为准 */
    public static boolean containsJapanese(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (isKana(cp) || isHan(cp)) {
                return true;
            }
        }
        return false;
    }

    /** 含假名：日语判别性特征（纯汉字词与中文同形，不能作为唯一依据） */
    public static boolean containsKana(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (isKana(cp)) {
                return true;
            }
        }
        return false;
    }

    /** 分词；空白与符号也会返回 token，调用方按需过滤 */
    public static List<Token> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<Token> out = new ArrayList<>();
        for (com.atilika.kuromoji.ipadic.Token t : TOKENIZER.get().tokenize(text)) {
            String surface = t.getSurface();
            if (surface == null || surface.isBlank()) {
                continue;
            }
            String base = t.getBaseForm();
            if (base == null || base.isBlank() || "*".equals(base)) {
                base = surface;
            }
            String reading = t.getReading();
            out.add(new Token(surface, base, reading == null ? "" : reading,
                    nullToEmpty(t.getPartOfSpeechLevel1()), nullToEmpty(t.getPartOfSpeechLevel2())));
        }
        return out;
    }

    /** 内容词判定（IPADIC 词性）：名词排除非自立/代名词/数词；动词/形容词排除非自立；副词/连体词保留 */
    public static boolean isContent(String pos1, String pos2) {
        if (pos1 == null) {
            return false;
        }
        return switch (pos1) {
            case "名詞" -> !"非自立".equals(pos2) && !"代名詞".equals(pos2) && !"数詞".equals(pos2);
            case "動詞", "形容詞" -> !"非自立".equals(pos2);
            case "副詞", "連体詞" -> true;
            default -> false;
        };
    }

    /** 片假名 → 平假名（长音符与未知字符原样保留） */
    public static String toHiragana(String kana) {
        if (kana == null || kana.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(kana.length());
        for (int i = 0; i < kana.length(); i++) {
            char c = kana.charAt(i);
            if (c >= '\u30a1' && c <= '\u30f6') {
                sb.append((char) (c - 0x60));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 查询词 → 词典形：优先第一个内容词的 base，其次第一个词的 base，最后原文 */
    public static String baseOf(String word) {
        if (word == null || word.isBlank()) {
            return "";
        }
        List<Token> toks = tokenize(word);
        for (Token t : toks) {
            if (t.content()) {
                return t.base();
            }
        }
        return toks.isEmpty() ? word.trim() : toks.get(0).base();
    }

    /** 索引归一：NFC 归一 + 去首尾空白；含拉丁字母时小写（日文假名/汉字不受影响） */
    public static String normalize(String s) {
        if (s == null) {
            return "";
        }
        String n = Normalizer.normalize(s, Normalizer.Form.NFC).trim();
        if (n.chars().anyMatch(c -> (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))) {
            n = n.toLowerCase(java.util.Locale.ROOT);
        }
        return n;
    }

    private static boolean isKana(int cp) {
        return (cp >= 0x3040 && cp <= 0x30ff) || (cp >= 0xff66 && cp <= 0xff9d)
                || (cp >= 0x31f0 && cp <= 0x31ff);
    }

    private static boolean isHan(int cp) {
        return (cp >= 0x4e00 && cp <= 0x9fff) || (cp >= 0x3400 && cp <= 0x4dbf);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
