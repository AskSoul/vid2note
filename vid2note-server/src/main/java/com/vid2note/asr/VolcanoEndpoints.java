package com.vid2note.asr;

import com.vid2note.common.exception.BizException;

import java.util.Locale;

/**
 * 火山方舟 / 豆包语音识别端点推导（2026-12-27 合并预设后引入）：
 * - Base URL 为 wss/ws 端点：历史火山豆包语音卡手填服务端点，原样使用；
 * - Base URL 留空：历史 Plan 默认端点；
 * - 方舟 Agent Plan（含 /api/plan）：Plan 专属语音端点；
 * - 方舟普通开通（/api/v3 等）：豆包语音标准端点；
 * - 方舟 Coding Plan（含 /api/coding）：官方不含语音模型，直接报错提示。
 */
public final class VolcanoEndpoints {

    public static final String STANDARD_ENDPOINT =
            "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_nostream";

    private VolcanoEndpoints() {
    }

    public static String resolve(String baseUrl) {
        String v = baseUrl == null ? "" : baseUrl.trim();
        if (v.isEmpty()) return VolcanoAsrClient.DEFAULT_ENDPOINT;
        String lower = v.toLowerCase(Locale.ROOT);
        if (lower.startsWith("ws://") || lower.startsWith("wss://")) return v;
        if (lower.contains("/api/coding")) {
            throw new BizException("Coding Plan 套餐不支持语音模型，请使用 Agent Plan 专属 API Key 或豆包语音控制台 API Key");
        }
        if (lower.contains("/api/plan")) return VolcanoAsrClient.DEFAULT_ENDPOINT;
        return STANDARD_ENDPOINT;
    }
}
