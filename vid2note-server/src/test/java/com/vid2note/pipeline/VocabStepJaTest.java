package com.vid2note.pipeline;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #38 日语词汇表：内容词频（词典形聚合 + 假名读音），不联网 */
class VocabStepJaTest {

    @Test
    void contentWordFrequencyUsesDictionaryForm() {
        List<VocabStep.JaWord> freq = VocabStep.wordFreqJa(
                "今日は学校で勉強します。明日も勉強しました。食べました。");
        List<String> words = freq.stream().map(VocabStep.JaWord::base).toList();
        assertTrue(words.contains("今日"), words.toString());
        assertTrue(words.contains("学校"), words.toString());
        assertTrue(words.contains("勉強"), words.toString());
        assertTrue(words.contains("食べる"), "活用形应还原成词典形，实际=" + words);
        // 助词/助动词不是内容词
        assertTrue(words.stream().noneMatch(w -> w.equals("は") || w.equals("で") || w.equals("します")), words.toString());

        VocabStep.JaWord benkyou = freq.stream().filter(w -> w.base().equals("勉強")).findFirst().orElseThrow();
        assertEquals(2, benkyou.count());
        assertEquals("べんきょう", benkyou.reading());
    }

    @Test
    void frequencyOrderAndCap() {
        List<VocabStep.JaWord> freq = VocabStep.wordFreqJa("本を読む。本を読む。本を読む。映画を見る。");
        assertEquals("本", freq.get(0).base());
        assertEquals(3, freq.get(0).count());
    }
}
