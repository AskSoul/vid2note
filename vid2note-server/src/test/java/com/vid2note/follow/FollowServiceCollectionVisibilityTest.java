package com.vid2note.follow;

import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.TaskService;
import com.vid2note.user.UserSettingMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 「订阅页显示合集里的视频」开关：未读数/收件箱过滤参数透传（不连库）。 */
class FollowServiceCollectionVisibilityTest {

    private static final long UID = 1L;
    private static final long SUB = 11L;

    private CreatorSubscriptionMapper subMapper;
    private SubscriptionVideoMapper videoMapper;
    private FollowTaskService followTaskService;
    private FollowService service;

    private static final class DirectExecutor extends AbstractExecutorService {
        @Override public void execute(Runnable command) { command.run(); }
        @Override public void shutdown() { }
        @Override public List<Runnable> shutdownNow() { return List.of(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
    }

    @BeforeEach
    void setUp() {
        subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        followTaskService = Mockito.mock(FollowTaskService.class);
        FollowService svc = new FollowService(subMapper, videoMapper, Mockito.mock(CreatorListProbe.class),
                new FollowPlatformSupport(Mockito.mock(UserSettingMapper.class), Mockito.mock(SecretCrypto.class)),
                Mockito.mock(TaskService.class), Mockito.mock(BilibiliClient.class), Mockito.mock(YtDlpClient.class),
                followTaskService, new FollowTestTx());
        ReflectionTestUtils.setField(svc, "titleFixWorker", new DirectExecutor());
        ReflectionTestUtils.setField(svc, "ytdlpProxy", "");
        service = svc;
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt())).thenReturn(List.of());
        when(videoMapper.listForInbox(eq(UID), anyInt(), anyInt(), eq(false), anyBoolean())).thenReturn(List.of());
        when(videoMapper.countSkippedOlderThan(eq(UID), anyInt(), anyBoolean())).thenReturn(0L);
    }

    @Test
    void inbox默认排除合集视频_开启后透传include() {
        service.listInbox(UID, 50);
        verify(videoMapper).listForInbox(eq(UID), eq(50), eq(30), eq(false), eq(false));
        verify(videoMapper).countSkippedOlderThan(eq(UID), eq(30), eq(false));

        service.listInbox(UID, 50, true);
        verify(videoMapper).listForInbox(eq(UID), eq(50), eq(30), eq(false), eq(true));
        verify(videoMapper).countSkippedOlderThan(eq(UID), eq(30), eq(true));
    }

    @Test
    void 订阅列表默认按合集去重重算未读数_开启后保留原计数() {
        CreatorSubscription sub = new CreatorSubscription();
        sub.setId(SUB);
        sub.setUserId(UID);
        sub.setPlatform("bilibili");
        sub.setCreatorUid("u1");
        sub.setCreatorName("UP");
        sub.setAvatar("https://i/a.jpg");
        when(subMapper.listByUser(UID)).thenReturn(List.of(sub));
        when(videoMapper.countNewForSub(SUB, false)).thenReturn(2);
        when(videoMapper.countNewForSub(SUB, true)).thenReturn(5);
        when(followTaskService.countChannelGeneratedTasks(UID, SUB)).thenReturn(3);

        FollowDtos.SubVO filtered = service.listSubsWithVisibility(UID, false).get(0);
        assertEquals(2, filtered.newCount(), "默认排除合集视频后的未读数");
        assertEquals(3, filtered.generatedTaskCount(), "取消订阅弹窗展示的可操作任务数");
        verify(videoMapper, org.mockito.Mockito.times(1)).countNewForSub(SUB, false);

        FollowDtos.SubVO all = service.listSubsWithVisibility(UID, true).get(0);
        assertEquals(5, all.newCount(), "开启显示合集视频时保持原未读数");
        assertEquals(3, all.generatedTaskCount());
    }

    @Test
    void 顶栏角标默认排除合集视频_开启后原样统计() {
        when(subMapper.countNewByUser(UID, false)).thenReturn(3);
        when(subMapper.countNewByUser(UID, true)).thenReturn(7);
        assertEquals(3, service.newCount(UID));
        assertEquals(7, service.newCount(UID, true));
    }
}
