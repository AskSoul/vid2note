package com.vid2note.common.util;

import com.vid2note.asr.Cue;
import com.vid2note.pipeline.TranscribeStep;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SrtUtilTest {

    @Test
    void formatsTime() {
        assertEquals("00:00:01,550", SrtUtil.formatTime(1.55));
        assertEquals("00:01:00,000", SrtUtil.formatTime(60));
        assertEquals("01:00:00,000", SrtUtil.formatTime(3600));
        assertEquals("00:00:00,000", SrtUtil.formatTime(-5));
    }

    @Test
    void buildsSrt() {
        String srt = SrtUtil.toSrt(List.of(new Cue(1.5, 2.6, "你好"), new Cue(3, 4, "世界")));
        assertEquals("""
                1
                00:00:01,500 --> 00:00:02,600
                你好

                2
                00:00:03,000 --> 00:00:04,000
                世界

                """, srt);
    }

    @Test
    void filtersPunctuationOnlyCues() {
        List<Cue> cues = List.of(
                new Cue(0, 1, "，。！"),
                new Cue(1, 2, "有内容的话"),
                new Cue(2, 3, "  "));
        List<Cue> out = TranscribeStep.filterPunctuation(cues);
        assertEquals(1, out.size());
        assertEquals("有内容的话", out.get(0).t());
    }

    @Test
    void stripsAnsiColors() {
        String line = "\u001B[0;33m[download]  50.0%\u001B[0m of 10.00MiB";
        assertEquals("[download]  50.0% of 10.00MiB", SrtUtil.stripAnsi(line));
    }

    @Test
    void shortTimeFormats() {
        assertEquals("01:05", SrtUtil.shortTime(65));
        assertEquals("1:01:05", SrtUtil.shortTime(3665));
    }
}
