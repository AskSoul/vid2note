package com.vid2note.task.dto;

/**
 * 某目标语言的总结译文版本（#113）：文本/修订号/相对原文的块级同步状态与两侧最后修改时间。
 */
public record SummaryTranslationVO(
        String lang,
        String langLabel,
        String text,
        String revision,
        boolean outOfSync,
        boolean sourceChanged,
        boolean transChanged,
        boolean bothChanged,
        String sourceUpdatedAt,
        String transUpdatedAt) {
}