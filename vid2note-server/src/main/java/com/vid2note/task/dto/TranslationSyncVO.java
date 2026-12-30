package com.vid2note.task.dto;

/**
 * 总结原文/译文同步结果：conflict=true 表示两侧都被改过且未开启自动同步（或时间无法判断），需前端弹窗选择；
 * synced=true 时 side=以哪侧为准（source/translation），summaryMd/revision 为同步后的原文（side=translation 时已更新）。
 */
public record TranslationSyncVO(
        boolean conflict,
        boolean synced,
        String side,
        String summaryMd,
        String summaryRevision,
        TranslationStateVO translation) {
}