package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.AppProperties;
import com.vid2note.file.FileStorageService;
import com.vid2note.file.SignedUrlService;
import com.vid2note.follow.CreatorSubscriptionMapper;
import com.vid2note.learn.LearnSentFavMapper;
import com.vid2note.learn.LearnSentNoteMapper;
import com.vid2note.learn.SentIdxRemapper;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.DouyinClient;
import com.vid2note.pipeline.FfmpegClient;
import com.vid2note.pipeline.PipelineExecutor;
import com.vid2note.pipeline.WechatFinderClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.dto.TaskVO;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TaskService.regen 事务边界（2026-12-28）：
 * - 全部 DB 写入（归档历史行/产物记录删除/fav-note 清理/任务行 PENDING+regen_flags）在 TransactionTemplate 回调内；
 * - 产物文件删除与快照复制在提交后执行；事务回滚时文件一个不删、任务状态不变 PENDING、不产生归档文件；
 * - regen_flags 与 PENDING 同一条 UPDATE 写入。
 */
class TaskRegenTxTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");
    private static final long TASK_ID = 11L;

    @TempDir
    Path dir;

    private VideoTaskMapper taskMapper;
    private TaskArtifactMapper artifactMapper;
    private TaskArtifactHistoryMapper historyMapper;
    private LearnSentFavMapper favMapper;
    private LearnSentNoteMapper noteMapper;
    private ProviderService providerService;
    private SummaryTemplateService templateService;
    private TaskTestTx tx;
    private TaskService service;
    private final Map<String, TaskArtifact> artifactRows = new LinkedHashMap<>();
    private final List<Path> originalFiles = new ArrayList<>();

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        MybatisTestSupport.init();
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        artifactMapper = Mockito.mock(TaskArtifactMapper.class);
        historyMapper = Mockito.mock(TaskArtifactHistoryMapper.class);
        favMapper = Mockito.mock(LearnSentFavMapper.class);
        noteMapper = Mockito.mock(LearnSentNoteMapper.class);
        ThreadPoolTaskExecutor cleanupExecutor = Mockito.mock(ThreadPoolTaskExecutor.class);
        ObjectProvider<PipelineExecutor> executorProvider = Mockito.mock(ObjectProvider.class);
        ObjectProvider<CreatorSubscriptionMapper> subProvider = Mockito.mock(ObjectProvider.class);
        when(executorProvider.getIfAvailable()).thenReturn(null);
        when(subProvider.getIfAvailable()).thenReturn(null);
        when(artifactMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(artifactRows.values()));
        when(artifactMapper.selectOne(any())).thenAnswer(inv -> {
            Object arg = inv.getArgument(0);
            if (arg instanceof AbstractWrapper<?, ?, ?> w) {
                for (Object v : w.getParamNameValuePairs().values()) {
                    if (v instanceof String s && artifactRows.containsKey(s)) {
                        return artifactRows.get(s);
                    }
                }
            }
            return null;
        });
        when(historyMapper.selectList(any())).thenReturn(List.of());
        FileStorageService storage = Mockito.mock(FileStorageService.class);
        when(storage.taskDir(anyLong(), anyLong())).thenReturn(dir);
        ObjectMapper om = new ObjectMapper();
        TaskSseEmitter sse = Mockito.mock(TaskSseEmitter.class);
        AppProperties props = Mockito.mock(AppProperties.class);
        providerService = Mockito.mock(ProviderService.class);
        when(providerService.active(anyLong(), any())).thenReturn(null);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        SignedUrlService signedUrlService = Mockito.mock(SignedUrlService.class);
        YtDlpClient ytDlpClient = Mockito.mock(YtDlpClient.class);
        DouyinClient douyinClient = Mockito.mock(DouyinClient.class);
        BilibiliClient bilibiliClient = Mockito.mock(BilibiliClient.class);
        WechatFinderClient wechatFinderClient = Mockito.mock(WechatFinderClient.class);
        templateService = Mockito.mock(SummaryTemplateService.class);
        TaskMetadataService metadataService = Mockito.mock(TaskMetadataService.class);
        TaskStatusService statusService = new TaskStatusService(taskMapper, artifactMapper, sse, props,
                executorProvider, providerService);
        TaskHistoryService historyService = new TaskHistoryService(taskMapper, artifactMapper, historyMapper,
                storage, om, executorProvider, cleanupExecutor);
        TaskBoardSupport boardSupport = new TaskBoardSupport(taskMapper, Mockito.mock(TaskGroupMapper.class));
        TaskVoAssembler voMapper = new TaskVoAssembler(signedUrlService);
        TaskCreationService creationService = new TaskCreationService(taskMapper, storage, templateService,
                settingsService, ytDlpClient, douyinClient, bilibiliClient, wechatFinderClient,
                props, boardSupport, voMapper, statusService, metadataService);
        tx = new TaskTestTx();
        service = new TaskService(
                taskMapper, artifactMapper, historyMapper,
                settingsService, storage,
                signedUrlService, sse,
                ytDlpClient, douyinClient,
                bilibiliClient, wechatFinderClient,
                Mockito.mock(TaskGroupMapper.class), templateService,
                om, props, providerService,
                Mockito.mock(SentIdxRemapper.class), favMapper, noteMapper, executorProvider, cleanupExecutor,
                Mockito.mock(PlatformContentService.class), Mockito.mock(LevelService.class),
                Mockito.mock(FfmpegClient.class), subProvider,
                metadataService, statusService, historyService,
                Mockito.mock(TaskContentService.class), Mockito.mock(TaskTranslationService.class),
                creationService, boardSupport, voMapper, tx);
    }

    private VideoTask task() {
        VideoTask t = new VideoTask();
        t.setId(TASK_ID);
        t.setUserId(1L);
        t.setStatus(TaskStatus.DONE);
        t.setTitle("t");
        t.setTaskType(VideoTask.TYPE_LINK);
        t.setPlatform("bilibili");
        t.setCreatedAt(LocalDateTime.now());
        t.setUpdatedAt(LocalDateTime.now());
        return t;
    }

    private Map<String, String> transcriptArtifacts() throws Exception {
        Map<String, String> paths = new LinkedHashMap<>();
        paths.put(TaskArtifact.CUES, "cues.json");
        paths.put(TaskArtifact.SRT, "subtitle.srt");
        paths.put(TaskArtifact.VOCAB, "vocab.json");
        paths.put(TaskArtifact.CUES_I18N, "cues-i18n.json");
        paths.put(TaskArtifact.IPA, "ipa.json");
        paths.put(TaskArtifact.CHUNKS, "chunks.json");
        for (Map.Entry<String, String> e : paths.entrySet()) {
            Path file = dir.resolve(e.getValue());
            Files.writeString(file, "old-" + e.getKey());
            originalFiles.add(file);
            artifactRows.put(e.getKey(), artifact(e.getKey(), file));
        }
        // 文稿重构校验需要本地音视频（AUDIO 不在删除计划内，保留）
        Path audio = dir.resolve("audio.m4a");
        Files.writeString(audio, "audio");
        artifactRows.put(TaskArtifact.AUDIO, artifact(TaskArtifact.AUDIO, audio));
        return paths;
    }

    private static TaskArtifact artifact(String type, Path path) {
        TaskArtifact a = new TaskArtifact();
        a.setTaskId(TASK_ID);
        a.setType(type);
        a.setPath(path.toString());
        a.setCreatedAt(LocalDateTime.now());
        return a;
    }

    private void stubWritesInsideTx() {
        doAnswer(inv -> {
            assertTrue(tx.active, "产物记录删除必须在事务回调内");
            assertTrue(Files.exists(originalFiles.get(0)), "事务回调内不得删除产物文件");
            return 0;
        }).when(artifactMapper).delete(any());
        doAnswer(inv -> {
            assertTrue(tx.active, "历史快照行插入必须在事务回调内");
            return 1;
        }).when(historyMapper).insert(any(TaskArtifactHistory.class));
        doAnswer(inv -> {
            assertTrue(tx.active, "句子收藏清理必须在事务回调内");
            return 1;
        }).when(favMapper).delete(any());
        doAnswer(inv -> {
            assertTrue(tx.active, "句子笔记清理必须在事务回调内");
            return 1;
        }).when(noteMapper).delete(any());
        doAnswer(inv -> {
            assertTrue(tx.active, "任务行 PENDING + regen_flags 必须在事务回调内");
            return 1;
        }).when(taskMapper).update(isNull(), any());
    }

    @Test
    void writesInTransactionAndFileOpsOnlyAfterCommit() throws Exception {
        transcriptArtifacts();
        VideoTask task = task();
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        stubWritesInsideTx();

        TaskVO vo = service.regen(USER, TASK_ID, List.of("transcript"), null, true);

        assertEquals(TaskStatus.PENDING, vo.status());
        assertEquals(TaskStatus.PENDING, task.getStatus());
        assertFalse(tx.active, "regen 返回时事务已结束");
        assertEquals(1, tx.begun);
        assertEquals(1, tx.committed);
        assertEquals(0, tx.rolledBack);
        verify(favMapper).delete(any());
        verify(noteMapper).delete(any());
        verify(artifactMapper, Mockito.times(6)).delete(any());
        assertEquals(7, artifactRows.size());
        // 产物原文件在提交后被删除
        for (Path p : originalFiles) {
            assertFalse(Files.exists(p), "提交后应删除原产物: " + p);
        }
        assertTrue(Files.exists(dir.resolve("audio.m4a")), "未选中删除的 AUDIO 产物应保留");
        // 可回看产物（cues/vocab）快照落盘且 DB 行插入在事务内
        ArgumentCaptor<TaskArtifactHistory> hist = ArgumentCaptor.forClass(TaskArtifactHistory.class);
        verify(historyMapper, Mockito.times(2)).insert(hist.capture());
        for (TaskArtifactHistory h : hist.getAllValues()) {
            assertTrue(h.getPath().startsWith(dir.resolve("history").toString()), h.getPath());
            assertTrue(Files.exists(Path.of(h.getPath())), "提交后应复制归档快照: " + h.getPath());
            assertEquals("old-" + h.getType(), Files.readString(Path.of(h.getPath())));
        }
        // regen_flags 与 PENDING 同一条 UPDATE
        ArgumentCaptor<LambdaUpdateWrapper<VideoTask>> upd = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper).update(isNull(), upd.capture());
        String sqlSet = upd.getValue().getSqlSet();
        assertTrue(sqlSet.contains("regen_flags") && sqlSet.contains("status") && sqlSet.contains("progress"), sqlSet);
        TaskRegenSupport.RegenFlags flags = TaskRegenSupport.decodeRegenFlags(task.getRegenFlags());
        assertNotNull(flags);
        assertEquals(Set.of("transcript"), flags.targets());
        assertTrue(flags.forceAsr());
        assertFalse(flags.forceSummary());
        assertFalse(flags.forceChunks());
        assertTrue(upd.getValue().getParamNameValuePairs().containsValue(task.getRegenFlags()));
        assertTrue(upd.getValue().getParamNameValuePairs().containsValue(TaskStatus.PENDING));
    }

    @Test
    void rollbackLeavesFilesAndTaskStatusUntouched() throws Exception {
        transcriptArtifacts();
        VideoTask task = task();
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        stubWritesInsideTx();
        doAnswer(inv -> {
            assertTrue(tx.active);
            throw new RuntimeException("db fail");
        }).when(taskMapper).update(isNull(), any());

        assertThrows(RuntimeException.class,
                () -> service.regen(USER, TASK_ID, List.of("transcript"), null, true));

        assertFalse(tx.active);
        assertEquals(1, tx.begun);
        assertEquals(0, tx.committed);
        assertEquals(1, tx.rolledBack);
        for (Path p : originalFiles) {
            assertTrue(Files.exists(p), "回滚时不得删除产物文件: " + p);
        }
        assertTrue(Files.notExists(dir.resolve("history")), "回滚时不得落盘归档快照");
        assertEquals(TaskStatus.DONE, task.getStatus());
        assertTrue(task.getRegenFlags() == null, "回滚时不得写入 regen_flags");
    }

    @Test
    void summaryRegenRunsTemplateUpdateAndMapErrorCleanupInsideBounds() throws Exception {
        Path cuesFile = dir.resolve("cues.json");
        Files.writeString(cuesFile, "old-cues");
        artifactRows.put(TaskArtifact.CUES, artifact(TaskArtifact.CUES, cuesFile));
        Path summaryFile = dir.resolve("summary.md");
        Files.writeString(summaryFile, "old-summary");
        originalFiles.add(summaryFile);
        artifactRows.put(TaskArtifact.SUMMARY, artifact(TaskArtifact.SUMMARY, summaryFile));
        Path mapError = dir.resolve(ArtifactMetaSupport.MAP_ERROR_FILE);
        Files.writeString(mapError, "{\"message\":\"boom\"}");
        VideoTask task = task();
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        when(providerService.active(anyLong(), any())).thenReturn(Mockito.mock(com.vid2note.user.UserProvider.class));
        when(templateService.resolveTemplateId(USER, 5L)).thenReturn(5L);
        stubWritesInsideTx();

        TaskVO vo = service.regen(USER, TASK_ID, List.of("summary"), 5L, false);

        assertEquals(TaskStatus.PENDING, vo.status());
        assertEquals(1L, tx.begun);
        assertEquals(1, tx.committed);
        // 模板更新与入队更新都在同一事务内
        ArgumentCaptor<LambdaUpdateWrapper<VideoTask>> upd = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper, Mockito.times(2)).update(isNull(), upd.capture());
        assertTrue(upd.getAllValues().stream().anyMatch(w -> w.getSqlSet().contains("template_id")),
                "模板更新应在事务内");
        assertTrue(upd.getAllValues().stream().anyMatch(w -> w.getSqlSet().contains("regen_flags")),
                "入队更新应在事务内");
        assertEquals(5L, task.getTemplateId());
        // 提交后：旧 summary 进历史快照、原文件与 map.error.json 被清理
        ArgumentCaptor<TaskArtifactHistory> hist = ArgumentCaptor.forClass(TaskArtifactHistory.class);
        verify(historyMapper).insert(hist.capture());
        assertTrue(Files.exists(Path.of(hist.getValue().getPath())));
        assertEquals("old-summary", Files.readString(Path.of(hist.getValue().getPath())));
        assertFalse(Files.exists(summaryFile));
        assertFalse(Files.exists(mapError));
    }

    @Test
    void preReadsAndConditionalStateUpdateRunInSameTransaction() throws Exception {
        transcriptArtifacts();
        VideoTask task = task();
        doAnswer(inv -> {
            assertTrue(tx.active, "任务归属/状态读取必须在事务回调内");
            return task;
        }).when(taskMapper).selectById(TASK_ID);
        doAnswer(inv -> {
            assertTrue(tx.active, "产物列表读取必须在事务回调内");
            return new ArrayList<>(artifactRows.values());
        }).when(artifactMapper).selectList(any());
        when(providerService.active(anyLong(), any())).thenAnswer(inv -> {
            assertTrue(tx.active, "LLM 配置读取必须在事务回调内");
            return null;
        });
        stubWritesInsideTx();

        service.regen(USER, TASK_ID, List.of("transcript"), null, false);

        assertEquals(1, tx.begun);
        assertEquals(1, tx.committed);
        assertFalse(tx.active);
        ArgumentCaptor<LambdaUpdateWrapper<VideoTask>> upd = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper).update(isNull(), upd.capture());
        String where = upd.getValue().getSqlSegment();
        assertTrue(where.contains("status") && where.contains("NOT IN"), "入队 UPDATE 应带非处理中/非已删条件: " + where);
    }

    @Test
    void enqueueConditionalUpdateFailureRollsBackAllWrites() throws Exception {
        transcriptArtifacts();
        VideoTask task = task();
        when(taskMapper.selectById(TASK_ID)).thenReturn(task);
        stubWritesInsideTx();
        // 模拟并发：读取时还是 DONE，入队前已被其他重构/调度器改为处理中 → 条件 UPDATE 影响 0 行
        doAnswer(inv -> {
            assertTrue(tx.active);
            LambdaUpdateWrapper<VideoTask> w = inv.getArgument(1);
            return w.getSqlSet().contains("regen_flags") ? 0 : 1;
        }).when(taskMapper).update(isNull(), any());

        BizException ex = assertThrows(BizException.class,
                () -> service.regen(USER, TASK_ID, List.of("transcript"), null, true));

        assertTrue(ex.getMessage().contains("正在处理中"), ex.getMessage());
        assertFalse(tx.active);
        assertEquals(1, tx.begun);
        assertEquals(0, tx.committed);
        assertEquals(1, tx.rolledBack);
        assertEquals(TaskStatus.DONE, task.getStatus());
        assertTrue(task.getRegenFlags() == null, "并发冲突回滚时不得写入 regen_flags");
        for (Path p : originalFiles) {
            assertTrue(Files.exists(p), "并发冲突回滚时不得删除产物文件: " + p);
        }
    }
}
