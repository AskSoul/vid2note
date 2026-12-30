package com.vid2note.user.dto;

/** 模型自动健康检测结果（2026-12-22 A+C：10 分钟缓存 + 配额耗尽冷却 + 跨设备落库） */
public record ModelHealthVO(boolean ok, String message, long checkedAt, Long retryAt, boolean cached) {
}
