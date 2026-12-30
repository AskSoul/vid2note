package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.file.FileStorageService;
import com.vid2note.llm.LlmClient;
import com.vid2note.pipeline.SummaryPrompts;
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
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

/** #113 分语言译文缓存、旧格式迁移、按语言失效与同步独立单测（不联网、临时目录）。 */
class TaskTranslationMultiLangTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");
    private static final long TASK = 10L;
    private static final String JA_SOURCE = "## 概要\n\n日本語の第一段落\n\n日本語の第二段落";
    private static final String ZH_MD = "## 摘要\n\n中文第一段\n\n中文第二段";
    private static final String EN_MD = "## Summary\n\nEnglish first\n\nEnglish second";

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
    }

    private static String systemContent(List<LlmClient.ChatMessage> msgs) {
        return msgs.stream().filter(m -> "system".equals(m.role()))
                .map(m -> String.valueOf(m.content())).findFirst().orElse("");
    }

    private static String userContent(List<LlmClient.ChatMessage> msgs) {
        return msgs.stream().filter(m -> "user".equals(m.role()))
                .map(m -> String.valueOf(m.content())).findFirst().orElse("");
    }

    private static String targetLabelIn(String sys) {
        for (String label : List.of("中文", "English", "日本語", "한국어")) {
            if (sys.contains("目标语言：" + label) || sys.contains("翻译为" + label) || sys.contains("只输出" + label)) {
                return label;
            }
        }
        return "";
    }

    private void mockByTarget(String zh, String en, String ja) {
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    String label = targetLabelIn(systemContent(inv.getArgument(3)));
                    if ("中文".equals(label)) {
                        return zh;
                    }
                    if ("English".equals(label)) {
                        return en;
                    }
                    if ("日本語".equals(label)) {
                        return ja;
                    }
                    throw new IllegalStateException("unexpected target label: " + label);
                });
    }

    private static SummaryTranslationVO sumVO(TranslationStateVO st, String lang) {
        return st.summaryVersions().get(lang);
    }

    private static MapTranslationVO mapVO(TranslationStateVO st, String lang) {
        return st.mapVersions().get(lang);
    }

    private void mockSummaryAndMap(String zhMd, String enMd, String zhMap, String enMap) {
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    String sys = systemContent(inv.getArgument(3));
                    boolean map = sys.contains("JSON 字符串数组");
                    String label = targetLabelIn(sys);
                    if ("中文".equals(label)) {
                        return map ? zhMap : zhMd;
                    }
                    if ("English".equals(label)) {
                        return map ? enMap : enMd;
                    }
                    throw new IllegalStateException("unexpected target label: " + label);
                });
    }

    private void writeSummary(String md) throws Exception {
        Files.writeString(dir.resolve("summary.md"), md);
    }

    private void writeMap(String json) throws Exception {
        Files.writeString(dir.resolve("map.json"), json);
    }

    private void assertFile(String fileName, boolean exists) {
        assertEquals(exists, Files.exists(dir.resolve(fileName)), fileName);
    }

    private static void fillArray(ArrayNode arr, List<String> items) {
        for (String item : items) {
            arr.add(item);
        }
    }

    /* ==================== 源语言判定 ==================== */

    @Test
    void detectsSummaryMapSourcesIndependentlyAndMapUsesNodeTextOnly() throws Exception {
        writeSummary("## 摘要\n\n原文段落");
        // 中文节点 + 英文字段名/source 值不得误判英文
        writeMap("{\"content\":\"视频导图根\",\"source\":\"llm\",\"sourceCuesRev\":\"r1\","
                + "\"children\":[{\"content\":\"分支节点\",\"t\":5}]}");
        TranslationStateVO st = service.stateForTask(task);
        assertEquals("zh", st.summarySourceLang());
        assertEquals("zh", st.mapSourceLang());

        // 总结与导图源语言各自独立
        writeSummary("## 概要\n\n日本語の段落です");
        TranslationStateVO jaSum = service.stateForTask(task);
        assertEquals("ja", jaSum.summarySourceLang());
        assertEquals("zh", jaSum.mapSourceLang());

        // 英文节点判 en；无字母内容无法识别返回 null
        writeMap("{\"content\":\"English root\",\"children\":[{\"content\":\"English branch\"}]}");
        assertEquals("en", service.stateForTask(task).mapSourceLang());
        writeSummary("12345 !!!");
        writeMap("{\"content\":\"12345\",\"children\":[{\"content\":\"67890\",\"t\":1}]}");
        TranslationStateVO unknown = service.stateForTask(task);
        assertNull(unknown.summarySourceLang());
        assertNull(unknown.mapSourceLang());
    }

    /* ==================== 目标语言校验与缓存 ==================== */

    @Test
    void translateTargetValidationSkipSourceEqualAndReuseCache() throws Exception {
        writeSummary("## 摘要\n\n原文段落");
        AtomicInteger calls = new AtomicInteger();
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    calls.incrementAndGet();
                    return EN_MD;
                });

        BizException invalid = assertThrows(BizException.class,
                () -> service.translateSummary(USER, TASK, "ja"));
        assertTrue(invalid.getMessage().contains("翻译目标只能是第一语言或第二语言"), invalid.getMessage());
        assertThrows(BizException.class, () -> service.translateSummary(USER, TASK, "fr"));

        // 目标 == 源语言（中文原文 → 中文）：直接返回状态，不调用 LLM、不写文件
        TranslationStateVO same = service.translateSummary(USER, TASK, "zh");
        assertEquals(0, calls.get());
        assertTrue(same.summaryVersions().isEmpty());
        assertFile(TranslationMetaStore.summaryFile("zh"), false);

        TranslationStateVO en = service.translateSummary(USER, TASK, "en");
        assertEquals(1, calls.get());
        assertEquals(EN_MD, sumVO(en, "en").text());
        assertEquals("English", sumVO(en, "en").langLabel());
        assertFile(TranslationMetaStore.summaryFile("en"), true);
        // 同语言有效缓存：直接返回不重复请求
        service.translateSummary(USER, TASK, "en");
        assertEquals(1, calls.get());
    }

    @Test
    void translateMapTargetValidationSkipSourceEqualAndReuseCache() throws Exception {
        writeMap("{\"content\":\"视频根\",\"sourceCuesRev\":\"r1\",\"children\":[{\"content\":\"分支\",\"t\":9}]}");
        AtomicInteger calls = new AtomicInteger();
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    calls.incrementAndGet();
                    return "[\"Video root\",\"Branch\"]";
                });
        assertThrows(BizException.class, () -> service.translateMap(USER, TASK, "ko"));
        TranslationStateVO same = service.translateMap(USER, TASK, "zh");
        assertEquals(0, calls.get());
        assertTrue(same.mapVersions().isEmpty());
        assertFile(TranslationMetaStore.mapFile("zh"), false);

        TranslationStateVO en = service.translateMap(USER, TASK, "en");
        assertEquals(1, calls.get());
        assertEquals("Video root", om.valueToTree(mapVO(en, "en").tree()).path("content").asText());
        assertFile(TranslationMetaStore.mapFile("en"), true);
        service.translateMap(USER, TASK, "en");
        assertEquals(1, calls.get());
    }

    @Test
    void perLanguageCacheBySourceLanguageCombination() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    calls.incrementAndGet();
                    return targetLabelIn(systemContent(inv.getArgument(3))).equals("中文")
                            ? "## 摘要\n\n中文译文段落" : "## Summary\n\nEnglish translated";
                });

        // 原文第一语言（中文）：只缓存第二语言译文；目标==第一语言不落盘
        writeSummary("## 摘要\n\n中文原文");
        TranslationStateVO firstClick = service.translateSummary(USER, TASK, "zh");
        assertTrue(firstClick.summaryVersions().isEmpty());
        TranslationStateVO en = service.translateSummary(USER, TASK, "en");
        assertEquals(1, calls.get());
        assertFile(TranslationMetaStore.summaryFile("en"), true);
        assertFile(TranslationMetaStore.summaryFile("zh"), false);
        assertNotNull(sumVO(en, "en"));
        assertNull(sumVO(en, "zh"));

        // 原文第二语言（English）：只缓存第一语言译文；目标==第二语言不落盘且不调用 LLM
        writeSummary("## Summary\n\nEnglish source");
        TranslationStateVO enSame = service.translateSummary(USER, TASK, "en");
        assertEquals(1, calls.get());
        assertTrue(enSame.summaryVersions().isEmpty());
        TranslationStateVO zh = service.translateSummary(USER, TASK, "zh");
        assertEquals(2, calls.get());
        assertFile(TranslationMetaStore.summaryFile("zh"), true);
        assertFile(TranslationMetaStore.summaryFile("en"), false);
        assertNotNull(sumVO(zh, "zh"));
        assertNull(sumVO(zh, "en"));
        // 兼容旧字段按第二语言版本取：第二语言未翻译时为 null
        assertNull(zh.summaryTrans());
    }

    @Test
    void thirdLanguageSourceCachesBothLanguagesIndependentlyAndHitsCache() throws Exception {
        writeSummary(JA_SOURCE);
        AtomicInteger calls = new AtomicInteger();
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    calls.incrementAndGet();
                    return targetLabelIn(systemContent(inv.getArgument(3))).equals("中文") ? ZH_MD : EN_MD;
                });
        TranslationStateVO zh = service.translateSummary(USER, TASK, "zh");
        TranslationStateVO both = service.translateSummary(USER, TASK, "en");
        assertEquals(2, calls.get());
        assertFile(TranslationMetaStore.summaryFile("zh"), true);
        assertFile(TranslationMetaStore.summaryFile("en"), true);
        assertEquals(ZH_MD, sumVO(both, "zh").text());
        assertEquals(EN_MD, sumVO(both, "en").text());
        // 互不覆盖；来回再点命中缓存不新增请求
        TranslationStateVO againZh = service.translateSummary(USER, TASK, "zh");
        TranslationStateVO againEn = service.translateSummary(USER, TASK, "en");
        assertEquals(2, calls.get());
        assertEquals(EN_MD, sumVO(againZh, "en").text());
        assertEquals(ZH_MD, sumVO(againEn, "zh").text());
        // 旧顶层字段 = 第二语言版本
        assertEquals(EN_MD, both.summaryTrans());
        assertEquals("en", both.lang());
    }

    /* ==================== 旧格式兼容迁移 ==================== */

    private void writeLegacyMeta(String summaryLang, String transContent, boolean includeMap,
                                 String mapTransRaw) throws Exception {
        String sourceMd = SummaryPrompts.cleanSummaryOutput(Files.readString(dir.resolve("summary.md")));
        List<String> srcHashes = TranslationSyncSupport.blockHashes(TranslationSyncSupport.splitBlocks(sourceMd));
        List<String> transHashes = TranslationSyncSupport.blockHashes(TranslationSyncSupport.splitBlocks(transContent));
        ObjectNode root = om.createObjectNode();
        ObjectNode sm = root.putObject("summary");
        sm.put("lang", summaryLang);
        sm.put("sourceRevision", "old-src-rev");
        sm.put("transRevision", "old-trans-rev");
        sm.put("sourceUpdatedAt", "2026-12-29T10:00:00");
        sm.put("transUpdatedAt", "2026-12-29T10:05:00");
        ObjectNode synced = sm.putObject("synced");
        fillArray(synced.putArray("source"), srcHashes);
        fillArray(synced.putArray("trans"), transHashes);
        if (includeMap) {
            ObjectNode mm = root.putObject("map");
            mm.put("lang", "en");
            mm.put("sourceCuesRev", "old-cues-rev");
            mm.put("transRevision", "old-map-rev");
            mm.put("transUpdatedAt", "2026-12-29T10:06:00");
        }
        Files.writeString(dir.resolve(TranslationMetaStore.META_FILE), om.writeValueAsString(root));
        Files.writeString(dir.resolve(TranslationMetaStore.LEGACY_SUMMARY_TRANS_FILE), transContent);
        if (includeMap) {
            Files.writeString(dir.resolve(TranslationMetaStore.LEGACY_MAP_TRANS_FILE), mapTransRaw);
        }
    }

    @Test
    void legacySingleFilesAreMigratedIdempotentlyWithoutLosingBaselinesOrTimestamps() throws Exception {
        writeSummary("## 摘要\n\n原文段落");
        String transContent = "## Summary\n\nArchived English";
        String mapTransRaw = "{\"content\":\"Root\",\"t\":1,\"children\":[{\"content\":\"Branch\",\"t\":5}]}";
        writeMap("{\"content\":\"中文根\",\"sourceCuesRev\":\"old-cues-rev\"}");
        writeLegacyMeta("en", transContent, true, mapTransRaw);

        TranslationStateVO st = service.stateForTask(task);
        assertFile(TranslationMetaStore.LEGACY_SUMMARY_TRANS_FILE, false);
        assertFile(TranslationMetaStore.LEGACY_MAP_TRANS_FILE, false);
        assertFile(TranslationMetaStore.summaryFile("en"), true);
        assertFile(TranslationMetaStore.mapFile("en"), true);
        assertEquals(transContent, Files.readString(dir.resolve(TranslationMetaStore.summaryFile("en"))));
        SummaryTranslationVO sum = sumVO(st, "en");
        assertNotNull(sum);
        assertEquals(transContent, sum.text());
        assertEquals(ContentRevision.of(transContent), sum.revision());
        assertFalse(sum.outOfSync());
        assertFalse(sum.sourceChanged());
        assertFalse(sum.transChanged());
        assertEquals("2026-12-29T10:00:00", sum.sourceUpdatedAt());
        assertEquals("2026-12-29T10:05:00", sum.transUpdatedAt());
        MapTranslationVO map = mapVO(st, "en");
        assertNotNull(map);
        assertEquals("Root", om.valueToTree(map.tree()).path("content").asText());
        assertEquals(ContentRevision.of(mapTransRaw), map.revision());
        assertEquals("2026-12-29T10:06:00", map.updatedAt());
        assertEquals(transContent, st.summaryTrans());

        JsonNode meta = om.readTree(dir.resolve(TranslationMetaStore.META_FILE).toFile());
        assertEquals(2, meta.path("version").asInt());
        assertEquals("en", meta.path("summary").path("en").path("lang").asText());
        assertEquals("en", meta.path("map").path("en").path("lang").asText());
        byte[] metaBytes = Files.readAllBytes(dir.resolve(TranslationMetaStore.META_FILE));
        // 幂等：再次读取不再迁移、不重复归档、meta 不变
        service.stateForTask(task);
        verify(historyService, never()).archiveHistory(anyLong(), anyString(), anyString(), any());
        assertTrue(java.util.Arrays.equals(metaBytes, Files.readAllBytes(dir.resolve(TranslationMetaStore.META_FILE))));
    }

    @Test
    void legacyTranslationsOutsideLanguagePairOrEqualToSourceAreArchivedOnce() throws Exception {
        writeSummary("## 摘要\n\n中文原文");
        writeMap("{\"content\":\"中文根\",\"sourceCuesRev\":\"old-cues-rev\"}");
        writeLegacyMeta("en", "## Summary\n\nOld English", true, "{\"content\":\"Root\"}");
        setting.setLearnNativeLang("zh");
        setting.setLearnSecondLang("ja");

        TranslationStateVO st = service.stateForTask(task);
        assertTrue(st.summaryVersions().isEmpty());
        assertTrue(st.mapVersions().isEmpty());
        assertFile(TranslationMetaStore.LEGACY_SUMMARY_TRANS_FILE, false);
        assertFile(TranslationMetaStore.summaryFile("en"), false);
        assertFile(TranslationMetaStore.mapFile("en"), false);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_en"),
                contains(TranslationMetaStore.summaryFile("en")), eq(dir));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_en"),
                contains(TranslationMetaStore.mapFile("en")), eq(dir));
        // 再次读取不重复归档
        service.stateForTask(task);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_en"), anyString(), eq(dir));
    }

    /* ==================== 逐语言失效 ==================== */

    @Test
    void languageSettingChangeArchivesDroppedLanguagesAndKeepsRemaining() throws Exception {
        writeSummary("## 摘要\n\n中文原文");
        writeMap("{\"content\":\"中文根\",\"sourceCuesRev\":\"rev-1\"}");
        mockSummaryAndMap(ZH_MD, EN_MD, "[\"中文根\"]", "[\"English root\"]");
        service.translateSummary(USER, TASK, "en");
        service.translateMap(USER, TASK, "en");

        // 第一/第二语言改为 ja/zh：en 不在新集合 → 逐语言归档清理
        setting.setLearnNativeLang("ja");
        setting.setLearnSecondLang("zh");
        TranslationStateVO st = service.stateForTask(task);
        assertTrue(st.summaryVersions().isEmpty());
        assertTrue(st.mapVersions().isEmpty());
        assertFile(TranslationMetaStore.summaryFile("en"), false);
        assertFile(TranslationMetaStore.mapFile("en"), false);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_en"), anyString(), eq(dir));

        // 旧语言若仍是新集合成员则保留（pair en/zh 仍包含 en）
        setting.setLearnNativeLang("zh");
        setting.setLearnSecondLang("en");
        Files.deleteIfExists(dir.resolve(TranslationMetaStore.META_FILE));
        service.translateSummary(USER, TASK, "en");
        setting.setLearnNativeLang("en");
        setting.setLearnSecondLang("zh");
        TranslationStateVO kept = service.stateForTask(task);
        assertNotNull(sumVO(kept, "en"));
        assertFile(TranslationMetaStore.summaryFile("en"), true);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));
    }

    @Test
    void sourceLanguageChangeArchivesVersionEqualToSourceOnce() throws Exception {
        writeSummary("## 摘要\n\n中文原文");
        mockByTarget(ZH_MD, EN_MD, "");
        service.translateSummary(USER, TASK, "en");
        // 原文编辑后变成英文：目标 en == 源语言，读时快照历史并清理
        writeSummary("## Summary\n\nEnglish source");
        TranslationStateVO st = service.stateForTask(task);
        assertEquals("en", st.summarySourceLang());
        assertTrue(st.summaryVersions().isEmpty());
        assertFile(TranslationMetaStore.summaryFile("en"), false);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));
        service.stateForTask(task);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));
    }

    @Test
    void afterSummaryEditedMarksAllVersionsPendingKeepingBaselines() throws Exception {
        writeSummary(JA_SOURCE);
        mockByTarget(ZH_MD, EN_MD, "");
        service.translateSummary(USER, TASK, "zh");
        service.translateSummary(USER, TASK, "en");
        JsonNode before = om.readTree(dir.resolve(TranslationMetaStore.META_FILE).toFile());
        List<String> zhBaselineBefore = new ArrayList<>();
        before.path("summary").path("zh").path("synced").path("source").forEach(n -> zhBaselineBefore.add(n.asText()));

        Path metaPath = dir.resolve(TranslationMetaStore.META_FILE);
        ObjectNode doc = (ObjectNode) om.readTree(metaPath.toFile());
        ((ObjectNode) doc.get("summary").get("zh")).put("sourceUpdatedAt", "2020-01-01T00:00:00");
        ((ObjectNode) doc.get("summary").get("en")).put("sourceUpdatedAt", "2020-01-01T00:00:00");
        Files.writeString(metaPath, om.writeValueAsString(doc));

        writeSummary(JA_SOURCE + "変更");
        TranslationStateVO after = service.afterSummaryEdited(task, dir);
        for (String lang : List.of("zh", "en")) {
            SummaryTranslationVO vo = sumVO(after, lang);
            assertNotNull(vo);
            assertTrue(vo.outOfSync());
            assertTrue(vo.sourceChanged());
            assertFalse(vo.transChanged());
            assertFalse(vo.bothChanged());
            assertFalse("2020-01-01T00:00:00".equals(vo.sourceUpdatedAt()));
        }
        JsonNode afterMeta = om.readTree(metaPath.toFile());
        List<String> zhBaselineAfter = new ArrayList<>();
        afterMeta.path("summary").path("zh").path("synced").path("source").forEach(n -> zhBaselineAfter.add(n.asText()));
        assertEquals(zhBaselineBefore, zhBaselineAfter);
    }

    @Test
    void mapVersionsIndependentCachesClearAllOnCuesEditAndCuesRevChange() throws Exception {
        writeSummary("## 摘要\n\n中文原文");
        writeMap("{\"content\":\"日本語ルート\",\"sourceCuesRev\":\"cues-1\","
                + "\"children\":[{\"content\":\"日本語ブランチ\",\"t\":7}]}");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    String sys = systemContent(inv.getArgument(3));
                    String label = targetLabelIn(sys);
                    if ("中文".equals(label)) {
                        return sys.contains("JSON 字符串数组") ? "[\"中文根\",\"中文分支\"]" : ZH_MD;
                    }
                    return sys.contains("JSON 字符串数组") ? "[\"English root\",\"English branch\"]" : EN_MD;
                });
        service.translateSummary(USER, TASK, "en");
        service.translateMap(USER, TASK, "zh");
        TranslationStateVO both = service.translateMap(USER, TASK, "en");
        assertEquals("ja", both.mapSourceLang());
        assertFile(TranslationMetaStore.mapFile("zh"), true);
        assertFile(TranslationMetaStore.mapFile("en"), true);
        assertEquals("中文根", om.valueToTree(mapVO(both, "zh").tree()).path("content").asText());
        assertEquals(7, om.valueToTree(mapVO(both, "zh").tree()).path("children").get(0).path("t").asInt());
        assertEquals("English root", om.valueToTree(mapVO(both, "en").tree()).path("content").asText());
        assertEquals(7, om.valueToTree(mapVO(both, "en").tree()).path("children").get(0).path("t").asInt());
        // 命中缓存互不覆盖
        AtomicInteger callsAfter = new AtomicInteger();
        Mockito.reset(llmClient);
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    callsAfter.incrementAndGet();
                    return "[]";
                });
        service.translateMap(USER, TASK, "zh");
        service.translateMap(USER, TASK, "en");
        assertEquals(0, callsAfter.get());

        // cues 编辑：清理全部导图译文版本（各自归档一次），总结译文不受影响
        service.onCuesEdited(TASK, 1L);
        TranslationStateVO cleared = service.stateForTask(task);
        assertTrue(cleared.mapVersions().isEmpty());
        assertNotNull(sumVO(cleared, "en"));
        assertFile(TranslationMetaStore.summaryFile("en"), true);
        assertFile(TranslationMetaStore.mapFile("zh"), false);
        assertFile(TranslationMetaStore.mapFile("en"), false);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_zh"), anyString(), eq(dir));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_en"), anyString(), eq(dir));
        service.onCuesEdited(TASK, 1L);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_zh"), anyString(), eq(dir));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_en"), anyString(), eq(dir));
    }

    @Test
    void mapSourceFingerprintChangeInvalidatesAllMapVersionsOnly() throws Exception {
        writeSummary("## 摘要\n\n中文原文");
        writeMap("{\"content\":\"中文根\",\"sourceCuesRev\":\"rev-1\"}");
        mockSummaryAndMap(ZH_MD, EN_MD, "[\"中文根\"]", "[\"English root\"]");
        service.translateSummary(USER, TASK, "en");
        service.translateMap(USER, TASK, "en");
        writeMap("{\"content\":\"中文根\",\"sourceCuesRev\":\"rev-2\"}");
        TranslationStateVO st = service.stateForTask(task);
        assertTrue(st.mapVersions().isEmpty());
        assertNotNull(sumVO(st, "en"));
        assertFile(TranslationMetaStore.mapFile("en"), false);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_en"), anyString(), eq(dir));
        service.stateForTask(task);
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_en"), anyString(), eq(dir));
    }

    @Test
    void regenInvalidatesAllSummaryOrAllMapVersionsOnce() throws Exception {
        writeSummary(JA_SOURCE);
        writeMap("{\"content\":\"日本語ルート\",\"sourceCuesRev\":\"cues-1\","
                + "\"children\":[{\"content\":\"日本語ブランチ\",\"t\":7}]}");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    String sys = systemContent(inv.getArgument(3));
                    boolean map = sys.contains("JSON 字符串数组");
                    if ("中文".equals(targetLabelIn(sys))) {
                        return map ? "[\"中文根\",\"中文分支\"]" : ZH_MD;
                    }
                    return map ? "[\"English root\",\"English branch\"]" : EN_MD;
                });
        service.translateSummary(USER, TASK, "zh");
        service.translateSummary(USER, TASK, "en");
        service.translateMap(USER, TASK, "zh");
        service.translateMap(USER, TASK, "en");

        service.invalidateForRegen(TASK, Set.of("summary"));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_zh"), anyString(), eq(dir));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));
        verify(historyService, never()).archiveHistory(eq(TASK), eq("map_trans_zh"), anyString(), eq(dir));
        assertFile(TranslationMetaStore.mapFile("zh"), true);
        assertFile(TranslationMetaStore.summaryFile("zh"), false);

        service.invalidateForRegen(TASK, Set.of("transcript"));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_zh"), anyString(), eq(dir));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_en"), anyString(), eq(dir));
        assertFile(TranslationMetaStore.mapFile("zh"), false);
        assertFile(TranslationMetaStore.mapFile("en"), false);

        service.invalidateForRegen(TASK, Set.of("summary", "mindmap", "transcript"));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_zh"), anyString(), eq(dir));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("map_trans_zh"), anyString(), eq(dir));
    }

    /* ==================== 按语言同步 ==================== */

    @Test
    void syncFromSourceOnlyTranslatesChangedBlocksOfSelectedLanguage() throws Exception {
        writeSummary(JA_SOURCE);
        mockByTarget(ZH_MD, EN_MD, "");
        service.translateSummary(USER, TASK, "zh");
        service.translateSummary(USER, TASK, "en");
        writeSummary("## 概要\n\n日本語の第一段落\n\n日本語の第二段落変更");
        Mockito.reset(llmClient);
        List<String> systems = new ArrayList<>();
        List<String> prompts = new ArrayList<>();
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    List<LlmClient.ChatMessage> msgs = inv.getArgument(3);
                    systems.add(systemContent(msgs));
                    prompts.add(userContent(msgs));
                    return "中文第二段変更";
                });
        String enBefore = Files.readString(dir.resolve(TranslationMetaStore.summaryFile("en")));
        TranslationSyncVO res = service.syncSummary(USER, TASK, null, "zh");
        assertFalse(res.conflict());
        assertTrue(res.synced());
        assertEquals("source", res.side());
        assertEquals(1, prompts.size(), "只翻译所选语言版本的改动块");
        assertTrue(systems.get(0).contains("目标语言：中文"), systems.get(0));
        assertTrue(prompts.get(0).contains("待翻译块：\n日本語の第二段落変更"), prompts.get(0));
        SummaryTranslationVO zh = sumVO(res.translation(), "zh");
        assertNotNull(zh);
        assertEquals("## 摘要\n\n中文第一段\n\n中文第二段変更", zh.text());
        assertFalse(zh.outOfSync());
        SummaryTranslationVO en = sumVO(res.translation(), "en");
        assertNotNull(en);
        assertTrue(en.outOfSync());
        assertTrue(en.sourceChanged());
        assertFalse(en.transChanged());
        assertEquals(enBefore, Files.readString(dir.resolve(TranslationMetaStore.summaryFile("en"))));
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq("summary_trans_zh"), anyString(), eq(dir));
        verify(historyService, never()).archiveHistory(eq(TASK), eq("summary_trans_en"), anyString(), eq(dir));
    }

    @Test
    void syncFromTranslationWritesSourceAndLeavesOtherVersionsPending() throws Exception {
        writeSummary(JA_SOURCE);
        mockByTarget(ZH_MD, EN_MD, "");
        service.translateSummary(USER, TASK, "zh");
        service.translateSummary(USER, TASK, "en");
        TranslationStateVO cur = service.stateForTask(task);
        service.saveSummaryTranslation(USER, TASK,
                "## 摘要\n\n中文第一段\n\n中文第二段改", sumVO(cur, "zh").revision(), "zh");
        Mockito.reset(llmClient);
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("日本語の第二段落戻し");
        String enBefore = Files.readString(dir.resolve(TranslationMetaStore.summaryFile("en")));
        TranslationSyncVO res = service.syncSummary(USER, TASK, null, "zh");
        assertFalse(res.conflict());
        assertEquals("translation", res.side());
        assertTrue(res.summaryMd().contains("日本語の第二段落戻し"), res.summaryMd());
        SummaryTranslationVO zh = sumVO(res.translation(), "zh");
        assertFalse(zh.outOfSync());
        SummaryTranslationVO en = sumVO(res.translation(), "en");
        assertNotNull(en);
        assertTrue(en.outOfSync());
        assertTrue(en.sourceChanged());
        assertEquals(enBefore, Files.readString(dir.resolve(TranslationMetaStore.summaryFile("en"))));
        assertEquals(zh.sourceUpdatedAt(), en.sourceUpdatedAt());
        verify(historyService, times(1)).archiveHistory(eq(TASK), eq(TaskArtifact.SUMMARY), anyString(), eq(dir));
    }

    @Test
    void perLanguageConflictAndSourceSideIndependence() throws Exception {
        writeSummary(JA_SOURCE);
        mockByTarget(ZH_MD, EN_MD, "");
        service.translateSummary(USER, TASK, "zh");
        service.translateSummary(USER, TASK, "en");
        writeSummary("## 概要\n\n日本語の第一段落\n\n日本語の第二段落変更");
        service.afterSummaryEdited(task, dir);
        TranslationStateVO cur = service.stateForTask(task);
        service.saveSummaryTranslation(USER, TASK,
                "## 摘要\n\n中文第一段\n\n中文第二段改", sumVO(cur, "zh").revision(), "zh");
        Mockito.reset(llmClient);
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("English second changed");
        TranslationSyncVO conflict = service.syncSummary(USER, TASK, null, "zh");
        assertTrue(conflict.conflict());
        assertFalse(conflict.synced());
        assertTrue(sumVO(conflict.translation(), "zh").bothChanged());
        verify(llmClient, never()).chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean());

        TranslationSyncVO enSync = service.syncSummary(USER, TASK, null, "en");
        assertFalse(enSync.conflict());
        assertTrue(enSync.synced());
        assertEquals("source", enSync.side());
        assertFalse(sumVO(enSync.translation(), "en").outOfSync());
        assertTrue(sumVO(enSync.translation(), "zh").bothChanged());
        assertEquals(1, Mockito.mockingDetails(llmClient).getInvocations().size());
    }

    @Test
    void autoSyncUsesSelectedLanguageTimestamps() throws Exception {
        writeSummary(JA_SOURCE);
        mockByTarget(ZH_MD, EN_MD, "");
        service.translateSummary(USER, TASK, "zh");
        service.translateSummary(USER, TASK, "en");
        writeSummary("## 概要\n\n日本語の第一段落\n\n日本語の第二段落変更");
        service.afterSummaryEdited(task, dir);
        TranslationStateVO cur = service.stateForTask(task);
        service.saveSummaryTranslation(USER, TASK,
                "## 摘要\n\n中文第一段\n\n中文第二段改", sumVO(cur, "zh").revision(), "zh");
        Path metaPath = dir.resolve(TranslationMetaStore.META_FILE);
        ObjectNode doc = (ObjectNode) om.readTree(metaPath.toFile());
        ObjectNode zh = (ObjectNode) doc.get("summary").get("zh");
        zh.put("sourceUpdatedAt", "2026-12-29T10:00:00");
        zh.put("transUpdatedAt", "2026-12-29T11:00:00");
        Files.writeString(metaPath, om.writeValueAsString(doc));
        setting.setTranslationAutoSync(1);
        Mockito.reset(llmClient);
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("日本語の第二段落戻し");
        TranslationSyncVO res = service.syncSummary(USER, TASK, null, "zh");
        assertFalse(res.conflict());
        assertTrue(res.synced());
        assertEquals("translation", res.side());
        assertTrue(res.summaryMd().contains("日本語の第二段落戻し"), res.summaryMd());
        assertFalse(sumVO(res.translation(), "zh").outOfSync());
        assertTrue(sumVO(res.translation(), "en").sourceChanged());
    }

    @Test
    void legacyNoLangUsesOnlyValidVersionOrSecondLanguage() throws Exception {
        setting.setLearnNativeLang("en");
        setting.setLearnSecondLang("ja");
        writeSummary("## 摘要\n\n原文第一段\n\n原文第二段");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    String label = targetLabelIn(systemContent(inv.getArgument(3)));
                    if ("中文".equals(label)) {
                        return "原文第二段修改";
                    }
                    return "## Summary\n\nFirst\n\nSecond";
                });
        service.translateSummary(USER, TASK, "en");
        TranslationStateVO cur = service.stateForTask(task);
        assertNull(cur.summaryTrans(), "第二语言 ja 未翻译，旧顶层字段按第二语言取为 null");
        SummaryTranslationVO en = sumVO(cur, "en");
        assertNotNull(en);
        // 不传 lang：唯一有效版本（en，即使它是第一语言）→ 保存/同步都定位到 en
        TranslationStateVO saved = service.saveSummaryTranslation(USER, TASK,
                "## Summary\n\nFirst\n\nSecond edited", en.revision());
        assertEquals("## Summary\n\nFirst\n\nSecond edited", sumVO(saved, "en").text());
        assertNull(sumVO(saved, "ja"));
        assertThrows(BizException.class, () -> service.saveSummaryTranslation(USER, TASK,
                "## Summary\n\nBad", "bad-rev", "en"));
        TranslationSyncVO synced = service.syncSummary(USER, TASK, null);
        assertTrue(synced.synced());
        assertEquals("translation", synced.side());
        assertTrue(synced.summaryMd().contains("原文第二段修改"), synced.summaryMd());
    }

    @Test
    void legacyNoLangWithTwoVersionsTargetsSecondLanguage() throws Exception {
        writeSummary(JA_SOURCE);
        mockByTarget(ZH_MD, EN_MD, "");
        service.translateSummary(USER, TASK, "zh");
        service.translateSummary(USER, TASK, "en");
        writeSummary("## 概要\n\n日本語の第一段落\n\n日本語の第二段落変更");
        Mockito.reset(llmClient);
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("English second changed");
        TranslationSyncVO res = service.syncSummary(USER, TASK, null);
        assertTrue(res.synced());
        assertEquals("source", res.side());
        assertFalse(sumVO(res.translation(), "en").outOfSync());
        assertTrue(sumVO(res.translation(), "zh").sourceChanged());
        assertTrue(sumVO(res.translation(), "zh").outOfSync());
    }

    /* ==================== 保存与语言校验 ==================== */

    @Test
    void saveTranslationUpdatesOnlySelectedLanguageVersion() throws Exception {
        writeSummary(JA_SOURCE);
        mockByTarget(ZH_MD, EN_MD, "");
        service.translateSummary(USER, TASK, "zh");
        service.translateSummary(USER, TASK, "en");
        TranslationStateVO cur = service.stateForTask(task);
        String enTextBefore = sumVO(cur, "en").text();
        String enUpdatedBefore = sumVO(cur, "en").transUpdatedAt();
        TranslationStateVO savedZh = service.saveSummaryTranslation(USER, TASK,
                "## 摘要\n\n中文改", sumVO(cur, "zh").revision(), "zh");
        assertEquals("## 摘要\n\n中文改", sumVO(savedZh, "zh").text());
        assertTrue(sumVO(savedZh, "zh").transChanged());
        assertEquals(enTextBefore, sumVO(savedZh, "en").text());
        assertEquals(enUpdatedBefore, sumVO(savedZh, "en").transUpdatedAt());
        assertFalse(sumVO(savedZh, "en").outOfSync());
        // 各语言各自 baseRevision 冲突保护
        BizException conflict = assertThrows(BizException.class, () -> service.saveSummaryTranslation(USER, TASK,
                "## 摘要\n\n冲突", sumVO(cur, "zh").revision(), "zh"));
        assertEquals(40901, conflict.getCode());
        BizException badLang = assertThrows(BizException.class, () -> service.saveSummaryTranslation(USER, TASK,
                "## Summary\n\nEdit", sumVO(cur, "en").revision(), "ja"));
        assertTrue(badLang.getMessage().contains("翻译目标只能是第一语言或第二语言"), badLang.getMessage());
    }

    /* ==================== 导图输出校验 ==================== */

    @Test
    void mapTranslationWrongLanguageRetriesThenSucceeds() throws Exception {
        writeMap("{\"content\":\"中文根\",\"sourceCuesRev\":\"r1\",\"children\":[{\"content\":\"中文分支\",\"t\":3}]}");
        Mockito.reset(llmClient);
        List<String> systems = new ArrayList<>();
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    systems.add(systemContent(inv.getArgument(3)));
                    return systems.size() == 1 ? "[\"中文根\",\"中文分支\"]" : "[\"English root\",\"English branch\"]";
                });
        TranslationStateVO st = service.translateMap(USER, TASK, "en");
        assertEquals(2, systems.size());
        assertTrue(systems.get(1).contains("上一次输出不符合要求"), systems.get(1));
        assertEquals("English root", om.valueToTree(mapVO(st, "en").tree()).path("content").asText());
    }

    @Test
    void mapTranslationWrongLanguageTwiceFailsWithoutWritingFiles() throws Exception {
        writeMap("{\"content\":\"中文根\",\"sourceCuesRev\":\"r1\"}");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenReturn("[\"中文根\"]", "[\"中文根\"]");
        BizException ex = assertThrows(BizException.class, () -> service.translateMap(USER, TASK, "en"));
        assertTrue(ex.getMessage().contains("翻译结果语言不符合目标语言（English）"), ex.getMessage());
        assertFile(TranslationMetaStore.mapFile("en"), false);
        assertFile(TranslationMetaStore.META_FILE, false);
        verify(historyService, never()).archiveHistory(anyLong(), anyString(), anyString(), any());
    }
    @Test
    void videoLanguageOutsideConfiguredPairReplacesSecondLanguage() throws Exception {
        writeSummary(ZH_MD);
        task.setLang("ja");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    String label = targetLabelIn(systemContent(inv.getArgument(3)));
                    if ("日本語".equals(label)) {
                        return JA_SOURCE;
                    }
                    throw new IllegalStateException("unexpected target label: " + label);
                });
        TranslationStateVO st = service.stateForTask(task);
        assertEquals("ja", st.lang());
        assertEquals("日本語", st.langLabel());
        // 视频语言=ja 既非第一(zh)也非第二(en)：第二语言被 ja 替代，en/en 目标拒绝
        assertThrows(BizException.class, () -> service.translateSummary(USER, TASK, "en"));
        // 目标==源语言（中文原文）：不调用 LLM、不写文件
        TranslationStateVO same = service.translateSummary(USER, TASK, "zh");
        assertTrue(same.summaryVersions().isEmpty());
        // 目标为视频语言 ja：允许并写入 summary.trans.ja.md
        TranslationStateVO ja = service.translateSummary(USER, TASK, "ja");
        assertEquals(JA_SOURCE, sumVO(ja, "ja").text());
        assertEquals("日本語", sumVO(ja, "ja").langLabel());
        assertFile(TranslationMetaStore.summaryFile("ja"), true);
        assertFile(TranslationMetaStore.summaryFile("en"), false);
        // 视频语言变为第二语言 en：实际语言对恢复 zh/en，旧 ja 版本读时归档清理
        task.setLang("en");
        TranslationStateVO restored = service.stateForTask(task);
        assertEquals("en", restored.lang());
        assertNull(sumVO(restored, "ja"));
        assertFile(TranslationMetaStore.summaryFile("ja"), false);
        verify(historyService).archiveHistory(eq(TASK), eq("summary_trans_ja"), anyString(), eq(dir));
    }

    @Test
    void videoLanguageWithinPairKeepsConfiguredSecondAndMapAllowsVideoLanguageTarget() throws Exception {
        writeSummary(ZH_MD);
        task.setLang("zh");
        assertThrows(BizException.class, () -> service.translateSummary(USER, TASK, "ja"));
        task.setLang("en");
        assertThrows(BizException.class, () -> service.translateSummary(USER, TASK, "ja"));

        writeMap("{\"content\":\"中文根\",\"source\":\"llm\",\"sourceCuesRev\":\"rev-1\"}");
        task.setLang("ja");
        when(llmClient.chatDirect(anyString(), anyString(), anyString(), any(), any(), anyBoolean()))
                .thenAnswer(inv -> {
                    String sys = systemContent(inv.getArgument(3));
                    if (sys.contains("JSON 字符串数组") && "日本語".equals(targetLabelIn(sys))) {
                        return "[\"日本語根\"]";
                    }
                    throw new IllegalStateException("unexpected target label: " + targetLabelIn(sys));
                });
        TranslationStateVO mapSt = service.translateMap(USER, TASK, "ja");
        assertNotNull(mapVO(mapSt, "ja"));
        assertEquals("日本語根", om.valueToTree(mapVO(mapSt, "ja").tree()).path("content").asText());
        assertEquals("ja", mapSt.lang());
        assertFile(TranslationMetaStore.mapFile("ja"), true);
    }

}