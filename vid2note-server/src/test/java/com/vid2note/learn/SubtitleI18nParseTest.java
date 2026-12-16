package com.vid2note.learn;

import com.vid2note.asr.Cue;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 字幕翻译批次解析：主格式「序号|||译文」按模型回显的输入编号对齐（缺行 null → 调用方回退原文）。
 * 另含语言检测四向判定（#38 语言能力矩阵，2026-11-28）：zh/en/ja/ko。
 */
class SubtitleI18nParseTest {

    @Test
    void parsesDelimiterLines() {
        String raw = """
                1|||Hello, today we talk about learning English.
                2|||The first step is to turn off the subtitles.
                3|||You can also record and rate yourself here.
                """;
        List<String> out = SubtitleI18nService.parseByIndex(raw, 3);
        assertEquals(3, out.size());
        assertEquals("Hello, today we talk about learning English.", out.get(0));
        assertEquals("You can also record and rate yourself here.", out.get(2));
    }

    @Test
    void missingLinesBecomeNullAndKeepPositions() {
        // 模型漏了第 2 行：第 2 位为 null（回退原文），其余按编号就位不错位
        String raw = "1|||First\n3|||Third\n";
        List<String> out = SubtitleI18nService.parseByIndex(raw, 3);
        assertEquals("First", out.get(0));
        assertNull(out.get(1));
        assertEquals("Third", out.get(2));
        assertEquals(2, SubtitleI18nService.countNonBlank(out));
    }

    @Test
    void toleratesFencesFullWidthBarsAndContinuation() {
        String raw = """
                ```text
                1｜｜｜First line
                continued here
                2|||Second
                ```
                """;
        List<String> out = SubtitleI18nService.parseByIndex(raw, 2);
        assertEquals("First line continued here", out.get(0));
        assertEquals("Second", out.get(1));
    }

    @Test
    void jsonArrayShapeIsNotMisparsed() {
        // 旧的 JSON 数组形态交给 parseLines/parseNumbered 兜底，本解析器不认（避免把数组行当译文）
        String raw = "[\"译文一\", \"译文二\"]";
        assertNull(SubtitleI18nService.parseByIndex(raw, 2));
    }

    @Test
    void legacyNumberedLinesAreNotConsumedAsDelimiter() {
        // 「1. 译文」是旧兜底格式，同样不由此解析器消费（由 parseNumbered 处理）
        assertNull(SubtitleI18nService.parseByIndex("1. Hello\n2. World\n", 2));
    }

    // ================= 语言检测四向判定（#38，2026-11-28） =================

    private static Cue cue(String t) {
        return new Cue(0, 3, t);
    }

    @Test
    void detectLangFourWay() {
        // 英文：拉丁字母为主
        assertEquals("en", SubtitleI18nService.detectLang(
                List.of(cue("Hello everyone, today we talk about learning English."))));
        // 中文：Han 占比高、无假名/谚文
        assertEquals("zh", SubtitleI18nService.detectLang(
                List.of(cue("今天我们来聊聊怎么高效学习英语这件事。"))));
        // 日文：假名占比 ≥0.1 优先判 ja（汉字+假名混排，假名是判别性特征）
        assertEquals("ja", SubtitleI18nService.detectLang(
                List.of(cue("今日は効率的な勉強方法について話しましょう。"))));
        // 韩文：谚文占比 ≥0.1 判 ko
        assertEquals("ko", SubtitleI18nService.detectLang(
                List.of(cue("오늘은 효율적인 공부 방법에 대해 이야기해 보겠습니다."))));
        // 空文稿 → null（定级 skip 同口径）
        assertNull(SubtitleI18nService.detectLang(List.of()));
    }

    @Test
    void detectLangRegressionZhEnUnchanged() {
        // 回归：中英混合但无假名/谚文（英文里夹汉字人名等）仍按原阈值判定
        assertEquals("en", SubtitleI18nService.detectLang(
                List.of(cue("Let's talk about the CEFR standard 今天不说中文。"))));
        assertEquals("zh", SubtitleI18nService.detectLang(
                List.of(cue("这个方法叫做番茄工作法，很多人都在用它提升专注力。"))));
        // 数字/标点占比高的短句（非字母非汉字）不崩溃
        assertEquals("en", SubtitleI18nService.detectLang(List.of(cue("12345... ???"))));
    }
}
