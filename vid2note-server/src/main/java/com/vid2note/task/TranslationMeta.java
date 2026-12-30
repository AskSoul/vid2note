package com.vid2note.task;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 翻译元数据模型（#105 2026-12-29；#113 按目标语言分桶）：总结/导图译文按语言保存各自的
 * 语言码、源指纹、块级同步基线与两侧最后修改时间。纯数据结构，供 TaskTranslationService 与存储共用。
 */
record BlockBases(List<String> source, List<String> trans) {
}

record SummaryMeta(String lang, String sourceRevision, String transRevision,
                   String sourceUpdatedAt, String transUpdatedAt,
                   BlockBases synced) {
    List<String> syncedSourceBlocks() {
        return synced == null ? null : synced.source();
    }

    List<String> syncedTransBlocks() {
        return synced == null ? null : synced.trans();
    }
}

record MapMeta(String lang, String sourceCuesRev, String transRevision, String transUpdatedAt) {
}

/** 分语言元数据：summary/map 各自按目标语言码（zh/en/ja/ko）索引，各自独立失效/归档 */
record MetaFile(Map<String, SummaryMeta> summary, Map<String, MapMeta> map) {

    MetaFile {
        summary = summary == null ? new LinkedHashMap<>() : new LinkedHashMap<>(summary);
        map = map == null ? new LinkedHashMap<>() : new LinkedHashMap<>(map);
    }

    static MetaFile empty() {
        return new MetaFile(null, null);
    }

    SummaryMeta summaryOf(String lang) {
        return lang == null ? null : summary.get(lang);
    }

    MapMeta mapOf(String lang) {
        return lang == null ? null : map.get(lang);
    }

    MetaFile withSummaryMeta(SummaryMeta meta) {
        Map<String, SummaryMeta> next = new LinkedHashMap<>(summary);
        next.put(meta.lang(), meta);
        return new MetaFile(next, map);
    }

    MetaFile withMapMeta(MapMeta meta) {
        Map<String, MapMeta> next = new LinkedHashMap<>(map);
        next.put(meta.lang(), meta);
        return new MetaFile(summary, next);
    }

    MetaFile withoutAllSummary() {
        return new MetaFile(null, map);
    }

    MetaFile withoutAllMap() {
        return new MetaFile(summary, null);
    }
}