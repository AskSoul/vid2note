package com.vid2note.pipeline;

import com.vid2note.learn.SubtitleI18nService;
import com.vid2note.task.TaskService;
import com.vid2note.task.VideoTask;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PipelineExecutor.run（5.1）：全部步骤用 mock，不联网、不连库、不靠 sleep。
 * - 步骤按 docs/02 §4 的顺序执行，成功后 markDone 并触发字幕后台预生成；
 * - 某一步抛异常后后续步骤不再执行，任务标记 PIPELINE_FAILED 且错误信息为异常消息。
 */
class PipelineExecutorRunTest {

    private static final long TASK_ID = 7L;
    private static final long USER_ID = 1L;

    private static ThreadPoolTaskExecutor directPool() {
        ThreadPoolTaskExecutor pool = Mockito.mock(ThreadPoolTaskExecutor.class);
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(pool).execute(any(Runnable.class));
        return pool;
    }

    private static VideoTask task() {
        VideoTask t = new VideoTask();
        t.setId(TASK_ID);
        t.setUserId(USER_ID);
        return t;
    }

    private static PipelineStep mockStep(String name, List<String> order) throws Exception {
        PipelineStep step = Mockito.mock(PipelineStep.class);
        when(step.name()).thenReturn(name);
        when(step.skip(any())).thenReturn(false);
        doAnswer(inv -> {
            order.add(name);
            return null;
        }).when(step).run(any());
        return step;
    }

    private static PipelineStep failingStep(String name, String message, List<String> order) throws Exception {
        PipelineStep step = Mockito.mock(PipelineStep.class);
        when(step.name()).thenReturn(name);
        when(step.skip(any())).thenReturn(false);
        doAnswer(inv -> {
            order.add(name);
            throw new RuntimeException(message);
        }).when(step).run(any());
        return step;
    }

    private static PipelineExecutor executorWith(ThreadPoolTaskExecutor pool, TaskService taskService,
                                                 SubtitleI18nService subtitle, List<PipelineStep> steps) {
        return new PipelineExecutor(pool, taskService, Mockito.mock(SettingsService.class),
                Mockito.mock(ProviderService.class), subtitle, steps);
    }

    @Test
    void runsStepsInDocumentedOrderAndMarksDone() throws Exception {
        List<String> order = new ArrayList<>();
        List<PipelineStep> steps = List.of(
                mockStep("subtitle", order),
                mockStep("download", order),
                mockStep("extract-audio", order),
                mockStep("transcribe", order),
                mockStep("summarize", order),
                mockStep("vocab", order),
                mockStep("chunks", order),
                mockStep("level", order),
                mockStep("mindmap", order));
        TaskService taskService = Mockito.mock(TaskService.class);
        VideoTask task = task();
        when(taskService.getTaskEntity(TASK_ID)).thenReturn(task);
        when(taskService.isDeleted(TASK_ID)).thenReturn(false);
        SubtitleI18nService subtitle = Mockito.mock(SubtitleI18nService.class);
        PipelineExecutor executor = executorWith(directPool(), taskService, subtitle, steps);

        executor.submit(TASK_ID);

        assertEquals(List.of("subtitle", "download", "extract-audio", "transcribe", "summarize",
                "vocab", "chunks", "level", "mindmap"), order, "步骤应按 docs/02 §4 的顺序执行");
        verify(taskService).markDone(TASK_ID);
        verify(taskService, never()).markFailed(anyLong(), anyString(), anyString());
        verify(subtitle).autoGenerateForTask(task);
    }

    @Test
    void springOrderAnnotationsMatchDocumentedStepOrder() {
        List<Class<? extends PipelineStep>> stepClasses = List.of(
                SubtitleStep.class, DownloadStep.class, ExtractAudioStep.class, TranscribeStep.class,
                SummarizeStep.class, VocabStep.class, ChunkStep.class, LevelStep.class, MindmapStep.class);
        int previous = Integer.MIN_VALUE;
        for (Class<? extends PipelineStep> clazz : stepClasses) {
            Order order = AnnotationUtils.findAnnotation(clazz, Order.class);
            assertNotNull(order, clazz.getSimpleName() + " 缺少 @Order");
            assertTrue(order.value() > previous,
                    clazz.getSimpleName() + " 的 @Order(" + order.value() + ") 应与 docs/02 §4 顺序递增");
            previous = order.value();
        }
    }

    @Test
    void exceptionStopsSubsequentStepsAndMarksFailedWithMessage() throws Exception {
        List<String> order = new ArrayList<>();
        PipelineStep before = mockStep("extract-audio", order);
        PipelineStep failing = failingStep("summarize", "LLM 调用失败", order);
        PipelineStep after = mockStep("mindmap", order);
        TaskService taskService = Mockito.mock(TaskService.class);
        when(taskService.getTaskEntity(TASK_ID)).thenReturn(task());
        when(taskService.isDeleted(TASK_ID)).thenReturn(false);
        SubtitleI18nService subtitle = Mockito.mock(SubtitleI18nService.class);
        PipelineExecutor executor = executorWith(directPool(), taskService, subtitle,
                List.of(before, failing, after));

        executor.submit(TASK_ID);

        assertEquals(List.of("extract-audio", "summarize"), order, "抛异常后的步骤不应继续执行");
        verify(taskService).markFailed(TASK_ID, "PIPELINE_FAILED", "LLM 调用失败");
        verify(taskService, never()).markDone(TASK_ID);
        verify(subtitle, never()).autoGenerateForTask(any());
    }
}
