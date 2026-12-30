package com.vid2note.user;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 界面偏好白名单：保留订阅页合集视频开关，两个旧工作台显示开关不再接收。 */
class UiPrefServiceTest {

    @Test
    void saveAcceptsCollectionDisplayPrefKeys() {
        UserUiPrefMapper mapper = Mockito.mock(UserUiPrefMapper.class);
        when(mapper.upsert(anyLong(), anyString(), anyString())).thenReturn(1);
        UiPrefService service = new UiPrefService(mapper);
        Map<String, String> prefs = new LinkedHashMap<>();
        prefs.put("v2n_show_collection_tasks", "1");
        prefs.put("v2n_show_subscribed_tasks", "1");
        prefs.put("v2n_show_collection_in_follow", "0");
        prefs.put("v2n_not_allowed_key", "1");
        assertEquals(1, service.save(1L, prefs));
        verify(mapper).upsert(1L, "v2n_show_collection_in_follow", "0");
        verify(mapper, never()).upsert(anyLong(), Mockito.eq("v2n_show_collection_tasks"), anyString());
        verify(mapper, never()).upsert(anyLong(), Mockito.eq("v2n_show_subscribed_tasks"), anyString());
        verify(mapper, never()).upsert(anyLong(), Mockito.eq("v2n_not_allowed_key"), anyString());
    }

    @Test
    void saveIgnoresRemovedAiStreamHintAndMobileFullscreenKeys() {
        UserUiPrefMapper mapper = Mockito.mock(UserUiPrefMapper.class);
        UiPrefService service = new UiPrefService(mapper);
        Map<String, String> prefs = new LinkedHashMap<>();
        prefs.put("v2n_ai_stream_hint", "0");
        prefs.put("v2n_ai_mobile_fullscreen", "1");
        assertEquals(0, service.save(1L, prefs));
        verify(mapper, never()).upsert(anyLong(), Mockito.eq("v2n_ai_stream_hint"), anyString());
        verify(mapper, never()).upsert(anyLong(), Mockito.eq("v2n_ai_mobile_fullscreen"), anyString());
    }

    @Test
    void saveAcceptsAndNormalizesUiLang() {
        UserUiPrefMapper mapper = Mockito.mock(UserUiPrefMapper.class);
        when(mapper.upsert(anyLong(), anyString(), anyString())).thenReturn(1);
        UiPrefService service = new UiPrefService(mapper);
        Map<String, String> prefs = new LinkedHashMap<>();
        prefs.put("v2n_ui_lang", " EN ");
        assertEquals(1, service.save(1L, prefs));
        verify(mapper).upsert(1L, "v2n_ui_lang", "en");
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("v2n_ui_lang", "fr");
        assertEquals(1, service.save(1L, bad));
        verify(mapper).upsert(1L, "v2n_ui_lang", "zh");
    }
}
