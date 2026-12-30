package com.vid2note.task;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 翻译输出目标语言确定性校验单测（#105 同步修复）：语言匹配、原样返回拦截、无字母/专有名词跳过与语言推断。 */
class TranslationLanguageSupportTest {

    @Test
    void englishTargetRequiresLatinAndLowCjkRatio() {
        assertTrue(TranslationLanguageSupport.matches("en", "## Model: Knowledgeable \"Good Games\""));
        assertTrue(TranslationLanguageSupport.matches("en", "DeepSeek R1 supports 混合术语"));
        assertFalse(TranslationLanguageSupport.matches("en", "### 模型：知识渊博，但并不天生知道什么是“好游戏”"));
        assertFalse(TranslationLanguageSupport.matches("en", "Model 模型 知识渊博"));
        assertFalse(TranslationLanguageSupport.matches("en", "これはテストです"));
    }

    @Test
    void chineseTargetRequiresCjkRatio() {
        assertTrue(TranslationLanguageSupport.matches("zh", "段落二最终"));
        assertTrue(TranslationLanguageSupport.matches("zh", "使用 React 构建前端界面"));
        assertFalse(TranslationLanguageSupport.matches("zh", "Para two changed"));
        assertFalse(TranslationLanguageSupport.matches("zh", "これはテストです"));
        assertFalse(TranslationLanguageSupport.matches("zh", "모델은 지식이 풍부하다"));
    }

    @Test
    void japaneseAndKoreanTargetsAcceptTheirScripts() {
        assertTrue(TranslationLanguageSupport.matches("ja", "## 概要\n\n日本語段落"));
        assertTrue(TranslationLanguageSupport.matches("ja", "これはテストです"));
        assertFalse(TranslationLanguageSupport.matches("ja", "English only text"));

        assertTrue(TranslationLanguageSupport.matches("ko", "모델은 지식이 풍부하다"));
        assertTrue(TranslationLanguageSupport.matches("ko", "한국어 漢字 mixed"));
        assertFalse(TranslationLanguageSupport.matches("ko", "中文输出"));
        assertFalse(TranslationLanguageSupport.matches("ko", "English only text"));
    }

    @Test
    void skipsLetterlessCodeUrlAndProperNounTexts() {
        assertTrue(TranslationLanguageSupport.matches("zh", "12345 !!!"));
        assertTrue(TranslationLanguageSupport.matches("zh", "```java\nString value = \"abc\";\n```"));
        assertTrue(TranslationLanguageSupport.matches("en", "`inline code` https://example.com/article"));
        assertTrue(TranslationLanguageSupport.matches("zh", "【12:34】 123"));
        assertTrue(TranslationLanguageSupport.matches("zh", "DeepSeek R1"));
        assertTrue(TranslationLanguageSupport.matches("ja", "OpenAI GPT"));
        assertFalse(TranslationLanguageSupport.matches("zh", "Model Knowledgeable"));
    }

    @Test
    void rejectsOutputIdenticalToSourceWhenLanguagesDiffer() {
        assertFalse(TranslationLanguageSupport.isValidTranslation("en", "段落二改", "段落二改"));
        assertFalse(TranslationLanguageSupport.isValidTranslation("zh", "Para two changed", "Para two changed"));
        assertFalse(TranslationLanguageSupport.isValidTranslation("zh", "你好", "Hello"));
        assertFalse(TranslationLanguageSupport.isValidTranslation("zh", "你好", "Model Knowledgeable"));
        assertTrue(TranslationLanguageSupport.isValidTranslation("en", "Para two changed", "Para two changed"));
        assertTrue(TranslationLanguageSupport.isValidTranslation("zh", "你好", "你好"));
        assertTrue(TranslationLanguageSupport.isValidTranslation("zh", "DeepSeek R1", "DeepSeek R1"));
        assertTrue(TranslationLanguageSupport.isValidTranslation("zh", "123 456", "123 456"));
        assertTrue(TranslationLanguageSupport.isValidTranslation("en", "中文标题", "English title"));
    }

    @Test
    void detectsDominantLanguageAndSkipsLetterless() {
        assertEquals("zh", TranslationLanguageSupport.detect("## 摘要\n\n原文第一段"));
        assertEquals("zh", TranslationLanguageSupport.detect("选择DeepSeek加DSH"));
        assertEquals("en", TranslationLanguageSupport.detect("English paragraph only"));
        assertEquals("ja", TranslationLanguageSupport.detect("これはテストです"));
        assertEquals("ko", TranslationLanguageSupport.detect("모델은 지식이 풍부하다"));
        assertNull(TranslationLanguageSupport.detect("123 !!!"));
        assertNull(TranslationLanguageSupport.detect(""));
    }

    @Test
    void normalizesLanguageCodesAndDisplayNames() {
        assertEquals("en", TranslationLanguageSupport.normalizeLang("English"));
        assertEquals("zh", TranslationLanguageSupport.normalizeLang("中文"));
        assertEquals("ja", TranslationLanguageSupport.normalizeLang("日本語"));
        assertEquals("ko", TranslationLanguageSupport.normalizeLang("한국어"));
        assertNull(TranslationLanguageSupport.normalizeLang("fr"));
    }
}