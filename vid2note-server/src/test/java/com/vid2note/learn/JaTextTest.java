package com.vid2note.learn;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #38 日语试点：Kuromoji 分词/词性/读音基础能力（不联网、无 DB） */
class JaTextTest {

    @Test
    void tokenizeSurfacesAndContentWords() {
        List<JaText.Token> toks = JaText.tokenize("今日は効率的な勉強方法について話しましょう。");
        List<String> surfaces = toks.stream().map(JaText.Token::surface).toList();
        assertTrue(surfaces.contains("今日"), surfaces.toString());
        assertTrue(surfaces.contains("勉強"), surfaces.toString());
        assertTrue(surfaces.contains("方法"), surfaces.toString());

        List<String> contents = toks.stream().filter(JaText.Token::content).map(JaText.Token::surface).toList();
        assertTrue(contents.contains("今日"), contents.toString());
        assertTrue(contents.contains("勉強"), contents.toString());
        assertTrue(contents.contains("方法"), contents.toString());
        // 助词/助动词不是内容词
        assertFalse(contents.contains("は"), contents.toString());
        assertFalse(contents.contains("について"), contents.toString());
        assertFalse(contents.contains("ましょう"), contents.toString());
    }

    @Test
    void readingsAndBaseForm() {
        List<JaText.Token> toks = JaText.tokenize("今日は勉強します。");
        JaText.Token kyou = toks.stream().filter(t -> "今日".equals(t.surface())).findFirst().orElseThrow();
        assertEquals("キョウ", kyou.reading());
        assertEquals("今日", kyou.base());

        assertEquals("きょう", JaText.toHiragana(kyou.reading()));
        // 活用形还原：食べました → 食べる
        assertEquals("食べる", JaText.baseOf("食べました"));
        assertEquals("勉強", JaText.baseOf("勉強"));
    }

    @Test
    void japaneseDetection() {
        assertTrue(JaText.containsKana("にほんご"));
        assertFalse(JaText.containsKana("日本語")); // 纯汉字无假名：日语判别必须结合任务 lang
        assertTrue(JaText.containsJapanese("勉強"));
        assertFalse(JaText.containsJapanese("hello"));
        assertTrue(JaText.containsJapanese("東京タワー"));
        assertTrue(JaText.containsJapanese("学习")); // 汉字中文同样命中：containsJapanese 只作路由提示
    }

    @Test
    void normalizeKeepsJapanese() {
        assertEquals("食べる", JaText.normalize(" 食べる "));
        assertEquals("hello", JaText.normalize("Hello"));
        assertEquals("", JaText.normalize(null));
    }
}
