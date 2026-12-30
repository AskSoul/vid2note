package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.vid2note.common.util.AtomicFiles;
import com.vid2note.user.LanguageOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 翻译元数据与译文文件的文件存储边界（#105 2026-12-29）：
 * - 新格式 translation.meta.json：version=2，summary/map 各按目标语言码分桶；
 * - 译文文件按目标语言分开：summary.trans.&lt;lang&gt;.md / map.trans.&lt;lang&gt;.json；
 * - 兼容旧单文件（summary.trans.md / map.trans.json）+ 旧单语言 meta 的幂等迁移（不丢译文/基线/时间戳），
 *   迁移完成后删除旧文件，后续只读新格式。
 */
class TranslationMetaStore {

    private static final Logger log = LoggerFactory.getLogger(TranslationMetaStore.class);
    static final String META_FILE = "translation.meta.json";
    static final String LEGACY_SUMMARY_TRANS_FILE = "summary.trans.md";
    static final String LEGACY_MAP_TRANS_FILE = "map.trans.json";
    private static final int META_VERSION = 2;

    private final ObjectMapper om;

    TranslationMetaStore(ObjectMapper om) {
        this.om = om;
    }

    static String summaryFile(String lang) {
        return "summary.trans." + lang + ".md";
    }

    static String mapFile(String lang) {
        return "map.trans." + lang + ".json";
    }

    String readText(Path p) {
        try {
            return Files.isRegularFile(p) ? Files.readString(p) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** 读取 meta；旧格式/旧单文件先幂等迁移成新格式（失败按无译文处理，不抛异常） */
    MetaFile readAndMigrate(Path dir) {
        Path p = dir.resolve(META_FILE);
        if (!Files.isRegularFile(p)) {
            return MetaFile.empty();
        }
        try {
            JsonNode root = om.readTree(p.toFile());
            if (root == null || !root.isObject()) {
                return MetaFile.empty();
            }
            if (root.path("version").asInt(0) == META_VERSION) {
                deleteLegacyQuietly(dir.resolve(LEGACY_SUMMARY_TRANS_FILE));
                deleteLegacyQuietly(dir.resolve(LEGACY_MAP_TRANS_FILE));
                return parseV2(root);
            }
            return migrateLegacy(dir, root);
        } catch (Exception e) {
            log.warn("翻译元数据读取失败（按无译文处理）: {}", e.getMessage());
            return MetaFile.empty();
        }
    }

    boolean write(Path dir, MetaFile meta) {
        try {
            ObjectNode root = om.createObjectNode();
            root.put("version", META_VERSION);
            root.set("summary", om.valueToTree(meta.summary()));
            root.set("map", om.valueToTree(meta.map()));
            AtomicFiles.writeString(dir.resolve(META_FILE), om.writeValueAsString(root));
            return true;
        } catch (Exception e) {
            log.warn("翻译元数据写入失败: {}", e.getMessage());
            return false;
        }
    }

    void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            log.warn("译文文件删除失败（忽略）: {}", p);
        }
    }

    private void deleteLegacyQuietly(Path p) {
        if (Files.isRegularFile(p)) {
            deleteQuietly(p);
        }
    }

    private MetaFile parseV2(JsonNode root) {
        Map<String, SummaryMeta> summary = parseSummaryMap(root.get("summary"));
        Map<String, MapMeta> map = parseMapMap(root.get("map"));
        return new MetaFile(summary, map);
    }

    private Map<String, SummaryMeta> parseSummaryMap(JsonNode node) {
        Map<String, SummaryMeta> out = new LinkedHashMap<>();
        if (node == null || !node.isObject()) {
            return out;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> e = fields.next();
            try {
                SummaryMeta m = om.treeToValue(e.getValue(), SummaryMeta.class);
                if (m == null) {
                    continue;
                }
                String lang = m.lang() == null || m.lang().isBlank() ? e.getKey() : m.lang();
                out.put(lang, new SummaryMeta(lang, m.sourceRevision(), m.transRevision(),
                        m.sourceUpdatedAt(), m.transUpdatedAt(), m.synced()));
            } catch (Exception ex) {
                log.warn("总结翻译元数据条目无效（忽略）: lang={}, {}", e.getKey(), ex.getMessage());
            }
        }
        return out;
    }

