package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.learn.JlptLexicon;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #38 日语试点：JLPT 词表覆盖率判级（不联网、无 DB；词表为内置资源） */
class LevelJaTest {

    private static final ObjectMapper OM = new ObjectMapper();
    private static final JlptLexicon LEX = new JlptLexicon();

    private static List<Cue> repeat(String text, int n, double dur) {
        List<Cue> cues = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            cues.add(new Cue(i * dur, (i + 1) * dur, text));
        }
        return cues;
    }

    private static int rankOf(String level) {
        return 6 - Integer.parseInt(level.substring(1));
    }

    @Test
    void lexiconSanity() {
        assertEquals(1, LEX.rank("食べる", "食べる", "タベル")); // N5
        assertEquals(3, LEX.rank("政府", "政府", "セイフ"));     // N3
        assertNull(LEX.rank("ぜんぜん未収録語", "ぜんぜん未収録語", "ゼンゼン"));
    }

    @Test
    void easyJapaneseGradesLow() {
        LevelService.LevelOutcome r = LevelService.computeJa(
                repeat("今日は学校で勉強します。", 12, 3), "ja", LEX, OM);
        assertNotNull(r);
        assertEquals("ja", r.lang());
        assertNotNull(r.level(), "样本足够应出等级");
        assertTrue(rankOf(r.level()) <= 2, "N5/N4 基础文本不应评成 N2+，实际=" + r.level());
    }

    @Test
    void hardJapaneseGradesHigh() {
        LevelService.LevelOutcome r = LevelService.computeJa(
                repeat("政府の原則的な見地から経済の現像を検討する。", 10, 3), "ja", LEX, OM);
        assertNotNull(r);
        assertNotNull(r.level());
        assertTrue(rankOf(r.level()) >= 3, "N1/N2 词汇文本不应评成 N5~N3，实际=" + r.level());
    }

    @Test
    void shortSampleNoLevel() {
        LevelService.LevelOutcome r = LevelService.computeJa(
                List.of(new Cue(0, 2, "今日は勉強します。")), "ja", LEX, OM);
        assertNotNull(r);
        assertNull(r.level());
        assertNull(r.metrics());
    }

    @Test
    void nonJapaneseReturnsNull() {
        LevelService.LevelOutcome r = LevelService.computeJa(
                repeat("今日は学校で勉強します。", 12, 3), "en", LEX, OM);
        assertNull(r.level());
    }

    @Test
    void metricsCarryJlptBands() throws Exception {
        LevelService.LevelOutcome r = LevelService.computeJa(
                repeat("今日は学校で勉強します。", 12, 3), "ja", LEX, OM);
        JsonNode m = OM.readTree(r.metrics());
        assertTrue(m.path("tokens").asInt() >= 30);
        assertTrue(m.path("bands").has("n5"));
        assertTrue(m.path("bands").has("n1"));
        assertEquals(r.level(), m.path("level").asText());
        assertTrue(m.path("mattr").asDouble() > 0);
    }
}
