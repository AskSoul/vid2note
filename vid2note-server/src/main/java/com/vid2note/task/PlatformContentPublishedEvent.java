package com.vid2note.task;

/**
 * 平台内容上架事件（2026-11-16）：素材上架/导入上架后发布，由 learn 包的监听器异步预生成双语译文。
 * 用事件而非直接依赖，避免 PlatformContentService → SubtitleI18nService → TaskService →
 * PlatformContentService 的循环依赖（Spring Boot 2.6+ 默认禁止循环引用）。
 */
public record PlatformContentPublishedEvent(long taskId) {
}
