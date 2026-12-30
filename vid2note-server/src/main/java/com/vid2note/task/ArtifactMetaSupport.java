package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.util.AtomicFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 产物旁路元数据（2026-12-28 过期指纹与导图失败原因；不进 artifact 表/历史/平台打包，删任务随目录清理）：
 * - summary.meta.json：{"sourceCuesRev": "<cues.json 原文 SHA-256>",
 *   "summaryMode": "full|chunked", "fallbackReason": "context_length|truncated|null"} —— 过期指纹 + 本次总结方式与降级提示；
 * - map.error.json：{"message": "失败原因"} —— LLM 导图生成失败时供导图页签展示失败原因占位；
 * - map.json 根节点的 sourceSummaryRevision 负责导图→总结指纹（在 MindmapStep 写入）。
 */
public final class ArtifactMetaSupport {

    public static final String SUMMARY_META_FILE = "summary.meta.json";
    public static final String MAP_ERROR_FILE = "map.error.json";

    private static final ObjectMapper OM = new ObjectMapper();

    private ArtifactMetaSupport() {
    }

    /** 总结运行信息：summaryMode=full|chunked（旧任务 null）；fallbackReason=context_length|truncated|null */
    public record SummaryRunInfo(String summaryMode, String fallbackReason) {
    }

    /** 写 summary.meta.json：只更新 sourceCuesRev，保留已有 summaryMode/fallbackReason（手动编辑总结保存走这里） */
    public static void writeSummaryMeta(Path dir, String cuesPath) {
        if (dir == null) {
            return;
        }
        try {
            String cuesRaw = readFileString(cuesPath);
            String cuesRev = cuesRaw == null ? null : ContentRevision.of(cuesRaw);
            JsonNode existing = readJson(dir.resolve(SUMMARY_META_FILE));
            String mode = existing == null ? null : textField(existing, "summaryMode");
            String fallback = existing == null ? null : textField(existing, "fallbackReason");
            writeSummaryMetaFile(dir, cuesRev, mode, fallback);
        } catch (Exception e) {
            // 指纹写入失败不影响主流程（读时按未知处理，不误报过期）
        }
    }

    /** 写 summary.meta.json：记录本次总结运行信息（sourceCuesRev + 实际路径 summaryMode + 降级原因 fallbackReason） */
    public static void writeSummaryMeta(Path dir, String cuesPath, String summaryMode, String fallbackReason) {
        if (dir == null) {
            return;
        }
        try {
            String cuesRaw = readFileString(cuesPath);
            String cuesRev = cuesRaw == null ? null : ContentRevision.of(cuesRaw);
            writeSummaryMetaFile(dir, cuesRev, summaryMode, fallbackReason);
        } catch (Exception e) {
            // 运行信息写入失败不影响主流程
        }
    }

    private static void writeSummaryMetaFile(Path dir, String cuesRev, String summaryMode,
                                             String fallbackReason) throws Exception {
        Map<String, Object> meta = new LinkedHashMap<>();
        if (cuesRev != null) {
            meta.put("sourceCuesRev", cuesRev);
        }
        if (summaryMode != null) {
            meta.put("summaryMode", summaryMode);
        }
        if (summaryMode != null || fallbackReason != null) {
            meta.put("fallbackReason", fallbackReason);
        }
        AtomicFiles.writeString(dir.resolve(SUMMARY_META_FILE), OM.writeValueAsString(meta));
    }

    /** 读取 summary.meta.json 的总结方式与降级原因；文件缺失/字段缺失/非法返回 null */
    public static SummaryRunInfo readSummaryRunInfo(Path dir) {
        JsonNode n = readJson(dir == null ? null : dir.resolve(SUMMARY_META_FILE));
        if (n == null) {
            return new SummaryRunInfo(null, null);
        }
        return new SummaryRunInfo(textField(n, "summaryMode"), textField(n, "fallbackReason"));
    }

    private static String textField(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull() || !v.isTextual()) {
            return null;
        }
        String s = v.asText();
        return s.isBlank() ? null : s;
    }

    /** 是否存在 summary.meta.json（判断旧导图无指纹时是否已被新总结编辑过） */
    public static boolean hasSummaryMeta(Path dir) {
        return dir != null && Files.isRegularFile(dir.resolve(SUMMARY_META_FILE));
    }

    /** 读取 summary.meta.json 的 sourceCuesRev；文件缺失/非法/空返回 null（按未知处理） */
    public static String readSummarySourceRev(Path dir) {
        JsonNode n = readJson(dir == null ? null : dir.resolve(SUMMARY_META_FILE));
        String rev = n == null ? null : n.path("sourceCuesRev").asText("");
        return rev == null || rev.isBlank() ? null : rev;
    }

    /** 写 map.error.json（导图 LLM 失败原因） */
    public static void writeMapError(Path dir, String message) {
        if (dir == null) {
            return;
        }
        try {
            String msg = message == null ? "未知错误" : message;
            if (msg.length() > 500) {
                msg = msg.substring(0, 500);
            }
            AtomicFiles.writeString(dir.resolve(MAP_ERROR_FILE), OM.writeValueAsString(Map.of("message", msg)));
        } catch (Exception e) {
            // 忽略：失败原因写不进内存旁路时仍由任务错误信息兜底
        }
    }

    /** 读取 map.error.json 的失败原因；无/非法返回 null */
    public static String readMapError(Path dir) {
        JsonNode n = readJson(dir == null ? null : dir.resolve(MAP_ERROR_FILE));
        String msg = n == null ? null : n.path("message").asText("");
        return msg == null || msg.isBlank() ? null : msg;
    }

    public static void clearMapError(Path dir) {
        if (dir == null) {
            return;
        }
        try {
            Files.deleteIfExists(dir.resolve(MAP_ERROR_FILE));
        } catch (IOException e) {
            // 忽略
        }
    }

    public static String readFileString(String path) {
        if (path == null) {
            return null;
        }
        try {
            Path p = Path.of(path);
            return Files.isRegularFile(p) ? Files.readString(p) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static JsonNode readJson(Path p) {
        if (p == null || !Files.isRegularFile(p)) {
            return null;
        }
        try {
            JsonNode n = OM.readTree(p.toFile());
            return n != null && n.isObject() ? n : null;
        } catch (Exception e) { /* 快照 JSON 读取失败按无元数据返回 */
            return null;
        }
    }
}
