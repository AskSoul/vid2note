package com.vid2note.pipeline;

import com.vid2note.asr.Cue;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 字幕规整（normalize = 过标点 → 长句切分 → 碎片合并）测试。
 * 核心约束：规整后任何 cue 的显示宽度（全角 1/半角 0.5）不超单行容量 24，播放器字幕浮层不折行；
 * 单词级碎片（豆包英文 utterance）并回完整句，不再一词一行。
 */
class TranscribeStepTest {

    /** 用户实测折成 3 行的原始 cue（58 个汉字，10s） */
    private static final String SCREENSHOT_CUE =
            "第一是他是有画面，你是在一个高端饭局，第二有身份的一个背书，A10级别，大家都想知道这个圈子里面的人在聊什么，对吧？";

    @Test
    void screenshotCueNeverWrapsAndIsIdempotent() {
        List<Cue> once = TranscribeStep.normalize(List.of(new Cue(460.0, 470.0, SCREENSHOT_CUE)));
        assertTrue(once.size() >= 2);
        for (Cue c : once) {
            assertTrue(TranscribeStep.width(c.t()) <= 24.0, "超单行会折行: " + c.t());
        }
        assertEquals(460.0, once.get(0).s());
        assertEquals(470.0, once.get(once.size() - 1).e());
        // 幂等：TaskService 播放器读取时会对已规整数据再跑一遍，必须是恒等变换
        assertEquals(once, TranscribeStep.normalize(once));
    }

    @Test
    void mergesWordLevelFragmentsIntoFullSentences() {
        // 任务 116 的豆包原始输出：英文按短语/单词切成碎 utterance，"achieve." 一词一条
        List<Cue> raw = List.of(
                new Cue(0.52, 1.34, "If you want to"),
                new Cue(1.34, 2.39, "change your  life,"),
                new Cue(2.39, 3.56, "you need to be busy."),
                new Cue(4.32, 5.44, "Pack your schedule."),
                new Cue(6.08, 7.5, "The more active you are,"),
                new Cue(7.5, 8.51, "the more you  will"),
                new Cue(8.51, 9.04, "achieve."));
        List<Cue> out = TranscribeStep.normalize(raw);
        for (Cue c : out) {
            assertTrue(TranscribeStep.width(c.t()) <= 24.0, "超单行会折行: " + c.t());
        }
        // 尾词并回前句，不再一词一行
        assertTrue(out.stream().noneMatch(c -> c.t().equals("achieve.")));
        assertTrue(out.stream().anyMatch(c -> c.t().equals("the more you will achieve.")));
        // 连续空白折叠为单空格
        assertTrue(out.stream().noneMatch(c -> c.t().contains("  ")));
        // 时间范围不变
        assertEquals(0.52, out.get(0).s());
        assertEquals(9.04, out.get(out.size() - 1).e());
    }

    @Test
    void tinyCueAcrossLargeGapStaysAlone() {
        List<Cue> out = TranscribeStep.normalize(List.of(
                new Cue(0, 2.0, "大家都想知道这个圈子里面的人在聊什么，"),
                new Cue(10.0, 10.5, "对吧？")));
        assertEquals(2, out.size());
        assertEquals("对吧？", out.get(1).t());
    }

    @Test
    void hardCutsUnpunctuatedEnglishAtWordBoundaries() {
        String text = "compression ".repeat(8).trim();
        String wider = text + " and more";
        List<Cue> out = TranscribeStep.normalize(List.of(new Cue(0, 30, wider)));
        for (Cue c : out) {
            assertTrue(TranscribeStep.width(c.t()) <= 24.0, "超单行会折行: " + c.t());
            // 空格处断开：不残留半截单词
            assertFalse(c.t().startsWith(" "));
            assertFalse(c.t().endsWith(" "));
        }
        assertEquals(wider, out.stream().map(Cue::t).reduce((a, b) -> a + " " + b).orElse(""));
    }

    @Test
    void keepsShortCueUntouched() {
        Cue c = new Cue(1.0, 3.0, "开悟开悟，老板讲的开悟跟我理解的有什么差异吗？");
        assertEquals(List.of(c), TranscribeStep.normalize(List.of(c)));
    }

    @Test
    void midCueSentenceBreakSplitsIntoSentenceCues() {
        // ASR 常把两句话拼进一条 utterance：句末标点在 cue 中间，必须按句切开
        List<Cue> out = TranscribeStep.normalize(List.of(
                new Cue(0, 4, "今天天气不错。我们一起去爬山吧！")));
        assertEquals(2, out.size());
        assertEquals("今天天气不错。", out.get(0).t());
        assertEquals("我们一起去爬山吧！", out.get(1).t());
        assertEquals(0, out.get(0).s());
        assertEquals(4, out.get(1).e());
    }

