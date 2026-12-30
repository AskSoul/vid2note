package com.vid2note.user;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2026-12-21：供应商模型列表入口解析（百炼工作空间域名走 /compatible-mode/v1/models）与分组分类 */
class ProviderModelListTest {

    @Test
    void bailianWorkspaceUsesCompatibleModelsEndpointFirst() {
        String base = "https://llm-au9oj2a444iu862f.cn-beijing.maas.aliyuncs.com";
        List<String> urls = ProviderService.remoteModelUrls(base);
        assertEquals(2, urls.size());
        assertEquals(base + "/compatible-mode/v1/models", urls.get(0));
        assertEquals(base + "/models", urls.get(1));
    }

    @Test
    void bailianNativeOrPublicHostNormalization() {
        assertEquals(List.of("https://dashscope.aliyuncs.com/compatible-mode/v1/models",
                        "https://dashscope.aliyuncs.com/models"),
                ProviderService.remoteModelUrls("https://dashscope.aliyuncs.com/"));
        List<String> apiV1 = ProviderService.remoteModelUrls("https://llm-abc.cn-beijing.maas.aliyuncs.com/api/v1/");
        assertEquals("https://llm-abc.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/models", apiV1.get(0));
    }

    @Test
    void existingCompatibleBaseAndOtherProvidersKeepSingleUrl() {
        assertEquals(List.of("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/models"),
                ProviderService.remoteModelUrls("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/"));
        assertEquals(List.of("https://api.deepseek.com/v1/models"),
                ProviderService.remoteModelUrls("https://api.deepseek.com/v1"));
    }

    @Test
    void bailianMixedListClassifiesLanguageModelsAsLlm() {
        // 老 bailian key 现在与 qwen 同能力（大模型 + 语音识别）：语言模型归「大模型」，仅 ASR 命名归语音识别
        List<String> all = List.of("deepseek-v4.1-flash-1214", "glm-5.4", "qwen4-max",
                "qwen-audio-3.1-asr-flash", "qwen3-asr-flash", "wan3.0-video");
        List<String> llm = new ArrayList<>();
        List<String> asr = new ArrayList<>();
        List<String> other = new ArrayList<>();
        ProviderService.classifyRemoteModels("bailian", all, llm, asr, other);
        assertEquals(List.of("deepseek-v4.1-flash-1214", "glm-5.4", "qwen4-max"), llm);
        assertEquals(List.of("qwen-audio-3.1-asr-flash", "qwen3-asr-flash"), asr);
        assertEquals(List.of("wan3.0-video"), other);
    }

    @Test
    void llmBaseUrlAddsCompatibleModePrefixForBailianWorkspace() {
        String base = "https://llm-au9oj2a444iu862f.cn-beijing.maas.aliyuncs.com";
        assertEquals(base + "/compatible-mode/v1", ProviderService.llmBaseUrl(base, "bailian"));
        assertEquals(base + "/compatible-mode/v1", ProviderService.llmBaseUrl(base + "/", "qwen"));
        assertEquals(base + "/compatible-mode/v1", ProviderService.llmBaseUrl(base + "/api/v1", "bailian"));
        // 已带兼容前缀 / 非阿里域名 / 普通自定义供应商保持原样
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1",
                ProviderService.llmBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1/", "qwen"));
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1",
                ProviderService.llmBaseUrl("https://dashscope.aliyuncs.com", "bailian"));
        assertEquals("https://api.deepseek.com/v1",
                ProviderService.llmBaseUrl("https://api.deepseek.com/v1", "deepseek"));
        assertEquals("https://api.deepseek.com/v1",
                ProviderService.llmBaseUrl("https://api.deepseek.com/v1", "custom"));
        // 自定义供应商但填了阿里工作空间域名：大模型也需走兼容入口
        assertEquals(base + "/compatible-mode/v1", ProviderService.llmBaseUrl(base, "custom"));
    }

    @Test
    void mixedProviderClassifiesByNameAndAsrOnlyUnmatchedKeepsOldBehavior() {
        List<String> all = List.of("deepseek-chat", "whisper-large-v3", "gpt-4o-transcribe", "text-embedding-3-small", "tts-1");
        List<String> llm = new ArrayList<>();
        List<String> asr = new ArrayList<>();
        List<String> other = new ArrayList<>();
        ProviderService.classifyRemoteModels("openai", all, llm, asr, other);
        assertEquals(List.of("deepseek-chat"), llm);
        assertEquals(List.of("whisper-large-v3", "gpt-4o-transcribe"), asr);
        assertEquals(List.of("text-embedding-3-small", "tts-1"), other);

        // 火山方舟合并语音后按模型名混合分类（语言模型 / seed-asr / 其他）
        List<String> vllm = new ArrayList<>();
        List<String> vasr = new ArrayList<>();
        List<String> vother = new ArrayList<>();
        ProviderService.classifyRemoteModels("volcano", List.of("doubao-seed-1-6", "seed-asr-2.0", "tts-1"), vllm, vasr, vother);
        assertEquals(List.of("doubao-seed-1-6"), vllm);
        assertEquals(List.of("seed-asr-2.0"), vasr);
        assertEquals(List.of("tts-1"), vother);

        // 内置 FunASR 仍为纯 ASR 预设：全部归 asr
        List<String> lllm = new ArrayList<>();
        List<String> lasr = new ArrayList<>();
        List<String> lother = new ArrayList<>();
        ProviderService.classifyRemoteModels("local", List.of("volc.bigasr.custom"), lllm, lasr, lother);
        assertTrue(lllm.isEmpty());
        assertFalse(lasr.isEmpty());
        assertTrue(lother.isEmpty());
    }

    @Test
    void arkAgentPlanFallbackListWhenModelsEndpointUnsupported() {
        assertTrue(ProviderService.isArkAgentPlanUrl("https://ark.cn-beijing.volces.com/api/plan/v3"));
        assertTrue(ProviderService.isArkAgentPlanUrl("https://ark.cn-beijing.volces.com/api/plan"));
        assertFalse(ProviderService.isArkAgentPlanUrl("https://ark.cn-beijing.volces.com/api/coding/v3"));
        assertFalse(ProviderService.isArkAgentPlanUrl("https://ark.cn-beijing.volces.com/api/v3"));
        com.vid2note.user.dto.RemoteModelsVO vo = ProviderService.arkAgentPlanFallback("ark");
        assertTrue(vo.ok());
        assertTrue(vo.models().contains("deepseek-v4.1-flash"));
        assertTrue(vo.models().contains("ark-code-latest"));
        assertTrue(vo.llmModels().size() == vo.models().size());
        assertTrue(vo.message().contains("Agent Plan"));
    }
}
