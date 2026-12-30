package com.vid2note.task.dto;

/**
 * 某目标语言的导图译文版本（#113）：译文树（结构/层级/t 锚点与原文一致）、修订号与最近更新时间。
 */
public record MapTranslationVO(
        String lang,
        String langLabel,
        Object tree,
        String revision,
        String updatedAt) {
}