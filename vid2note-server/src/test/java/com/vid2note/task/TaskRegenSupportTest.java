package com.vid2note.task;

import com.vid2note.common.exception.BizException;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2026-12-28 三产物解耦：regen 目标解析/校验/删除计划（不级联删除下游）。 */
class TaskRegenSupportTest {

    private static Map<String, String> artifacts(String... types) {
        Map<String, String> m = new HashMap<>();
        for (String t : types) {
            m.put(t, "/tmp/" + t);
        }
        return m;
    }

    @Test
    void normalizeTargetsTrimsAndFilters() {
        Set<String> want = TaskRegenSupport.normalizeTargets(List.of(" Summary ", "MINDMAP", "unknown", ""));
        assertEquals(Set.of("summary", "mindmap"), want);
        assertThrows(BizException.class, () -> TaskRegenSupport.normalizeTargets(List.of()));
        assertThrows(BizException.class, () -> TaskRegenSupport.normalizeTargets(null));
    }

    @Test
    void transcriptOnlyDoesNotDeleteSummaryOrMap() {
        Set<String> doomed = TaskRegenSupport.doomedArtifacts(Set.of("transcript"));
        assertTrue(doomed.contains(TaskArtifact.CUES));
        assertTrue(doomed.contains(TaskArtifact.SRT));
        assertTrue(doomed.contains(TaskArtifact.VOCAB));
        assertTrue(doomed.contains(TaskArtifact.CUES_I18N));
        assertTrue(doomed.contains(TaskArtifact.IPA));
        assertTrue(doomed.contains(TaskArtifact.CHUNKS));
        assertFalse(doomed.contains(TaskArtifact.SUMMARY));
        assertFalse(doomed.contains(TaskArtifact.MAP));
    }

    @Test
    void summaryOnlyKeepsMap() {
        Set<String> doomed = TaskRegenSupport.doomedArtifacts(Set.of("summary"));
        assertEquals(Set.of(TaskArtifact.SUMMARY), doomed);
    }

    @Test
    void mindmapOnlyDeletesMap() {
        Set<String> doomed = TaskRegenSupport.doomedArtifacts(Set.of("mindmap"));
        assertEquals(Set.of(TaskArtifact.MAP), doomed);
    }

    @Test
    void combinedTargetsUnionDeletion() {
        Set<String> doomed = TaskRegenSupport.doomedArtifacts(Set.of("transcript", "summary", "mindmap"));
        assertTrue(doomed.contains(TaskArtifact.CUES));
        assertTrue(doomed.contains(TaskArtifact.SUMMARY));
        assertTrue(doomed.contains(TaskArtifact.MAP));
    }

    @Test
    void transcriptWithMindmapAllowedWithoutSummaryAssociation() {
        // #107：导图依赖文稿不依赖总结，字幕+导图可独立关联（无需同时关联总结或已有总结）
        Map<String, String> onlyCuesAndAudio = artifacts(TaskArtifact.CUES, TaskArtifact.AUDIO);
        TaskRegenSupport.validate(Set.of("transcript", "mindmap"), onlyCuesAndAudio, true);
        Map<String, String> withSummary = artifacts(TaskArtifact.CUES, TaskArtifact.SUMMARY, TaskArtifact.AUDIO);
        TaskRegenSupport.validate(Set.of("transcript", "mindmap"), withSummary, true);
    }

    @Test
    void transcriptWithSummaryAndMindmapAllowed() {
        Map<String, String> a = artifacts(TaskArtifact.CUES, TaskArtifact.SUMMARY, TaskArtifact.AUDIO);
        TaskRegenSupport.validate(Set.of("transcript", "summary", "mindmap"), a, true);
    }

