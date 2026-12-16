package com.vid2note.asr;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 纯填充词长串过滤（2026-11-04）：ASR 会把海浪/哼唱/背景音等非语音转成「hmm, hmm, hmm…」「呃，呃，呃…」
 * 这类纯填充词长串——作为字幕行毫无价值，还会污染说话人聚类（被贴到真说话人身上或自立碎簇）与词汇表。
 * 判定：cue 文本按标点/空白切 token 后全部为填充词，且（时长 ≥1.5s 或 token ≥3 个）才丢弃——
 * 单个有意义的短应答（"Hmm." "Mmm-hmm." 0.6s）保留，不伤正常对白。
 * 仅用于新转写链路（火山 diarize / 云端 / FunASR 兜底）；读取存量 cues 的展示路径不过滤，避免句下标漂移。
 */
public final class FillerFilter {

    private FillerFilter() {
    }

    /** 丢弃阈值：纯填充串需时长 ≥1.5s 或 token ≥3 个才算噪声长串 */
    static final double MIN_RUN_SECONDS = 1.5;
    static final int MIN_RUN_TOKENS = 3;

    /** ASCII 填充词（含连写/重复形态）：hmm/hmmm/mmm/mm-hmm(mmhmm)/uh-huh(uhhuh)/uh/um/uhm/er/erm/ah/ahh/la(la la 唱声） */
    static final Pattern ASCII_FILLER = Pattern.compile("(?:h+m+|m+h+m+|u+h+u+h+|u+h+m+|u+m+|e+r+m*|a+h+|l+a+)+");
    /** 中文填充/拟声字（哼唱、风声呜呼、水声哗哗、叹词唉哎等；单字短应答不受影响，仅长串被过滤） */
    static final Set<Integer> CJK_FILLER = Set.of(
            (int) '嗯', (int) '呃', (int) '唔', (int) '哦', (int) '噢', (int) '喔', (int) '啊',
            (int) '唉', (int) '哎', (int) '诶', (int) '呜', (int) '呼', (int) '哗', (int) '哼', (int) '啦');

    /** cue 是否纯填充词长串（应丢弃） */
    public static boolean isFillerRun(Cue c) {
        if (c == null || c.t() == null) {
            return false;
        }
        String text = c.t().trim();
        if (text.isEmpty()) {
            return false;
        }
        int tokens = 0;
        for (String raw : text.split("[\\p{P}\\p{S}\\p{Z}\\s]+")) {
            if (raw.isEmpty()) {
                continue;
            }
            tokens++;
            if (!isFillerToken(raw)) {
                return false;
            }
        }
        if (tokens == 0) {
            return false;
        }
        return tokens >= MIN_RUN_TOKENS || c.e() - c.s() >= MIN_RUN_SECONDS;
    }

    private static boolean isFillerToken(String raw) {
        String t = raw.toLowerCase(Locale.ROOT);
        if (t.codePoints().allMatch(CJK_FILLER::contains)) {
            return true;
        }
        return ASCII_FILLER.matcher(t).matches();
    }

    /** 过滤纯填充词长串（保持顺序与时间轴不变） */
    public static List<Cue> dropRuns(List<Cue> cues) {
        if (cues == null || cues.isEmpty()) {
            return cues;
        }
        List<Cue> out = new ArrayList<>(cues.size());
        for (Cue c : cues) {
            if (!isFillerRun(c)) {
                out.add(c);
            }
        }
        return out.size() == cues.size() ? cues : out;
    }
}
