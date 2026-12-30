package com.vid2note.follow;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.TaskService;
import com.vid2note.user.UserSettingMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 订阅条目已查看/新视频状态切换与批量已读单测（不连库）。 */
class FollowViewedTest {

    private static boolean mybatisInit;
    private CreatorSubscriptionMapper subMapper;
    private SubscriptionVideoMapper videoMapper;
    private FollowService service;

    private static synchronized void initMybatis() {
        if (mybatisInit) return;
        MybatisConfiguration cfg = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, CreatorSubscription.class);
        TableInfoHelper.initTableInfo(assistant, SubscriptionVideo.class);
        mybatisInit = true;
    }

    @BeforeEach
    void setUp() {
        initMybatis();
        subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        FollowPlatformSupport platformSupport = new FollowPlatformSupport(
                Mockito.mock(UserSettingMapper.class), Mockito.mock(SecretCrypto.class));
        service = new FollowService(subMapper, videoMapper, Mockito.mock(CreatorListProbe.class),
                platformSupport, Mockito.mock(TaskService.class), Mockito.mock(BilibiliClient.class),
                Mockito.mock(YtDlpClient.class), Mockito.mock(FollowTaskService.class), new FollowTestTx());
        ReflectionTestUtils.setField(service, "ytdlpProxy", "");
    }

    private SubscriptionVideo video(long id, String state) {
        SubscriptionVideo v = new SubscriptionVideo();
        v.setId(id);
        v.setSubscriptionId(51L);
        v.setState(state);
        when(videoMapper.selectById(id)).thenReturn(v);
        CreatorSubscription s = new CreatorSubscription();
        s.setId(51L);
        s.setUserId(1L);
        when(subMapper.selectById(51L)).thenReturn(s);
        return v;
    }

    @Test
    void viewedOnlyAllowedOnNewAndIdempotent() {
        video(60L, SubscriptionVideo.STATE_NEW);
        service.setVideoState(1L, 60L, "viewed");
        verify(videoMapper).markViewed(eq(60L), any(LocalDateTime.class));
        verify(videoMapper, never()).markState(60L, SubscriptionVideo.STATE_NEW);

        for (String state : List.of(SubscriptionVideo.STATE_SKIPPED, SubscriptionVideo.STATE_QUEUED,
                SubscriptionVideo.STATE_BACKLOG)) {
            clearInvocations(videoMapper);
            video(61L, state);
            BizException e = assertThrows(BizException.class, () -> service.setVideoState(1L, 61L, "viewed"));
            assertTrue(e.getMessage().contains("只有新视频可设为已查看"), e.getMessage());
            verify(videoMapper, never()).markViewed(eq(61L), any());
        }
    }

    @Test
    void newRestoresOnlyFromNewSkippedBacklogAndRejectsQueued() {
        for (String state : List.of(SubscriptionVideo.STATE_NEW, SubscriptionVideo.STATE_SKIPPED,
                SubscriptionVideo.STATE_BACKLOG)) {
            clearInvocations(videoMapper);
            video(60L, state);
            service.setVideoState(1L, 60L, "new");
            verify(videoMapper).markState(60L, SubscriptionVideo.STATE_NEW);
        }
        clearInvocations(videoMapper);
        video(61L, SubscriptionVideo.STATE_QUEUED);
        BizException e = assertThrows(BizException.class, () -> service.setVideoState(1L, 61L, "new"));
        assertEquals("不支持的状态", e.getMessage());
        verify(videoMapper, never()).markState(eq(61L), any());
    }

    @Test
    void skippedAllowedExceptQueuedAndInvalidStateRejected() {
        video(60L, SubscriptionVideo.STATE_NEW);
        service.setVideoState(1L, 60L, "skipped");
        verify(videoMapper).markState(60L, SubscriptionVideo.STATE_SKIPPED);

        video(61L, SubscriptionVideo.STATE_QUEUED);
        BizException queued = assertThrows(BizException.class, () -> service.setVideoState(1L, 61L, "skipped"));
        assertEquals("不支持的状态", queued.getMessage());

        video(62L, SubscriptionVideo.STATE_NEW);
        BizException bad = assertThrows(BizException.class, () -> service.setVideoState(1L, 62L, "bad"));
        assertTrue(bad.getMessage().contains("不支持的状态：bad"), bad.getMessage());
    }

    @Test
    void markInboxViewedHandlesAllIdsEmptyAndOwnershipPassThrough() {
        LocalDateTime now = LocalDateTime.now();
        when(videoMapper.markViewedForUser(eq(1L), isNull(), any(LocalDateTime.class))).thenReturn(3);

        assertEquals(3, service.markInboxViewed(1L, null, true));
        verify(videoMapper).markViewedForUser(eq(1L), isNull(), any(LocalDateTime.class));

        when(videoMapper.markViewedForUser(eq(1L), eq(List.of(7L, 8L)), any(LocalDateTime.class))).thenReturn(2);
        assertEquals(2, service.markInboxViewed(1L, List.of(7L, 8L), false));
        verify(videoMapper).markViewedForUser(eq(1L), eq(List.of(7L, 8L)), any(LocalDateTime.class));

        assertEquals(0, service.markInboxViewed(1L, List.of(), false));
        assertEquals(0, service.markInboxViewed(1L, null, false));
    }
}