    @Test
    void mindmapAloneRequiresExistingCuesNotSummary() {
        Map<String, String> noCues = artifacts(TaskArtifact.AUDIO);
        BizException ex = assertThrows(BizException.class, () -> TaskRegenSupport.validate(Set.of("mindmap"), noCues, true));
        assertTrue(ex.getMessage().contains("缺少文稿"), ex.getMessage());
        // 无总结但已有文稿 → 可重构导图
        TaskRegenSupport.validate(Set.of("mindmap"), artifacts(TaskArtifact.CUES), true);
        TaskRegenSupport.validate(Set.of("mindmap"), artifacts(TaskArtifact.CUES, TaskArtifact.SUMMARY), true);
    }

    @Test
    void summaryAndMindmapRequireLlm() {
        Map<String, String> a = artifacts(TaskArtifact.CUES, TaskArtifact.SUMMARY);
        BizException ex = assertThrows(BizException.class,
                () -> TaskRegenSupport.validate(Set.of("summary"), a, false));
        assertTrue(ex.getMessage().contains("未配置大模型"));
        BizException ex2 = assertThrows(BizException.class,
                () -> TaskRegenSupport.validate(Set.of("mindmap"), a, false));
        assertTrue(ex2.getMessage().contains("导图"));
        // 文稿重构不依赖大模型
        TaskRegenSupport.validate(Set.of("transcript"), artifacts(TaskArtifact.CUES, TaskArtifact.AUDIO), false);
    }

    @Test
    void transcriptRequiresMediaAndSummaryNeedsCues() {
        assertThrows(BizException.class,
                () -> TaskRegenSupport.validate(Set.of("transcript"), artifacts(TaskArtifact.CUES), true));
        assertThrows(BizException.class,
                () -> TaskRegenSupport.validate(Set.of("summary"), artifacts(TaskArtifact.AUDIO), true));
    }

    @Test
    void snapshotWorthyMatchesLegacyRule() {
        assertTrue(TaskRegenSupport.isSnapshotWorthy(TaskArtifact.CUES));
        assertTrue(TaskRegenSupport.isSnapshotWorthy(TaskArtifact.SUMMARY));
        assertTrue(TaskRegenSupport.isSnapshotWorthy(TaskArtifact.MAP));
        assertFalse(TaskRegenSupport.isSnapshotWorthy(TaskArtifact.SRT));
        assertFalse(TaskRegenSupport.isSnapshotWorthy(TaskArtifact.CHUNKS));
    }

    @Test
    void regenFlagsEncodeDecodeRoundTrip() {
        Set<String> want = Set.of("transcript", "summary", "chunks");
        TaskRegenSupport.RegenFlags flags = TaskRegenSupport.flagsForTargets(want);
        assertTrue(flags.forceSummary());
        assertTrue(flags.forceAsr());
        assertTrue(flags.forceChunks());
        String json = TaskRegenSupport.encodeRegenFlags(flags);
        assertTrue(json != null && json.contains("transcript"));
        TaskRegenSupport.RegenFlags decoded = TaskRegenSupport.decodeRegenFlags(json);
        assertEquals(want, decoded.targets());
        assertEquals(flags.forceSummary(), decoded.forceSummary());
        assertEquals(flags.forceAsr(), decoded.forceAsr());
        assertEquals(flags.forceChunks(), decoded.forceChunks());
    }

    @Test
    void regenFlagsDecodeHandlesNullAndBadJsonSafely() {
        assertNull(TaskRegenSupport.encodeRegenFlags(null));
        assertNull(TaskRegenSupport.decodeRegenFlags(null));
        assertNull(TaskRegenSupport.decodeRegenFlags("   "));
        assertNull(TaskRegenSupport.decodeRegenFlags("{bad json"));
        assertNull(TaskRegenSupport.decodeRegenFlags("[1,2,3]"));
        assertNull(TaskRegenSupport.decodeRegenFlags("\"text\""));
        TaskRegenSupport.RegenFlags partial = TaskRegenSupport.decodeRegenFlags("{}");
        assertEquals(Set.of(), partial.targets());
        assertFalse(partial.forceSummary());
        assertFalse(partial.forceAsr());
        assertFalse(partial.forceChunks());
    }
}
