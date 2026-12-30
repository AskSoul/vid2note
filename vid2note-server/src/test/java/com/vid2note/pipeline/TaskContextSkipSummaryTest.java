package com.vid2note.pipeline;

import com.vid2note.task.TaskArtifact;
import com.vid2note.task.VideoTask;
import com.vid2note.user.UserSetting;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #93（2026-12-20）：单任务级「不要总结」skip_summary 语义。
 * 账号级「仅生成文稿」user_setting.no_summary 与任务级 skip_summary 任一为真即跳过总结（导图随总结跳过）；
 * 显式「重新生成总结」(forceSummary) 仍可覆盖两者。
 */
class TaskContextSkipSummaryTest {

    private static TaskContext ctx(int taskSkip, int settingNoSummary, boolean forceSummary, boolean hasSummary) {
        return ctx(taskSkip, settingNoSummary, forceSummary, hasSummary, null);
    }

    private static TaskContext ctx(int taskSkip, int settingNoSummary, boolean forceSummary,
                                   boolean hasSummary, String summaryMode) {
        VideoTask task = new VideoTask();
        task.setId(1L);
        task.setSkipSummary(taskSkip);
        UserSetting setting = new UserSetting();
        setting.setUserId(1L);
        setting.setNoSummary(settingNoSummary);
        setting.setSummaryMode(summaryMode);
        TaskContext.Ops ops = new TaskContext.Ops() {
            @Override public boolean isCancelled() { return false; }
            @Override public void status(String status, int progress, String detail) {}
            @Override public void progress(int progress, String detail) {}
            @Override public void updateMeta(String title, String coverUrl, Double duration) {}
            @Override public boolean hasArtifact(String type) { return hasSummary && TaskArtifact.SUMMARY.equals(type); }
            @Override public String artifactPath(String type) { return null; }
            @Override public void addArtifact(String type, String path) {}
            @Override public String progressCallbackUrl() { return null; }
        };
        return new TaskContext(task, setting, null, Map.of(), null, ops, new AtomicBoolean(false),
                forceSummary, false, false, null);
    }

    @Test
    void taskLevelSkipSummarySkipsSummarizeStep() {
        TaskContext c = ctx(1, 0, false, false);
        assertTrue(c.noSummary());
        assertTrue(new SummarizeStep(null, null, null).skip(c));
    }

    @Test
    void accountLevelNoSummaryStillWorks() {
        TaskContext c = ctx(0, 1, false, false);
        assertTrue(c.noSummary());
        assertTrue(new SummarizeStep(null, null, null).skip(c));
    }

    @Test
    void defaultDoesNotSkipSummary() {
        TaskContext c = ctx(0, 0, false, false);
        assertFalse(c.noSummary());
        assertFalse(new SummarizeStep(null, null, null).skip(c));
    }

    @Test
    void forceSummaryOverridesTaskLevelSkip() {
        TaskContext c = ctx(1, 1, true, false);
        assertTrue(c.noSummary());
        assertFalse(new SummarizeStep(null, null, null).skip(c));
    }

    @Test
    void existingSummaryArtifactStillSkips() {
        TaskContext c = ctx(0, 0, false, true);
        assertTrue(new SummarizeStep(null, null, null).skip(c));
    }

    @Test
    void summaryModeDefaultsToFullAndChunkedIsCaseInsensitive() {
        TaskContext def = ctx(0, 0, false, false);
        assertFalse(def.summaryChunked());
        assertTrue("full".equals(def.summaryMode()));

        TaskContext full = ctx(0, 0, false, false, "full");
        assertFalse(full.summaryChunked());
        assertTrue("full".equals(full.summaryMode()));

        TaskContext chunked = ctx(0, 0, false, false, "CHUNKED");
        assertTrue(chunked.summaryChunked());
        assertTrue("chunked".equals(chunked.summaryMode()));

        TaskContext invalid = ctx(0, 0, false, false, "bogus");
        assertFalse(invalid.summaryChunked());
        assertTrue("full".equals(invalid.summaryMode()));
    }
}
