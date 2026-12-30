package com.vid2note.pipeline;

import com.vid2note.llm.LlmClient;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.VideoTask;
import com.vid2note.user.UserSetting;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2026-12-28 三产物解耦：显式重构只跑目标步骤，不因产物缺失顺带执行未选中的 LLM 步骤；#107 导图依赖文稿不依赖总结。 */
class PipelineRegenScopeTest {

    private static TaskContext ctx(Set<String> artifacts, Set<String> regenTargets, boolean forceSummary) {
        return ctx(artifacts, regenTargets, forceSummary, true);
    }

    private static TaskContext ctx(Set<String> artifacts, Set<String> regenTargets,
                                   boolean forceSummary, boolean configuredLlm) {
        VideoTask task = new VideoTask();
        task.setId(1L);
        UserSetting setting = new UserSetting();
        TaskContext.Ops ops = new TaskContext.Ops() {
            @Override public boolean isCancelled() { return false; }
            @Override public void status(String status, int progress, String detail) {}
            @Override public void progress(int progress, String detail) {}
            @Override public void updateMeta(String title, String coverUrl, Double duration) {}
            @Override public boolean hasArtifact(String type) { return artifacts.contains(type); }
            @Override public String artifactPath(String type) { return null; }
            @Override public void addArtifact(String type, String path) {}
            @Override public String progressCallbackUrl() { return null; }
        };
        TaskContext.LlmConfig llm = configuredLlm
                ? new TaskContext.LlmConfig("http://llm.local/v1", "m", "k", false) : null;
        return new TaskContext(task, setting, llm, Map.of(), null, ops, new AtomicBoolean(false),
                forceSummary, false, false, regenTargets);
    }

    private static Set<String> set(String... types) {
        return new HashSet<>(Set.of(types));
    }

    private static MindmapStep mindmapStep() {
        return new MindmapStep((LlmClient) null, new com.fasterxml.jackson.databind.ObjectMapper());
    }

    @Test
    void transcriptOnlySkipsSummaryAndMindmapEvenWhenMissing() {
        TaskContext c = ctx(set(TaskArtifact.CUES), set("transcript"), false);
        assertTrue(c.regenScoped());
        assertTrue(new SummarizeStep(null, null, null).skip(c));
        assertTrue(mindmapStep().skip(c));
    }

    @Test
    void summaryOnlySkipsMindmapEvenWhenMapMissing() {
        TaskContext c = ctx(set(), set("summary"), true);
        assertFalse(new SummarizeStep(null, null, null).skip(c));
        assertTrue(mindmapStep().skip(c));
    }

    @Test
    void selectedSummaryAndMindmapRunInOrder() {
        // 重构 summary+mindmap：summary 先跑，导图依赖文稿而非总结（此处 CUES 已存在）
        TaskContext afterSummary = ctx(set(TaskArtifact.CUES), set("summary", "mindmap"), true);
        assertFalse(mindmapStep().skip(afterSummary));
    }

    @Test
    void mindmapRequiresCuesArtifactNotSummary() {
        TaskContext noCues = ctx(set(), set("mindmap"), false);
        assertTrue(mindmapStep().skip(noCues));
        TaskContext withCuesOnly = ctx(set(TaskArtifact.CUES), set("mindmap"), false);
        assertFalse(mindmapStep().skip(withCuesOnly), "无总结但有文稿可重构导图");
        TaskContext withCuesAndSummary = ctx(set(TaskArtifact.CUES, TaskArtifact.SUMMARY), set("mindmap"), false);
        assertFalse(mindmapStep().skip(withCuesAndSummary));
    }

    @Test
    void regenMindmapRunsEvenWhenNoSummarySettingOn() {
        TaskContext c = ctx(set(TaskArtifact.CUES), set("mindmap"), false);
        c.getTask().setSkipSummary(1);
        assertFalse(mindmapStep().skip(c), "显式重构导图不受仅生成文稿开关限制");
    }

    @Test
    void nonRegenFlowKeepsArtifactBasedResume() {
        // 无 regen 目标（新建/重试）：缺什么跑什么（导图依赖文稿 + 已配置 LLM）
        TaskContext missingCues = ctx(set(), null, false);
        assertFalse(new SummarizeStep(null, null, null).skip(missingCues));
        assertTrue(mindmapStep().skip(missingCues));
        TaskContext cuesNoSummary = ctx(set(TaskArtifact.CUES), null, false);
        assertFalse(mindmapStep().skip(cuesNoSummary));
        TaskContext hasBoth = ctx(set(TaskArtifact.CUES, TaskArtifact.MAP), null, false);
        assertTrue(mindmapStep().skip(hasBoth));
        // 非显式重构：仅生成文稿开关/未配置 LLM 仍跳过导图
        TaskContext noSummarySetting = ctx(set(TaskArtifact.CUES), null, false);
        noSummarySetting.getTask().setSkipSummary(1);
        assertTrue(mindmapStep().skip(noSummarySetting));
        TaskContext noLlm = ctx(set(TaskArtifact.CUES), null, false, false);
        assertTrue(mindmapStep().skip(noLlm));
    }
}