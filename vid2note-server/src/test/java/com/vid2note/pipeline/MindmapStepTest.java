package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.common.exception.BizException;
import com.vid2note.llm.LlmClient;
import com.vid2note.task.ArtifactMetaSupport;
import com.vid2note.task.ContentRevision;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.VideoTask;
import com.vid2note.user.UserSetting;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 2026-12-28 #107 导图文稿直出：基于 cues.json 带时间戳文稿生成 map.json（source=llm / sourceCuesRev / ground 后 t）；
 * 无总结但已有文稿可生成；文稿超上下文且存在总结时回退总结；失败写 map.error.json 并抛错。
 */
class MindmapStepTest {

    @TempDir
    Path dir;

    private final ObjectMapper om = new ObjectMapper();

    private static final class Ops implements TaskContext.Ops {
        final List<String> added = new ArrayList<>();
        String cuesPath;
        String summaryPath;

        @Override public boolean isCancelled() { return false; }
        @Override public void status(String status, int progress, String detail) {}
        @Override public void progress(int progress, String detail) {}
        @Override public void updateMeta(String title, String coverUrl, Double duration) {}
        @Override public boolean hasArtifact(String type) {
            if (TaskArtifact.CUES.equals(type)) return cuesPath != null;
            if (TaskArtifact.SUMMARY.equals(type)) return summaryPath != null;
            if (TaskArtifact.MAP.equals(type)) return added.stream().anyMatch(s -> s.startsWith(TaskArtifact.MAP + ":"));
            return false;
        }
        @Override public String artifactPath(String type) {
            if (TaskArtifact.CUES.equals(type)) return cuesPath;
            if (TaskArtifact.SUMMARY.equals(type)) return summaryPath;
            return null;
        }
        @Override public void addArtifact(String type, String path) { added.add(type + ":" + path); }
        @Override public String progressCallbackUrl() { return null; }
    }

    private Ops ops;

    private TaskContext ctx(TaskContext.LlmConfig llm, boolean withSummary, String summaryMd) throws Exception {
        Path cues = dir.resolve("cues.json");
        om.writeValue(cues.toFile(), List.of(
                new Cue(0, 4, "第一句话内容"),
                new Cue(5, 9, "第二句话内容")));
        ops = new Ops();
        ops.cuesPath = cues.toString();
        if (withSummary) {
            Path summary = dir.resolve("summary.md");
            Files.writeString(summary, summaryMd);
            ops.summaryPath = summary.toString();
        }
        VideoTask task = new VideoTask();
        task.setId(1L);
        task.setTitle("视频标题");
        task.setFileDir(dir.toString());
        UserSetting setting = new UserSetting();
        return new TaskContext(task, setting, llm, Map.of(), null, ops, new AtomicBoolean(false),
                false, false, false, null);
    }

    private TaskContext ctx(TaskContext.LlmConfig llm, String summaryMd) throws Exception {
        return ctx(llm, true, summaryMd);
    }

    private static TaskContext.LlmConfig llm() {
        return new TaskContext.LlmConfig("http://llm.local/v1", "test-model", "key", false);
    }

    private static String userContent(List<LlmClient.ChatMessage> messages) {
        return messages.stream().filter(m -> "user".equals(m.role()))
                .map(m -> String.valueOf(m.content())).findFirst().orElse("");
    }

    private static String systemContent(List<LlmClient.ChatMessage> messages) {
        return messages.stream().filter(m -> "system".equals(m.role()))
                .map(m -> String.valueOf(m.content())).findFirst().orElse("");
    }

