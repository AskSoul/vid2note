package com.vid2note.pipeline;

import java.util.List;
import java.util.Locale;

/**
 * 总结降级判定纯逻辑（2026-12-28）：
 * - 全文单次路径遇到「上下文/输入超限」自动降级为分段摘要；
 * - 提高 max_tokens 时遇到「参数不支持/超过模型最大输出」停止提额并降级；
 * - 鉴权（401/403）、限流（429）、模型不存在等普通错误不得误判为可降级。
 */
public final class SummaryFallbackSupport {

    private SummaryFallbackSupport() {
    }

    /** 上下文/输入超限关键词（大小写不敏感，覆盖 OpenAI 兼容网关与常见国产厂商文案） */
    private static final List<String> CONTEXT_OVERFLOW_HINTS = List.of(
            "maximum context length",
            "context_length_exceeded",
            "context length",
            "context window",
            "prompt is too long",
            "input is too long",
            "request is too large",
            "too many tokens",
            "reduce the length of the messages",
            "tokens in request",
            "exceeds the model",
            "exceeds the context",
            "exceeds maximum context",
            "上下文过长",
            "上下文超限",
            "超出上下文",
            "超过最大上下文",
            "输入过长",
            "token 数超出",
            "超出最大 token");

    /** 明确不可降级的错误信号：鉴权/限流/模型名/额度等，避免被宽泛关键词误伤 */
    private static final List<String> NON_FALLBACK_HINTS = List.of(
            "调用失败(401)",
            "调用失败(403)",
            "调用失败(429)",
            "http 401",
            "http 403",
            "http 429",
            "status=401",
            "status=403",
            "status=429",
            "unauthorized",
            "authentication",
            "invalid api key",
            "incorrect api key",
            "鉴权",
            "密钥",
            "余额不足",
            "insufficient_quota",
            "rate limit",
            "rate_limit",
            "too many requests",
            "model_not_found",
            "model not found",
            "模型不存在",
            "invalid model");

    /** 模型不接受/超过上限的 max_tokens 参数错误 */
    private static final List<String> MAX_TOKENS_MENTIONS = List.of(
            "max_tokens", "max tokens", "max_completion_tokens", "max_output_tokens");

    private static final List<String> MAX_TOKENS_PARAM_ERROR_HINTS = List.of(
            "invalid",
            "must be",
            "less than",
            "at most",
            "maximum",
            "exceed",
            "too large",
            "too big",
            "greater than",
            "out of range",
            "unsupported",
            "not support",
            "does not support",
            "超过",
            "不能超过",
            "上限",
            "范围",
            "不支持");

    /**
     * 是否上下文/输入长度超限：命中明确超限文案或 HTTP 413；401/403/429 与模型名/Key 错误返回 false。
     */
    public static boolean isContextOverflow(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String m = message.toLowerCase(Locale.ROOT);
        if (containsAny(m, NON_FALLBACK_HINTS)) {
            return false;
        }
        if (m.contains("调用失败(413)") || m.contains("status=413") || m.contains("http 413")) {
            return true;
        }
        return containsAny(m, CONTEXT_OVERFLOW_HINTS);
    }

    /**
     * 是否 max_tokens 参数错误（模型不支持该参数或超过允许的最大输出值）：
     * 仅在消息提到 max_tokens 相关参数且含参数非法/超上限语义时命中。
     */
    public static boolean isMaxTokensParamError(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String m = message.toLowerCase(Locale.ROOT);
        if (!containsAny(m, MAX_TOKENS_MENTIONS)) {
            return false;
        }
        return containsAny(m, MAX_TOKENS_PARAM_ERROR_HINTS);
    }

    private static boolean containsAny(String lowerMessage, List<String> hints) {
        for (String h : hints) {
            if (lowerMessage.contains(h)) {
                return true;
            }
        }
        return false;
    }
}
