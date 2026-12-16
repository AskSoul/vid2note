package com.vid2note.pipeline;

import com.vid2note.asr.Cue;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「文稿标点优先」判据（2026-12-09）：平台字幕是否带句读。
 * 样本取自真实上游——B站 ai-zh 字幕轨 839 行 0 标点；ai-en 74 个、ai-ja 680 个。
 */
class SubtitleStepPunctTest {

    private static Cue c(String t) {
        return new Cue(0, 1, t, null);
    }

    @Test
    void bilibiliAiZhSubtitleHasNoPunctuation() {
        // 实测样本：ai-zh 前几条，一个标点都没有
        List<Cue> cues = List.of(
                c("哈喽大家好"), c("Hello"), c("在当下的这个周期啊"),
                c("普通人机会越来越少"), c("生意越来越难做"), c("AI又在改变当下的就业市场"));
        assertFalse(SubtitleStep.hasPunctuation(cues));
    }

    @Test
    void englishSubtitleWithPeriodsCountsAsPunctuated() {
        List<Cue> cues = List.of(
                c("Hey everyone,"),
                c("In the current economic cycle,"),
                c("It's getting harder and harder for ordinary people to find opportunities."),
                c("And on top of that, AI is reshaping the job market all over again."));
        assertTrue(SubtitleStep.hasPunctuation(cues));
    }

    @Test
    void asrStyleChineseWithTerminalsCountsAsPunctuated() {
        List<Cue> cues = List.of(
                c("现在全国灵活就业人口已经快两亿了，"),
                c("很多人都是不上班，"),
                c("就靠个技能养活自己。"));
        assertTrue(SubtitleStep.hasPunctuation(cues));
    }

    @Test
    void mostlyUnpunctuatedWithOccasionalPercentIsStillTreatedAsUnpunctuated() {
        // 实测：ai-zh 偶尔只有 % ~ 这类符号，不该算「有句读」
        List<Cue> cues = new java.util.ArrayList<>();
        for (int i = 0; i < 40; i++) {
            cues.add(c("这是一条没有句读的字幕内容" + i));
        }
        cues.add(c("增长了30%"));
        assertFalse(SubtitleStep.hasPunctuation(cues));
    }

    @Test
    void emptyCuesDoNotTriggerFallback() {
        assertTrue(SubtitleStep.hasPunctuation(List.of()));
        assertTrue(SubtitleStep.hasPunctuation(List.of(c(""), c(null))));
    }
}
