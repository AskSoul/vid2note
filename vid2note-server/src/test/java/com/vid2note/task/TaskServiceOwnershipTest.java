package com.vid2note.task;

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
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** TaskService 核心单测：归属校验 / 归档排序 / 重试校验 / 链接边界（纯 Mockito，不连库）。 */
class TaskServiceOwnershipTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");

    private VideoTaskMapper taskMapper;
    private TaskGroupMapper groupMapper;
    private ThreadPoolTaskExecutor cleanupExecutor;
    private TaskService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        MybatisTestSupport.init();
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        groupMapper = Mockito.mock(TaskGroupMapper.class);
        cleanupExecutor = Mockito.mock(ThreadPoolTaskExecutor.class);
        ObjectProvider<PipelineExecutor> executorProvider = Mockito.mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<CreatorSubscriptionMapper> subProvider = Mockito.mock(ObjectProvider.class);
        when(executorProvider.getIfAvailable()).thenReturn(null);
        when(subProvider.getIfAvailable()).thenReturn(null);
        TaskArtifactMapper artifactMapper = Mockito.mock(TaskArtifactMapper.class);
        TaskArtifactHistoryMapper historyMapper = Mockito.mock(TaskArtifactHistoryMapper.class);
        FileStorageService storage = Mockito.mock(FileStorageService.class);
        ObjectMapper om = new ObjectMapper();
        TaskSseEmitter sse = Mockito.mock(TaskSseEmitter.class);
        AppProperties props = Mockito.mock(AppProperties.class);
        ProviderService providerService = Mockito.mock(ProviderService.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        SignedUrlService signedUrlService = Mockito.mock(SignedUrlService.class);
        YtDlpClient ytDlpClient = Mockito.mock(YtDlpClient.class);
        DouyinClient douyinClient = Mockito.mock(DouyinClient.class);
        BilibiliClient bilibiliClient = Mockito.mock(BilibiliClient.class);
        WechatFinderClient wechatFinderClient = Mockito.mock(WechatFinderClient.class);
        SummaryTemplateService templateService = Mockito.mock(SummaryTemplateService.class);
        TaskMetadataService metadataService = Mockito.mock(TaskMetadataService.class);
        TaskStatusService statusService = new TaskStatusService(taskMapper, artifactMapper, sse, props, executorProvider, providerService);
        TaskHistoryService historyService = new TaskHistoryService(taskMapper, artifactMapper, historyMapper, storage, om, executorProvider, cleanupExecutor);
        TaskBoardSupport boardSupport = new TaskBoardSupport(taskMapper, groupMapper);
        TaskVoAssembler voMapper = new TaskVoAssembler(signedUrlService);
        TaskCreationService creationService = new TaskCreationService(taskMapper, storage, templateService,
                settingsService, ytDlpClient, douyinClient, bilibiliClient, wechatFinderClient,
                props, boardSupport, voMapper, statusService, metadataService);
        service = new TaskService(
                taskMapper, artifactMapper, historyMapper,
                settingsService, storage,
                signedUrlService, sse,
                ytDlpClient, douyinClient,
                bilibiliClient, wechatFinderClient,
                groupMapper, templateService,
                om, props, providerService,
                Mockito.mock(SentIdxRemapper.class), Mockito.mock(LearnSentFavMapper.class),
                Mockito.mock(LearnSentNoteMapper.class), executorProvider, cleanupExecutor,
                Mockito.mock(PlatformContentService.class), Mockito.mock(LevelService.class),
                Mockito.mock(FfmpegClient.class), subProvider,
                metadataService, statusService, historyService,
                Mockito.mock(TaskContentService.class), Mockito.mock(TaskTranslationService.class),
                creationService, boardSupport, voMapper,
                Mockito.mock(PlatformTransactionManager.class));
    }

    private static VideoTask task(long id, long userId, String status) {
        VideoTask t = new VideoTask();
        t.setId(id);
        t.setUserId(userId);
        t.setStatus(status);
        t.setTitle("t");
        t.setTaskType(VideoTask.TYPE_LINK);
        t.setPlatform("bilibili");
        t.setCreatedAt(LocalDateTime.now());
        t.setUpdatedAt(LocalDateTime.now());
        return t;
    }

    @Test
    void mustOwnedRejectsMissingDeletedAndForeignTask() {
        when(taskMapper.selectById(10L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.mustOwned(USER, 10L));
        assertTrue(missing.getMessage().contains("任务不存在"));

        when(taskMapper.selectById(11L)).thenReturn(task(11L, 1L, TaskStatus.DELETED));
        BizException deleted = assertThrows(BizException.class, () -> service.mustOwned(USER, 11L));
        assertTrue(deleted.getMessage().contains("任务不存在"));

        when(taskMapper.selectById(12L)).thenReturn(task(12L, 2L, TaskStatus.DONE));
        BizException foreign = assertThrows(BizException.class, () -> service.mustOwned(USER, 12L));
        assertTrue(foreign.getMessage().contains("无权访问"));

        VideoTask own = task(13L, 1L, TaskStatus.DONE);
        when(taskMapper.selectById(13L)).thenReturn(own);
        assertEquals(13L, service.mustOwned(USER, 13L).getId());
        assertEquals(13L, service.getOwned(USER, 13L).id());
    }

    @Test
    void setArchivedMovesTaskToLayerTailAndHeadWithOwnership() {
        VideoTask t = task(10L, 1L, TaskStatus.DONE);
        t.setGroupId(null);
        t.setBoardOrder(5);
        when(taskMapper.selectById(10L)).thenReturn(t);
        VideoTask layerTask = task(99L, 1L, TaskStatus.DONE);
        layerTask.setBoardOrder(5);
        TaskGroup layerGroup = new TaskGroup();
        layerGroup.setId(30L);
        layerGroup.setUserId(1L);
        layerGroup.setScope("workbench");
        layerGroup.setBoardOrder(9);
        when(taskMapper.selectList(any())).thenReturn(List.of(layerTask));
        when(groupMapper.selectList(any())).thenReturn(List.of(layerGroup));

        TaskVO archived = service.setArchived(USER, 10L, true);
        assertTrue(archived.archived());
        assertEquals(1, t.getArchived());
        assertEquals(10, t.getBoardOrder());
        verify(taskMapper).updateById(t);

        TaskGroup lowerGroup = new TaskGroup();
        lowerGroup.setId(31L);
        lowerGroup.setUserId(1L);
        lowerGroup.setScope("workbench");
        lowerGroup.setBoardOrder(2);
        when(groupMapper.selectList(any())).thenReturn(List.of(lowerGroup));
        t.setBoardOrder(5);
        TaskVO restored = service.setArchived(USER, 10L, false);
        assertEquals(false, restored.archived());
        assertEquals(0, t.getArchived());
        // 当前实现：归档=层内最大序号+1；取消归档=层内最大序号-1（按 max 极值减 1 落位）
        assertEquals(4, t.getBoardOrder());

        when(taskMapper.selectById(11L)).thenReturn(task(11L, 2L, TaskStatus.DONE));
        assertThrows(BizException.class, () -> service.setArchived(USER, 11L, true));
    }

    @Test
    void mustOwnedGroupChecksOwnerAndScope() {
        when(groupMapper.selectById(20L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.mustOwnedGroup(USER, 20L));

        TaskGroup foreign = new TaskGroup();
        foreign.setId(21L);
        foreign.setUserId(2L);
        foreign.setScope("workbench");
        when(groupMapper.selectById(21L)).thenReturn(foreign);
        BizException foreignEx = assertThrows(BizException.class, () -> service.mustOwnedGroup(USER, 21L));
        assertTrue(foreignEx.getMessage().contains("分组不存在"));

        TaskGroup own = new TaskGroup();
        own.setId(22L);
        own.setUserId(1L);
        own.setScope("workbench");
        when(groupMapper.selectById(22L)).thenReturn(own);
        BizException scopeEx = assertThrows(BizException.class, () -> service.mustOwnedGroup(USER, 22L, "notes"));
        assertTrue(scopeEx.getMessage().contains("分组不属于当前页面"));
        assertEquals(22L, service.mustOwnedGroup(USER, 22L, "workbench").getId());
    }

    @Test
    void retryRequiresFailedTaskAndResetsErrorFields() {
        VideoTask done = task(10L, 1L, TaskStatus.DONE);
        when(taskMapper.selectById(10L)).thenReturn(done);
        BizException ex = assertThrows(BizException.class, () -> service.retry(USER, 10L));
        assertTrue(ex.getMessage().contains("仅失败任务可重试"));

        VideoTask failed = task(11L, 1L, TaskStatus.FAILED);
        failed.setRetryCount(2);
        failed.setErrorMsg("boom");
        failed.setRegenFlags("{\"targets\":[\"transcript\"],\"forceAsr\":true}");
        when(taskMapper.selectById(11L)).thenReturn(failed);
        TaskVO vo = service.retry(USER, 11L);
        assertEquals(TaskStatus.PENDING, vo.status());
        assertEquals(3, failed.getRetryCount());
        assertNull(failed.getErrorMsg());
        assertEquals("{\"targets\":[\"transcript\"],\"forceAsr\":true}", failed.getRegenFlags());
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>> cap =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(taskMapper).update(isNull(), cap.capture());
        assertEquals(false, cap.getValue().getSqlSet().contains("regen_flags"), "重试不得清空 regen_flags");
    }

    @Test
    void updateProgressIgnoresDeletedOrMissingTask() {
        when(taskMapper.selectById(10L)).thenReturn(null);
        service.updateProgress(10L, TaskStatus.TRANSCRIBING, 10, "x");
        verify(taskMapper, never()).updateById(any(VideoTask.class));

        when(taskMapper.selectById(11L)).thenReturn(task(11L, 1L, TaskStatus.DELETED));
        service.updateProgress(11L, TaskStatus.TRANSCRIBING, 10, "x");
        verify(taskMapper, never()).updateById(any(VideoTask.class));
    }

    @Test
    void deleteRejectsForeignTaskBeforeAnyCleanup() {
        when(taskMapper.selectById(10L)).thenReturn(task(10L, 2L, TaskStatus.DONE));
        assertThrows(BizException.class, () -> service.delete(USER, 10L));
        verify(taskMapper, never()).updateById(any(VideoTask.class));
        verify(cleanupExecutor, never()).execute(any(Runnable.class));
    }

    @Test
    void createLinkTaskRejectsInvalidAndDrmUrlsBeforeInsert() {
        BizException invalid = assertThrows(BizException.class,
                () -> service.createLinkTask(USER, "not a url", null, null));
        assertTrue(invalid.getMessage().contains("未在输入中找到有效链接"));

        BizException drm = assertThrows(BizException.class,
                () -> service.createLinkTask(USER, "https://www.iqiyi.com/v_abc.html", null, null));
        assertTrue(drm.getMessage().contains("DRM"));
        verify(taskMapper, never()).insert(any(VideoTask.class));
        assertNotNull(USER);
    }
}