    @Test
    void sentenceBoundaryNeverMergesAcross() {
        // 任务 104 存量数据的实际形态：两句宽度合计 ≤24，碎片合并不得再把它们拼回一条
        List<Cue> raw = List.of(
                new Cue(42.47, 44.39, "沉在底下的东西才会显出来。"),
                new Cue(44.47, 49.59, "不知道大家感受到没有，现在互联网里面人和概念已经牢牢绑在一起了。"));
        List<Cue> out = TranscribeStep.normalize(raw);
        assertEquals("沉在底下的东西才会显出来。", out.get(0).t());
        assertEquals(42.47, out.get(0).s());
        assertTrue(TranscribeStep.endsSentenceFinal(out.get(0).t()));
        // 第二条超宽按句内标点切开，末条仍以句末标点收尾（文稿重组的依据）
        assertTrue(out.size() >= 3);
        assertTrue(TranscribeStep.endsSentenceFinal(out.get(out.size() - 1).t()));
        assertEquals(49.59, out.get(out.size() - 1).e());
    }

    @Test
    void sentenceEndWithClosingQuoteStaysOneSentence() {
        List<Cue> out = TranscribeStep.normalize(List.of(
                new Cue(0, 3, "他说：「你好！」然后转身走了。")));
        assertEquals(2, out.size());
        assertEquals("他说：「你好！」", out.get(0).t());
        assertEquals("然后转身走了。", out.get(1).t());
    }

    @Test
    void normalizeIsIdempotentOnSentenceData() {
        List<Cue> once = TranscribeStep.normalize(List.of(
                new Cue(0, 4, "今天天气不错。我们一起去爬山吧！"),
                new Cue(4.1, 8, "顺便再吃个饭，"),
                new Cue(8, 10, "好吗？")));
        assertEquals(once, TranscribeStep.normalize(once));
    }

    @Test
    void englishPeriodEndsSentenceAndNeverMergesAcross() {
        // 英文句点也是句末标点：句边界必须保持为 cue 边界，不得跨句合并
        List<Cue> out = TranscribeStep.normalize(List.of(
                new Cue(1.4, 21.0, "We're no strangers to love."),
                new Cue(22.44, 26.84, "You know the rules, and so What do I?")));
        assertEquals(2, out.size());
        assertEquals("We're no strangers to love.", out.get(0).t());
        assertTrue(TranscribeStep.endsSentenceFinal(out.get(0).t()));
    }

    @Test
    void decimalPointIsNotSentenceBreak() {
        // 小数点的句点不是句末："3.5" 不得切开
        Cue c = new Cue(0, 3, "今年增长了 3.5 倍，势头很猛。");
        assertEquals(List.of(c), TranscribeStep.normalize(List.of(c)));
    }

    @Test
    void decimalSplitAcrossCuesIsMergedBackWithoutSpace() {
        // 任务 987040 的豆包原始输出："0.01" 被劈成 "…就0."+"01…" 两条无缝 utterance，
        // 结尾句点是小数点不是句末——必须并回且拼接不补空格（不能出 "0. 01"）
        List<Cue> out = TranscribeStep.normalize(List.of(
                new Cue(34.06, 36.24, "你们现在纠结的问题基本上就0."),
                new Cue(36.24, 37.25, "01这种概念。")));
        assertEquals(1, out.size());
        assertEquals("你们现在纠结的问题基本上就0.01这种概念。", out.get(0).t());
        assertEquals(34.06, out.get(0).s());
        assertEquals(37.25, out.get(0).e());
        // 幂等：合并结果再规整不变
        assertEquals(out, TranscribeStep.normalize(out));
    }

    @Test
    void englishSentenceEndingWithDigitPeriodNeverMerges() {
        // 数字+句点收尾但下一句不以数字开头=真句末（"…ended at 3."+"5 people…" 不受小数规则误并）
        List<Cue> out = TranscribeStep.normalize(List.of(
                new Cue(0, 3, "The countdown stopped at 3."),
                new Cue(3.5, 6, "5 seconds later it exploded.")));
        assertEquals(2, out.size());
    }

    @Test
    void mergesBailianSliceBoundaryFragments() {
        // 百炼 270s 精确分段的边界：前片末尾半句（逗号收尾）+ 后片开头续句，宽度够就并回一条
        List<Cue> out = TranscribeStep.normalize(List.of(
                new Cue(266.4, 270.0, "现在还是处于一种理论，"),
                new Cue(270.0, 272.5, "慢慢地在实行。")));
        assertEquals(1, out.size());
        assertEquals("现在还是处于一种理论，慢慢地在实行。", out.get(0).t());
        assertEquals(266.4, out.get(0).s());
        assertEquals(272.5, out.get(0).e());
    }
}
