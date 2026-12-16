package com.vid2note.user.dto;

/**
 * 供应商连通性测试结果（大模型 / 语音识别统一形态）。
 */
public record ProviderTestResult(boolean ok, long latencyMs, String message) {
}
