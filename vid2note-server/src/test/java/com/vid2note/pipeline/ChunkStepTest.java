package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.llm.LlmClient;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ChunkStep.run（5.3）：正常解析 LLM 词块并落盘；LLM 连续抛错时异常传播且不登记产物。 */
class ChunkStepTest {

    @TempDir
    Path tempDir;

    private static TaskContext ctx(VideoTask task, TaskContext.Ops ops, TaskContext.LlmConfig llm) {
        return new TaskContext(task, null, llm, Map.of(), null, ops, new AtomicBoolean(false),
                false, false, false, null);
    }

    private static VideoTask task(Path dir) {
        VideoTask task = new VideoTask();
        task.setId(31L);
        task.setUserId(1L);
        task.setFileDir(dir.toString());
        return task;
    }

    @Test
    void annotatesChunksAndWritesArtifact() throws Exception {
        ObjectMapper om = new ObjectMapper();
        Path cuesFile = tempDir.resolve("cues.json");
        Files.writeString(cuesFile, om.writeValueAsString(
                List.of(new Cue(0.0, 2.0, "Hello world this is a test sentence."))));
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        when(ops.artifactPath(TaskArtifact.CUES)).thenReturn(cuesFile.toString());
        LlmClient llmClient = Mockito.mock(LlmClient.class);
        when(llmClient.chatDetailed(anyString(), anyString(), anyString(), anyList(), anyInt(), anyBoolean()))
                .thenReturn(new LlmClient.ChatOutcome("1|||hello world|||2\n", "stop", false));
        ChunkStep step = new ChunkStep(llmClient, om);
        TaskContext.LlmConfig llm = new TaskContext.LlmConfig("http://llm", "model-x", "key-x", false);

        step.run(ctx(task(tempDir), ops, llm));

        Path chunksFile = tempDir.resolve("chunks.json");
        try {
            assertTrue(Files.exists(chunksFile));
            String json = Files.readString(chunksFile);
            assertTrue(json.contains("hello world"), json);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        verify(ops).status(TaskStatus.SUMMARIZING, 95, "标注词块表达…");
        verify(ops).progress(97, "词块标注完成（1 句）");
        verify(ops).addArtifact(TaskArtifact.CHUNKS, chunksFile.toString());
        verify(llmClient).chatDetailed(eq("http://llm"), eq("key-x"), eq("model-x"), anyList(), eq(6000), eq(true));
    }

    @Test
    void llmFailurePropagatesAndRegistersNoArtifact() throws Exception {
        ObjectMapper om = new ObjectMapper();
        Path cuesFile = tempDir.resolve("cues.json");
        Files.writeString(cuesFile, om.writeValueAsString(
                List.of(new Cue(0.0, 2.0, "Hello world this is a test sentence."))));
        TaskContext.Ops ops = Mockito.mock(TaskContext.Ops.class);
        when(ops.artifactPath(TaskArtifact.CUES)).thenReturn(cuesFile.toString());
        LlmClient llmClient = Mockito.mock(LlmClient.class);
        when(llmClient.chatDetailed(anyString(), anyString(), anyString(), anyList(), anyInt(), anyBoolean()))
                .thenThrow(new RuntimeException("LLM 调用失败"));
        ChunkStep step = new ChunkStep(llmClient, om);
        TaskContext.LlmConfig llm = new TaskContext.LlmConfig("http://llm", "model-x", "key-x", false);

        RuntimeException e = assertThrows(RuntimeException.class,
                () -> step.run(ctx(task(tempDir), ops, llm)));

        assertEquals("LLM 调用失败", e.getMessage());
        verify(llmClient, times(2)).chatDetailed(anyString(), anyString(), anyString(), anyList(), anyInt(), anyBoolean());
        verify(ops, never()).addArtifact(anyString(), anyString());
        verify(ops, never()).progress(eq(97), anyString());
    }
}
