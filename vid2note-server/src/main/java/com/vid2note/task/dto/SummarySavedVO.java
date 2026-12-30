package com.vid2note.task.dto;

/** 总结编辑保存响应：现有导图树（不自动重建，保留旧图，无则 null）+ 新内容版本号 + 导图是否待更新 + 最新翻译状态。 */
public record SummarySavedVO(Object mapTree, String revision, boolean mapStale, TranslationStateVO translation) {
}