    private Map<String, MapMeta> parseMapMap(JsonNode node) {
        Map<String, MapMeta> out = new LinkedHashMap<>();
        if (node == null || !node.isObject()) {
            return out;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> e = fields.next();
            try {
                MapMeta m = om.treeToValue(e.getValue(), MapMeta.class);
                if (m == null) {
                    continue;
                }
                String lang = m.lang() == null || m.lang().isBlank() ? e.getKey() : m.lang();
                out.put(lang, new MapMeta(lang, m.sourceCuesRev(), m.transRevision(), m.transUpdatedAt()));
            } catch (Exception ex) {
                log.warn("导图翻译元数据条目无效（忽略）: lang={}, {}", e.getKey(), ex.getMessage());
            }
        }
        return out;
    }

    /** 旧格式（单 summary/单 map + 单文件）迁移为新格式：先复制旧译文到分语言文件，再写新 meta，最后删旧文件 */
    private MetaFile migrateLegacy(Path dir, JsonNode root) {
        Map<String, SummaryMeta> summary = new LinkedHashMap<>();
        Map<String, MapMeta> map = new LinkedHashMap<>();
        Path oldSummary = dir.resolve(LEGACY_SUMMARY_TRANS_FILE);
        SummaryMeta oldSm = parseLegacySummary(root.get("summary"));
        if (oldSm != null) {
            String raw = readText(oldSummary);
            if (raw != null) {
                copyTo(dir.resolve(summaryFile(oldSm.lang())), raw);
                summary.put(oldSm.lang(), oldSm);
            }
        }
        Path oldMap = dir.resolve(LEGACY_MAP_TRANS_FILE);
        MapMeta oldMm = parseLegacyMap(root.get("map"));
        if (oldMm != null) {
            String raw = readText(oldMap);
            if (raw != null) {
                copyTo(dir.resolve(mapFile(oldMm.lang())), raw);
                map.put(oldMm.lang(), oldMm);
            }
        }
        MetaFile migrated = new MetaFile(summary, map);
        if (!write(dir, migrated)) {
            throw new IllegalStateException("翻译元数据迁移写入失败（保留旧文件下次重试）");
        }
        deleteLegacyQuietly(oldSummary);
        deleteLegacyQuietly(oldMap);
        return migrated;
    }

    private SummaryMeta parseLegacySummary(JsonNode node) {
        if (node == null || !node.isObject() || !node.has("lang")) {
            return null;
        }
        try {
            SummaryMeta m = om.treeToValue(node, SummaryMeta.class);
            String lang = LanguageOptions.normalizeOrNull(m == null ? null : m.lang());
            if (m == null || lang == null) {
                return null;
            }
            return new SummaryMeta(lang, m.sourceRevision(), m.transRevision(),
                    m.sourceUpdatedAt(), m.transUpdatedAt(), m.synced());
        } catch (Exception e) {
            log.warn("旧总结翻译元数据无效（忽略）: {}", e.getMessage());
            return null;
        }
    }

    private MapMeta parseLegacyMap(JsonNode node) {
        if (node == null || !node.isObject() || !node.has("lang")) {
            return null;
        }
        try {
            MapMeta m = om.treeToValue(node, MapMeta.class);
            String lang = LanguageOptions.normalizeOrNull(m == null ? null : m.lang());
            if (m == null || lang == null) {
                return null;
            }
            return new MapMeta(lang, m.sourceCuesRev(), m.transRevision(), m.transUpdatedAt());
        } catch (Exception e) {
            log.warn("旧导图翻译元数据无效（忽略）: {}", e.getMessage());
            return null;
        }
    }

    private void copyTo(Path target, String raw) {
        try {
            AtomicFiles.writeString(target, raw);
        } catch (Exception e) {
            throw new IllegalStateException("旧译文迁移写入失败（保留旧文件下次重试）: " + e.getMessage(), e);
        }
    }
}