package com.vid2note.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.file.FileStorageService;
import com.vid2note.learn.SentIdxRemapper;
import com.vid2note.pipeline.PipelineExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** TaskContentService 总结自动保存相关单测：版本冲突、历史快照开关、导图同步。 */
class TaskContentServiceTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");

    @TempDir
    Path tmp;

    private VideoTaskMapper taskMapper;
    private FileStorageService storage;
    private PlatformContentService platformContentService;
    private ObjectProvider<PipelineExecutor> executorProvider;
    private TaskStatusService statusService;
    private TaskHistoryService historyService;
    private TaskContentService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        MybatisTestSupport.init();
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        storage = Mockito.mock(FileStorageService.class);
        platformContentService = Mockito.mock(PlatformContentService.class);
        executorProvider = Mockito.mock(ObjectProvider.class);
        statusService = Mockito.mock(TaskStatusService.class);
        historyService = Mockito.mock(TaskHistoryService.class);
        when(executorProvider.getIfAvailable()).thenReturn(null);
        service = new TaskContentService(
                taskMapper, storage, new ObjectMapper(), platformContentService,
                Mockito.mock(SentIdxRemapper.class), executorProvider, statusService, historyService,
                Mockito.mock(TaskTranslationService.class));
        VideoTask task = new VideoTask();
        task.setId(10L);
        task.setUserId(1L);
        task.setStatus(TaskStatus.DONE);
        task.setTitle("测试任务");
        when(taskMapper.selectById(10L)).thenReturn(task);
        when(storage.taskDir(1L, 10L)).thenReturn(tmp);
    }

    private Path oldSummary(String content) throws Exception {
        Path file = tmp.resolve("summary.md");
        Files.writeString(file, content);
        when(statusService.artifactPathOf(10L, TaskArtifact.SUMMARY)).thenReturn(file.toString());
        when(statusService.artifactPathOf(10L, TaskArtifact.MAP)).thenReturn(null);
        return file;
    }

    @Test
    void autoSaveSkipsHistorySnapshotWhenSnapshotFalseAndDoesNotSyncMap() throws Exception {
        Path summary = oldSummary("旧总结");
        var out = service.saveSummary(USER, 10L, "## 新总结\n\n内容", false, ContentRevision.of("旧总结"));

        assertEquals(ContentRevision.of("## 新总结\n\n内容"), out.revision());
        // 2026-12-28 三产物解耦：保存总结不再自动重建导图（无导图 → mapTree null / mapStale false）
        assertEquals(null, out.mapTree());
        assertTrue(!out.mapStale());
        assertEquals("## 新总结\n\n内容", Files.readString(summary));
        assertTrue(!Files.exists(tmp.resolve("map.json")));
        verify(historyService, never()).archiveHistory(anyLong(), anyString(), anyString(), any(Path.class));
        verify(statusService, never()).addArtifact(anyLong(), anyString(), anyString());
        // 过期指纹：保存总结时写入 summary.meta.json
        assertTrue(Files.exists(tmp.resolve(ArtifactMetaSupport.SUMMARY_META_FILE)));
    }

    @Test
    void saveSummaryKeepsExistingMapAndDoesNotMarkStale() throws Exception {
        Path summary = oldSummary("旧总结");
        Path map = tmp.resolve("map.json");
        Files.writeString(map, "{\"content\":\"旧图\",\"children\":[]}");
        when(statusService.artifactPathOf(10L, TaskArtifact.MAP)).thenReturn(map.toString());

        var out = service.saveSummary(USER, 10L, "## 新总结\n\n内容", false, ContentRevision.of("旧总结"));

        // 旧导图保留不动（不重建）；#107 导图由文稿生成，编辑总结不再标 mapStale
        assertNotNull(out.mapTree());
        assertTrue(!out.mapStale());
        assertEquals("{\"content\":\"旧图\",\"children\":[]}", Files.readString(map));
        assertEquals("## 新总结\n\n内容", Files.readString(summary));
    }

    @Test
    void snapshotTrueArchivesOldSummaryOnlyWhenRequested() throws Exception {
        oldSummary("旧总结");
        service.saveSummary(USER, 10L, "第一次", true, ContentRevision.of("旧总结"));
        verify(historyService, times(1)).archiveHistory(anyLong(), anyString(), anyString(), any(Path.class));

        service.saveSummary(USER, 10L, "第二次", false, ContentRevision.of("第一次"));
        verify(historyService, times(1)).archiveHistory(anyLong(), anyString(), anyString(), any(Path.class));
    }

    @Test
    void saveSummaryRejectsStaleRevisionAndBlank() throws Exception {
        Path summary = oldSummary("旧总结");
        BizException conflict = assertThrows(BizException.class,
                () -> service.saveSummary(USER, 10L, "新内容", false, "stale"));
        assertEquals(40901, conflict.getCode());
        assertEquals("旧总结", Files.readString(summary));
        verify(historyService, never()).archiveHistory(anyLong(), anyString(), anyString(), any(Path.class));

        BizException blank = assertThrows(BizException.class,
                () -> service.saveSummary(USER, 10L, "   ", false, ContentRevision.of("旧总结")));
        assertTrue(blank.getMessage().contains("不能为空"));
    }

    @Test
    void legacyManualSaveStillArchivesHistoryByDefault() throws Exception {
        oldSummary("旧总结");
        service.saveSummary(USER, 10L, "手动保存");
        verify(historyService, times(1)).archiveHistory(anyLong(), anyString(), anyString(), any(Path.class));
        assertEquals("手动保存", Files.readString(tmp.resolve("summary.md")));
    }

    @Test
    void saveSummaryUpdatesCuesRevAndKeepsRunInfo() throws Exception {
        oldSummary("旧总结");
        Path cues = tmp.resolve("cues.json");
        Files.writeString(cues, "cues-v1");
        ArtifactMetaSupport.writeSummaryMeta(tmp, cues.toString(), "chunked", "context_length");
        Files.writeString(cues, "cues-v2");
        when(statusService.artifactPathOf(10L, TaskArtifact.CUES)).thenReturn(cues.toString());

        service.saveSummary(USER, 10L, "## 新总结\n\n手动修改", false, ContentRevision.of("旧总结"));

        assertEquals(ContentRevision.of("cues-v2"), ArtifactMetaSupport.readSummarySourceRev(tmp));
        ArtifactMetaSupport.SummaryRunInfo info = ArtifactMetaSupport.readSummaryRunInfo(tmp);
        assertEquals("chunked", info.summaryMode());
        assertEquals("context_length", info.fallbackReason());
        assertEquals("## 新总结\n\n手动修改", Files.readString(tmp.resolve("summary.md")));
    }
}
