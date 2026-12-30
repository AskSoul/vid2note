package com.vid2note.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.file.FileStorageService;
import com.vid2note.llm.LlmClient;
import com.vid2note.task.dto.MapTranslationVO;
import com.vid2note.task.dto.SummaryTranslationVO;
import com.vid2note.task.dto.TranslationStateVO;
import com.vid2note.task.dto.TranslationSyncVO;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserProvider;
import com.vid2note.user.UserSetting;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 总结/导图翻译、增量同步、冲突策略、失效与历史快照单测（#105）。 */
class TaskTranslationServiceTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");
    private static final long TASK = 10L;

    @TempDir
    Path dir;

    private final ObjectMapper om = new ObjectMapper();
    private VideoTaskMapper taskMapper;
    private FileStorageService storage;
    private TaskHistoryService historyService;
    private SettingsService settingsService;
    private ProviderService providerService;
    private LlmClient llmClient;
    private TaskTranslationService service;
    private UserSetting setting;
    private VideoTask task;

    @BeforeEach
    void setUp() {
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        storage = Mockito.mock(FileStorageService.class);
        historyService = Mockito.mock(TaskHistoryService.class);
        settingsService = Mockito.mock(SettingsService.class);
        providerService = Mockito.mock(ProviderService.class);
        llmClient = Mockito.mock(LlmClient.class);
        service = new TaskTranslationService(taskMapper, storage, om, historyService,
                settingsService, providerService, llmClient);
        task = new VideoTask();
        task.setId(TASK);
        task.setUserId(1L);
        task.setStatus(TaskStatus.DONE);
        task.setTitle("测试视频");
        when(taskMapper.selectById(TASK)).thenReturn(task);
        when(storage.taskDir(1L, TASK)).thenReturn(dir);
        setting = new UserSetting();
        setting.setUserId(1L);
        setting.setLearnNativeLang("zh");
        setting.setLearnSecondLang("en");
        when(settingsService.loadSetting(1L)).thenReturn(setting);
        UserProvider provider = new UserProvider();
        provider.setBaseUrl("http://llm.local/v1");
        provider.setModel("m");
        when(providerService.active(1L, ProviderService.KIND_LLM)).thenReturn(provider);
        when(providerService.decryptKey(provider)).thenReturn("key");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("译文");
    }

    private static String userContent(List<LlmClient.ChatMessage> msgs) {
        return msgs.stream().filter(m -> "user".equals(m.role()))
                .map(m -> String.valueOf(m.content())).findFirst().orElse("");
    }

    private static String systemContent(List<LlmClient.ChatMessage> msgs) {
        return msgs.stream().filter(m -> "system".equals(m.role()))
                .map(m -> String.valueOf(m.content())).findFirst().orElse("");
    }

    private static SummaryTranslationVO sumVO(TranslationStateVO st, String lang) {
        return st.summaryVersions().get(lang);
    }

    private static MapTranslationVO mapVO(TranslationStateVO st, String lang) {
        return st.mapVersions().get(lang);
    }

    @Test
    void translateSummaryCachesSameLanguageAndSnapshotsOldOnLanguageChange() throws Exception {
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n原文第一段");
        AtomicInteger calls = new AtomicInteger();
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    calls.incrementAndGet();
                    return calls.get() == 1 ? "## Summary\n\nEnglish paragraph" : "## 概要\n\n日本語段落";
                });

        TranslationStateVO en = service.translateSummary(USER, TASK);
        assertEquals("en", en.lang());
        assertEquals("English", en.langLabel());
        assertEquals("## Summary\n\nEnglish paragraph", en.summaryTrans());
        assertFalse(en.summaryOutOfSync());
        assertTrue(Files.isRegularFile(dir.resolve(TranslationMetaStore.summaryFile("en"))));
        assertEquals(1, calls.get());

        // 同语言缓存：不重复请求 LLM
        TranslationStateVO cached = service.translateSummary(USER, TASK);
        assertEquals(en.summaryTrans(), cached.summaryTrans());
        assertEquals(1, calls.get());

        // 切换第二语言后重新翻译：旧译文先快照进历史再覆盖
        setting.setLearnSecondLang("ja");
        TranslationStateVO ja = service.translateSummary(USER, TASK);
        assertEquals("ja", ja.lang());
        assertEquals("## 概要\n\n日本語段落", ja.summaryTrans());
        assertEquals(2, calls.get());
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_en"),
                eq(dir.resolve(TranslationMetaStore.summaryFile("en")).toString()), eq(dir));
        assertTrue(Files.isRegularFile(dir.resolve(TranslationMetaStore.summaryFile("ja"))));
    }

    @Test
    void languageSwitchInvalidatesOnNoteReadAndSnapshotsHistory() throws Exception {
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n原文");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("## Summary\n\nText");
        service.translateSummary(USER, TASK);
        setting.setLearnSecondLang("ja");
        TranslationStateVO st = service.stateForTask(task);
        assertEquals("ja", st.lang());
        assertNull(st.summaryTrans());
        assertFalse(st.summaryOutOfSync());
        assertFalse(Files.exists(dir.resolve(TranslationMetaStore.summaryFile("en"))));
        verify(historyService).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));
    }

    @Test
    void summaryTranslationAutosaveConflictAndIncrementalSyncFromSource() throws Exception {
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n段落一\n\n段落二");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("## Summary\n\nPara one\n\nPara two");
        TranslationStateVO initial = service.translateSummary(USER, TASK);
        assertFalse(initial.summaryOutOfSync());

        // 编辑原文：保存后 outOfSync=true（sourceChanged only），不使导图过期
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n段落一\n\n段落二改");
        TranslationStateVO afterEdit = service.afterSummaryEdited(task, dir);
        assertTrue(afterEdit.summaryOutOfSync());
        assertTrue(afterEdit.summarySourceChanged());
        assertFalse(afterEdit.summaryTransChanged());
        assertFalse(afterEdit.summaryBothChanged());
        assertNotNull(afterEdit.summarySourceUpdatedAt());

        // 点击同步（无弹窗）：只翻译改动块（带邻近上下文），未变块复用；旧译文快照进历史
        Mockito.reset(llmClient);
        AtomicInteger blockCalls = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> firstPrompt = new java.util.concurrent.atomic.AtomicReference<>("");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    blockCalls.incrementAndGet();
                    firstPrompt.set(userContent(inv.getArgument(3)));
                    return "Para two changed";
                });
        TranslationSyncVO synced = service.syncSummary(USER, TASK, null);
        assertFalse(synced.conflict());
        assertTrue(synced.synced());
        assertEquals("source", synced.side());
        assertEquals(1, blockCalls.get(), "只翻译改动块，不整篇重译");
        String prompt = firstPrompt.get();
        assertTrue(prompt.contains("待翻译块：\n段落二改"), prompt);
        assertTrue(prompt.contains("上文（仅参考，不要翻译）：\n段落一"), prompt);
        assertEquals("## Summary\n\nPara one\n\nPara two changed", synced.translation().summaryTrans());
        assertFalse(synced.translation().summaryOutOfSync());
        verify(historyService).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));

        // 译文编辑自动保存：冲突保护（错误 baseRevision → 40901），正确版本成功
        String rev = synced.translation().summaryTransRevision();
        BizException conflict = assertThrows(BizException.class,
                () -> service.saveSummaryTranslation(USER, TASK, "## Summary\n\nPara one\n\nEdited", "bad-rev"));
        assertEquals(40901, conflict.getCode());
        TranslationStateVO saved = service.saveSummaryTranslation(USER, TASK,
                "## Summary\n\nPara one\n\nEdited", rev);
        assertTrue(saved.summaryOutOfSync());
        assertTrue(saved.summaryTransChanged());
        assertFalse(saved.summarySourceChanged());

        // 仅译文改动：同步以译文为准，增量翻译回原文并快照旧原文
        Mockito.reset(llmClient);
        java.util.concurrent.atomic.AtomicReference<String> backPrompt = new java.util.concurrent.atomic.AtomicReference<>("");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    backPrompt.set(userContent(inv.getArgument(3)));
                    return "段落二最终";
                });
        TranslationSyncVO back = service.syncSummary(USER, TASK, null);
        assertTrue(back.synced());
        assertEquals("translation", back.side());
        assertTrue(back.summaryMd().contains("段落二最终"), back.summaryMd());
        assertTrue(back.summaryMd().contains("段落一"), back.summaryMd());
        assertFalse(back.translation().summaryOutOfSync());
        assertTrue(backPrompt.get().contains("待翻译块：\nEdited"), backPrompt.get());
        verify(historyService).archiveHistory(eq(TASK), eq(TaskArtifact.SUMMARY), anyString(), eq(dir));
    }

    @Test
    void bothSidesChangedReturnsConflictThenAutoSyncByNewerSideOrChosenSide() throws Exception {
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n原文");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("## Summary\n\nTrans");
        service.translateSummary(USER, TASK);
        // 两侧都改
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n原文改");
        service.afterSummaryEdited(task, dir);
        TranslationStateVO cur = service.stateForTask(task);
        TranslationStateVO edited = service.saveSummaryTranslation(USER, TASK,
                "## Summary\n\nTrans改", cur.summaryTransRevision());
        assertTrue(edited.summaryBothChanged());

        // 默认关闭自动同步：不传 side → conflict=true，不调用 LLM
        Mockito.reset(llmClient);
        TranslationSyncVO conflict = service.syncSummary(USER, TASK, null);
        assertTrue(conflict.conflict());
        assertFalse(conflict.synced());
        assertNotNull(conflict.translation().summaryTrans());
        verify(llmClient, never()).chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean());

        // 篡改 meta 时间戳，开启自动同步 → 以较新的译文侧为准
        Path metaPath = dir.resolve(TranslationMetaStore.META_FILE);
        var meta = (com.fasterxml.jackson.databind.node.ObjectNode) om.readTree(metaPath.toFile());
        var enMeta = (com.fasterxml.jackson.databind.node.ObjectNode) meta.get("summary").get("en");
        enMeta.put("sourceUpdatedAt", "2026-12-29T10:00:00");
        enMeta.put("transUpdatedAt", "2026-12-29T11:00:00");
        Files.writeString(metaPath, om.writeValueAsString(meta));
        setting.setTranslationAutoSync(1);
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("译文回译");
        // 两侧都改且自动同步开启 → 以较新的译文侧为准：增量回译改动块覆盖原文
        TranslationSyncVO auto = service.syncSummary(USER, TASK, null);
        assertFalse(auto.conflict());
        assertTrue(auto.synced());
        assertEquals("translation", auto.side());
        assertTrue(auto.summaryMd().contains("译文回译"), auto.summaryMd());

        // 再次修改原文后显式 side=source：以原文为准覆盖译文
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n原文二改");
        service.afterSummaryEdited(task, dir);
        Mockito.reset(llmClient);
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("Trans from source");
        TranslationSyncVO chosen = service.syncSummary(USER, TASK, "source");
        assertTrue(chosen.synced());
        assertEquals("source", chosen.side());
        assertEquals("## Summary\n\nTrans from source", chosen.translation().summaryTrans());
        assertTrue(chosen.summaryMd().contains("原文二改"));

        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n再改");
        service.afterSummaryEdited(task, dir);
        assertThrows(BizException.class, () -> service.syncSummary(USER, TASK, "bogus"));
    }

    @Test
    void translateMapPreservesTreeTAndInvalidatesOnCuesEdit() throws Exception {
        Files.writeString(dir.resolve("cues.json"), "cues-v1");
        Files.writeString(dir.resolve("map.json"), "{\"content\":\"视频标题\",\"sourceCuesRev\":\"cues-rev\","
                + "\"children\":[{\"content\":\"分支\",\"t\":42,\"children\":[{\"content\":\"子节点\",\"t\":100}]}]}");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("[\"Video Title\",\"Branch\",\"Child\"]");

        TranslationStateVO st = service.translateMap(USER, TASK);
        assertEquals("en", st.lang());
        assertNotNull(st.mapTransTree());
        assertNotNull(mapVO(st, "en"));
        var tree = om.valueToTree(st.mapTransTree());
        assertEquals("Video Title", tree.path("content").asText());
        assertEquals("Branch", tree.path("children").get(0).path("content").asText());
        assertEquals(42, tree.path("children").get(0).path("t").asInt());
        assertEquals("Child", tree.path("children").get(0).path("children").get(0).path("content").asText());
        assertEquals(100, tree.path("children").get(0).path("children").get(0).path("t").asInt());
        assertTrue(Files.isRegularFile(dir.resolve(TranslationMetaStore.mapFile("en"))));

        // 同语言缓存不重复调用
        service.translateMap(USER, TASK);
        verify(llmClient, times(1)).chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean());

        // 文稿编辑改变 cues → 导图译文快照历史并失效
        service.onCuesEdited(TASK, 1L);
        TranslationStateVO after = service.stateForTask(task);
        assertNull(after.mapTransTree());
        assertFalse(Files.exists(dir.resolve(TranslationMetaStore.mapFile("en"))));
        verify(historyService).archiveHistory(eq(TASK), eq("map_trans_en"), anyString(), eq(dir));
    }

    @Test
    void translateMapInvalidArrayFailsReadably() throws Exception {
        Files.writeString(dir.resolve("map.json"), "{\"content\":\"根\",\"children\":[{\"content\":\"分支\"}]}");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("not-json");
        BizException ex = assertThrows(BizException.class, () -> service.translateMap(USER, TASK));
        assertTrue(ex.getMessage().contains("格式无效"), ex.getMessage());
    }

    @Test
    void regenInvalidatesOnlyAffectedTranslations() throws Exception {
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n原文");
        Files.writeString(dir.resolve("map.json"), "{\"content\":\"根\",\"children\":[{\"content\":\"分支\"}]}");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> userContent(inv.getArgument(3)).startsWith("[") ? "[\"Root\",\"Branch\"]"
                        : "## Summary\n\nText");
        service.translateSummary(USER, TASK);
        service.translateMap(USER, TASK);

        service.invalidateForRegen(TASK, Set.of("transcript"));
        verify(historyService).archiveHistory(eq(TASK), eq("map_trans_en"), anyString(), eq(dir));
        verify(historyService, never()).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));

        service.invalidateForRegen(TASK, Set.of("summary"));
        verify(historyService).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));
        assertFalse(Files.exists(dir.resolve(TranslationMetaStore.summaryFile("en"))));
        assertFalse(Files.exists(dir.resolve(TranslationMetaStore.mapFile("en"))));
    }

    @Test
    void translateSummaryRequiresSummaryAndLlm() throws Exception {
        BizException noSummary = assertThrows(BizException.class, () -> service.translateSummary(USER, TASK));
        assertTrue(noSummary.getMessage().contains("缺少内容总结"));
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n原文");
        when(providerService.active(1L, ProviderService.KIND_LLM)).thenReturn(null);
        BizException noLlm = assertThrows(BizException.class, () -> service.translateSummary(USER, TASK));
        assertTrue(noLlm.getMessage().contains("未配置大模型"));
    }

    @Test
    void syncBlockRetriesWrongLanguageThenSucceeds() throws Exception {
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n段落一\n\n段落二");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("## Summary\n\nPara one\n\nPara two");
        service.translateSummary(USER, TASK);
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n段落一\n\n段落二改");
        service.afterSummaryEdited(task, dir);

        Mockito.reset(llmClient);
        List<String> prompts = new java.util.ArrayList<>();
        List<String> systems = new java.util.ArrayList<>();
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    List<LlmClient.ChatMessage> msgs = inv.getArgument(3);
                    prompts.add(userContent(msgs));
                    systems.add(systemContent(msgs));
                    return prompts.size() == 1 ? "### 模型：知识渊博" : "### Model: Knowledgeable";
                });
        TranslationSyncVO synced = service.syncSummary(USER, TASK, null);

        assertEquals(2, prompts.size(), "首轮中文输出被拒绝后重试一次");
        assertTrue(systems.get(0).contains("目标语言：English"), systems.get(0));
        assertTrue(systems.get(1).contains("上一次输出不符合目标语言"), systems.get(1));
        assertTrue(prompts.get(0).contains("上文（仅参考，不要翻译）：\n段落一"), prompts.get(0));
        assertFalse(prompts.get(1).contains("上文（仅参考，不要翻译）"), "重试去掉上下文干扰");
        assertTrue(prompts.get(1).contains("段落二改"), prompts.get(1));
        assertEquals("## Summary\n\nPara one\n\n### Model: Knowledgeable", synced.translation().summaryTrans());
        assertFalse(synced.translation().summaryOutOfSync());
    }

    @Test
    void syncBlockWrongLanguageTwiceFailsWithoutWritingMetaOrHistory() throws Exception {
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n段落一\n\n段落二");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("## Summary\n\nPara one\n\nPara two");
        service.translateSummary(USER, TASK);
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n段落一\n\n段落二改");
        service.afterSummaryEdited(task, dir);
        String transBefore = Files.readString(dir.resolve(TranslationMetaStore.summaryFile("en")));
        byte[] metaBefore = Files.readAllBytes(dir.resolve(TranslationMetaStore.META_FILE));

        Mockito.reset(llmClient);
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("### 模型：知识渊博", "### 模型：仍然错误");
        BizException ex = assertThrows(BizException.class, () -> service.syncSummary(USER, TASK, null));
        assertTrue(ex.getMessage().contains("翻译结果语言不符合目标语言（English），请重试"), ex.getMessage());
        verify(llmClient, times(2)).chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean());
        assertEquals(transBefore, Files.readString(dir.resolve(TranslationMetaStore.summaryFile("en"))));
        assertTrue(java.util.Arrays.equals(metaBefore, Files.readAllBytes(dir.resolve(TranslationMetaStore.META_FILE))));
        verify(historyService, never()).archiveHistory(anyLong(), anyString(), anyString(), any());
    }

    @Test
    void translateSummaryMarkdownRetriesWrongLanguageThenSucceeds() throws Exception {
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n原文");
        Mockito.reset(llmClient);
        List<String> systems = new java.util.ArrayList<>();
        List<String> prompts = new java.util.ArrayList<>();
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    List<LlmClient.ChatMessage> msgs = inv.getArgument(3);
                    systems.add(systemContent(msgs));
                    prompts.add(userContent(msgs));
                    return prompts.size() == 1 ? "## 模型：错误中文" : "## Summary\n\nEnglish paragraph";
                });
        TranslationStateVO st = service.translateSummary(USER, TASK);
        assertEquals(2, prompts.size());
        assertTrue(systems.get(0).contains("目标语言：English"), systems.get(0));
        assertTrue(systems.get(1).contains("上一次输出不符合目标语言"), systems.get(1));
        assertEquals("## Summary\n\nEnglish paragraph", st.summaryTrans());
        assertEquals(st.summaryTrans(), Files.readString(dir.resolve(TranslationMetaStore.summaryFile("en"))));
    }

    @Test
    void translateSummaryMarkdownWrongLanguageTwiceFailsWithoutFiles() throws Exception {
        Files.writeString(dir.resolve("summary.md"), "## 摘要\n\n原文");
        Mockito.reset(llmClient);
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("## 模型：错误中文", "## 摘要：仍然是中文");
        BizException ex = assertThrows(BizException.class, () -> service.translateSummary(USER, TASK));
        assertTrue(ex.getMessage().contains("翻译结果语言不符合目标语言（English），请重试"), ex.getMessage());
        verify(llmClient, times(2)).chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean());
        assertFalse(Files.exists(dir.resolve(TranslationMetaStore.summaryFile("en"))));
        assertFalse(Files.exists(dir.resolve(TranslationMetaStore.META_FILE)));
        verify(historyService, never()).archiveHistory(anyLong(), anyString(), anyString(), any());
    }
}