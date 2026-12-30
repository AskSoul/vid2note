package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 重新生成（regen）目标解析 / 校验 / 删除计划 / 选项持久化编解码（2026-12-28 三产物解耦）：
 * 纯逻辑无副作用，TaskService.regen 与单测共用；不再把下游（总结/导图）自动级联删除——
 * 是否关联由调用方显式传入组合 targets 决定。
 */
public final class TaskRegenSupport {

    private static final ObjectMapper OM = new ObjectMapper();

    static final String TRANSCRIPT = "transcript";
    static final String SUMMARY = "summary";
    static final String MINDMAP = "mindmap";
    static final String VOCAB = "vocab";
    static final String CHUNKS = "chunks";

    private static final Set<String> VALID = Set.of(TRANSCRIPT, SUMMARY, MINDMAP, VOCAB, CHUNKS);

    /**
     * 重新生成选项（持久化到 video_task.regen_flags，任务行是唯一来源）：
     * targets=本次显式要求的目标集合；forceSummary=总结无视「仅生成文稿」；forceAsr=文稿强制语音识别；
     * forceChunks=词块标注无视生成开关。DONE 时清空，失败/中断/取消/重启保留，重试/恢复按原选项继续。
     */
    public record RegenFlags(Set<String> targets, boolean forceSummary, boolean forceAsr, boolean forceChunks) {
        public RegenFlags {
            Set<String> copy = new LinkedHashSet<>();
            if (targets != null) {
                for (String t : targets) {
                    if (t != null) {
                        copy.add(t);
                    }
                }
            }
            targets = Set.copyOf(copy);
        }
    }

    /** 由规范化后的目标集合构造标志：summary/transcript/chunks 分别强制对应步骤 */
    public static RegenFlags flagsForTargets(Set<String> want) {
        Set<String> targets = want == null ? Set.of() : want;
        return new RegenFlags(targets, targets.contains(SUMMARY), targets.contains(TRANSCRIPT),
                targets.contains(CHUNKS));
    }

