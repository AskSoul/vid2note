package com.vid2note.learn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 音标工具（2026-12-25 从 DictLibraryService 拆出）：
 * ARPAbet → IPA（CMU 词典下载/导入与 AI 音标补全共用）、IPA 白名单校验、ICIBA 记法归一化。
 * 纯静态无状态，DictLibraryService / LlmDictService / DictPhoneticsTest 共用。
 */
public final class DictPhonetics {

    private DictPhonetics() {
    }

    // ================= CMU 美式音标（BSD 可商用，13.4 万词，ARPAbet → IPA） =================

    private static final java.util.Map<String, String> ARPABET_IPA = java.util.Map.ofEntries(
            java.util.Map.entry("AA", "ɑ"), java.util.Map.entry("AE", "æ"), java.util.Map.entry("AH", "ʌ"), java.util.Map.entry("AO", "ɔ"),
            java.util.Map.entry("AW", "aʊ"), java.util.Map.entry("AY", "aɪ"), java.util.Map.entry("B", "b"), java.util.Map.entry("CH", "tʃ"),
            java.util.Map.entry("D", "d"), java.util.Map.entry("DH", "ð"), java.util.Map.entry("EH", "ɛ"), java.util.Map.entry("ER", "ɝ"),
            java.util.Map.entry("EY", "eɪ"), java.util.Map.entry("F", "f"), java.util.Map.entry("G", "ɡ"), java.util.Map.entry("HH", "h"),
            java.util.Map.entry("IH", "ɪ"), java.util.Map.entry("IY", "i"), java.util.Map.entry("JH", "dʒ"), java.util.Map.entry("K", "k"),
            java.util.Map.entry("L", "l"), java.util.Map.entry("M", "m"), java.util.Map.entry("N", "n"), java.util.Map.entry("NG", "ŋ"),
            java.util.Map.entry("OW", "oʊ"), java.util.Map.entry("OY", "ɔɪ"), java.util.Map.entry("P", "p"), java.util.Map.entry("R", "r"),
            java.util.Map.entry("S", "s"), java.util.Map.entry("SH", "ʃ"), java.util.Map.entry("T", "t"), java.util.Map.entry("TH", "θ"),
            java.util.Map.entry("UH", "ʊ"), java.util.Map.entry("UW", "u"), java.util.Map.entry("V", "v"), java.util.Map.entry("W", "w"),
            java.util.Map.entry("Y", "j"), java.util.Map.entry("Z", "z"), java.util.Map.entry("ZH", "ʒ"));

    /** ARPAbet 元音表（其余音素按辅音处理，用于音节首判定） */
    private static final java.util.Set<String> ARPABET_VOWELS = java.util.Set.of(
            "AA", "AE", "AH", "AO", "AW", "AY", "EH", "ER", "EY", "IH", "IY", "OW", "OY", "UH", "UW");

    /** 合法音节首辅音丛：重音符归位到重读音节的音节首时按最长匹配切分音节界 */
    private static final java.util.Set<String> LEGAL_ONSETS = java.util.Set.of(
            "spl", "str", "spr", "skr", "skw", "skl",
            "pl", "pr", "pj", "bl", "br", "bj", "tr", "tw", "tj", "dr", "dw", "dj",
            "kl", "kr", "kj", "kw", "gl", "gr", "gj", "fl", "fr", "fj",
            "sl", "sw", "sj", "sm", "sn", "sp", "st", "sk", "ʃr", "θr");

