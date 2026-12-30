package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.learn.SubtitleI18nService;
import com.vid2note.task.TaskRegenSupport;
import com.vid2note.task.TaskService;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserSetting;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 重构选项持久化生效（模拟重启后空内存状态新建 PipelineExecutor）：
 * - buildContext 从任务行 regen_flags 解码 targets/forceSummary/forceAsr/forceChunks；
 * - noSummary/skip_summary 时 forceSummary 仍跑总结，B站/YouTube 文稿重构 forceAsr 跳过平台字幕直读；
 * - 空值/坏 JSON 按非 regen 流程处理且不抛异常；失败/取消不清除任务行选项。
 */
class PipelineRegenPersistenceTest {

    private static final long TASK_ID = 7L;
    private static final long USER_ID = 1L;
    private static final String FLAGS = TaskRegenSupport.encodeRegenFlags(
            TaskRegenSupport.flagsForTargets(Set.of("transcript", "summary", "chunks")));

    private static ThreadPoolTaskExecutor directPool() {
        ThreadPoolTaskExecutor pool = Mockito.mock(ThreadPoolTaskExecutor.class);
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(pool).execute(any(Runnable.class));
        return pool;
    }

    private static VideoTask task(String flagsJson) {
        VideoTask t = new VideoTask();
        t.setId(TASK_ID);
        t.setUserId(USER_ID);
        t.setPlatform("bilibili");
        t.setSourceUrl("https://www.bilibili.com/video/BV1xx");
        t.setStatus(TaskStatus.PENDING);
        t.setSkipSummary(1);
        t.setRegenFlags(flagsJson);
        return t;
    }

    private static TaskContext runAndCapture(VideoTask task, AtomicReference<TaskContext> captured) {
        TaskService taskService = Mockito.mock(TaskService.class);
        when(taskService.getTaskEntity(TASK_ID)).thenReturn(task);
        when(taskService.isDeleted(TASK_ID)).thenReturn(false);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        UserSetting setting = new UserSetting();
        setting.setNoSummary(1);
        setting.setChunkAnnotation(0);
        when(settingsService.loadSetting(USER_ID)).thenReturn(setting);
        ProviderService providerService = Mockito.mock(ProviderService.class);
        PipelineStep capture = new PipelineStep() {
            @Override
            public String name() {
                return "capture";
            }

            @Override
            public boolean skip(TaskContext ctx) {
                captured.set(ctx);
                return false;
            }

            @Override
            public void run(TaskContext ctx) {
            }
        };
        PipelineExecutor executor = new PipelineExecutor(directPool(), taskService, settingsService,
                providerService, Mockito.mock(SubtitleI18nService.class), List.of(capture));
        executor.submit(TASK_ID);
        return captured.get();
    }

    @Test
    void persistedFlagsRestoredByFreshExecutor() {
        VideoTask task = task(FLAGS);
        AtomicReference<TaskContext> captured = new AtomicReference<>();
        TaskContext ctx = runAndCapture(task, captured);
        assertTrue(ctx.regenScoped());
        assertTrue(ctx.forceSummary());
        assertTrue(ctx.forceAsr());
        assertTrue(ctx.forceChunks());
        assertTrue(ctx.regenWants("summary") && ctx.regenWants("transcript") && ctx.regenWants("chunks"));
        assertFalse(ctx.regenWants("mindmap"));
        // noSummary + skip_summary 时仍跑总结
        assertFalse(new SummarizeStep(null, null, new ObjectMapper()).skip(ctx));
        // 文稿重构走 ASR：跳过平台字幕直读
        assertTrue(new SubtitleStep(null, null, null, new ObjectMapper(), null).skip(ctx));
        // 仅用一次性 options 解码，任务行本身在运行期不被 PipelineExecutor 改写（DONE 才由 markDone 清空）
        assertEquals(FLAGS, task.getRegenFlags());
    }

    @Test
    void nullFlagsKeepNonRegenResumeBehavior() {
        VideoTask task = task(null);
        TaskContext ctx = runAndCapture(task, new AtomicReference<>());
        assertFalse(ctx.regenScoped());
        assertFalse(ctx.forceSummary());
        assertFalse(ctx.forceAsr());
        assertFalse(ctx.forceChunks());
        assertTrue(new SummarizeStep(null, null, new ObjectMapper()).skip(ctx), "noSummary 时非 regen 任务跳过总结");
        assertFalse(new SubtitleStep(null, null, null, new ObjectMapper(), null).skip(ctx), "非 regen 任务可走平台字幕");
    }

    @Test
    void badJsonFallsBackToNonRegenWithoutBreakingPipeline() {
        TaskContext ctx = runAndCapture(task("{not-json"), new AtomicReference<>());
        assertFalse(ctx.regenScoped());
        assertFalse(ctx.forceSummary());
        assertFalse(ctx.forceAsr());
        assertFalse(ctx.forceChunks());
    }

    @Test
    void cancelledPipelineKeepsRegenFlags() throws Exception {
        VideoTask task = task(FLAGS);
        TaskService taskService = Mockito.mock(TaskService.class);
        when(taskService.getTaskEntity(TASK_ID)).thenReturn(task);
        when(taskService.isDeleted(TASK_ID)).thenReturn(false);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        when(settingsService.loadSetting(USER_ID)).thenReturn(new UserSetting());
        PipelineStep cancel = new PipelineStep() {
            @Override
            public String name() {
                return "cancel";
            }

            @Override
            public boolean skip(TaskContext ctx) {
                return false;
            }

            @Override
            public void run(TaskContext ctx) {
                throw new TaskContext.CancelledException();
            }
        };
        PipelineExecutor executor = new PipelineExecutor(directPool(), taskService, settingsService,
                Mockito.mock(ProviderService.class), Mockito.mock(SubtitleI18nService.class), List.of(cancel));
        executor.submit(TASK_ID);
        verify(taskService, never()).markDone(anyLong());
        verify(taskService, never()).markFailed(anyLong(), anyString(), anyString());
        assertEquals(FLAGS, task.getRegenFlags(), "取消/中断保留重构选项");
    }

    @Test
    void failedPipelineKeepsRegenFlags() throws Exception {
        VideoTask task = task(FLAGS);
        TaskService taskService = Mockito.mock(TaskService.class);
        when(taskService.getTaskEntity(TASK_ID)).thenReturn(task);
        when(taskService.isDeleted(TASK_ID)).thenReturn(false);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        when(settingsService.loadSetting(USER_ID)).thenReturn(new UserSetting());
        PipelineStep fail = new PipelineStep() {
            @Override
            public String name() {
                return "fail";
            }

            @Override
            public boolean skip(TaskContext ctx) {
                return false;
            }

            @Override
            public void run(TaskContext ctx) {
                throw new RuntimeException("boom");
            }
        };
        PipelineExecutor executor = new PipelineExecutor(directPool(), taskService, settingsService,
                Mockito.mock(ProviderService.class), Mockito.mock(SubtitleI18nService.class), List.of(fail));
        executor.submit(TASK_ID);
        verify(taskService).markFailed(TASK_ID, "PIPELINE_FAILED", "boom");
        assertEquals(FLAGS, task.getRegenFlags(), "失败保留重构选项");
    }
}