    @Test
    void successWritesMapFromTranscriptWithCuesRevAndGroundedT() throws Exception {
        String json = "{\"content\":\"模型根\",\"children\":[{\"content\":\"第一句话内容\",\"t\":20},{\"content\":\"分支二\"}]}";
        LlmClient client = Mockito.mock(LlmClient.class);
        List<String> users = new ArrayList<>();
        List<String> systems = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    List<LlmClient.ChatMessage> msgs = inv.getArgument(3);
                    users.add(userContent(msgs));
                    systems.add(systemContent(msgs));
                    return new LlmClient.ChatOutcome("```json\n" + json + "\n```", "stop", false);
                });
        TaskContext ctx = ctx(llm(), false, null);
        MindmapStep step = new MindmapStep(client, om);
        assertFalse(step.skip(ctx), "无总结但有文稿时导图可生成");
        step.run(ctx);

        Path map = dir.resolve("map.json");
        assertTrue(Files.isRegularFile(map));
        var root = om.readTree(map.toFile());
        assertEquals("视频标题", root.path("content").asText());
        assertEquals("llm", root.path("source").asText());
        String cuesRaw = Files.readString(dir.resolve("cues.json"));
        assertEquals(ContentRevision.of(cuesRaw), root.path("sourceCuesRev").asText());
        assertTrue(root.path("sourceSummaryRevision").asText("").isEmpty(), "新导图不再写总结指纹");
        // 文稿输入带时间戳；节点「第一句话内容」原 t=20 经 ground 纠正到 cue0 的 0 秒
        assertTrue(users.get(0).contains("带时间戳文稿"), users.get(0));
        assertTrue(users.get(0).contains("[0:00] 第一句话内容"), users.get(0));
        assertEquals(0, root.path("children").get(0).path("t").asInt());
        assertNull(root.path("children").get(1).path("t").textValue());
        assertFalse(root.path("children").get(1).has("t"));
        assertTrue(systems.get(0).contains("输出语言要求"), systems.get(0));
        assertTrue(ops.added.stream().anyMatch(s -> s.startsWith(TaskArtifact.MAP + ":")));
        assertFalse(Files.exists(dir.resolve(ArtifactMetaSupport.MAP_ERROR_FILE)));
    }

    @Test
    void transcriptPreferredOverSummaryWhenBothExist() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<String> users = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(), any(), anyInt(), anyBoolean()))
                .thenAnswer(inv -> {
                    users.add(userContent(inv.getArgument(3)));
                    return new LlmClient.ChatOutcome(
                            "{\"content\":\"根\",\"children\":[{\"content\":\"第一句话内容\",\"t\":0}]}", "stop", false);
                });
        TaskContext ctx = ctx(llm(), "## 摘要\n旧总结");
        new MindmapStep(client, om).run(ctx);
        assertTrue(users.get(0).contains("带时间戳文稿"), users.get(0));
        assertFalse(users.get(0).contains("视频总结"), users.get(0));
    }

    @Test
    void transcriptContextOverflowFallsBackToSummary() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<String> users = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(), any(), anyInt(), anyBoolean()))
                .thenAnswer(inv -> {
                    String user = userContent(inv.getArgument(3));
                    users.add(user);
                    if (users.size() == 1) {
                        throw new RuntimeException("This model's maximum context length is 8192 tokens. "
                                + "Please reduce the length of the messages.");
                    }
                    return new LlmClient.ChatOutcome(
                            "{\"content\":\"根\",\"children\":[{\"content\":\"总结分支\"}]}", "stop", false);
                });
        TaskContext ctx = ctx(llm(), "## 摘要\n长文稿的总结内容");
        new MindmapStep(client, om).run(ctx);

        assertEquals(2, users.size());
        assertTrue(users.get(0).contains("带时间戳文稿"), users.get(0));
        assertTrue(users.get(1).contains("视频总结"), users.get(1));
        assertTrue(users.get(1).contains("长文稿的总结内容"), users.get(1));
        assertTrue(Files.isRegularFile(dir.resolve("map.json")));
        assertFalse(Files.exists(dir.resolve(ArtifactMetaSupport.MAP_ERROR_FILE)));
    }

    @Test
    void transcriptContextOverflowWithoutSummaryFailsWithReadableReason() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        when(client.chatDetailed(anyString(), anyString(), anyString(), any(), anyInt(), anyBoolean()))
                .thenThrow(new RuntimeException("maximum context length exceeded"));
        TaskContext ctx = ctx(llm(), false, null);
        BizException ex = assertThrows(BizException.class, () -> new MindmapStep(client, om).run(ctx));
        assertTrue(ex.getMessage().contains("超出模型上下文"), ex.getMessage());
        assertTrue(ArtifactMetaSupport.readMapError(dir).contains("超出模型上下文"));
        assertFalse(Files.exists(dir.resolve("map.json")));
    }

    @Test
    void llmFailureWritesMapErrorAndThrows() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        when(client.chatDetailed(anyString(), anyString(), anyString(), any(), anyInt(), anyBoolean()))
                .thenThrow(new RuntimeException("LLM HTTP 500 限流"));
        TaskContext ctx = ctx(llm(), "## 摘要\n内容");
        BizException ex = assertThrows(BizException.class, () -> new MindmapStep(client, om).run(ctx));
        assertTrue(ex.getMessage().contains("导图生成失败"));
        assertTrue(ex.getMessage().contains("LLM HTTP 500"));
        assertEquals("LLM HTTP 500 限流", ArtifactMetaSupport.readMapError(dir));
        assertFalse(Files.exists(dir.resolve("map.json")));
        assertTrue(ops.added.isEmpty());
    }

    @Test
    void invalidOutlineJsonFailsWithReadableReason() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        when(client.chatDetailed(anyString(), anyString(), anyString(), any(), anyInt(), anyBoolean()))
                .thenReturn(new LlmClient.ChatOutcome("not-a-json", "stop", false));
        TaskContext ctx = ctx(llm(), "## 摘要\n内容");
        BizException ex = assertThrows(BizException.class, () -> new MindmapStep(client, om).run(ctx));
        assertTrue(ex.getMessage().contains("格式无效"), ex.getMessage());
        assertNotNull(ArtifactMetaSupport.readMapError(dir));
    }

    @Test
    void unconfiguredLlmFailsWithReason() throws Exception {
        TaskContext ctx = ctx(null, "## 摘要\n内容");
        BizException ex = assertThrows(BizException.class, () -> new MindmapStep(Mockito.mock(LlmClient.class), om).run(ctx));
        assertTrue(ex.getMessage().contains("未配置大模型"), ex.getMessage());
        assertTrue(ArtifactMetaSupport.readMapError(dir).contains("未配置大模型"));
        assertNull(ops.added.stream().findFirst().orElse(null));
    }

    @Test
    void skipDependsOnCuesNotSummary() throws Exception {
        MindmapStep step = new MindmapStep((LlmClient) null, om);
        TaskContext noSummaryWithCues = ctx(llm(), false, null);
        assertFalse(step.skip(noSummaryWithCues), "有文稿无总结应生成导图");
        Ops old = ops;
        old.cuesPath = null;
        assertTrue(step.skip(noSummaryWithCues), "缺文稿跳过");
        // 非显式重构：noSummary / 未配置 LLM 仍跳过导图（保持仅生成文稿）
        TaskContext noSummarySetting = ctx(llm(), false, null);
        noSummarySetting.getTask().setSkipSummary(1);
        assertTrue(step.skip(noSummarySetting));
        TaskContext noLlm = ctx(null, false, null);
        assertTrue(step.skip(noLlm));
    }
}