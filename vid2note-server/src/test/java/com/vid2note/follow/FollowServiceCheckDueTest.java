package com.vid2note.follow;

import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.TaskService;
import com.vid2note.user.UserSettingMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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

/** 创作者订阅批量检查 force 语义单测（#106，全桩，不联网）。 */
class FollowServiceCheckDueTest {

    private static final long UID = 1L;

    private CreatorSubscriptionMapper subMapper;
    private SubscriptionVideoMapper videoMapper;
    private CreatorListProbe listProbe;
    private FollowService service;

    @BeforeEach
    void setUp() {
        subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        listProbe = Mockito.mock(CreatorListProbe.class);
        FollowPlatformSupport platformSupport = Mockito.mock(FollowPlatformSupport.class);
        service = new FollowService(subMapper, videoMapper, listProbe, platformSupport,
                Mockito.mock(TaskService.class), Mockito.mock(BilibiliClient.class),
                Mockito.mock(YtDlpClient.class), Mockito.mock(FollowTaskService.class), new FollowTestTx());
        ReflectionTestUtils.setField(service, "ytdlpProxy", "");
        when(videoMapper.listKnownVideoIds(anyLong())).thenReturn(List.of());
        when(videoMapper.listIncompleteVideoIds(anyLong())).thenReturn(List.of());
        when(videoMapper.listHandled(anyLong())).thenReturn(List.of());
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt())).thenReturn(List.of());
    }

    private CreatorSubscription sub(long id, String platform, String uid, String name) {
        CreatorSubscription s = new CreatorSubscription();
        s.setId(id);
        s.setUserId(UID);
        s.setPlatform(platform);
        s.setCreatorUid(uid);
        s.setCreatorName(name);
        s.setEnabled(1);
        s.setBaselineDone(1);
        when(subMapper.selectById(id)).thenReturn(s);
        return s;
    }

    @Test
    void forceSelectsAllEnabledAndClearsBackoff() {
        CreatorSubscription bili = sub(21L, Platforms.BILIBILI, "u1", "UP1");
        bili.setBackoffUntil(LocalDateTime.now().plusMinutes(20));
        bili.setLastCheckedAt(LocalDateTime.now().minusMinutes(1));
        CreatorSubscription yt = sub(22L, Platforms.YOUTUBE, "u2", "UP2");
        yt.setLastCheckedAt(LocalDateTime.now().minusMinutes(1));
        when(subMapper.listEnabledAll(UID)).thenReturn(List.of(bili, yt));
        when(listProbe.listRecent(anyString(), anyString(), anyInt(), any(), any())).thenReturn(List.of());

        FollowDtos.CheckDueResult r = service.checkDue(UID, true);

        assertEquals(2, r.checked());
        assertEquals(0, r.added());
        assertEquals(0, r.failed());
        assertEquals(2, r.results().size());
        assertTrue(r.results().stream().allMatch(v -> v.error() == null));
        verify(subMapper).listEnabledAll(UID);
        verify(subMapper, never()).listDue(anyLong(), anyInt(), anyInt());
        verify(listProbe, times(2)).listRecent(anyString(), anyString(), anyInt(), any(), any());
        assertNull(bili.getBackoffUntil());
        assertNull(yt.getBackoffUntil());
    }

    @Test
    void autoCheckKeepsDueQueryWithCooldownAndLimit() {
        CreatorSubscription bili = sub(21L, Platforms.BILIBILI, "u1", "UP1");
        when(subMapper.listDue(UID, 10, 10)).thenReturn(List.of(bili));
        when(listProbe.listRecent(anyString(), anyString(), anyInt(), any(), any())).thenReturn(List.of());

        FollowDtos.CheckDueResult r = service.checkDue(UID, false);

        assertEquals(1, r.checked());
        verify(subMapper).listDue(UID, 10, 10);
        verify(subMapper, never()).listEnabledAll(UID);
    }

    @Test
    @SuppressWarnings("unchecked")
    void forceSkipsInFlightSubscriptionAsSkipNotFailure() {
        CreatorSubscription bili = sub(21L, Platforms.BILIBILI, "u1", "UP1");
        CreatorSubscription yt = sub(22L, Platforms.YOUTUBE, "u2", "UP2");
        Set<Long> inFlight = (Set<Long>) ReflectionTestUtils.getField(service, "checkingInFlight");
        assertNotNull(inFlight);
        inFlight.add(21L);
        when(subMapper.listEnabledAll(UID)).thenReturn(List.of(bili, yt));
        when(listProbe.listRecent(anyString(), anyString(), anyInt(), any(), any())).thenReturn(List.of());

        FollowDtos.CheckDueResult r = service.checkDue(UID, true);

        assertEquals(2, r.checked());
        assertEquals(0, r.failed());
        FollowDtos.SubCheckVO skipped = r.results().stream()
                .filter(v -> v.subscriptionId().equals(21L)).findFirst().orElseThrow();
        assertNull(skipped.error());
        assertTrue(skipped.message().contains("skip"), skipped.message());
        verify(listProbe, times(1)).listRecent(eq(Platforms.YOUTUBE), eq("u2"), anyInt(), any(), any());
        verify(listProbe, never()).listRecent(eq(Platforms.BILIBILI), anyString(), anyInt(), any(), any());
    }

    @Test
    void forceFailureRecordsBackoffForAutoCheck() {
        CreatorSubscription bili = sub(21L, Platforms.BILIBILI, "u1", "UP1");
        when(subMapper.listEnabledAll(UID)).thenReturn(List.of(bili));
        when(listProbe.listRecent(anyString(), anyString(), anyInt(), any(), any()))
                .thenThrow(new BizException("风控拦截 412"));

        FollowDtos.CheckDueResult r = service.checkDue(UID, true);

        assertEquals(1, r.checked());
        assertEquals(1, r.failed());
        assertTrue(r.results().get(0).error().contains("风控拦截"));
        assertNotNull(bili.getBackoffUntil());
        assertTrue(bili.getBackoffUntil().isAfter(LocalDateTime.now()));
        assertTrue(bili.getLastResult().startsWith("error:"));
        verify(subMapper).updateById(bili);
    }
}