package com.vid2note.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2026-12-22：语言模型看图能力按模型名判断（模型列表视觉徽标 + 发图开关共用） */
class LlmFlavorVisionTest {

    private static boolean vision(String model) {
        // 判断与 flavor 无关（LlmFlavor 按模型名统一判断）
        return LlmFlavor.OPENAI_GENERIC.visionSupported(model);
    }

    @Test
    void multimodalModelNamesAreSupported() {
        assertTrue(vision("doubao-seed-2.1-pro"));
        assertTrue(vision("doubao-seed-2.1-lite"));
        assertTrue(vision("deepseek-v4.1-flash"));
        assertTrue(vision("deepseek-flash"));
        assertTrue(vision("deepseek-vl2"));
        assertTrue(vision("glm-5.3-flash"));
        assertTrue(vision("glm-4v-plus"));
        assertTrue(vision("qwen2.5-vl-72b-instruct"));
        assertTrue(vision("qwen3-vl-plus"));
        assertTrue(vision("gpt-4o-mini"));
        assertTrue(vision("gpt-4.1"));
        assertTrue(vision("gpt-5"));
        assertTrue(vision("gemini-2.5-flash"));
        assertTrue(vision("claude-3-5-sonnet"));
        assertTrue(vision("claude-sonnet-4"));
        assertTrue(vision("kimi-vision"));
        assertTrue(vision("kimi-k3.1-pro"));
        assertTrue(vision("kimi-k2.5"));
        assertTrue(vision("meta-llama/llama-4-scout-17b-16e-instruct"));
        assertTrue(vision("x-ai/grok-4"));
        assertTrue(vision("google/gemma-3-27b-it"));
        assertTrue(vision("o3"));
        assertTrue(vision("o4-mini"));
        assertTrue(vision("llava-v1.6"));
    }

    @Test
    void webSearchCapabilityDependsOnFlavorAndModel() {
        assertTrue(LlmFlavor.of("https://ark.cn-beijing.volces.com/api/v3").webSearchSupported("doubao-seed-2.1-pro"));
        assertTrue(LlmFlavor.of("https://api.deepseek.com/v1").webSearchSupported("deepseek-flash"));
        assertFalse(LlmFlavor.of("https://api.deepseek.com/v1").webSearchSupported("deepseek-v4-pro"));
        assertTrue(LlmFlavor.of("https://open.bigmodel.cn/api/paas/v4").webSearchSupported("glm-5.3"));
        // 百炼 / DashScope（含工作空间域名）走 enable_search
        assertEquals(LlmFlavor.QWEN, LlmFlavor.of("https://llm-au9oj2a444iu862f.cn-beijing.maas.aliyuncs.com"));
        assertTrue(LlmFlavor.of("https://llm-au9oj2a444iu862f.cn-beijing.maas.aliyuncs.com").webSearchSupported("deepseek-v4.1-flash-1214"));
        assertTrue(LlmFlavor.of("https://dashscope.aliyuncs.com/compatible-mode/v1").webSearchSupported("qwen-plus"));
        assertEquals(true, LlmFlavor.of("https://dashscope.aliyuncs.com/compatible-mode/v1").webSearchExtraBody("qwen-plus").get("enable_search"));
        // OpenRouter：plugins web
        assertEquals(LlmFlavor.OPENROUTER, LlmFlavor.of("https://openrouter.ai/api/v1"));
        assertTrue(LlmFlavor.of("https://openrouter.ai/api/v1").webSearchSupported("openai/gpt-4o-mini"));
        assertEquals(java.util.List.of(java.util.Map.of("id", "web")),
                LlmFlavor.of("https://openrouter.ai/api/v1").webSearchExtraBody("openai/gpt-4o-mini").get("plugins"));
        // Kimi：本地 web_search 工具（/v1/tools/search）
        assertEquals(LlmFlavor.KIMI, LlmFlavor.of("https://api.moonshot.cn/v1"));
        assertTrue(LlmFlavor.of("https://api.moonshot.cn/v1").webSearchSupported("kimi-k3.1-pro"));
        assertNull(LlmFlavor.of("https://api.moonshot.cn/v1").webSearchExtraBody("kimi-k3.1-pro"));
        // OpenAI：仅 search-preview 系列支持 web_search_options
        assertEquals(LlmFlavor.OPENAI, LlmFlavor.of("https://api.openai.com/v1"));
        assertTrue(LlmFlavor.of("https://api.openai.com/v1").webSearchSupported("gpt-4o-search-preview"));
        assertFalse(LlmFlavor.of("https://api.openai.com/v1").webSearchSupported("gpt-4o-mini"));
        // 未知通用网关不启用
        assertFalse(LlmFlavor.of("https://example.com/v1").webSearchSupported("deepseek-flash"));
    }

    @Test
    void textOnlyOrUnknownModelNamesAreNotSupported() {
        assertFalse(vision("glm-5.3"));
        assertFalse(vision("glm-5.4"));
        assertFalse(vision("deepseek-v4-pro"));
        assertFalse(vision("qwen-plus"));
        assertFalse(vision("gpt-3.5-turbo"));
        assertFalse(vision("text-embedding-3-large"));
        assertFalse(vision(""));
        assertFalse(vision(null));
    }
}
