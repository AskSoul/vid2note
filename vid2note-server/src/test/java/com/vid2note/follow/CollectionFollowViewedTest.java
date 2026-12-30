package com.vid2note.follow;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.task.TaskService;
import com.vid2note.task.TaskVoAssembler;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 合集条目已查看/新视频状态切换、批量已读与未读计数单测（不连库）。 */
class CollectionFollowViewedTest {

    private static boolean mybatisInit;
    private static final long UID = 1L;

    private CollectionSubscriptionMapper subMapper;
    private CollectionVideoMapper videoMapper;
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
        FollowTaskService followTaskService = Mockito.mock(FollowTaskService.class);
        when(followTaskService.countCollectionGeneratedTasks(any(Long.class), any(Long.class))).thenReturn(0);
        service = new CollectionFollowService(subMapper, videoMapper, Mockito.mock(CollectionListProbe.class),
                Mockito.mock(TaskService.class), followTaskService, Mockito.mock(VideoTaskMapper.class),
                Mockito.mock(TaskVoAssembler.class), new FollowTestTx());
    }

    private CollectionSubscription sub(long id, long userId) {
        CollectionSubscription s = new CollectionSubscription();
        s.setId(id);
        s.setUserId(userId);
        s.setPlatform(Platforms.BILIBILI);
        s.setCollectionType("season");
        s.setCollectionId("cid");
        s.setCollectionName("合集");
        s.setEnabled(1);
        s.setBaselineDone(1);
        when(subMapper.selectById(id)).thenReturn(s);
        return s;
    }

    private CollectionVideo entry(long id, long subId, String state) {
        CollectionVideo v = new CollectionVideo();
        v.setId(id);
        v.setCollectionSubscriptionId(subId);
        v.setVideoId("v" + id);
        v.setState(state);
        when(videoMapper.selectById(id)).thenReturn(v);
        return v;
    }

    @Test
    void setVideoStateViewedNewSkippedBranches() {
        entry(60L, 51L, CollectionVideo.STATE_NEW);
        sub(51L, UID);
        service.setVideoState(UID, 60L, "viewed");
        verify(videoMapper).markViewed(eq(60L), any(LocalDateTime.class));

        entry(61L, 51L, CollectionVideo.STATE_QUEUED);
        BizException viewedQueued = assertThrows(BizException.class, () -> service.setVideoState(UID, 61L, "viewed"));
        assertTrue(viewedQueued.getMessage().contains("只有新视频可设为已查看"));

        BizException newQueued = assertThrows(BizException.class, () -> service.setVideoState(UID, 61L, "new"));
        assertEquals("不支持的状态", newQueued.getMessage());
        BizException skipQueued = assertThrows(BizException.class, () -> service.setVideoState(UID, 61L, "skipped"));
        assertEquals("不支持的状态", skipQueued.getMessage());

        entry(62L, 51L, CollectionVideo.STATE_BACKLOG);
        service.setVideoState(UID, 62L, "new");
        verify(videoMapper).markState(62L, CollectionVideo.STATE_NEW);

        entry(63L, 51L, CollectionVideo.STATE_SKIPPED);
        service.setVideoState(UID, 63L, "new");
        verify(videoMapper).markState(63L, CollectionVideo.STATE_NEW);

        entry(64L, 51L, CollectionVideo.STATE_NEW);
        service.setVideoState(UID, 64L, "skipped");
        verify(videoMapper).markState(64L, CollectionVideo.STATE_SKIPPED);

        BizException bad = assertThrows(BizException.class, () -> service.setVideoState(UID, 64L, "bad"));
        assertTrue(bad.getMessage().contains("不支持的状态：bad"));
    }

    @Test
    void markCollectionViewedValidatesOwnershipAndFilters() {
        sub(51L, UID);
        when(videoMapper.markViewedForUser(eq(UID), eq(51L), isNull(), any(LocalDateTime.class))).thenReturn(1);
        assertEquals(1, service.markCollectionViewed(UID, 51L, null, true));
        verify(videoMapper).markViewedForUser(eq(UID), eq(51L), isNull(), any(LocalDateTime.class));

        when(videoMapper.markViewedForUser(eq(UID), eq(51L), eq(List.of(1L, 2L)), any(LocalDateTime.class)))
                .thenReturn(2);
        assertEquals(2, service.markCollectionViewed(UID, 51L, List.of(1L, 2L), false));
        verify(videoMapper).markViewedForUser(eq(UID), eq(51L), eq(List.of(1L, 2L)), any(LocalDateTime.class));

        assertEquals(0, service.markCollectionViewed(UID, 51L, List.of(), false));
        assertEquals(0, service.markCollectionViewed(UID, 51L, null, false));

        sub(52L, 2L);
        BizException foreign = assertThrows(BizException.class, () -> service.markCollectionViewed(UID, 52L, null, true));
        assertTrue(foreign.getMessage().contains("合集订阅不存在"));
    }

    @Test
    void markAllCollectionsViewedHandlesAllAndIds() {
        when(videoMapper.markViewedForUser(eq(UID), isNull(), isNull(), any(LocalDateTime.class))).thenReturn(5);
        assertEquals(5, service.markAllCollectionsViewed(UID, null, true));
        verify(videoMapper).markViewedForUser(eq(UID), isNull(), isNull(), any(LocalDateTime.class));

        when(videoMapper.markViewedForUser(eq(UID), isNull(), eq(List.of(9L)), any(LocalDateTime.class))).thenReturn(1);
        assertEquals(1, service.markAllCollectionsViewed(UID, List.of(9L), false));
        assertEquals(0, service.markAllCollectionsViewed(UID, List.of(), false));
    }

    @Test
    void subCountAndEntryViewedAtUseUnreadAndDTOFields() {
        CollectionSubscription s = sub(55L, UID);
        when(videoMapper.countUnreadNewBySub(55L)).thenReturn(4);
        when(videoMapper.countByState(55L, CollectionVideo.STATE_NEW)).thenReturn(9);
        when(videoMapper.countVisible(55L)).thenReturn(7);
        CollectionDtos.SubVO vo = service.getSub(UID, 55L);
        assertEquals(4, vo.newCount);
        verify(videoMapper, never()).countByState(55L, CollectionVideo.STATE_NEW);

        CollectionVideo v = entry(70L, 55L, CollectionVideo.STATE_NEW);
        LocalDateTime at = LocalDateTime.of(2026, 12, 27, 10, 0);
        v.setViewedAt(at);
        when(videoMapper.listVisible(55L, 10)).thenReturn(List.of(v));
        List<CollectionDtos.EntryVO> rows = service.listEntries(UID, 55L, 10);
        assertEquals(at, rows.get(0).viewedAt);
    }
}
