package com.vid2note.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #23 工具循环请求序列化回归（2026-11-21 用户实测踩坑）：
 * ChatMessage 的工具字段必须 snake_case（tool_calls/tool_call_id）——camelCase 会被网关当未知字段
 * 忽略，round≥2 请求的 tool 消息缺 tool_call_id 被 DeepSeek 422（missing field `tool_call_id`）。
 */
class LlmClientSerializationTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void toolMessageUsesSnakeCaseToolCallId() throws Exception {
        LlmClient.ChatMessage m = LlmClient.ChatMessage.tool("call_1_0", "检索结果文本");
        JsonNode node = om.readTree(om.writeValueAsString(m));
        assertTrue(node.has("tool_call_id"), "tool 消息必须带 tool_call_id");
        assertTrue("call_1_0".equals(node.path("tool_call_id").asText()), "tool_call_id 值正确");
        assertTrue("tool".equals(node.path("role").asText()));
        assertFalse(node.has("toolCallId"), "不得残留 camelCase 字段（网关当未知字段忽略）");
    }

    @Test
    void assistantToolCallsUseSnakeCaseToolCalls() throws Exception {
        Map<String, Object> fn = new HashMap<>();
        fn.put("name", "get_transcript");
        fn.put("arguments", "{\"startSec\":630,\"endSec\":720}");
        Map<String, Object> tc = new HashMap<>();
        tc.put("id", "call_1_0");
        tc.put("type", "function");
        tc.put("function", fn);
        LlmClient.ChatMessage m = LlmClient.ChatMessage.assistantToolCalls("我先调取文稿", List.of(tc));
        JsonNode node = om.readTree(om.writeValueAsString(m));
        assertTrue(node.has("tool_calls"), "assistant 消息必须带 tool_calls");
        assertTrue("call_1_0".equals(node.path("tool_calls").get(0).path("id").asText()), "tool_calls[0].id 正确");
        assertFalse(node.has("toolCallId"), "assistant 回合不得带 tool_call_id");
        assertFalse(node.has("toolCalls".toUpperCase()), "sanity");
    }

    @Test
    void plainMessageKeepsNullFieldsOut() throws Exception {
        JsonNode node = om.readTree(om.writeValueAsString(LlmClient.ChatMessage.user("你好")));
        assertFalse(node.has("tool_calls"), "普通消息不序列化工具字段（部分网关拒收 null tool_calls）");
        assertFalse(node.has("tool_call_id"));
        assertTrue("你好".equals(node.path("content").asText()));
    }
}
