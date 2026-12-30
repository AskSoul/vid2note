package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.vid2note.pipeline.PipelineExecutor;
import com.vid2note.pipeline.PipelineStartupRecovery;
import com.vid2note.task.dto.TaskProgressEvent;
import com.vid2note.user.ProviderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 重构选项清除规则：DONE 清空；FAILED / 取消 / 未完成 / 重启恢复保留，重试仍按原选项执行。
 */
class TaskRegenLifecycleTest {

    private static final long TASK_ID = 11L;
    private static final String FLAGS = "{\"targets\":[\"transcript\",\"summary\"],"
            + "\"forceSummary\":true,\"forceAsr\":true,\"forceChunks\":false}";

    private VideoTaskMapper taskMapper;
    private TaskSseEmitter sse;
    private TaskStatusService status;

    @BeforeEach
    void setUp() {
        MybatisTestSupport.init();
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        TaskArtifactMapper artifactMapper = Mockito.mock(TaskArtifactMapper.class);
        sse = Mockito.mock(TaskSseEmitter.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<PipelineExecutor> executorProvider = Mockito.mock(ObjectProvider.class);
        when(executorProvider.getIfAvailable()).thenReturn(null);
        status = new TaskStatusService(taskMapper, artifactMapper, sse, Mockito.mock(com.vid2note.config.AppProperties.class),
                executorProvider, Mockito.mock(ProviderService.class));
    }

    private VideoTask task(String statusValue) {
        VideoTask t = new VideoTask();
        t.setId(TASK_ID);
        t.setUserId(1L);
        t.setStatus(statusValue);
        t.setRegenFlags(FLAGS);
        t.setProgress(30);
        t.setStepDetail("working");
        return t;
    }

    @Test
    void markDoneClearsRegenFlags() {
        when(taskMapper.selectById(TASK_ID)).thenReturn(task(TaskStatus.SUMMARIZING));

        status.markDone(TASK_ID);

        ArgumentCaptor<LambdaUpdateWrapper<VideoTask>> cap =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper).update(isNull(), cap.capture());
        String sqlSet = cap.getValue().getSqlSet();
        assertTrue(sqlSet.contains("status") && sqlSet.contains("progress") && sqlSet.contains("regen_flags"), sqlSet);
        assertFalse(cap.getValue().getParamNameValuePairs().containsValue(FLAGS), "DONE 不得保留旧 regen_flags");
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue(TaskStatus.DONE));
        ArgumentCaptor<TaskProgressEvent> ev = ArgumentCaptor.forClass(TaskProgressEvent.class);
        verify(sse).send(eq(TASK_ID), eq(1L), ev.capture());
        assertEquals(TaskStatus.DONE, ev.getValue().status());
    }

    @Test
    void markFailedKeepsRegenFlags() {
        VideoTask t = task(TaskStatus.TRANSCRIBING);
        when(taskMapper.selectById(TASK_ID)).thenReturn(t);

        status.markFailed(TASK_ID, "PIPELINE_FAILED", "boom");

        assertEquals(TaskStatus.FAILED, t.getStatus());
        assertEquals(FLAGS, t.getRegenFlags(), "失败保留重构选项以便重试按原目标执行");
        verify(taskMapper).updateById(t);
    }

    @Test
    void updateProgressKeepsRegenFlags() {
        when(taskMapper.selectById(TASK_ID)).thenReturn(task(TaskStatus.TRANSCRIBING));

        status.updateProgress(TASK_ID, TaskStatus.TRANSCRIBING, 60, "d");

        ArgumentCaptor<VideoTask> cap = ArgumentCaptor.forClass(VideoTask.class);
        verify(taskMapper).updateById(cap.capture());
        assertNull(cap.getValue().getRegenFlags(), "非 DONE 进度更新不带 regen_flags（DB 行保留原值）");
        assertEquals(TaskStatus.TRANSCRIBING, cap.getValue().getStatus());
    }

    @Test
    void startupRecoveryDoesNotClearRegenFlags() {
        PipelineStartupRecovery recovery = new PipelineStartupRecovery(taskMapper);
        recovery.run(null);

        ArgumentCaptor<LambdaUpdateWrapper<VideoTask>> cap =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper).update(isNull(), cap.capture());
        String sqlSet = cap.getValue().getSqlSet();
        assertTrue(sqlSet.contains("status"));
        assertFalse(sqlSet.contains("regen_flags"), "服务重启恢复不得清空 regen_flags");
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue(TaskStatus.FAILED));
    }
}
