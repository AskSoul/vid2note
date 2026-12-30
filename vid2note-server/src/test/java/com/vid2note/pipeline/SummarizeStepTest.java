package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.llm.LlmClient;
import com.vid2note.task.ArtifactMetaSupport;
import com.vid2note.task.SummaryTemplateMapper;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.VideoTask;
import com.vid2note.user.UserSetting;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 总结方式与自动降级（2026-12-28）：
 * full 默认全文单次；上下文超限/输出截断自动降级；chunked 始终 map-reduce；鉴权/模型错误不降级。
 */
class SummarizeStepTest {

    @TempDir
    Path dir;

    private final ObjectMapper om = new ObjectMapper();

    private static final class Ops implements TaskContext.Ops {
        final List<String> progress = new ArrayList<>();
        final List<String> added = new ArrayList<>();
        final java.util.Set<String> addedTypes = new java.util.HashSet<>();
        String cuesPath;
        /** 默认 true：既有 full 专项用例验证非融合路径；融合用例置 false */
        boolean hasMapArtifact = true;
        boolean hasCuesArtifact = true;

        @Override public boolean isCancelled() { return false; }
        @Override public void status(String status, int progress, String detail) {}
        @Override public void progress(int p, String detail) { progress.add(p + ":" + detail); }
        @Override public void updateMeta(String title, String coverUrl, Double duration) {}
        @Override public boolean hasArtifact(String type) {
            if (TaskArtifact.CUES.equals(type)) return hasCuesArtifact;
            if (TaskArtifact.MAP.equals(type)) return hasMapArtifact || addedTypes.contains(TaskArtifact.MAP);
            if (TaskArtifact.SUMMARY.equals(type)) return addedTypes.contains(TaskArtifact.SUMMARY);
            return false;
        }
        @Override public String artifactPath(String type) { return TaskArtifact.CUES.equals(type) ? cuesPath : null; }
        @Override public void addArtifact(String type, String path) {
            added.add(type + ":" + path);
            addedTypes.add(type);
        }
        @Override public String progressCallbackUrl() { return null; }
    }

    private Ops ops;

    private TaskContext ctx(String summaryMode) throws Exception {
        Path cuesPath = dir.resolve("cues.json");
        List<Cue> cues = List.of(new Cue(0, 4, "第一句话内容"), new Cue(5, 9, "第二句话内容"));
        om.writeValue(cuesPath.toFile(), cues);
        ops = new Ops();
        ops.cuesPath = cuesPath.toString();
        VideoTask task = new VideoTask();
        task.setId(42L);
        task.setUserId(1L);
        task.setFileDir(dir.toString());
        UserSetting setting = new UserSetting();
        setting.setUserId(1L);
        setting.setSummaryMode(summaryMode);
        TaskContext.LlmConfig llm = new TaskContext.LlmConfig(
                "http://llm.local/v1", "test-model", "key", false);
        return new TaskContext(task, setting, llm, Map.of(), null, ops, new AtomicBoolean(false),
                false, false, false, null);
    }

    private static SummarizeStep step(LlmClient client) {
        return new SummarizeStep(client, Mockito.mock(SummaryTemplateMapper.class), new ObjectMapper()) {
            @Override
            void backoff(int attempt) {
                // 单测不实际等待
            }
        };
    }

