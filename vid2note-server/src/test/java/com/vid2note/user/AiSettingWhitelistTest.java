package com.vid2note.user;

import com.vid2note.common.exception.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #93（2026-12-20）：AI 助手设置白名单归一校验（敏感凭据键不可读写） */
class AiSettingWhitelistTest {

    private final SettingsService svc = new SettingsService(null, null, null, null, null, null, null);

    @Test
    void booleanAndEnumNormalization() {
        assertEquals(Boolean.TRUE, svc.aiNormalizeSetting("llmNoThinking", "true"));
        assertEquals(Boolean.FALSE, svc.aiNormalizeSetting("noSummary", 0));
        assertEquals("range", svc.aiNormalizeSetting("summaryTsMode", "RANGE"));
        assertEquals("chunked", svc.aiNormalizeSetting("summaryMode", " Chunked "));
        assertEquals("full", svc.aiNormalizeSetting("summaryMode", "full"));
        assertEquals("youdao", svc.aiNormalizeSetting("dictProvider", " YouDao "));
        assertEquals("en", svc.aiNormalizeSetting("learnNativeLang", "EN"));
        assertEquals("ja", svc.aiNormalizeSetting("learnSecondLang", "JA"));
        assertEquals(Boolean.TRUE, svc.aiNormalizeSetting("summaryVideoLanguageDefault", "on"));
        assertEquals("uk", svc.aiNormalizeSetting("learnPronVoice", "uk"));
        assertEquals(25, svc.aiNormalizeSetting("followBackfill", "25"));
        assertEquals("Vino", svc.aiNormalizeSetting("aiName", "  "));
        assertTrue(AiProfile.name((String) svc.aiNormalizeSetting("aiName", "A".repeat(40))).length() <= 20);
    }

    @Test
    void credentialKeysAreRejected() {
        for (String k : new String[]{"bilibiliCookie", "douyinCookie", "llmApiKey", "smtpPassword", "youdaoKey"}) {
            assertFalse(SettingsService.AI_WRITABLE_SETTING_KEYS.contains(k));
            assertThrows(BizException.class, () -> svc.aiNormalizeSetting(k, "x"));
        }
    }

    @Test
    void invalidValuesAreRejected() {
        assertThrows(BizException.class, () -> svc.aiNormalizeSetting("llmNoThinking", "maybe"));
        assertThrows(BizException.class, () -> svc.aiNormalizeSetting("learnRepeatCount", 10));
        assertThrows(BizException.class, () -> svc.aiNormalizeSetting("learnRepeatPauseSec", 0.15));
        assertThrows(BizException.class, () -> svc.aiNormalizeSetting("summaryTsMode", "full"));
        assertThrows(BizException.class, () -> svc.aiNormalizeSetting("summaryMode", "auto"));
        assertThrows(BizException.class, () -> svc.aiNormalizeSetting("dictProvider", "google"));
    }
}
