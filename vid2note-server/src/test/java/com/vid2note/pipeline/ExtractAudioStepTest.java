package com.vid2note.pipeline;

import com.vid2note.common.exception.BizException;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.VideoTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** ExtractAudioStep.run（5.2）：正常抽音轨 + 缺源文件/ffmpeg 抛错的失败路径，不落盘不联网。 */
class ExtractAudioStepTest {

    @TempDir
    Path tempDir;

    private static TaskContext ctx(VideoTask task, TaskContext.Ops ops) {
        return new TaskContext(task, null, null, Map.of(), null, ops, new AtomicBoolean(false),
                false, false, false, null);
    }

    private static VideoTask task(long id, Path dir) {
        VideoTask task = new VideoTask();
        task.setId(id);
        task.setFileDir(dir.toString());
        return task;
    }

    @Test
    void extractsAudioAndRegistersArtifact() {
        Path source = tempDir.resolve("source.mp4");
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        when(ops.artifactPath(TaskArtifact.SOURCE)).thenReturn(source.toString());
        FfmpegClient ffmpeg = Mockito.mock(FfmpegClient.class);
        ExtractAudioStep step = new ExtractAudioStep(ffmpeg);
        Path out = tempDir.resolve("audio.m4a");

        step.run(ctx(task(11L, tempDir), ops));

        verify(ffmpeg).extractAudio(source, out);
        verify(ops).progress(56, "抽取音轨…");
        verify(ops).progress(60, "音轨抽取完成");
        verify(ops).addArtifact(TaskArtifact.AUDIO, out.toString());
    }

    @Test
    void missingSourceFailsBeforeCallingFfmpeg() {
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        when(ops.artifactPath(TaskArtifact.SOURCE)).thenReturn(null);
        FfmpegClient ffmpeg = Mockito.mock(FfmpegClient.class);
        ExtractAudioStep step = new ExtractAudioStep(ffmpeg);

        BizException e = assertThrows(BizException.class, () -> step.run(ctx(task(12L, tempDir), ops)));

        assertTrue(e.getMessage().contains("缺少音视频源文件"), e.getMessage());
        verifyNoInteractions(ffmpeg);
        verify(ops, never()).addArtifact(anyString(), anyString());
    }

    @Test
    void ffmpegFailurePropagatesAndDoesNotRegisterArtifact() {
        Path source = tempDir.resolve("source.mp4");
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        when(ops.artifactPath(TaskArtifact.SOURCE)).thenReturn(source.toString());
        FfmpegClient ffmpeg = Mockito.mock(FfmpegClient.class);
        doThrow(new RuntimeException("ffmpeg exit 1")).when(ffmpeg).extractAudio(any(), any());
        ExtractAudioStep step = new ExtractAudioStep(ffmpeg);

        RuntimeException e = assertThrows(RuntimeException.class, () -> step.run(ctx(task(13L, tempDir), ops)));

        assertEquals("ffmpeg exit 1", e.getMessage());
        verify(ops).progress(56, "抽取音轨…");
        verify(ops, never()).progress(60, "音轨抽取完成");
        verify(ops, never()).addArtifact(anyString(), anyString());
    }
}
