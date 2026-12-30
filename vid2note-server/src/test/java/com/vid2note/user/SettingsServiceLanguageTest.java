package com.vid2note.user;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.user.dto.SaveSettingsReq;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** 第一/第二语言与默认视频语言设置（2026-12-28 #105）：默认值、保存校验/互换拒绝、AI 白名单。 */
class SettingsServiceLanguageTest {

    private final ObjectMapper om = new ObjectMapper();
    private UserSettingMapper mapper;
    private SettingsService svc;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(UserSettingMapper.class);
        svc = new SettingsService(mapper, Mockito.mock(SecretCrypto.class), null, null, null, null,
                Mockito.mock(CookieMetaService.class));
    }

    private SaveSettingsReq req(String json) throws Exception {
        return om.readValue(json, SaveSettingsReq.class);
    }

    private UserSetting row() {
        UserSetting row = new UserSetting();
        row.setUserId(1L);
        when(mapper.selectById(1L)).thenReturn(row);
        return row;
    }

    @Test
    void defaultsAndNormalization() {
        when(mapper.selectById(1L)).thenReturn(null);
        var empty = svc.get(1L);
        assertEquals("zh", empty.learnNativeLang());
        assertEquals("en", empty.learnSecondLang());
        assertFalse(empty.summaryVideoLanguageDefault());
        assertFalse(empty.translationAutoSync());

        UserSetting row = row();
        assertEquals("zh", svc.get(1L).learnNativeLang());
        assertEquals("en", svc.get(1L).learnSecondLang());
        assertFalse(svc.get(1L).summaryVideoLanguageDefault());

        row.setLearnNativeLang(" EN ");
        row.setLearnSecondLang("ja");
        row.setSummaryVideoLanguageDefault(1);
        row.setTranslationAutoSync(1);
        assertEquals("en", svc.get(1L).learnNativeLang());
        assertEquals("ja", svc.get(1L).learnSecondLang());
        assertTrue(svc.get(1L).summaryVideoLanguageDefault());
        assertTrue(svc.get(1L).translationAutoSync());

        // 存量异常值（非法/两语言相同）读取时归一，保证有效值域与互异
        row.setLearnNativeLang("bogus");
        row.setLearnSecondLang("zh");
        assertEquals("zh", svc.get(1L).learnNativeLang());
        assertEquals("en", svc.get(1L).learnSecondLang());
        row.setLearnNativeLang("en");
        row.setLearnSecondLang("en");
        assertEquals("zh", svc.get(1L).learnSecondLang());
    }

    @Test
    void saveSwapsOnCollisionRejectsSameAndPersistsVideoLanguageDefault() throws Exception {
        UserSetting row = row();

        // 默认 zh/en：只改第一语言为 en → 撞第二语言自动互换
        svc.save(1L, req("{\"learnNativeLang\":\"en\"}"));
        assertEquals("en", row.getLearnNativeLang());
        assertEquals("zh", row.getLearnSecondLang());

        // 只改第二语言为 en → 撞第一语言自动互换
        svc.save(1L, req("{\"learnSecondLang\":\"en\"}"));
        assertEquals("zh", row.getLearnNativeLang());
        assertEquals("en", row.getLearnSecondLang());

        // 两边同时提交相同 → 拒绝且不改原值
        BizException same = assertThrows(BizException.class,
                () -> svc.save(1L, req("{\"learnNativeLang\":\"ja\",\"learnSecondLang\":\"ja\"}")));
        assertTrue(same.getMessage().contains("不能相同"), same.getMessage());
        assertEquals("zh", row.getLearnNativeLang());
        assertEquals("en", row.getLearnSecondLang());

        // 非法语言值拒绝
        assertThrows(BizException.class, () -> svc.save(1L, req("{\"learnNativeLang\":\"fr\"}")));
        assertThrows(BizException.class, () -> svc.save(1L, req("{\"learnSecondLang\":\"fr\"}")));

        // 两边同时提交不同 → 都生效；只传其一不覆盖另一
        svc.save(1L, req("{\"learnNativeLang\":\"ja\",\"learnSecondLang\":\"ko\"}"));
        assertEquals("ja", row.getLearnNativeLang());
        assertEquals("ko", row.getLearnSecondLang());

        svc.save(1L, req("{\"summaryVideoLanguageDefault\":true}"));
        assertEquals(1, row.getSummaryVideoLanguageDefault());
        svc.save(1L, req("{\"summaryVideoLanguageDefault\":false}"));
        assertEquals(0, row.getSummaryVideoLanguageDefault());
        svc.save(1L, req("{\"translationAutoSync\":true}"));
        assertEquals(1, row.getTranslationAutoSync());
        svc.save(1L, req("{}"));
        assertEquals(1, row.getTranslationAutoSync());
        assertEquals(0, row.getSummaryVideoLanguageDefault());
        assertEquals("ja", row.getLearnNativeLang());
        assertEquals("ko", row.getLearnSecondLang());
    }

    @Test
    void aiWhitelistSupportsSecondLangVideoDefaultAndSwaps() throws Exception {
        assertTrue(SettingsService.AI_WRITABLE_SETTING_KEYS.contains("learnSecondLang"));
        assertTrue(SettingsService.AI_WRITABLE_SETTING_KEYS.contains("summaryVideoLanguageDefault"));
        assertTrue(SettingsService.AI_WRITABLE_SETTING_KEYS.contains("translationAutoSync"));
        assertEquals("ja", svc.aiNormalizeSetting("learnSecondLang", " JA "));
        assertEquals(Boolean.TRUE, svc.aiNormalizeSetting("summaryVideoLanguageDefault", "1"));
        assertEquals(Boolean.FALSE, svc.aiNormalizeSetting("translationAutoSync", "off"));
        assertThrows(BizException.class, () -> svc.aiNormalizeSetting("learnSecondLang", "fr"));

        UserSetting row = row();
        svc.aiUpdateSetting(1L, "learnNativeLang", "en");
        assertEquals("en", row.getLearnNativeLang());
        assertEquals("zh", row.getLearnSecondLang());
        svc.aiUpdateSetting(1L, "learnSecondLang", "en");
        assertEquals("zh", row.getLearnNativeLang());
        assertEquals("en", row.getLearnSecondLang());
        svc.aiUpdateSetting(1L, "summaryVideoLanguageDefault", true);
        assertEquals(1, row.getSummaryVideoLanguageDefault());
    }
}