    /**
     * ARPAbet 音素序列 → IPA（AH0→ə、ER0→ɚ；重音 1→ˈ、2→ˌ）。
     * 重音符放在重读音节的音节首而非元音前（ˈwɔtɚ 而非 wˈɔtɚ）：辅音丛按最长合法音节首切分，
     * 切不开时重音符落在最后一个辅音之前（ɪɡˈzɪst）。
     */
    public static String arpabetToIpa(List<String> phones) {
        List<String> ipa = new ArrayList<>();
        List<Boolean> vowel = new ArrayList<>();
        List<Character> stress = new ArrayList<>();
        for (String raw : phones) {
            if (raw == null || raw.isBlank()) continue;
            String phone = raw;
            char st = 0;
            char last = phone.charAt(phone.length() - 1);
            if (last == '0' || last == '1' || last == '2') {
                st = last == '1' ? 'ˈ' : last == '2' ? 'ˌ' : 0;
                phone = phone.substring(0, phone.length() - 1);
            }
            String key = phone.toUpperCase(Locale.ROOT);
            String p = ARPABET_IPA.get(key);
            if (p == null) continue;
            if (phone.equals("AH") && st == 0) p = "ə";
            if (phone.equals("ER") && st == 0) p = "ɚ";
            ipa.add(p);
            vowel.add(ARPABET_VOWELS.contains(key));
            stress.add(st);
        }
        StringBuilder sb = new StringBuilder();
        List<Integer> clusterPos = new ArrayList<>();
        List<String> clusterTok = new ArrayList<>();
        for (int i = 0; i < ipa.size(); i++) {
            if (!vowel.get(i)) {
                clusterPos.add(sb.length());
                clusterTok.add(ipa.get(i));
                sb.append(ipa.get(i));
                continue;
            }
            char st = stress.get(i);
            if (st != 0) {
                int onset = clusterTok.isEmpty() ? 0 : 1;
                for (int len = Math.min(3, clusterTok.size()); len >= 2; len--) {
                    String cand = String.join("", clusterTok.subList(clusterTok.size() - len, clusterTok.size()));
                    if (LEGAL_ONSETS.contains(cand)) {
                        onset = len;
                        break;
                    }
                }
                if (onset == 0) {
                    sb.append(st);
                } else {
                    int at = clusterPos.get(clusterTok.size() - onset);
                    sb.insert(at, st);
                }
            }
            sb.append(ipa.get(i));
            clusterPos.clear();
            clusterTok.clear();
        }
        return sb.toString();
    }

    // ================= 音标归一化与校验（清洗与 LLM 输出共用） =================

    /** IPA 白名单：超出视为脏数据（清洗时保持原样、LLM 输出直接丢弃） */
    private static final String IPA_ALLOWED = "a-zA-Zɑæʌɔɛɪʊəɚɝɜɒʃʒθðŋɡɹːˈˌˑ.()\\- ";

    /** 音标合法性：非空、长度合理、全部字符落在 IPA 白名单内 */
    public static boolean isValidIpa(String s) {
        return s != null && !s.isBlank() && s.length() <= 64 && s.matches("[" + IPA_ALLOWED + "]+");
    }

    /**
     * 音标归一化：多读音只留第一个（". "、";"、"/" 分隔），剥截断尾巴，
     * ICIBA 记法转标准 IPA（西里尔 ә→ə、ASCII :→ː、'/ˊ→ˈ、音节界 .→ˌ、g→ɡ、є/ε→ɛ），
     * 英式字段再把混入的美式 r 化（ɚ→ə、ɝ→ɜː）转回英式写法。
     * 清洗结果不过白名单时原样返回，绝不损坏存量数据。
     */
    public static String normalizePhonetic(String raw, boolean british) {
        if (raw == null) return "";
        String s = raw.trim().replace('\u00A0', ' ');
        while (s.length() >= 2 && s.charAt(0) == '/' && s.charAt(s.length() - 1) == '/') {
            s = s.substring(1, s.length() - 1).trim();
        }
        s = s.split("\\.\\s+|;|/|,\\s+|,,|,-|,'")[0].trim();
        // ^ 为音节界标记（无 IPA 含义，剥离）；ICIBA 用 , 与 . 标次重音（可跟在长度符 : 后）、行首亦然——
        // 先做符号转换再做首尾垃圾剥离，否则行首次重音符会被当垃圾前缀误删
        s = s.replace("^", "");
        s = s.replaceAll("(?<=\\p{L}|:),(?=\\p{L})", "ˌ")
                .replaceAll("^,(?=\\p{L})", "ˌ")
                .replaceAll("(?<=\\p{L})\\.(?=\\p{L})", "ˌ")
                .replaceAll("^\\.(?=\\p{L})", "ˌ");
        s = s.replaceAll("[-.,;\\s]+$", "").replaceAll("^[.,;\\s]+", "");
        if (s.isEmpty()) {
            return raw.trim();
        }
        s = s.replace("ә", "ə")
                .replace("ˊ", "ˈ")
                .replace("є", "ɛ")
                .replace("ε", "ɛ")
                .replace(':', 'ː')
                .replace('\'', 'ˈ')
                .replace('g', 'ɡ')
                .replace('G', 'ɡ');
        if (british) {
            s = s.replace("ɚ", "ə").replace("ɝ", "ɜː");
        }
        s = s.replaceAll(" {2,}", " ")
                .trim();
        return isValidIpa(s) ? s : raw.trim();
    }
}
