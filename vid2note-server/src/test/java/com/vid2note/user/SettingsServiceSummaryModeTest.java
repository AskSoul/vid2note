package com.vid2note.user;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.user.dto.SaveSettingsReq;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** 总结方式设置（2026-12-28）：读取归一、保存归一/AI 白名单写入。 */
class SettingsServiceSummaryModeTest {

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

    @Test
    void getNormalizesNullBlankAndInvalidToFull() {
        UserSetting row = new UserSetting();
        row.setUserId(1L);
        when(mapper.selectById(1L)).thenReturn(row);

        assertEquals("full", svc.get(1L).summaryMode());
        row.setSummaryMode("");
        assertEquals("full", svc.get(1L).summaryMode());
        row.setSummaryMode("garbage");
        assertEquals("full", svc.get(1L).summaryMode());
        row.setSummaryMode("chunked");
        assertEquals("chunked", svc.get(1L).summaryMode());
        row.setSummaryMode(" CHUNKED ");
        assertEquals("chunked", svc.get(1L).summaryMode());

        when(mapper.selectById(2L)).thenReturn(null);
        assertEquals("full", svc.get(2L).summaryMode());
    }

    @Test
    void saveNormalizesProvidedModeAndKeepsExistingWhenAbsent() throws Exception {
        UserSetting row = new UserSetting();
        row.setUserId(1L);
        row.setSummaryMode("chunked");
        when(mapper.selectById(1L)).thenReturn(row);

        svc.save(1L, req("{\"summaryMode\":\" full \"}"));
        assertEquals("full", row.getSummaryMode());

        row.setSummaryMode("chunked");
        svc.save(1L, req("{\"summaryMode\":\"bogus\"}"));
        assertEquals("full", row.getSummaryMode());

        row.setSummaryMode("chunked");
        svc.save(1L, req("{\"summaryMode\":\"CHUNKED\"}"));
        assertEquals("chunked", row.getSummaryMode());

        svc.save(1L, req("{}"));
        assertEquals("chunked", row.getSummaryMode(), "不传=保持原值");
    }

    @Test
    void aiWhitelistAcceptsOnlyFullOrChunkedAndPersists() throws Exception {
        assertTrue(SettingsService.AI_WRITABLE_SETTING_KEYS.contains("summaryMode"));
        assertEquals("chunked", svc.aiNormalizeSetting("summaryMode", " CHUNKED "));
        assertEquals("full", svc.aiNormalizeSetting("summaryMode", "full"));
        assertThrows(BizException.class, () -> svc.aiNormalizeSetting("summaryMode", "auto"));

        UserSetting row = new UserSetting();
        row.setUserId(1L);
        when(mapper.selectById(1L)).thenReturn(row);
        svc.aiUpdateSetting(1L, "summaryMode", "chunked");
        assertEquals("chunked", row.getSummaryMode());
    }
}
