package com.vid2note.task;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 翻译输出目标语言确定性校验（2026-12-29 #105 同步修复）：
 * 剥离代码块/行内代码/URL/HTML 标签后按文字脚本统计——
 * en 要求拉丁字母且 CJK 等非拉丁占比低；zh 要求 CJK 占比达标；ja 允许假名或汉字；ko 要求 Hangul（可含汉字）。
 * 无字母文本（纯数字/符号/URL/代码块）跳过校验；纯专有名词（如 DeepSeek R1）保留允许；
 * 目标语言与待翻译块不同却原样返回视为失败。纯逻辑无 IO，供 TaskTranslationService 与单测共用。
 */
public final class TranslationLanguageSupport {

    public static final double EN_NON_LATIN_MAX_RATIO = 0.25;
    public static final double ZH_CJK_MIN_RATIO = 0.3;
    public static final double JA_MIN_RATIO = 0.2;
    public static final double KO_MIN_RATIO = 0.2;
    private static final double DETECT_ZH_MIN_RATIO = 0.2;

    private static final Pattern FENCED_CODE = Pattern.compile("(?s)```.*?```|~~~.*?~~~");
    private static final Pattern INLINE_CODE = Pattern.compile("`[^`]*`");
    private static final Pattern URL = Pattern.compile("(?i)https?://\\S+|www\\.\\S+");
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern SENTENCE_PUNCT = Pattern.compile("[.!?。！？;；]");
    private static final Pattern MD_HEADING = Pattern.compile("^\\s*#{1,6}\\s*");
    private static final Pattern MD_LIST = Pattern.compile("^\\s*[-*+]\\s+");
    private static final Pattern MD_MARKUP = Pattern.compile("[`#*_>~\\[\\]()（）\"'“”‘’：:、，,/\\\\|]");
    private static final Set<String> CONNECTORS = Set.of(
            "of", "and", "the", "for", "de", "van", "von", "der", "la", "le", "to", "in");

    private TranslationLanguageSupport() {
    }

    private record Counts(int latin, int cjk, int kana, int hangul, int other) {
        int total() {
            return latin + cjk + kana + hangul + other;
        }
    }

    /** 归一语言码（接受 zh/en/ja/ko 与显示名）；未知返回 null（跳过校验） */
    public static String normalizeLang(String lang) {
        if (lang == null) {
            return null;
        }
        return switch (lang.trim().toLowerCase(Locale.ROOT)) {
            case "zh", "中文" -> "zh";
            case "en", "english" -> "en";
            case "ja", "日本語" -> "ja";
            case "ko", "한국어" -> "ko";
            default -> null;
        };
    }

    /** 输出文本是否符合目标语言（无字母/纯专有名词跳过校验） */
    public static boolean matches(String lang, String text) {
        String code = normalizeLang(lang);
        if (code == null) {
            return true;
        }
        Counts c = counts(text);
        int total = c.total();
        if (total == 0 || isProperNounLike(text)) {
            return true;
        }
        double latin = (double) c.latin() / total;
        double cjk = (double) c.cjk() / total;
        double kana = (double) c.kana() / total;
        double hangul = (double) c.hangul() / total;
        return switch (code) {
            case "en" -> c.latin() > 0 && 1 - latin <= EN_NON_LATIN_MAX_RATIO;
            case "zh" -> c.cjk() > 0 && c.cjk() >= c.kana() && c.cjk() >= c.hangul() && cjk >= ZH_CJK_MIN_RATIO;
            case "ja" -> c.cjk() + c.kana() > 0 && cjk + kana >= JA_MIN_RATIO;
            case "ko" -> c.hangul() > 0 && hangul + cjk >= KO_MIN_RATIO;
            default -> true;
        };
    }

    /** 翻译结果校验：目标语言匹配，且不能在不同语言时原样返回待翻译文本（纯专有名词除外） */
    public static boolean isValidTranslation(String lang, String source, String output) {
        String code = normalizeLang(lang);
        if (code == null) {
            return true;
        }
        if (sameText(source, output)) {
            if (counts(output).total() == 0) {
                return true;
            }
            return matches(code, source) || isProperNounLike(output);
        }
        return matches(code, output);
    }

    /** 推断文本主语言（zh/en/ja/ko）；无字母/无法判断返回 null */
    public static String detect(String text) {
        Counts c = counts(text);
        int total = c.total();
        if (total == 0) {
            return null;
        }
        if (c.kana() > 0 && (double) (c.kana() + c.cjk()) / total >= JA_MIN_RATIO) {
            return "ja";
        }
        if (c.hangul() > 0 && (double) (c.hangul() + c.cjk()) / total >= KO_MIN_RATIO) {
            return "ko";
        }
        if (c.cjk() > 0 && (double) c.cjk() / total >= DETECT_ZH_MIN_RATIO) {
            return "zh";
        }
        if (c.latin() > 0 && (double) (total - c.latin()) / total <= EN_NON_LATIN_MAX_RATIO) {
            return "en";
        }
        return null;
    }

    private static String stripNoise(String text) {
        if (text == null) {
            return "";
        }
        String s = FENCED_CODE.matcher(text).replaceAll(" ");
        s = INLINE_CODE.matcher(s).replaceAll(" ");
        s = URL.matcher(s).replaceAll(" ");
        return HTML_TAG.matcher(s).replaceAll(" ");
    }

    private static Counts counts(String text) {
        String s = stripNoise(text);
        int latin = 0, cjk = 0, kana = 0, hangul = 0, other = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isLetter(cp)) {
                continue;
            }
            switch (Character.UnicodeScript.of(cp)) {
                case LATIN -> latin++;
                case HAN -> cjk++;
                case HIRAGANA, KATAKANA -> kana++;
                case HANGUL -> hangul++;
                default -> other++;
            }
        }
        return new Counts(latin, cjk, kana, hangul, other);
    }

    /** 短纯拉丁专有名词/技术名（DeepSeek R1、OpenAI GPT、VS Code 等）：保留允许 */
    private static boolean isProperNounLike(String text) {
        String s = stripNoise(text);
        Counts c = counts(s);
        if (c.total() == 0 || c.cjk() + c.kana() + c.hangul() + c.other() > 0 || SENTENCE_PUNCT.matcher(s).find()) {
            return false;
        }
        String cleaned = MD_HEADING.matcher(s.trim()).replaceFirst("");
        cleaned = MD_LIST.matcher(cleaned).replaceFirst("");
        cleaned = MD_MARKUP.matcher(cleaned).replaceAll(" ").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty() || c.latin() > 40) {
            return false;
        }
        String[] tokens = cleaned.split(" ");
        if (tokens.length > 4) {
            return false;
        }
        boolean strong = false;
        for (String tok : tokens) {
            if (!tok.matches("[A-Za-z0-9][A-Za-z0-9.\\-+&]*")) {
                return false;
            }
            if (tok.matches("\\d+")) {
                continue;
            }
            boolean connector = CONNECTORS.contains(tok.toLowerCase(Locale.ROOT));
            if (!Character.isUpperCase(tok.charAt(0)) && !connector) {
                return false;
            }
            strong = strong || hasStrongMarker(tok);
        }
        return strong;
    }

    private static boolean hasStrongMarker(String tok) {
        if (tok.matches(".*\\d.*")) {
            return true;
        }
        if (tok.length() >= 2 && tok.equals(tok.toUpperCase(Locale.ROOT))) {
            return true;
        }
        for (int i = 1; i < tok.length(); i++) {
            if (Character.isUpperCase(tok.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameText(String a, String b) {
        return norm(a).equals(norm(b));
    }

    private static String norm(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }
}