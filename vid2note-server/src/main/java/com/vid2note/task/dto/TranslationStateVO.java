package com.vid2note.task.dto;

import java.util.Map;

/**
 * 播放器 NoteVO 的翻译状态（#105 2026-12-29；#113 分语言多版本）：
 * - summarySourceLang/mapSourceLang=实际检测的源内容语言码（无法识别为 null）；
 * - summaryVersions/mapVersions=按目标语言分桶的当前有效译文版本（各自独立失效/同步）；
 * - 旧顶层字段保留兼容：lang/langLabel=当前实际第二语言（视频语言既非第一也非第二时由视频语言替代）；
 *   summaryTrans/... 与 mapTransTree/... 取实际第二语言版本（无则 null/false），新前端读取 lang 计算切换按钮两端。
 */
public record TranslationStateVO(
        String lang,
        String langLabel,
        String summarySourceLang,
        String mapSourceLang,
        Map<String, SummaryTranslationVO> summaryVersions,
        Map<String, MapTranslationVO> mapVersions,
        String summaryTrans,
        String summaryTransRevision,
        boolean summaryOutOfSync,
        boolean summarySourceChanged,
        boolean summaryTransChanged,
        boolean summaryBothChanged,
        String summarySourceUpdatedAt,
        String summaryTransUpdatedAt,
        Object mapTransTree,
        String mapTransRevision) {
}