package com.vid2note.asr;

import com.vid2note.common.exception.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 火山方舟/豆包语音合并后的端点推导单测（2026-12-27）。 */
class VolcanoEndpointsTest {

    @Test
    void planBaseUrlUsesPlanEndpoint() {
        assertEquals(VolcanoAsrClient.DEFAULT_ENDPOINT,
                VolcanoEndpoints.resolve("https://ark.cn-beijing.volces.com/api/plan/v3"));
    }

    @Test
    void normalArkBaseUrlUsesStandardEndpoint() {
        assertEquals(VolcanoEndpoints.STANDARD_ENDPOINT,
                VolcanoEndpoints.resolve("https://ark.cn-beijing.volces.com/api/v3"));
    }

    @Test
    void blankOrWssKeepsLegacyVolcanoBehavior() {
        assertEquals(VolcanoAsrClient.DEFAULT_ENDPOINT, VolcanoEndpoints.resolve(null));
        assertEquals(VolcanoAsrClient.DEFAULT_ENDPOINT, VolcanoEndpoints.resolve(" "));
        String custom = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_nostream";
        assertEquals(custom, VolcanoEndpoints.resolve(custom));
    }

    @Test
    void codingPlanRejectsVoiceModel() {
        BizException ex = assertThrows(BizException.class,
                () -> VolcanoEndpoints.resolve("https://ark.cn-beijing.volces.com/api/coding/v3"));
        assertTrue(ex.getMessage().contains("Coding Plan"));
    }
}
