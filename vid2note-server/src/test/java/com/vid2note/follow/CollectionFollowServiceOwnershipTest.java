package com.vid2note.follow;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.task.TaskService;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import com.vid2note.task.dto.TaskVO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 合集订阅归属/增删改/生成任务去重单测（不连库、不联网）。 */
class CollectionFollowServiceOwnershipTest {

    private static boolean mybatisInit;
    private static final long UID = 1L;

    private CollectionSubscriptionMapper subMapper;
    private CollectionVideoMapper videoMapper;
    private CollectionListProbe probe;
    private TaskService taskService;
    private FollowTaskService followTaskService;
    private VideoTaskMapper taskMapper;
    private com.vid2note.task.TaskVoAssembler voMapper;
    private CollectionFollowService service;

    private static synchronized void initMybatis() {
        if (mybatisInit) return;
        MybatisConfiguration cfg = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, CollectionSubscription.class);
        TableInfoHelper.initTableInfo(assistant, CollectionVideo.class);
        TableInfoHelper.initTableInfo(assistant, VideoTask.class);
        mybatisInit = true;
    }

    @BeforeEach
    void setUp() {
        initMybatis();
        subMapper = Mockito.mock(CollectionSubscriptionMapper.class);
        videoMapper = Mockito.mock(CollectionVideoMapper.class);
        probe = Mockito.mock(CollectionListProbe.class);
        taskService = Mockito.mock(TaskService.class);
        followTaskService = Mockito.mock(FollowTaskService.class);
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        voMapper = Mockito.mock(com.vid2note.task.TaskVoAssembler.class);
        service = new CollectionFollowService(subMapper, videoMapper, probe, taskService,
                followTaskService, taskMapper, voMapper, new FollowTestTx());
        when(videoMapper.countByState(anyLong(), anyString())).thenReturn(0);
        when(videoMapper.countUnreadNewBySub(anyLong())).thenReturn(0);
        when(videoMapper.countVisible(anyLong())).thenReturn(0);
        when(followTaskService.countCollectionGeneratedTasks(anyLong(), anyLong())).thenReturn(0);
    }

    private static CollectionSubscription sub(long id, long userId) {
        CollectionSubscription s = new CollectionSubscription();
        s.setId(id);
        s.setUserId(userId);
        s.setPlatform(Platforms.BILIBILI);
        s.setCollectionType("season");
        s.setCollectionId("cid");
        s.setCollectionName("合集");
        s.setEnabled(1);
        s.setBaselineDone(1);
        return s;
    }

    private static CollectionVideo entry(long id, long subId, String videoId, String state) {
        CollectionVideo v = new CollectionVideo();
        v.setId(id);
        v.setCollectionSubscriptionId(subId);
        v.setVideoId(videoId);
        v.setVideoUrl("https://www.bilibili.com/video/" + videoId);
        v.setState(state);
        return v;
    }

    private static CollectionListProbe.Entry item(String id, int idx) {
        return new CollectionListProbe.Entry(id, "标题" + id, 60.0, "https://c/" + id + ".jpg",
                1700000000L + idx, idx);
    }

    @Test
    void resolveParsesUrlAndReturnsProbeMeta() {
        when(probe.resolve(Platforms.BILIBILI, "season", "456", "123", UID))
                .thenReturn(new CollectionListProbe.Meta("合集名", "123", "UP", "https://c/a.jpg", 8));
        CollectionDtos.ResolveVO vo = service.resolve(UID,
                "https://space.bilibili.com/123/lists/456?type=season");
        assertEquals("bilibili", vo.platform);
        assertEquals("456", vo.collectionId);
        assertEquals("123", vo.ownerUid);
        assertEquals("合集名", vo.collectionName);
        assertEquals("UP", vo.ownerName);
        assertEquals("https://c/a.jpg", vo.cover);
        assertEquals(8, vo.total);
        assertEquals("https://space.bilibili.com/123/lists/456?type=season", vo.sourceUrl);
    }

    @Test
    void foreignSubAndEntryRejected() {
        when(subMapper.selectById(50L)).thenReturn(null);
        assertTrue(assertThrows(BizException.class, () -> service.getSub(UID, 50L)).getMessage().contains("合集订阅不存在"));

        when(subMapper.selectById(51L)).thenReturn(sub(51L, 2L));
        assertThrows(BizException.class, () -> service.setEnabled(UID, 51L, false));
        assertThrows(BizException.class, () -> service.listEntries(UID, 51L, 10));
        verify(subMapper, never()).updateById(any(CollectionSubscription.class));
        verify(videoMapper, never()).delete(any());

        when(videoMapper.selectById(60L)).thenReturn(entry(60L, 51L, "BV1aaaaaaaaa", CollectionVideo.STATE_NEW));
        BizException ex = assertThrows(BizException.class, () -> service.setVideoState(UID, 60L, "skipped"));
        assertTrue(ex.getMessage().contains("无权操作该条目"));
        verify(videoMapper, never()).markState(anyLong(), any());
    }

    @Test
    void setEnabledUpdatesOwnedSubscription() {
        CollectionSubscription own = sub(52L, UID);
        when(subMapper.selectById(52L)).thenReturn(own);
        when(videoMapper.countUnreadNewBySub(52L)).thenReturn(3);
        when(videoMapper.countVisible(52L)).thenReturn(7);
        CollectionDtos.SubVO vo = service.setEnabled(UID, 52L, false);
        assertEquals(0, vo.enabled);
        assertEquals(3, vo.newCount);
        assertEquals(7, vo.entryCount);
        verify(subMapper).updateById(own);
    }

    @Test
    void removeSubDeletesEntriesAndSubscription() {
        CollectionSubscription own = sub(53L, UID);
        when(subMapper.selectById(53L)).thenReturn(own);
        LoginUser user = new LoginUser(UID, "a@b.c", "USER");
        service.removeSub(user, 53L, "move", "new");
        verify(followTaskService).handleCollectionCancel(user, own, "move", "new");
        verify(videoMapper).delete(any());
        verify(subMapper).deleteById(53L);
    }

    @Test
    void addRejectsDuplicateAndBaselinesWithBackfill() {
        when(subMapper.countExisting(UID, Platforms.BILIBILI, "season", "456")).thenReturn(1);
        assertThrows(BizException.class, () -> service.addCollection(UID,
                new CollectionDtos.AddReq("https://space.bilibili.com/123/lists/456?type=season", "合集", "UP", "c", 0)));

        when(subMapper.countExisting(UID, Platforms.BILIBILI, "season", "456")).thenReturn(0);
        doAnswer(inv -> {
            ((CollectionSubscription) inv.getArgument(0)).setId(10L);
            return 1;
        }).when(subMapper).insert(any(CollectionSubscription.class));
        List<CollectionListProbe.Entry> entries = List.of(item("v1", 0), item("v2", 1), item("v3", 2));
        when(probe.fetch(Platforms.BILIBILI, "season", "456", "123", UID, CollectionListProbe.MAX_ENTRIES))
                .thenReturn(new CollectionListProbe.Snapshot(
                        new CollectionListProbe.Meta("合集名", "123", "UP", "https://c/a.jpg", 3), entries));
        when(videoMapper.insertIgnore(any(CollectionVideo.class))).thenReturn(1);
        when(videoMapper.promoteToBacklogAt(eq(10L), anyString(), any())).thenReturn(1);

        CollectionDtos.SubVO vo = service.addCollection(UID,
                new CollectionDtos.AddReq("https://space.bilibili.com/123/lists/456?type=season", "合集名", "UP", "https://c/a.jpg", 2));

        assertEquals(10L, vo.id);
        assertEquals(1, vo.baselineDone);
        assertTrue(vo.lastResult.contains("基线已建立（3 条）"), vo.lastResult);
        ArgumentCaptor<CollectionVideo> cap = ArgumentCaptor.forClass(CollectionVideo.class);
        verify(videoMapper, times(3)).insertIgnore(cap.capture());
        for (CollectionVideo row : cap.getAllValues()) {
            assertEquals(CollectionVideo.STATE_BASELINE, row.getState());
            assertEquals(10L, row.getCollectionSubscriptionId());
        }
        verify(videoMapper).promoteToBacklogAt(eq(10L), eq("v3"), any());
        verify(videoMapper).promoteToBacklogAt(eq(10L), eq("v2"), any());
        verify(videoMapper, never()).promoteToBacklogAt(eq(10L), eq("v1"), any());
    }

    @Test
    void addBaselineFailureStillKeepsSubscriptionWithErrorBackoff() {
        when(subMapper.countExisting(anyLong(), anyString(), anyString(), anyString())).thenReturn(0);
        doAnswer(inv -> {
            ((CollectionSubscription) inv.getArgument(0)).setId(11L);
            return 1;
        }).when(subMapper).insert(any(CollectionSubscription.class));
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt()))
                .thenThrow(new BizException("Cookie 失效"));
        CollectionDtos.SubVO vo = service.addCollection(UID,
                new CollectionDtos.AddReq("https://space.bilibili.com/123/lists/456?type=season", "合集", "UP", "c", 10));
        assertEquals(0, vo.baselineDone);
        assertTrue(vo.lastResult.contains("Cookie 失效"), vo.lastResult);
        assertNotNull(vo.backoffUntil);
    }

    @Test
    void setVideoStateValidatesOwnershipAndTargetState() {
        when(videoMapper.selectById(60L)).thenReturn(entry(60L, 51L, "BV1aaaaaaaaa", CollectionVideo.STATE_NEW));
        when(subMapper.selectById(51L)).thenReturn(sub(51L, UID));
        assertThrows(BizException.class, () -> service.setVideoState(UID, 60L, "queued"));
        verify(videoMapper, never()).markState(anyLong(), anyString());
        service.setVideoState(UID, 60L, CollectionVideo.STATE_SKIPPED);
        verify(videoMapper).markState(60L, CollectionVideo.STATE_SKIPPED);
    }

    @Test
    void skipAllNewMarksOnlyNewEntries() {
        when(subMapper.selectById(54L)).thenReturn(sub(54L, UID));
        List<CollectionVideo> list = new ArrayList<>();
        list.add(entry(61L, 54L, "v1", CollectionVideo.STATE_NEW));
        list.add(entry(62L, 54L, "v2", CollectionVideo.STATE_NEW));
        when(videoMapper.selectList(any())).thenReturn(list);
        int n = service.skipAllNew(UID, 54L);
        assertEquals(2, n);
        verify(videoMapper).markState(61L, CollectionVideo.STATE_SKIPPED);
        verify(videoMapper).markState(62L, CollectionVideo.STATE_SKIPPED);
    }

    @Test
    void createTaskIdempotentWhenQueuedTaskAlive() {
        CollectionVideo v = entry(70L, 51L, "BV1aaaaaaaaa", CollectionVideo.STATE_QUEUED);
        v.setTaskId(5L);
        when(videoMapper.selectById(70L)).thenReturn(v);
        when(subMapper.selectById(51L)).thenReturn(sub(51L, UID));
        when(taskService.isDeleted(5L)).thenReturn(false);
        long id = service.createTaskFromEntry(UID, new LoginUser(UID, "a@b.c", "USER"), 70L, null);
        assertEquals(5L, id);
        verify(taskService, never()).createLinkTask(any(), anyString(), any(), any(), any());
    }

    @Test
    void createTaskReusesExistingTaskWithSameNormalizedUrl() {
        CollectionVideo v = entry(71L, 51L, "BV1aaaaaaaaa", CollectionVideo.STATE_NEW);
        v.setVideoUrl("https://www.bilibili.com/video/BV1aaaaaaaaa?spm_id_from=333");
        when(videoMapper.selectById(71L)).thenReturn(v);
        when(subMapper.selectById(51L)).thenReturn(sub(51L, UID));
        LoginUser user = new LoginUser(UID, "a@b.c", "USER");
        when(followTaskService.createTaskFromFollow(user, Platforms.BILIBILI, v.getVideoUrl(), null,
                com.vid2note.task.VideoTask.ORIGIN_COLLECTION)).thenReturn(7L);

        long id = service.createTaskFromEntry(UID, user, 71L, null);

        assertEquals(7L, id);
        verify(videoMapper).markQueued(71L, 7L);
        verify(taskService, never()).createLinkTask(any(), anyString(), any(), any(), any());
    }

    @Test
    void createTaskCreatesNewLinkTaskWhenNoDuplicate() {
        CollectionVideo v = entry(72L, 51L, "BV1aaaaaaaaa", CollectionVideo.STATE_NEW);
        when(videoMapper.selectById(72L)).thenReturn(v);
        when(subMapper.selectById(51L)).thenReturn(sub(51L, UID));
        LoginUser user = new LoginUser(UID, "a@b.c", "USER");
        when(followTaskService.createTaskFromFollow(user, Platforms.BILIBILI, v.getVideoUrl(), -1L,
                com.vid2note.task.VideoTask.ORIGIN_COLLECTION)).thenReturn(88L);

        long id = service.createTaskFromEntry(UID, user, 72L, -1L);

        assertEquals(88L, id);
        verify(videoMapper).markQueued(72L, 88L);
    }

    @Test
    void listTasksReturnsOnlyOwnedAliveTasksInCreateTimeOrder() {
        when(subMapper.selectById(51L)).thenReturn(sub(51L, UID));
        CollectionVideo e1 = entry(80L, 51L, "v1", CollectionVideo.STATE_QUEUED);
        e1.setTaskId(10L);
        CollectionVideo e2 = entry(81L, 51L, "v2", CollectionVideo.STATE_QUEUED);
        e2.setTaskId(11L);
        CollectionVideo e3 = entry(82L, 51L, "v3", CollectionVideo.STATE_NEW);
        when(videoMapper.listAll(51L)).thenReturn(List.of(e1, e2, e3));
        VideoTask own = new VideoTask();
        own.setId(10L);
        own.setUserId(UID);
        own.setStatus(TaskStatus.DONE);
        own.setCreatedAt(LocalDateTime.of(2026, 12, 26, 10, 0));
        VideoTask foreign = new VideoTask();
        foreign.setId(11L);
        foreign.setUserId(2L);
        foreign.setStatus(TaskStatus.DONE);
        foreign.setCreatedAt(LocalDateTime.of(2026, 12, 26, 11, 0));
        VideoTask deleted = new VideoTask();
        deleted.setId(12L);
        deleted.setUserId(UID);
        deleted.setStatus(TaskStatus.DELETED);
        when(taskMapper.selectBatchIds(any())).thenReturn(List.of(foreign, deleted, own));
        com.vid2note.task.dto.TaskVO vo = Mockito.mock(com.vid2note.task.dto.TaskVO.class);
        when(voMapper.toVO(own)).thenReturn(vo);

        List<com.vid2note.task.dto.TaskVO> out = service.listTasks(UID, 51L);

        assertEquals(List.of(vo), out);
        verify(voMapper).toVO(own);
        verify(voMapper, never()).toVO(foreign);
        verify(voMapper, never()).toVO(deleted);
    }

    @Test
    void listTasksBreaksSameTimestampTiesByIdDesc() {
        when(subMapper.selectById(51L)).thenReturn(sub(51L, UID));
        CollectionVideo e1 = entry(83L, 51L, "v1", CollectionVideo.STATE_QUEUED);
        e1.setTaskId(10L);
        CollectionVideo e2 = entry(84L, 51L, "v2", CollectionVideo.STATE_QUEUED);
        e2.setTaskId(12L);
        when(videoMapper.listAll(51L)).thenReturn(List.of(e1, e2));
        LocalDateTime same = LocalDateTime.of(2026, 12, 26, 10, 0);
        VideoTask t10 = new VideoTask();
        t10.setId(10L);
        t10.setUserId(UID);
        t10.setStatus(TaskStatus.DONE);
        t10.setCreatedAt(same);
        VideoTask t12 = new VideoTask();
        t12.setId(12L);
        t12.setUserId(UID);
        t12.setStatus(TaskStatus.DONE);
        t12.setCreatedAt(same);
        when(taskMapper.selectBatchIds(any())).thenReturn(List.of(t10, t12));
        com.vid2note.task.dto.TaskVO vo10 = Mockito.mock(com.vid2note.task.dto.TaskVO.class);
        com.vid2note.task.dto.TaskVO vo12 = Mockito.mock(com.vid2note.task.dto.TaskVO.class);
        when(voMapper.toVO(t10)).thenReturn(vo10);
        when(voMapper.toVO(t12)).thenReturn(vo12);

        assertEquals(List.of(vo12, vo10), service.listTasks(UID, 51L), "同创建时间按 id 倒序，避免批量创建乱序");
    }

    @Test
    void dtoPublicFieldsSerializeWithExpectedNames() throws Exception {
        CollectionDtos.SubVO vo = new CollectionDtos.SubVO();
        vo.id = 1L;
        vo.collectionName = "合集";
        vo.newCount = 2;
        String json = new ObjectMapper().writeValueAsString(vo);
        assertTrue(json.contains("\"collectionName\":\"合集\""), json);
        assertTrue(json.contains("\"newCount\":2"), json);
    }
}
