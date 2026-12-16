package com.vid2note.user.dto;

/**
 * LLM 连通性测试：apiKey 传空时使用已保存的 Key。
 */
public record LlmTestReq(String baseUrl, String model, String apiKey) {
}