    private static String userContent(List<LlmClient.ChatMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("user".equals(messages.get(i).role())) {
                return String.valueOf(messages.get(i).content());
            }
        }
        return "";
    }

    private static String systemContent(List<LlmClient.ChatMessage> messages) {
        return messages.stream().filter(m -> "system".equals(m.role()))
                .map(m -> String.valueOf(m.content())).findFirst().orElse("");
    }

    private static void stubMapReduce(LlmClient client, List<String> directUsers, List<String> directSystems) {
        when(client.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    List<LlmClient.ChatMessage> msgs = inv.getArgument(3);
                    String user = userContent(msgs);
                    directUsers.add(user);
                    directSystems.add(systemContent(msgs));
                    if (user.startsWith("以下是视频文稿的第")) {
                        return "- 分段要点【0:00】";
                    }
                    return "## 摘要\n降级后的分段总结";
                });
    }

    @Test
    void defaultFullModeSendsWholeTranscriptOnce() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        AtomicInteger calls = new AtomicInteger();
        List<String> users = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    calls.incrementAndGet();
                    users.add(userContent(inv.getArgument(3)));
                    return new LlmClient.ChatOutcome("## 摘要\n全文总结", "stop", false);
                });
        TaskContext ctx = ctx(null);
        step(client).run(ctx);

        assertEquals(1, calls.get());
        assertTrue(users.get(0).startsWith("视频文稿：\n\n"), users.get(0));
        assertTrue(users.get(0).contains("第一句话内容") && users.get(0).contains("第二句话内容"));
        assertFalse(users.get(0).contains("第 1/1 段"));
        assertEquals("## 摘要\n全文总结", Files.readString(dir.resolve("summary.md")));
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("full", info.summaryMode());
        assertNull(info.fallbackReason());
        verify(client, never()).chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean());
    }

    @Test
    void outputLanguageRuleAppliesToFullAndChunkedStages() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<String> systems = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    systems.add(systemContent(inv.getArgument(3)));
                    return new LlmClient.ChatOutcome("## 摘要\nEnglish summary", "stop", false);
                });
        TaskContext fullCtx = ctx(null);
        fullCtx.getSetting().setLearnNativeLang("en");
        fullCtx.getSetting().setLearnSecondLang("ja");
        step(client).run(fullCtx);
        assertTrue(systems.get(0).contains("默认使用English输出"), systems.get(0));
        assertTrue(systems.get(0).contains("若提供的模板明确指定了输出语言，则以模板指定的语言为准"));

        LlmClient chunkClient = Mockito.mock(LlmClient.class);
        List<String> directUsers = new ArrayList<>();
        List<String> directSystems = new ArrayList<>();
        stubMapReduce(chunkClient, directUsers, directSystems);
        TaskContext chunkCtx = ctx("chunked");
        chunkCtx.getSetting().setLearnNativeLang("en");
        step(chunkClient).run(chunkCtx);
        assertTrue(directSystems.get(0).contains("默认使用English输出"), directSystems.get(0));
        assertTrue(directSystems.get(1).contains("默认使用English输出"), directSystems.get(1));

        // 默认视频语言开关开：提示词改用视频语言规则（不确定时回退第一语言）
        LlmClient videoClient = Mockito.mock(LlmClient.class);
        List<String> videoSystems = new ArrayList<>();
        when(videoClient.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    videoSystems.add(systemContent(inv.getArgument(3)));
                    return new LlmClient.ChatOutcome("## 摘要\n内容", "stop", false);
                });
        TaskContext videoCtx = ctx(null);
        videoCtx.getSetting().setLearnNativeLang("ja");
        videoCtx.getSetting().setSummaryVideoLanguageDefault(1);
        step(videoClient).run(videoCtx);
        assertTrue(videoSystems.get(0).contains("视频文稿的主要语言（视频语言）"), videoSystems.get(0));
        assertTrue(videoSystems.get(0).contains("则改用日本語输出"), videoSystems.get(0));
    }

    @Test
    void fusedFullModeWritesSummaryAndMapInSingleCall() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<Integer> maxTokensSeen = new ArrayList<>();
        List<String> systems = new ArrayList<>();
        List<String> users = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    maxTokensSeen.add(inv.getArgument(4));
                    systems.add(systemContent(inv.getArgument(3)));
                    users.add(userContent(inv.getArgument(3)));
                    return new LlmClient.ChatOutcome("## 摘要\n融合总结\n\n"
                            + MindmapPrompts.FUSED_MAP_DELIMITER
                            + "\n{\"content\":\"模型根\",\"children\":[{\"content\":\"第一句话内容\",\"t\":0}]}",
                            "stop", false);
                });
        TaskContext ctx = ctx(null);
        ops.hasMapArtifact = false;
        step(client).run(ctx);

        assertEquals(1, maxTokensSeen.size());
        assertTrue(maxTokensSeen.get(0) != null, "融合请求应携带估算 max_tokens");
        assertTrue(maxTokensSeen.get(0) >= 4096, String.valueOf(maxTokensSeen.get(0)));
        assertTrue(systems.get(0).contains(MindmapPrompts.FUSED_MAP_DELIMITER), systems.get(0));
        assertTrue(systems.get(0).contains("附加输出"), systems.get(0));
        assertTrue(users.get(0).startsWith("视频文稿：\n\n"), users.get(0));
        assertEquals("## 摘要\n融合总结", Files.readString(dir.resolve("summary.md")));
        var root = om.readTree(dir.resolve("map.json").toFile());
        String cuesRaw = Files.readString(dir.resolve("cues.json"));
        assertEquals(com.vid2note.task.ContentRevision.of(cuesRaw), root.path("sourceCuesRev").asText());
        assertEquals(0, root.path("children").get(0).path("t").asInt());
        assertTrue(ops.added.stream().anyMatch(s -> s.startsWith(TaskArtifact.SUMMARY + ":")));
        assertTrue(ops.added.stream().anyMatch(s -> s.startsWith(TaskArtifact.MAP + ":")));
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("full", info.summaryMode());
        assertNull(info.fallbackReason());
        assertTrue(ops.progress.stream().anyMatch(s -> s.contains("总结与导图完成")), String.valueOf(ops.progress));
        // 融合已生成导图产物 → 独立导图步骤跳过
        assertTrue(new MindmapStep(Mockito.mock(LlmClient.class), om).skip(ctx));
    }

    @Test
    void fusedTruncatedWithCompleteSummaryKeepsSummaryAndOwnMapMissing() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        AtomicInteger calls = new AtomicInteger();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    calls.incrementAndGet();
                    return new LlmClient.ChatOutcome("## 摘要\n完整总结\n\n"
                            + MindmapPrompts.FUSED_MAP_DELIMITER + "\n{\"content\":\"半截",
                            "length", true);
                });
        TaskContext ctx = ctx(null);
        ops.hasMapArtifact = false;
        step(client).run(ctx);

        assertEquals(1, calls.get(), "分隔标记前总结已完整时不再提额重试，导图交独立步骤兜底");
        assertEquals("## 摘要\n完整总结", Files.readString(dir.resolve("summary.md")));
        assertFalse(Files.exists(dir.resolve("map.json")));
        assertTrue(ops.added.stream().noneMatch(s -> s.startsWith(TaskArtifact.MAP + ":")));
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("full", info.summaryMode());
        assertNull(info.fallbackReason());
        assertEquals(null, ArtifactMetaSupport.readMapError(dir), "融合导图无效不写失败占位，交由独立导图路径");
    }

    @Test
    void fusedInvalidMapJsonKeepsSummaryAndLetsIndependentMindmapFallback() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenReturn(new LlmClient.ChatOutcome("## 摘要\n保留总结\n\n"
                        + MindmapPrompts.FUSED_MAP_DELIMITER + "\nnot-json", "stop", false));
        TaskContext ctx = ctx(null);
        ops.hasMapArtifact = false;
        step(client).run(ctx);

        assertEquals("## 摘要\n保留总结", Files.readString(dir.resolve("summary.md")));
        assertFalse(Files.exists(dir.resolve("map.json")));
        assertTrue(ops.added.stream().noneMatch(s -> s.startsWith(TaskArtifact.MAP + ":")));
        assertEquals("full", ArtifactMetaSupport.readSummaryRunInfo(dir).summaryMode());
    }

    @Test
    void fusedBlankSummaryBeforeDelimiterFallsBackToChunked() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        AtomicInteger detailedCalls = new AtomicInteger();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    detailedCalls.incrementAndGet();
                    return new LlmClient.ChatOutcome(MindmapPrompts.FUSED_MAP_DELIMITER
                            + "\n{\"content\":\"根\",\"children\":[{\"content\":\"第一句话内容\"}]}", "stop", false);
                });
        List<String> directUsers = new ArrayList<>();
        stubMapReduce(client, directUsers, new ArrayList<>());
        TaskContext ctx = ctx(null);
        ops.hasMapArtifact = false;
        step(client).run(ctx);

        assertEquals(3, detailedCalls.get(), "总结不完整：估算阶梯 3 档后降级分段摘要");
        assertEquals(2, directUsers.size());
        assertEquals("## 摘要\n降级后的分段总结", Files.readString(dir.resolve("summary.md")));
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("chunked", info.summaryMode());
        assertEquals("truncated", info.fallbackReason());
        assertFalse(Files.exists(dir.resolve("map.json")));
    }

    @Test
    void fusedContextOverflowFallsBackToChunked() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenThrow(new RuntimeException(
                        "This model's maximum context length is 8192 tokens. Please reduce the length of the messages."));
        List<String> directUsers = new ArrayList<>();
        stubMapReduce(client, directUsers, new ArrayList<>());
        TaskContext ctx = ctx(null);
        ops.hasMapArtifact = false;
        step(client).run(ctx);

        assertEquals(2, directUsers.size());
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("chunked", info.summaryMode());
        assertEquals("context_length", info.fallbackReason());
        assertFalse(Files.exists(dir.resolve("map.json")));
    }

    @Test
    void fusedMaxTokensParamErrorTriesNextLadderAndSucceeds() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<Integer> maxTokensSeen = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    Integer mt = inv.getArgument(4);
                    maxTokensSeen.add(mt);
                    if (maxTokensSeen.size() == 1) {
                        throw new RuntimeException("LLM 调用失败(400): max_tokens is too large for this model");
                    }
                    return new LlmClient.ChatOutcome("## 摘要\n成功\n\n" + MindmapPrompts.FUSED_MAP_DELIMITER
                            + "\n{\"content\":\"根\",\"children\":[{\"content\":\"第一句话内容\",\"t\":0}]}", "stop", false);
                });
        TaskContext ctx = ctx(null);
        ops.hasMapArtifact = false;
        step(client).run(ctx);

        assertEquals(2, maxTokensSeen.size());
        assertTrue(maxTokensSeen.get(1) > maxTokensSeen.get(0), String.valueOf(maxTokensSeen));
        assertTrue(Files.isRegularFile(dir.resolve("map.json")));
        assertEquals("## 摘要\n成功", Files.readString(dir.resolve("summary.md")));
    }

    @Test
    void chunkedModeNeverFusesSummaryAndMap() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<String> directUsers = new ArrayList<>();
        List<String> directSystems = new ArrayList<>();
        stubMapReduce(client, directUsers, directSystems);
        TaskContext ctx = ctx("chunked");
        ops.hasMapArtifact = false;
        step(client).run(ctx);

        assertEquals(2, directUsers.size(), "分段摘要始终 map-reduce，不走融合请求");
        assertTrue(directUsers.get(0).startsWith("以下是视频文稿的第"), directUsers.get(0));
        verify(client, never()).chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean());
        assertEquals("chunked", ArtifactMetaSupport.readSummaryRunInfo(dir).summaryMode());
        assertFalse(Files.exists(dir.resolve("map.json")));
    }

    @Test
    void fullContextOverflowFallsBackToMapReduceWithoutRetry() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        AtomicInteger detailedCalls = new AtomicInteger();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    detailedCalls.incrementAndGet();
                    throw new RuntimeException(
                            "LLM 调用失败(400): This model's maximum context length is 8192 tokens. "
                                    + "Please reduce the length of the messages.");
                });
        List<String> directUsers = new ArrayList<>();
        List<String> directSystems = new ArrayList<>();
        stubMapReduce(client, directUsers, directSystems);
        TaskContext ctx = ctx("full");

        step(client).run(ctx);

        assertEquals(1, detailedCalls.get(), "上下文超限不重复重试 3 次");
        assertEquals(2, directUsers.size(), "map + reduce 各一次");
        assertTrue(directUsers.get(0).startsWith("以下是视频文稿的第 1/1 段（覆盖 0:00–0:05）"), directUsers.get(0));
        assertTrue(directSystems.get(0).contains("相邻段之间有少量重叠"), directSystems.get(0));
        assertTrue(directUsers.get(1).contains("以下是一个长视频各分段"), directUsers.get(1));
        assertEquals("## 摘要\n降级后的分段总结", Files.readString(dir.resolve("summary.md")));
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("chunked", info.summaryMode());
        assertEquals("context_length", info.fallbackReason());
        assertTrue(ops.progress.stream().anyMatch(s -> s.contains("文稿超出模型上下文，自动改用分段摘要…")), String.valueOf(ops.progress));
    }

    @Test
    void fullTruncatedRetriesWithLargerMaxTokensAndSucceeds() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<Integer> maxTokensSeen = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    Integer maxTokens = inv.getArgument(4);
                    maxTokensSeen.add(maxTokens);
                    if (maxTokens == null) {
                        return new LlmClient.ChatOutcome("被截断的半截内容", "length", true);
                    }
                    return new LlmClient.ChatOutcome("## 摘要\n完整总结", "stop", false);
                });
        TaskContext ctx = ctx("full");

        step(client).run(ctx);

        assertEquals(2, maxTokensSeen.size());
        assertNull(maxTokensSeen.get(0));
        assertEquals(8192, maxTokensSeen.get(1));
        assertEquals("## 摘要\n完整总结", Files.readString(dir.resolve("summary.md")));
        assertFalse(Files.readString(dir.resolve("summary.md")).contains("被截断"));
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("full", info.summaryMode());
        assertNull(info.fallbackReason());
        verify(client, never()).chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean());
    }

    @Test
    void fullTruncationExhaustedFallsBackToChunked() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<Integer> maxTokensSeen = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    maxTokensSeen.add(inv.getArgument(4));
                    return new LlmClient.ChatOutcome("半截", "length", true);
                });
        List<String> directUsers = new ArrayList<>();
        stubMapReduce(client, directUsers, new ArrayList<>());

        step(client).run(ctx(null));

        assertEquals(List.of(0, 8192, 16384).size(), maxTokensSeen.size());
        assertNull(maxTokensSeen.get(0));
        assertEquals(8192, maxTokensSeen.get(1));
        assertEquals(16384, maxTokensSeen.get(2));
        assertEquals(2, directUsers.size());
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("chunked", info.summaryMode());
        assertEquals("truncated", info.fallbackReason());
        assertTrue(ops.progress.stream().anyMatch(s -> s.contains("全文总结输出被截断，自动改用分段摘要…")), String.valueOf(ops.progress));
    }

    @Test
    void maxTokensParamErrorStopsLadderAndFallsBack() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<Integer> maxTokensSeen = new ArrayList<>();
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    Integer maxTokens = inv.getArgument(4);
                    maxTokensSeen.add(maxTokens);
                    if (maxTokens == null) {
                        return new LlmClient.ChatOutcome("半截", "length", true);
                    }
                    throw new RuntimeException("LLM 调用失败(400): max_tokens must be less than or equal to 4096");
                });
        List<String> directUsers = new ArrayList<>();
        stubMapReduce(client, directUsers, new ArrayList<>());

        step(client).run(ctx("full"));

        assertEquals(2, maxTokensSeen.size(), "参数错误后不再尝试 16384");
        assertNull(maxTokensSeen.get(0));
        assertEquals(8192, maxTokensSeen.get(1));
        assertEquals(2, directUsers.size());
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("chunked", info.summaryMode());
        assertEquals("truncated", info.fallbackReason());
    }

    @Test
    void authErrorDoesNotFallbackAndFailsAfterRetries() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        when(client.chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean()))
                .thenThrow(new RuntimeException("LLM 调用失败(401): 鉴权被拒——Key 无效、过期或无该端点权限"));
        TaskContext ctx = ctx("full");

        RuntimeException ex = assertThrows(RuntimeException.class, () -> step(client).run(ctx));

        assertFalse(ex instanceof SummarizeStep.FallbackNeeded, "401 不得被降级掩盖");
        assertTrue(ex.getMessage().contains("401"), ex.getMessage());
        verify(client, times(3)).chatDetailed(anyString(), anyString(), anyString(),
                ArgumentMatchers.<List<LlmClient.ChatMessage>>any(), ArgumentMatchers.<Integer>any(), anyBoolean());
        verify(client, never()).chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean());
        assertFalse(Files.exists(dir.resolve("summary.md")));
        assertNotEquals("context_length", ArtifactMetaSupport.readSummaryRunInfo(dir).fallbackReason());
        assertNull(ArtifactMetaSupport.readSummaryRunInfo(dir).summaryMode());
    }

    @Test
    void chunkedModeAlwaysUsesMapReduceForShortTranscript() throws Exception {
        LlmClient client = Mockito.mock(LlmClient.class);
        List<String> directUsers = new ArrayList<>();
        List<String> directSystems = new ArrayList<>();
        stubMapReduce(client, directUsers, directSystems);
        TaskContext ctx = ctx("chunked");

        step(client).run(ctx);

        verify(client, never()).chatDetailed(anyString(), anyString(), anyString(),
                any(), any(), anyBoolean());
        assertEquals(2, directUsers.size());
        assertTrue(directUsers.get(0).startsWith("以下是视频文稿的第 1/1 段（覆盖 0:00–0:05）"), directUsers.get(0));
        assertTrue(directSystems.get(0).contains("相邻段之间有少量重叠"), directSystems.get(0));
        assertTrue(directSystems.get(0).contains("重叠内容不要重复列点"), directSystems.get(0));
        assertTrue(directUsers.get(1).contains("相邻段重叠处的重复要点请合并去重"), directUsers.get(1));
        assertEquals("## 摘要\n降级后的分段总结", Files.readString(dir.resolve("summary.md")));
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(dir);
        assertEquals("chunked", info.summaryMode());
        assertNull(info.fallbackReason());
    }
}
