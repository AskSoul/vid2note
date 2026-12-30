package com.vid2note.pipeline;

import com.vid2note.user.LanguageOptions;
import com.vid2note.user.UserSetting;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 总结/导图输出语言规则纯逻辑（2026-12-28 #105）：第一/第二语言、默认视频语言、模板优先、名称映射。 */
class SummaryLanguageSupportTest {

    @Test
    void languageNamesAndDefaults() {
        assertEquals("中文", LanguageOptions.displayName("zh"));
        assertEquals("English", LanguageOptions.displayName("en"));
        assertEquals("日本語", LanguageOptions.displayName("ja"));
        assertEquals("한국어", LanguageOptions.displayName("ko"));
        assertEquals("中文", LanguageOptions.displayName("bogus"));
        UserSetting empty = new UserSetting();
        assertEquals("zh", SummaryLanguageSupport.firstLanguage(empty));
        assertEquals("en", SummaryLanguageSupport.secondLanguage(empty));
        assertFalse(SummaryLanguageSupport.videoLanguageDefault(empty));
        assertEquals("English", SummaryLanguageSupport.translationTargetName(empty));
    }

    @Test
    void firstLanguageAndTemplatePriorityRule() {
        UserSetting s = new UserSetting();
        s.setLearnNativeLang("en");
        s.setLearnSecondLang("ja");
        String rule = SummaryLanguageSupport.outputLanguageRule(s);
        assertTrue(rule.contains("默认使用English输出"), rule);
        assertTrue(rule.contains("若提供的模板明确指定了输出语言，则以模板指定的语言为准"), rule);
        assertTrue(rule.contains("不要照搬中文占位标题"), rule);
        assertTrue(rule.contains("统一使用同一输出语言"), rule);
        assertEquals("English", SummaryLanguageSupport.targetLanguageName(s));
        assertEquals("日本語", SummaryLanguageSupport.translationTargetName(s));
    }

    @Test
    void videoLanguageDefaultSwitchesTargetAndFallsBackToFirstLanguage() {
        UserSetting s = new UserSetting();
        s.setLearnNativeLang("ko");
        s.setSummaryVideoLanguageDefault(1);
        assertTrue(SummaryLanguageSupport.videoLanguageDefault(s));
        assertEquals("视频语言", SummaryLanguageSupport.targetLanguageName(s));
        String rule = SummaryLanguageSupport.outputLanguageRule(s);
        assertTrue(rule.contains("视频文稿的主要语言（视频语言）"), rule);
        assertTrue(rule.contains("若无法确定视频的主要语言，则改用한국어输出"), rule);
        String mapRule = SummaryLanguageSupport.mindmapLanguageRule(s);
        assertTrue(mapRule.contains("默认使用视频语言输出"), mapRule);
        assertTrue(mapRule.contains("总结模板明确指定了输出语言，则尽量与该模板指定的输出语言保持一致"), mapRule);
    }

    @Test
    void mindmapRuleFollowsFirstLanguage() {
        UserSetting s = new UserSetting();
        s.setLearnNativeLang("ja");
        String rule = SummaryLanguageSupport.mindmapLanguageRule(s);
        assertTrue(rule.contains("默认使用日本語输出"), rule);
        assertTrue(rule.contains("所有节点文字统一使用同一输出语言"), rule);
    }
}