    /** 编码为 JSON 文本；null 或编码失败返回 null（安全降级，不抛异常） */
    public static String encodeRegenFlags(RegenFlags flags) {
        if (flags == null) {
            return null;
        }
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("targets", new ArrayList<>(flags.targets()));
            m.put("forceSummary", flags.forceSummary());
            m.put("forceAsr", flags.forceAsr());
            m.put("forceChunks", flags.forceChunks());
            return OM.writeValueAsString(m);
        } catch (Exception e) { /* 选项编码失败按无选项处理 */
            return null;
        }
    }

    /** 解码 regen_flags；空值/坏 JSON/非对象返回 null（按非 regen 流程处理，不抛异常拖垮流水线） */
    public static RegenFlags decodeRegenFlags(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode n = OM.readTree(json);
            if (n == null || !n.isObject()) {
                return null;
            }
            Set<String> targets = new LinkedHashSet<>();
            JsonNode t = n.get("targets");
            if (t != null && t.isArray()) {
                for (JsonNode x : t) {
                    if (x.isTextual()) {
                        targets.add(x.asText());
                    }
                }
            }
            return new RegenFlags(targets, n.path("forceSummary").asBoolean(false),
                    n.path("forceAsr").asBoolean(false), n.path("forceChunks").asBoolean(false));
        } catch (Exception e) { /* 坏 JSON 安全降级为无选项 */
            return null;
        }
    }

    /** 事务提交后要执行的文件操作（归档快照复制在前，产物/过期历史/错误标记删除在后） */
    static final class FileOps {
        final List<CopyOp> copies = new ArrayList<>();
        final List<Path> deletes = new ArrayList<>();
    }

    record CopyOp(Path src, Path dest) {
    }

    /** 文稿目标只连带清理文稿派生缓存（字幕/词汇/译文/IPA/词块），不动总结与导图 */
    private static final List<String> TRANSCRIPT_DOOMED = List.of(
            TaskArtifact.CUES, TaskArtifact.SRT, TaskArtifact.VOCAB,
            TaskArtifact.CUES_I18N, TaskArtifact.IPA, TaskArtifact.CHUNKS);

    /** 派生缓存无历史快照价值（可重出），其余产物删除前归档历史快照 */
    private static final Set<String> NO_SNAPSHOT = Set.of(
            TaskArtifact.SRT, TaskArtifact.CUES_I18N, TaskArtifact.IPA, TaskArtifact.CHUNKS);

    private TaskRegenSupport() {
    }

    /** 规范化目标：trim + 小写 + 白名单过滤；有效目标为空时抛业务异常 */
    static Set<String> normalizeTargets(List<String> targets) {
        Set<String> want = new LinkedHashSet<>();
        if (targets != null) {
            for (String t : targets) {
                if (t != null && !t.isBlank()) {
                    String n = t.trim().toLowerCase(Locale.ROOT);
                    if (VALID.contains(n)) {
                        want.add(n);
                    }
                }
            }
        }
        if (want.isEmpty()) {
            throw new BizException("请指定要重新生成的内容（transcript / summary / mindmap / vocab / chunks）");
        }
        return want;
    }

    /**
     * 校验目标前置条件：文稿/素材依赖（导图依赖文稿，不依赖总结）与 LLM 配置。
     * 显式重构总结/导图/词块依赖大模型：未配置时直接报错，避免入队跑一趟静默无产物。
     */
    static void validate(Set<String> want, Map<String, String> artifacts, boolean hasLlm) {
        validateMediaDeps(want, artifacts);
        validateLlm(want, hasLlm);
    }

    private static void validateMediaDeps(Set<String> want, Map<String, String> artifacts) {
        boolean hasCues = artifacts.containsKey(TaskArtifact.CUES);
        boolean hasMedia = artifacts.containsKey(TaskArtifact.AUDIO) || artifacts.containsKey(TaskArtifact.SOURCE);
        boolean wantTranscript = want.contains(TRANSCRIPT);
        if (wantTranscript && !hasMedia) {
            throw new BizException("本地没有已下载的音视频文件，无法重新生成文稿（请改用「重试」重新下载）");
        }
        if (!wantTranscript && (want.contains(SUMMARY) || want.contains(MINDMAP)) && !hasCues) {
            throw new BizException("缺少文稿，请先重新生成文稿");
        }
        if ((want.contains(VOCAB) || want.contains(CHUNKS)) && !wantTranscript && !hasCues) {
            throw new BizException("缺少文稿，请先重新生成文稿");
        }
    }

    private static void validateLlm(Set<String> want, boolean hasLlm) {
        if (hasLlm) {
            return;
        }
        if (want.contains(SUMMARY)) {
            throw new BizException("未配置大模型，无法重新生成总结（请先在设置→供应商板块配置并启用）");
        }
        if (want.contains(MINDMAP)) {
            throw new BizException("未配置大模型，无法重新生成导图（请先在设置→供应商板块配置并启用）");
        }
        if (want.contains(CHUNKS)) {
            throw new BizException("未配置大模型，无法标注词块（请先在设置→供应商板块配置并启用）");
        }
    }

    /** 目标 → 需删除的产物集合（只删目标自身及其文稿派生缓存，不再级联下游总结/导图） */
    static Set<String> doomedArtifacts(Set<String> want) {
        Set<String> doomed = new LinkedHashSet<>();
        if (want.contains(TRANSCRIPT)) {
            doomed.addAll(TRANSCRIPT_DOOMED);
        }
        if (want.contains(SUMMARY)) {
            doomed.add(TaskArtifact.SUMMARY);
        }
        if (want.contains(MINDMAP)) {
            doomed.add(TaskArtifact.MAP);
        }
        if (want.contains(VOCAB)) {
            doomed.add(TaskArtifact.VOCAB);
        }
        if (want.contains(CHUNKS)) {
            doomed.add(TaskArtifact.CHUNKS);
        }
        return doomed;
    }

    static boolean isSnapshotWorthy(String type) {
        return !NO_SNAPSHOT.contains(type);
    }
}
