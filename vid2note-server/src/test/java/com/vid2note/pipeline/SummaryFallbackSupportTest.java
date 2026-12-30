package com.vid2note.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 总结降级判定（2026-12-28）：只认明确上下文超限/max_tokens 参数错误，鉴权/限流/模型名不误判。 */
class SummaryFallbackSupportTest {

    @Test
    void contextOverflowMatchesCommonMessages() {
        assertTrue(SummaryFallbackSupport.isContextOverflow(
                "LLM 调用失败(400): This model's maximum context length is 8192 tokens. However, you requested 12000 tokens in the request."));
        assertTrue(SummaryFallbackSupport.isContextOverflow("error code: context_length_exceeded"));
        assertTrue(SummaryFallbackSupport.isContextOverflow("This model's maximum context length is 128000 tokens"));
        assertTrue(SummaryFallbackSupport.isContextOverflow("Prompt is too long: 210000 tokens > 200000 maximum"));
        assertTrue(SummaryFallbackSupport.isContextOverflow("input is too long for requested model"));
        assertTrue(SummaryFallbackSupport.isContextOverflow("too many tokens in request"));
        assertTrue(SummaryFallbackSupport.isContextOverflow("Please reduce the length of the messages and try again"));
        assertTrue(SummaryFallbackSupport.isContextOverflow("LLM 调用失败(413): request entity too large"));
        assertTrue(SummaryFallbackSupport.isContextOverflow("文稿上下文过长，请缩短输入"));
    }

    @Test
    void contextOverflowDoesNotMisclassifyAuthRateLimitOrModelErrors() {
        assertFalse(SummaryFallbackSupport.isContextOverflow(
                "LLM 调用失败(401): 鉴权被拒——Key 无效、过期或无该端点权限"));
        assertFalse(SummaryFallbackSupport.isContextOverflow("LLM 调用失败(403): forbidden"));
        assertFalse(SummaryFallbackSupport.isContextOverflow("LLM 调用失败(429): rate limit reached"));
        assertFalse(SummaryFallbackSupport.isContextOverflow("LLM 调用失败(400): model not found"));
        assertFalse(SummaryFallbackSupport.isContextOverflow("LLM 调用失败(400): invalid api key"));
        assertFalse(SummaryFallbackSupport.isContextOverflow("LLM 调用失败(400): 模型不存在"));
        assertFalse(SummaryFallbackSupport.isContextOverflow("LLM 调用失败: ResourceAccessException timeout"));
        assertFalse(SummaryFallbackSupport.isContextOverflow(null));
        assertFalse(SummaryFallbackSupport.isContextOverflow("  "));
    }

    @Test
    void maxTokensParamErrorMatchesOnlyParameterFailures() {
        assertTrue(SummaryFallbackSupport.isMaxTokensParamError(
                "LLM 调用失败(400): max_tokens must be less than or equal to 8192"));
        assertTrue(SummaryFallbackSupport.isMaxTokensParamError(
                "LLM 调用失败(400): Unsupported parameter: 'max_tokens' is not supported with this model"));
        assertTrue(SummaryFallbackSupport.isMaxTokensParamError("max_tokens is too large: 16384"));
        assertTrue(SummaryFallbackSupport.isMaxTokensParamError("max_tokens 超过模型上限"));
        assertFalse(SummaryFallbackSupport.isMaxTokensParamError(
                "LLM 调用失败(400): This model's maximum context length is 8192 tokens"));
        assertFalse(SummaryFallbackSupport.isMaxTokensParamError("LLM 调用失败(401): 鉴权被拒"));
        assertFalse(SummaryFallbackSupport.isMaxTokensParamError("LLM 调用失败(429): rate limit"));
        assertFalse(SummaryFallbackSupport.isMaxTokensParamError(null));
    }
}
