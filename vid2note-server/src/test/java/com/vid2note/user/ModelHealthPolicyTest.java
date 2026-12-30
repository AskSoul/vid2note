package com.vid2note.user;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2026-12-22 A+C：模型可用状态策略（10 分钟缓存 + 配额耗尽重置时间解析 + 400 不算模型不可用） */
class ModelHealthPolicyTest {

    @Test
    void parseResetAtUtcFromQuotaMessage() {
        ZonedDateTime future = ZonedDateTime.now(ZoneOffset.UTC).plusDays(20);
        String when = future.format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"));
        String msg = "LLM 调用失败(429): {\"error\":{\"message\":\"Your token-plan 1-month quota has been exhausted. "
                + "The quota will reset at " + when + " UTC.\",\"type\":\"insufficient_quota\"}}";
        LocalDateTime retry = ModelHealthPolicy.parseRetryAt(msg);
        assertNotNull(retry);
        long retryMs = retry.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        long expected = future.toInstant().toEpochMilli();
        assertTrue(Math.abs(retryMs - expected) < 2000, "retry=" + retryMs + " expected=" + expected);
        // 无重置时间 / 非法日期返回 null
        assertNull(ModelHealthPolicy.parseRetryAt("quota exhausted"));
        assertNull(ModelHealthPolicy.parseRetryAt("reset at 99-99 99:99:99 UTC"));
    }

    @Test
    void modelHealthErrorClassification() {
        assertTrue(ModelHealthPolicy.isModelHealthError("LLM 调用失败(401): invalid api key"));
        assertTrue(ModelHealthPolicy.isModelHealthError("LLM 调用失败(429): insufficient_quota"));
        assertTrue(ModelHealthPolicy.isModelHealthError("LLM 调用失败(404): model not found"));
        assertFalse(ModelHealthPolicy.isModelHealthError(
                "LLM 调用失败(400): {\"error\":{\"type\":\"invalid_request_error\",\"message\":\"an assistant message must follow a user message\"}}"));
        assertFalse(ModelHealthPolicy.isModelHealthError("连接中断"));
    }
}
