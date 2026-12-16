package com.vid2note.user.dto;

/**
 * 云端语音识别连通性测试：apiKey 传空时使用已保存的 Key；
 * engine=volcano 走火山豆包 WebSocket 探测，engine=bailian 走百炼原生接口真实转写探测。
 */
public record AsrTestReq(String baseUrl, String apiKey, String engine, String model) {
}
