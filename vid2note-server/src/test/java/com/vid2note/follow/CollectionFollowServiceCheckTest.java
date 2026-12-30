package com.vid2note.follow;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.task.TaskService;
import com.vid2note.task.VideoTaskMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 合集检查/回填/批量检查单测（全桩，不联网）。 */
class CollectionFollowServiceCheckTest {

    private static boolean mybatisInit;
    private static final long UID = 1L;
    private static final long SUB = 40L;

    private CollectionSubscriptionMapper subMapper;
    private CollectionVideoMapper videoMapper;
    private CollectionListProbe probe;
    private CollectionFollowService service;
    private CollectionSubscription sub;

    private static synchronized void initMybatis() {
        if (mybatisInit) return;
        MybatisConfiguration cfg = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, CollectionSubscription.class);
        TableInfoHelper.initTableInfo(assistant, CollectionVideo.class);
        TableInfoHelper.initTableInfo(assistant, com.vid2note.task.VideoTask.class);
        mybatisInit = true;
    }

    @BeforeEach
    void setUp() {
        initMybatis();
        subMapper = Mockito.mock(CollectionSubscriptionMapper.class);
        videoMapper = Mockito.mock(CollectionVideoMapper.class);
        probe = Mockito.mock(CollectionListProbe.class);
        service = new CollectionFollowService(subMapper, videoMapper, probe,
                Mockito.mock(TaskService.class), Mockito.mock(FollowTaskService.class),
                Mockito.mock(VideoTaskMapper.class), Mockito.mock(com.vid2note.task.TaskVoAssembler.class),
                new FollowTestTx());
        sub = new CollectionSubscription();
        sub.setId(SUB);
        sub.setUserId(UID);
        sub.setPlatform(Platforms.BILIBILI);
        sub.setCollectionType("season");
        sub.setCollectionId("cid");
        sub.setOwnerUid("mid");
        sub.setCollectionName("合集");
        sub.setEnabled(1);
        sub.setBaselineDone(1);
        when(subMapper.selectById(SUB)).thenReturn(sub);
        when(videoMapper.countByState(anyLong(), anyString())).thenReturn(0);
        when(videoMapper.countVisible(anyLong())).thenReturn(0);
    }

    private static CollectionListProbe.Entry item(String id, int idx) {
        return new CollectionListProbe.Entry(id, "标题" + id, 60.0, "https://c/" + id + ".jpg",
                1700000000L + idx, idx);
    }

    private static CollectionListProbe.Snapshot snap(CollectionListProbe.Entry... entries) {
        return new CollectionListProbe.Snapshot(
                new CollectionListProbe.Meta("合集", "mid", "UP", "https://c/a.jpg", entries.length),
                List.of(entries));
    }

    @Test
    void initialCheckBuildsBaselineInsteadOfNewEntries() {
        sub.setBaselineDone(0);
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt()))
                .thenReturn(snap(item("v1", 0), item("v2", 1)));
        CollectionDtos.CheckResult r = service.checkOne(UID, SUB);
        assertEquals(0, r.added());
        assertEquals(2, r.scanned());
        assertTrue(r.message().contains("基线已建立（2 条）"), r.message());
        assertEquals(1, sub.getBaselineDone());
        ArgumentCaptor<CollectionVideo> cap = ArgumentCaptor.forClass(CollectionVideo.class);
        verify(videoMapper, times(2)).insertIgnore(cap.capture());
        for (CollectionVideo row : cap.getAllValues()) {
            assertEquals(CollectionVideo.STATE_BASELINE, row.getState());
        }
        verify(videoMapper, never()).listKnownVideoIds(anyLong());
    }

    @Test
    void incrementalCheckInsertsOnlyUnknownAsNewAndUpdatesResult() {
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt()))
                .thenReturn(snap(item("v1", 0), item("v2", 1), item("v3", 2)));
        when(videoMapper.listKnownVideoIds(SUB)).thenReturn(List.of("v1", "v2"));
        when(videoMapper.insertIgnore(any(CollectionVideo.class))).thenReturn(1);
        CollectionDtos.CheckResult r = service.checkOne(UID, SUB);
        assertEquals(1, r.added());
        assertEquals(3, r.scanned());
        assertTrue(r.message().contains("发现 1 个新视频"), r.message());
        assertEquals("ok: 发现 1 个新视频", sub.getLastResult());
        assertNotNull(sub.getLastCheckedAt());
        ArgumentCaptor<CollectionVideo> cap = ArgumentCaptor.forClass(CollectionVideo.class);
        verify(videoMapper).insertIgnore(cap.capture());
        assertEquals("v3", cap.getValue().getVideoId());
        assertEquals(CollectionVideo.STATE_NEW, cap.getValue().getState());
        assertEquals(2, cap.getValue().getEntryIndex());
    }

    @Test
    void checkFailureSetsBackoffAndRethrows() {
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt()))
                .thenThrow(new BizException("风控拦截"));
        BizException ex = assertThrows(BizException.class, () -> service.checkOne(UID, SUB));
        assertTrue(ex.getMessage().contains("风控拦截"));
        assertTrue(sub.getLastResult().startsWith("error: "));
        assertNotNull(sub.getBackoffUntil());
        assertTrue(sub.getBackoffUntil().isAfter(LocalDateTime.now()));
        verify(subMapper).updateById(sub);
    }

    @Test
    void cooldownDisabledAndForceBehaviors() {
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt()))
                .thenReturn(snap());
        sub.setLastCheckedAt(LocalDateTime.now().minusMinutes(1));
        BizException cold = assertThrows(BizException.class, () -> service.checkOne(UID, SUB));
        assertTrue(cold.getMessage().contains("刚刚检查过"));
        assertEquals(0, service.checkOne(UID, SUB, true).added());

        sub.setEnabled(0);
        BizException disabled = assertThrows(BizException.class, () -> service.checkOne(UID, SUB, true));
        assertTrue(disabled.getMessage().contains("已停用"));
    }

    @Test
    void backfillPromotesBaselineFromNewestAndSkipsVisible() {
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt()))
                .thenReturn(snap(item("v1", 0), item("v2", 1), item("v3", 2), item("v4", 3), item("v5", 4)));
        CollectionVideo v5 = row("v5", CollectionVideo.STATE_BASELINE);
        CollectionVideo v4 = row("v4", CollectionVideo.STATE_BACKLOG);
        CollectionVideo v3 = row("v3", CollectionVideo.STATE_BASELINE);
        when(videoMapper.listAll(SUB)).thenReturn(List.of(v3, v4, v5));
        when(videoMapper.promoteToBacklogAt(eq(SUB), anyString(), any())).thenReturn(1);

        CollectionDtos.CheckResult r = service.backfillForUser(UID, SUB, 2);

        assertEquals(2, r.added());
        assertTrue(r.message().contains("新增 2 条"), r.message());
        verify(videoMapper).promoteToBacklogAt(eq(SUB), eq("v5"), any());
        verify(videoMapper).promoteToBacklogAt(eq(SUB), eq("v3"), any());
        verify(videoMapper, never()).promoteToBacklogAt(eq(SUB), eq("v4"), any());
        verify(videoMapper, never()).insertIgnore(any(CollectionVideo.class));
    }

    @Test
    void backfillInsertsMissingEntriesAsBacklogNewestFirst() {
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt()))
                .thenReturn(snap(item("v1", 0), item("v2", 1), item("v3", 2)));
        when(videoMapper.listAll(SUB)).thenReturn(List.of());
        when(videoMapper.insertIgnore(any(CollectionVideo.class))).thenReturn(1);

        CollectionDtos.CheckResult r = service.backfillForUser(UID, SUB, 2);

        assertEquals(2, r.added());
        ArgumentCaptor<CollectionVideo> cap = ArgumentCaptor.forClass(CollectionVideo.class);
        verify(videoMapper, times(2)).insertIgnore(cap.capture());
        assertEquals("v3", cap.getAllValues().get(0).getVideoId());
        assertEquals("v2", cap.getAllValues().get(1).getVideoId());
        for (CollectionVideo row : cap.getAllValues()) {
            assertEquals(CollectionVideo.STATE_BACKLOG, row.getState());
        }
    }

    @Test
    void checkDueRunsBothPlatformsAndReportsResults() {
        CollectionSubscription yt = new CollectionSubscription();
        yt.setId(41L);
        yt.setUserId(UID);
        yt.setPlatform(Platforms.YOUTUBE);
        yt.setCollectionType("playlist");
        yt.setCollectionId("PLx");
        yt.setCollectionName("播放列表");
        yt.setEnabled(1);
        yt.setBaselineDone(1);
        when(subMapper.listDue(UID, 10, 10)).thenReturn(List.of(sub, yt));
        when(subMapper.selectById(41L)).thenReturn(yt);
        when(probe.fetch(anyString(), anyString(), anyString(), any(), anyLong(), anyInt())).thenReturn(snap());
        when(videoMapper.listKnownVideoIds(anyLong())).thenReturn(List.of());

        CollectionDtos.CheckDueResult r = service.checkDue(UID);

        assertEquals(2, r.checked());
        assertEquals(0, r.added());
        assertEquals(0, r.failed());
        assertEquals(2, r.results().size());
        assertTrue(r.results().stream().allMatch(v -> v.error() == null));
    }

    @Test
    void newCountDelegatesToMapper() {
        when(subMapper.countNewByUser(UID)).thenReturn(4);
        assertEquals(4, service.newCount(UID));
    }

    @Test
    @SuppressWarnings("unchecked")
    void checkDueForceUsesAllEnabledClearsBackoffAndSkipsInFlight() {
        CollectionSubscription yt = new CollectionSubscription();
        yt.setId(41L);
        yt.setUserId(UID);
        yt.setPlatform(Platforms.YOUTUBE);
        yt.setCollectionType("playlist");
        yt.setCollectionId("PLx");
        yt.setCollectionName("播放列表");
        yt.setEnabled(1);
        yt.setBaselineDone(1);
        sub.setBackoffUntil(LocalDateTime.now().plusMinutes(20));
        sub.setLastCheckedAt(LocalDateTime.now().minusMinutes(1));
        when(subMapper.listEnabledAll(UID)).thenReturn(List.of(sub, yt));
        when(subMapper.selectById(41L)).thenReturn(yt);
        Set<Long> inFlight = (Set<Long>) org.springframework.test.util.ReflectionTestUtils
                .getField(service, "checkingInFlight");
        assertNotNull(inFlight);
        inFlight.add(41L);
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt())).thenReturn(snap());
        when(videoMapper.listKnownVideoIds(anyLong())).thenReturn(List.of());

        CollectionDtos.CheckDueResult r = service.checkDue(UID, true);

        assertEquals(2, r.checked());
        assertEquals(0, r.failed());
        assertNull(sub.getBackoffUntil());
        CollectionDtos.SubCheckVO skipped = r.results().stream()
                .filter(v -> v.collectionSubscriptionId().equals(41L)).findFirst().orElseThrow();
        assertNull(skipped.error());
        assertTrue(skipped.message().contains("skip"), skipped.message());
        verify(subMapper).listEnabledAll(UID);
        verify(subMapper, never()).listDue(anyLong(), anyInt(), anyInt());
        verify(probe, times(1)).fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt());
    }

    @Test
    void checkDueForceFailureRecordsBackoff() {
        when(subMapper.listEnabledAll(UID)).thenReturn(List.of(sub));
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt()))
                .thenThrow(new BizException("Cookie 失效"));
        when(videoMapper.listKnownVideoIds(anyLong())).thenReturn(List.of());

        CollectionDtos.CheckDueResult r = service.checkDue(UID, true);

        assertEquals(1, r.checked());
        assertEquals(1, r.failed());
        assertTrue(r.results().get(0).error().contains("Cookie 失效"));
        assertNotNull(sub.getBackoffUntil());
        assertTrue(sub.getBackoffUntil().isAfter(LocalDateTime.now()));
        verify(subMapper).updateById(sub);
    }

    private static CollectionVideo row(String videoId, String state) {
        CollectionVideo v = new CollectionVideo();
        v.setId(1L);
        v.setCollectionSubscriptionId(SUB);
        v.setVideoId(videoId);
        v.setState(state);
        return v;
    }
}
