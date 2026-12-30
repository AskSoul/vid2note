package com.vid2note.pipeline;

import com.vid2note.task.LevelService;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** LevelStep.run（5.2）：正常调用 computeForTask；依赖抛错被吞掉不升级为任务失败。 */
class LevelStepTest {

    private static TaskContext ctx(VideoTask task, TaskContext.Ops ops) {
        return new TaskContext(task, null, null, Map.of(), null, ops, new AtomicBoolean(false),
                false, false, false, null);
    }

    private static VideoTask task(long id) {
        VideoTask task = new VideoTask();
        task.setId(id);
        task.setUserId(1L);
        return task;
    }

    @Test
    void computesLevelAndReportsStatus() throws Exception {
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        when(ops.hasArtifact(TaskArtifact.CUES)).thenReturn(true);
        LevelService levelService = Mockito.mock(LevelService.class);
        LevelStep step = new LevelStep(levelService);

        step.run(ctx(task(21L), ops));

        verify(ops).status(TaskStatus.SUMMARIZING, 97, "评估英语难度…");
        verify(levelService).computeForTask(21L, true);
    }

    @Test
    void computeFailureIsSwallowedAndStatusStillReported() throws Exception {
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        when(ops.hasArtifact(TaskArtifact.CUES)).thenReturn(true);
        LevelService levelService = Mockito.mock(LevelService.class);
        doThrow(new IOException("词频库缺失")).when(levelService).computeForTask(21L, true);
        LevelStep step = new LevelStep(levelService);

        assertDoesNotThrow(() -> step.run(ctx(task(21L), ops)));

        verify(ops).status(TaskStatus.SUMMARIZING, 97, "评估英语难度…");
        verify(levelService).computeForTask(21L, true);
    }
}
