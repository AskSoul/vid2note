package com.vid2note.asr;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 百炼原生接口的时间轴拼接：词级标点聚句 + 分片毫秒偏移 + 重叠区去重。
 * 数据取自 2026-12-04 真实响应（sentence.words 带 punctuation）。
 */
class BailianAsrClientTest {

    private static BailianAsrClient.Word w(double beginMs, double endMs, String text, String punct) {
        return new BailianAsrClient.Word(beginMs, endMs, text, punct);
    }

    @Test
    void groupsWordsIntoChineseSentencesAndAppliesSliceOffset() {
        List<BailianAsrClient.Word> words = List.of(
                w(0, 400, "今天", ""),
                w(400, 900, "天气", ""),
                w(900, 1200, "很好", "。"),
                w(2400, 2800, "我们", ""),
                w(2800, 3200, "出发", "。"));
        List<Cue> cues = BailianAsrClient.cuesOf(words, 270);
        assertEquals(2, cues.size());
        assertEquals(270.0, cues.get(0).s(), 0.001);
        assertEquals(271.2, cues.get(0).e(), 0.001);
        assertEquals("今天天气很好。", cues.get(0).t());
        assertEquals(272.4, cues.get(1).s(), 0.001);
        assertEquals("我们出发。", cues.get(1).t());
    }

    @Test
    void splitsOnLongPauseWithoutTerminalPunctuation() {
        List<BailianAsrClient.Word> words = List.of(
                w(0, 1000, "第一段没有标点", ""),
                w(3000, 3500, "停顿后接着说", "。"));
        List<Cue> cues = BailianAsrClient.cuesOf(words, 0);
        assertEquals(2, cues.size());
        assertEquals("第一段没有标点", cues.get(0).t());
        assertEquals(1.0, cues.get(0).e(), 0.001);
        assertEquals("停顿后接着说。", cues.get(1).t());
        assertEquals(3.0, cues.get(1).s(), 0.001);
    }

    @Test
    void concatenatesSegmentsWithExactOffsets() {
        // 精确分段：片0 0~270s，片1 270s 起；片1 时间轴加 270s 偏移，无重叠重复
        List<BailianAsrClient.Segment> segments = List.of(
                new BailianAsrClient.Segment(0, 0, null),
                new BailianAsrClient.Segment(1, 270, null));
        List<List<BailianAsrClient.Word>> perSeg = List.of(
                List.of(w(266_000, 270_000, "现在还是处于一种理论，", "")),
                List.of(w(0, 300, "慢慢地", ""), w(300, 900, "在实行。", "")));
        List<Cue> cues = BailianAsrClient.mergeCues(segments, perSeg);
        assertEquals(2, cues.size());
        assertEquals("现在还是处于一种理论，", cues.get(0).t());
        assertEquals(270.0, cues.get(1).s(), 0.001);
        assertEquals("慢慢地在实行。", cues.get(1).t());
    }

    @Test
    void cutsSnapToNearestSilenceAndStayUnderFiveMinutes() {
        double duration = 1201;
        int count = (int) Math.ceil(duration / 270); // 5 片
        List<double[]> silences = List.of(
                new double[]{268.0, 269.0},   // 270s 边界附近
                new double[]{538.0, 541.0},   // 540s 附近，更长 → 优先
                new double[]{600.0, 601.0},   // 离 540 边界 60s，超窗忽略
                new double[]{808.0, 810.0});
        List<Double> bounds = BailianAsrClient.chooseCuts(duration, count, silences);
        assertEquals(count + 1, bounds.size());
        assertEquals(0.0, bounds.get(0), 0.001);
        assertEquals(duration, bounds.get(bounds.size() - 1), 0.001);
        assertEquals(268.5, bounds.get(1), 0.001);
        assertEquals(539.5, bounds.get(2), 0.001);
        assertEquals(809.0, bounds.get(3), 0.001);
        for (int i = 1; i < bounds.size(); i++) {
            assertTrue(bounds.get(i) > bounds.get(i - 1), "切点必须严格递增");
            assertTrue(bounds.get(i) - bounds.get(i - 1) <= 290.5, "单片不得超过 5 分钟接口限制");
        }
    }

    @Test
    void fallsBackToNominalCutsWithoutSilence() {
        List<Double> bounds = BailianAsrClient.chooseCuts(1201, 5, List.of());
        assertEquals(List.of(0.0, 270.0, 540.0, 810.0, 1080.0, 1201.0), bounds);
    }

    @Test
    void keepsEnglishSpaceWordsAsSeparators() {
        List<BailianAsrClient.Word> words = List.of(
                w(0, 200, "Just", ""),
                w(200, 300, " ", ""),
                w(300, 500, " give", ""),
                w(500, 700, " me", ""),
                w(700, 900, " under", ""),
                w(900, 1000, " ", ""),
                w(1000, 1100, "a", ""),
                w(1100, 1400, " minute", ""),
                w(1400, 1500, ".", ""));
        List<Cue> cues = BailianAsrClient.cuesOf(words, 0);
        assertEquals(1, cues.size());
        assertEquals("Just give me under a minute.", cues.get(0).t());
    }

    @Test
    void stripsCompatibleModeSuffixWhenDerivingNativeHost() {
        assertEquals("https://llm-abc.cn-beijing.maas.aliyuncs.com",
                BailianAsrClient.nativeHost("https://llm-abc.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"));
        assertEquals("https://dashscope.aliyuncs.com",
                BailianAsrClient.nativeHost("https://dashscope.aliyuncs.com"));
        assertEquals("https://dashscope.aliyuncs.com",
                BailianAsrClient.nativeHost("https://dashscope.aliyuncs.com/api/v1/"));
    }
}
