package com.vid2note.llm;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2026-12-21：思考深度（off/low/high/max）按 flavor 注入请求体 */
class LlmFlavorThinkingDepthTest {

    @Test
    void arkMapsThinkingSwitchAndReasoningEffort() {
        Map<String, Object> body = new HashMap<>();
        LlmFlavor.ARK.applyThinking(body, true, "doubao-seed", "high");
        assertEquals(Map.of("type", "enabled"), body.get("thinking"));
        assertEquals("high", body.get("reasoning_effort"));

        Map<String, Object> off = new HashMap<>();
        LlmFlavor.ARK.applyThinking(off, false, "doubao-seed", "off");
        assertEquals(Map.of("type", "disabled"), off.get("thinking"));
        assertFalse(off.containsKey("reasoning_effort"));
    }

    @Test
    void deepseekAndZhipuDepthParameters() {
        Map<String, Object> ds = new HashMap<>();
        LlmFlavor.DEEPSEEK.applyThinking(ds, true, "deepseek-v4.1-flash", "max");
        assertEquals(Map.of("type", "enabled"), ds.get("thinking"));
        assertEquals("max", ds.get("reasoning_effort"));

        Map<String, Object> zp = new HashMap<>();
        LlmFlavor.ZHIPU.applyThinking(zp, false, "glm-5.3", "off");
        assertEquals(true, zp.get("enable_thinking"));
        assertNull(zp.get("reasoning_effort"));
    }

    @Test
    void genericUsesReasoningEffortOnlyWhenDepthSelected() {
        Map<String, Object> none = new HashMap<>();
        LlmFlavor.OPENAI_GENERIC.applyThinking(none, true, "deepseek-v4.1-flash");
        assertTrue(none.isEmpty());

        Map<String, Object> low = new HashMap<>();
        LlmFlavor.OPENAI_GENERIC.applyThinking(low, true, "deepseek-v4.1-flash", "low");
        assertEquals("low", low.get("reasoning_effort"));
        assertFalse(low.containsKey("thinking"));

        Map<String, Object> off = new HashMap<>();
        LlmFlavor.OPENAI_GENERIC.applyThinking(off, false, "deepseek-v4.1-flash", "off");
        assertEquals(false, off.get("enable_thinking"));
        assertFalse(off.containsKey("reasoning_effort"));
    }
}
