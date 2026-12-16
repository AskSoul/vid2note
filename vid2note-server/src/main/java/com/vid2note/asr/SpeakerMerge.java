package com.vid2note.asr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 说话人簇后处理（2026-11-04）：碎簇归并 + 编号重排，火山 diarize 与 FunASR 声纹聚类两链路共用。
 * 声纹聚类对超短句特征不足会自立碎簇（实测两人对白出现 4 个「一人三句」碎簇：Sadie./Mmm-hmm./
 * Oh god. 等全被独立编号）——总句数 ≤TAIL_MAX_CUES 且总时长 <TAIL_MAX_SECONDS 的簇判为聚类碎片，
 * 逐句并入时间上最近的正常说话人（对话轮流发言，短句几乎必属邻近说话人；逐句而非逐簇——碎簇的
 * 几句可能分属不同邻座）；窗口内无正常说话人 → 取消徽标（null，诚实不乱标）；归并后按首次出现
 * 重排编号消除空洞。
 */
public final class SpeakerMerge {

    private SpeakerMerge() {
    }

    /** 碎簇归并判定阈值：总句数 ≤ 此值的簇视为碎片候选 */
    private static final int FRAGMENT_MAX_CUES = 4;
    /** 碎簇归并判定阈值：总发言时长低于此秒数视为碎片候选（真实次要说话人一般有完整句子，总时长更高） */
    private static final double FRAGMENT_MAX_SECONDS = 10.0;
    /** 碎簇归并目标窗口：距最近正常说话人 cue 超过此间隔的不并入（取消徽标，不乱标） */
    private static final double MERGE_WINDOW_SECONDS = 10.0;

    /**
     * 碎簇归并 + 按首次出现重排编号（入参 cue 已带全局说话人编号；无编号的 cue 原样保留）。
     * 全部为主簇或无说话人信息时原样返回。
     */
    public static List<Cue> dissolveFragmentClusters(List<Cue> cues) {
        Map<Integer, List<Cue>> bySpk = new HashMap<>();
        for (Cue c : cues) {
            if (c.spk() != null) {
                bySpk.computeIfAbsent(c.spk(), k -> new ArrayList<>()).add(c);
            }
        }
        Set<Integer> mains = new HashSet<>();
        for (var e : bySpk.entrySet()) {
            double total = 0;
            for (Cue c : e.getValue()) {
                total += c.e() - c.s();
            }
            if (e.getValue().size() > FRAGMENT_MAX_CUES || total >= FRAGMENT_MAX_SECONDS) {
                mains.add(e.getKey());
            }
        }
        if (mains.isEmpty() || mains.size() == bySpk.size()) {
            return cues;
        }
        List<Cue> mainCues = new ArrayList<>();
        for (int m : mains) {
            mainCues.addAll(bySpk.get(m));
        }
        List<Cue> merged = new ArrayList<>(cues.size());
        for (Cue c : cues) {
            Integer spk = c.spk();
            if (spk == null || mains.contains(spk)) {
                merged.add(c);
                continue;
            }
            Cue best = null;
            double bestGap = Double.MAX_VALUE;
            for (Cue m : mainCues) {
                double gap = gapBetween(c, m);
                if (gap < bestGap) {
                    bestGap = gap;
                    best = m;
                }
            }
            merged.add(new Cue(c.s(), c.e(), c.t(),
                    best != null && bestGap <= MERGE_WINDOW_SECONDS ? best.spk() : null));
        }
        // 按首次出现重排编号（消除归并后的空洞）
        Map<Integer, Integer> old2new = new HashMap<>();
        List<Cue> out = new ArrayList<>(merged.size());
        int dense = 0;
        for (Cue c : merged) {
            Integer spk = c.spk();
            if (spk == null) {
                out.add(c);
                continue;
            }
            Integer n2 = old2new.get(spk);
            if (n2 == null) {
                n2 = dense++;
                old2new.put(spk, n2);
            }
            out.add(new Cue(c.s(), c.e(), c.t(), n2));
        }
        return out;
    }

    /** 两 cue 间隔：重叠=0，否则空隙秒数 */
    private static double gapBetween(Cue a, Cue b) {
        double overlap = Math.min(a.e(), b.e()) - Math.max(a.s(), b.s());
        return overlap >= 0 ? 0 : -overlap;
    }
}
