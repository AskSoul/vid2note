package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.AsrClient;
import com.vid2note.asr.BailianAsrClient;
import com.vid2note.asr.CloudAsrClient;
import com.vid2note.asr.Cue;
import com.vid2note.asr.Transcript;
import com.vid2note.asr.VolcanoAsrClient;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.AppProperties;
import com.vid2note.learn.SentIdxRemapper;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** TranscribeStep.run（5.3）：本地 ASR 正常写 cues/srt；ASR 抛错时异常传播且不登记产物。 */
class TranscribeStepRunTest {

    @TempDir
    Path tempDir;

    private static TaskContext ctx(VideoTask task, TaskContext.Ops ops) {
        return new TaskContext(task, null, null, Map.of(), null, ops, new AtomicBoolean(false),
                false, false, false, null);
    }

    private static VideoTask task(long id, Path dir) {
        VideoTask task = new VideoTask();
        task.setId(id);
        task.setUserId(1L);
        task.setFileDir(dir.toString());
        return task;
    }

    private static TranscribeStep step(AsrClient asrClient, AppProperties props, ObjectMapper om,
                                       SentIdxRemapper remapper, TranscriptCjkFixer cjkFixer) {
        return new TranscribeStep(asrClient, Mockito.mock(CloudAsrClient.class),
                Mockito.mock(VolcanoAsrClient.class), Mockito.mock(BailianAsrClient.class),
                props, om, remapper, cjkFixer);
    }

    @Test
    void localAsrWritesCuesAndSrtAndRegistersArtifacts() throws Exception {
        Path audio = tempDir.resolve("audio.m4a");
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        when(ops.artifactPath(TaskArtifact.AUDIO)).thenReturn(audio.toString());
        AsrClient asrClient = Mockito.mock(AsrClient.class);
        when(asrClient.transcribe(eq(audio.toString()), eq("zh"), isNull(), eq(false)))
                .thenReturn(new Transcript(10.0, List.of(new Cue(0.0, 2.0, "Hello world."))));
        AppProperties props = Mockito.mock(AppProperties.class);
        when(props.getFfmpegBin()).thenReturn(tempDir.resolve("no-such-ffmpeg").toString());
        ObjectMapper om = new ObjectMapper();
        SentIdxRemapper remapper = Mockito.mock(SentIdxRemapper.class);
        TranscriptCjkFixer cjkFixer = Mockito.mock(TranscriptCjkFixer.class);
        when(cjkFixer.fix(anyList(), any(), anyLong())).thenAnswer(inv -> inv.getArgument(0));

        step(asrClient, props, om, remapper, cjkFixer).run(ctx(task(51L, tempDir), ops));

        Path cuesPath = tempDir.resolve("cues.json");
        Path srtPath = tempDir.resolve("subtitle.srt");
        assertTrue(Files.exists(cuesPath));
        assertTrue(Files.exists(srtPath));
        assertTrue(Files.readString(cuesPath).contains("Hello world."));
        assertTrue(Files.readString(srtPath).contains("Hello world."));
        verify(ops).status(TaskStatus.TRANSCRIBING, 62, "提交转写…");
        verify(ops).addArtifact(TaskArtifact.CUES, cuesPath.toString());
        verify(ops).addArtifact(TaskArtifact.SRT, srtPath.toString());
        verify(ops).updateMeta(null, null, 10.0);
        verify(ops).status(TaskStatus.TRANSCRIBING, 90, "转写完成，共 1 句");
        verify(remapper).remap(eq(1L), eq(51L), isNull(), anyList());
    }

    @Test
    void asrFailurePropagatesWithoutArtifacts() throws Exception {
        Path audio = tempDir.resolve("audio.m4a");
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        when(ops.artifactPath(TaskArtifact.AUDIO)).thenReturn(audio.toString());
        AsrClient asrClient = Mockito.mock(AsrClient.class);
        when(asrClient.transcribe(anyString(), anyString(), any(), anyBoolean()))
                .thenThrow(new BizException("转写服务不可用"));
        AppProperties props = Mockito.mock(AppProperties.class);
        ObjectMapper om = new ObjectMapper();
        SentIdxRemapper remapper = Mockito.mock(SentIdxRemapper.class);
        TranscriptCjkFixer cjkFixer = Mockito.mock(TranscriptCjkFixer.class);
        TranscribeStep step = step(asrClient, props, om, remapper, cjkFixer);

        BizException e = assertThrows(BizException.class, () -> step.run(ctx(task(52L, tempDir), ops)));

        assertTrue(e.getMessage().contains("转写服务不可用"), e.getMessage());
        assertFalse(Files.exists(tempDir.resolve("cues.json")));
        assertFalse(Files.exists(tempDir.resolve("subtitle.srt")));
        verify(ops).status(TaskStatus.TRANSCRIBING, 62, "提交转写…");
        verify(ops, never()).addArtifact(anyString(), anyString());
        verify(ops, never()).status(eq(TaskStatus.TRANSCRIBING), eq(90), anyString());
    }
}
