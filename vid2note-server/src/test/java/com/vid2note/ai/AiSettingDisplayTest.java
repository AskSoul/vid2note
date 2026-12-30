package com.vid2note.ai;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AI 设置展示（2026-12-28）：总结方式标签/展示值与工具说明。 */
class AiSettingDisplayTest {

    @Test
    void summaryModeLabelAndDisplay() {
        assertEquals("总结方式", AiChatToolSupport.settingLabel("summaryMode"));
        assertEquals("全文单次", AiChatToolSupport.settingDisplay("summaryMode", "full"));
        assertEquals("分段摘要", AiChatToolSupport.settingDisplay("summaryMode", "chunked"));
        assertEquals("未设置", AiChatToolSupport.settingDisplay("summaryMode", null));
        assertEquals("时间段", AiChatToolSupport.settingDisplay("summaryTsMode", "range"));
        assertEquals("第一语言", AiChatToolSupport.settingLabel("learnNativeLang"));
        assertEquals("第二语言", AiChatToolSupport.settingLabel("learnSecondLang"));
        assertEquals("English", AiChatToolSupport.settingDisplay("learnSecondLang", "en"));
        assertEquals("开", AiChatToolSupport.settingDisplay("summaryVideoLanguageDefault", true));
    }

    @Test
    void updateSettingToolDescriptionListsSummaryMode() {
        @SuppressWarnings("unchecked")
        Map<String, Object> fn = (Map<String, Object>) AiChatToolDefs.UPDATE_SETTING_TOOL.get("function");
        String desc = String.valueOf(fn.get("description"));
        assertTrue(desc.contains("summaryMode(full/chunked)"), desc);
    }
}
