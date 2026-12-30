package com.vid2note.user;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模型可用状态策略（2026-12-22 A+C 方案）：
 * - 自动检测结果缓存 10 分钟；期间打开面板/切换模型直接复用；
 * - 配额耗尽类 429 解析服务商给的 UTC 重置时间（如 "reset at 01-15 16:00:00 UTC"），
 *   在此之前保持不可用且不重复请求，到期后允许重新检测；
 * - 运行时对话结果（成功/失败）也写入状态；400 请求格式错误不算模型不可用。
 */
public final class ModelHealthPolicy {

    /** 自动检测结果缓存时间：10 分钟 */
    public static final long CACHE_TTL_MS = 10 * 60 * 1000L;

    /** "reset(s) at MM-DD HH:mm:ss UTC"（百炼 token-plan 配额耗尽报错文案） */
    private static final Pattern RESET_AT_UTC = Pattern.compile(
            "(?i)reset(?:s)?\\s+at\\s+(\\d{1,2})-(\\d{1,2})\\s+(\\d{1,2}):(\\d{2}):(\\d{2})\\s*UTC");

    private ModelHealthPolicy() {
    }

    /**
     * 模型/账号不可用类错误判定（用于运行时对话结果写健康状态）：
     * 400 请求格式错误（invalid_request_error / 历史消息角色不合法）不算模型不可用。
     */
    public static boolean isModelHealthError(String msg) {
        if (msg == null || msg.isBlank()) {
            return false;
        }
        String m = msg.toLowerCase();
        if (m.contains("invalid_request_error") || m.contains("must follow a user message")
                || m.contains("bad_request") || m.contains("llm 调用失败(400)")) {
            return false;
        }
        return m.contains("llm 调用失败(401)") || m.contains("llm 调用失败(403)")
                || m.contains("llm 调用失败(404)") || m.contains("llm 调用失败(429)")
                || m.contains("llm 调用失败(500)") || m.contains("llm 调用失败(502)")
                || m.contains("llm 调用失败(503)") || m.contains("llm 调用失败(504)")
                || m.contains("insufficient_quota") || m.contains("invalid api key")
                || m.contains("invalid_api_key") || (m.contains("api key") && (m.contains("无效") || m.contains("错误") || m.contains("过期")))
                || m.contains("unauthorized") || m.contains("authentication")
                || m.contains("model not found") || m.contains("does not exist")
                || m.contains("配额") || m.contains("余额") || m.contains("额度") || m.contains("欠费")
                || (m.contains("quota") && (m.contains("exhausted") || m.contains("exceeded")));
    }

    /**
     * 解析配额耗尽报错里的重置时间（UTC 年月日推断：今年该时刻已过则取明年），转为服务器本地时区。
     * 无可解析日期返回 null（此时仅按 10 分钟缓存重试）。
     */
    public static LocalDateTime parseRetryAt(String msg) {
        if (msg == null || msg.isBlank()) {
            return null;
        }
        Matcher matcher = RESET_AT_UTC.matcher(msg);
        if (!matcher.find()) {
            return null;
        }
        try {
            int month = Integer.parseInt(matcher.group(1));
            int day = Integer.parseInt(matcher.group(2));
            int hour = Integer.parseInt(matcher.group(3));
            int minute = Integer.parseInt(matcher.group(4));
            int second = Integer.parseInt(matcher.group(5));
            ZoneOffset utc = ZoneOffset.UTC;
            int year = Instant.now().atZone(utc).getYear();
            LocalDateTime candidate = LocalDateTime.of(year, month, day, hour, minute, second);
            if (!candidate.toInstant(utc).isAfter(Instant.now())) {
                candidate = LocalDateTime.of(year + 1, month, day, hour, minute, second);
            }
            return candidate.atZone(utc).withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        } catch (DateTimeException | NumberFormatException e) {
            return null;
        }
    }

    /** 本地时间 → epoch millis（null 安全） */
    public static Long toMillis(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
