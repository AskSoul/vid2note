package com.vid2note.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2026-12-21：模型面板思考深度参数校验与参数错误降级判定 */
class AiChatThinkingDepthTest {

    @Test
    void depthWhitelistAndNormalize() {
        assertEquals("off", AiChatService.normThinkingDepth("off"));
        assertEquals("low", AiChatService.normThinkingDepth(" LOW "));
        assertEquals("high", AiChatService.normThinkingDepth("High"));
        assertEquals("max", AiChatService.normThinkingDepth("max"));
        assertNull(AiChatService.normThinkingDepth(null));
        assertNull(AiChatService.normThinkingDepth(""));
        assertNull(AiChatService.normThinkingDepth("medium"));
        assertNull(AiChatService.normThinkingDepth("unknown"));
    }

    @Test
    void paramErrorDetectionForFallback() {
        assertTrue(AiChatService.isThinkingParamError("LLM 调用失败(400): Unrecognized request argument: reasoning_effort"));
        assertTrue(AiChatService.isThinkingParamError("LLM调用失败(422): unknown field reasoning_effort"));
        assertTrue(AiChatService.isThinkingParamError("LLM 调用失败(400): InvalidParameter unsupported parameter"));
        assertTrue(AiChatService.isThinkingParamError("LLM 调用失败(400): unknown parameter enable_thinking"));
        assertTrue(AiChatService.isThinkingParamError("LLM 调用失败(400): {\"error\":{\"code\":\"invalid_parameter_error\",\"message\":\"The value of the enable_thinking parameter is restricted to True.\"}}"));
        assertFalse(AiChatService.isThinkingParamError("LLM 调用失败(400): context length exceeded"));
        assertFalse(AiChatService.isThinkingParamError("LLM 调用失败(500): internal error"));
        assertFalse(AiChatService.isThinkingParamError(null));
    }
}
