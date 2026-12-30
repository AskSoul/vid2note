package com.vid2note.follow;

import com.vid2note.common.util.Platforms;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.TaskService;
import com.vid2note.task.TaskVoAssembler;
import com.vid2note.task.VideoTaskMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 订阅事务边界（2026-12-28）：yt-dlp / HTTP 探测必须在事务回调外，数据库写入在事务回调内。
 * 用 FollowTestTx 记录事务回调是否激活，在 mock 应答里断言。
 */
class FollowTxBoundaryTest {

    private static final long UID = 1L;
    private static final long SUB = 35L;

    private static CreatorSubscription creatorSub(String platform, String uid) {
        CreatorSubscription s = new CreatorSubscription();
        s.setId(SUB);
        s.setUserId(UID);
        s.setPlatform(platform);
        s.setCreatorUid(uid);
        s.setEnabled(1);
        s.setBaselineDone(1);
        return s;
    }

    private static FollowService followService(CreatorSubscriptionMapper subMapper, SubscriptionVideoMapper videoMapper,
                                               CreatorListProbe listProbe, FollowPlatformSupport platformSupport,
                                               BilibiliClient bilibiliClient, FollowTestTx tx) {
        return new FollowService(subMapper, videoMapper, listProbe, platformSupport,
                Mockito.mock(TaskService.class), bilibiliClient, Mockito.mock(YtDlpClient.class),
                Mockito.mock(FollowTaskService.class), tx);
    }

    private static CollectionFollowService collectionService(CollectionSubscriptionMapper subMapper,
                                                             CollectionVideoMapper videoMapper,
                                                             CollectionListProbe probe,
                                                             FollowTaskService followTaskService,
                                                             FollowTestTx tx) {
        return new CollectionFollowService(subMapper, videoMapper, probe, Mockito.mock(TaskService.class),
                followTaskService, Mockito.mock(VideoTaskMapper.class), Mockito.mock(TaskVoAssembler.class), tx);
    }

    @Test
    void addSubRunsBaselineProbeOutsideTransactionAndWritesInside() {
        FollowTestTx tx = new FollowTestTx();
        CreatorSubscriptionMapper subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        SubscriptionVideoMapper videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        CreatorListProbe listProbe = Mockito.mock(CreatorListProbe.class);
        FollowPlatformSupport platformSupport = Mockito.mock(FollowPlatformSupport.class);
        FollowService service = followService(subMapper, videoMapper, listProbe, platformSupport,
                Mockito.mock(BilibiliClient.class), tx);

        when(subMapper.countExisting(UID, Platforms.YOUTUBE, "uc1")).thenReturn(0);
        doAnswer(inv -> {
            assertTrue(tx.active, "订阅写入必须在事务回调内");
            ((CreatorSubscription) inv.getArgument(0)).setId(10L);
            return 1;
        }).when(subMapper).insert(any(CreatorSubscription.class));
        when(listProbe.listRecent(eq(Platforms.YOUTUBE), eq("uc1"), anyInt(), any(), any())).thenAnswer(inv -> {
            assertFalse(tx.active, "基线列表探测必须在事务回调外");
            return List.of(new CreatorListProbe.ListItem("v1", "https://y/v1", "标题"));
        });
        when(videoMapper.listKnownVideoIds(10L)).thenReturn(List.of());
        doAnswer(inv -> {
            assertTrue(tx.active, "基线条目写入必须在事务回调内");
            return 1;
        }).when(videoMapper).insertIgnore(anyLong(), anyString(), anyString(), anyString(), any(), any(), any(), anyString());
        doAnswer(inv -> {
            assertTrue(tx.active, "基线状态更新必须在事务回调内");
            return 1;
        }).when(subMapper).updateById(any(CreatorSubscription.class));

        FollowDtos.SubVO vo = service.addSub(UID, new FollowDtos.AddReq(
                Platforms.YOUTUBE, "uc1", "作者", "https://a.png", null, 0));

        assertEquals(10L, vo.id.longValue());
        ArgumentCaptor<CreatorSubscription> cap = ArgumentCaptor.forClass(CreatorSubscription.class);
        verify(subMapper).insert(cap.capture());
        assertEquals(1, cap.getValue().getBaselineDone());
        assertFalse(tx.active);
        assertEquals(tx.begun, tx.committed, "所有事务都应提交");
        assertTrue(tx.begun >= 2, "订阅写入与基线写入应分别在事务内");
    }

    @Test
    void backfillRunsPlatformProbesOutsideTransactionAndBatchWritesInside() {
        FollowTestTx tx = new FollowTestTx();
        CreatorSubscriptionMapper subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        SubscriptionVideoMapper videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        CreatorListProbe listProbe = Mockito.mock(CreatorListProbe.class);
        FollowPlatformSupport platformSupport = Mockito.mock(FollowPlatformSupport.class);
        BilibiliClient bilibiliClient = Mockito.mock(BilibiliClient.class);
        FollowService service = followService(subMapper, videoMapper, listProbe, platformSupport,
                bilibiliClient, tx);
        CreatorSubscription sub = creatorSub(Platforms.BILIBILI, "mid1");
        when(subMapper.selectById(SUB)).thenReturn(sub);
        when(listProbe.listRecent(eq(Platforms.BILIBILI), eq("mid1"), anyInt(), any(), any())).thenAnswer(inv -> {
            assertFalse(tx.active, "yt-dlp 回填列表探测必须在事务回调外");
            return List.of(new CreatorListProbe.ListItem("BV1", "https://b/BV1", "标题"));
        });
        when(videoMapper.selectList(any())).thenReturn(List.of());
        doAnswer(inv -> {
            assertTrue(tx.active, "回填条目写入必须在事务回调内");
            return 1;
        }).when(videoMapper).insertIgnore(anyLong(), anyString(), anyString(), anyString(), any(), any(), any(), anyString());
        when(bilibiliClient.detailsByBvid(eq("BV1"), any())).thenAnswer(inv -> {
            assertFalse(tx.active, "B站详情 HTTP 探测必须在事务回调外");
            return new BilibiliClient.BiliMeta(1L, "BV1", 2L, "标题", 60.0, "cover", "UP", "mid1", 1700000000L, "");
        });
        when(videoMapper.updateDetails(anyLong(), anyString(), anyString(), anyString(), any(), any())).thenReturn(1);
        when(platformSupport.rawCookie(UID, Platforms.BILIBILI)).thenReturn("SESSDATA=x");

        FollowDtos.CheckResult r = service.backfillForUser(UID, SUB, 1);

        assertEquals(1, r.added().intValue());
        verify(bilibiliClient).detailsByBvid(eq("BV1"), eq("SESSDATA=x"));
        assertFalse(tx.active);
        assertEquals(tx.begun, tx.committed, "所有事务都应提交");
        assertEquals(2, tx.begun, "回填批量写入与 B站单条 updateDetails 各开一个事务（外部探测在事务外）");
    }

    @Test
    void baselineRunsProbeOutsideTransactionAndWritesInside() {
        FollowTestTx tx = new FollowTestTx();
        CreatorSubscriptionMapper subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        SubscriptionVideoMapper videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        CreatorListProbe listProbe = Mockito.mock(CreatorListProbe.class);
        FollowPlatformSupport platformSupport = Mockito.mock(FollowPlatformSupport.class);
        FollowService service = followService(subMapper, videoMapper, listProbe, platformSupport,
                Mockito.mock(BilibiliClient.class), tx);
        CreatorSubscription sub = creatorSub(Platforms.YOUTUBE, "uc35");
        when(listProbe.listRecent(eq(Platforms.YOUTUBE), eq("uc35"), anyInt(), any(), any())).thenAnswer(inv -> {
            assertFalse(tx.active, "基线列表探测必须在事务回调外");
            return List.of(new CreatorListProbe.ListItem("v1", "https://y/v1", "标题"));
        });
        when(videoMapper.listKnownVideoIds(SUB)).thenReturn(List.of());
        doAnswer(inv -> {
            assertTrue(tx.active, "基线写入必须在事务回调内");
            return 1;
        }).when(videoMapper).insertIgnore(anyLong(), anyString(), anyString(), anyString(), any(), any(), any(), anyString());
        doAnswer(inv -> {
            assertTrue(tx.active, "基线状态更新必须在事务回调内");
            return 1;
        }).when(subMapper).updateById(any(CreatorSubscription.class));

        service.baseline(sub, UID);

        assertEquals(1, sub.getBaselineDone());
        assertFalse(tx.active);
        assertEquals(1, tx.begun);
        assertEquals(1, tx.committed);
    }

    @Test
    void addCollectionRunsResolveAndFetchOutsideTransactionAndWritesInside() {
        FollowTestTx tx = new FollowTestTx();
        CollectionSubscriptionMapper subMapper = Mockito.mock(CollectionSubscriptionMapper.class);
        CollectionVideoMapper videoMapper = Mockito.mock(CollectionVideoMapper.class);
        CollectionListProbe probe = Mockito.mock(CollectionListProbe.class);
        FollowTaskService followTaskService = Mockito.mock(FollowTaskService.class);
        CollectionFollowService service = collectionService(subMapper, videoMapper, probe, followTaskService, tx);
        String url = "https://space.bilibili.com/123/lists/456?type=season";
        when(subMapper.countExisting(UID, Platforms.BILIBILI, "season", "456")).thenReturn(0);
        when(probe.resolve(Platforms.BILIBILI, "season", "456", "123", UID)).thenAnswer(inv -> {
            assertFalse(tx.active, "合集元信息解析必须在事务回调外");
            return new CollectionListProbe.Meta("合集名", "123", "UP", "https://c/a.jpg", 2);
        });
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt())).thenAnswer(inv -> {
            assertFalse(tx.active, "合集列表探测必须在事务回调外");
            return new CollectionListProbe.Snapshot(
                    new CollectionListProbe.Meta("合集名", "123", "UP", "https://c/a.jpg", 2),
                    List.of(entry("v1", 0), entry("v2", 1)));
        });
        doAnswer(inv -> {
            assertTrue(tx.active, "合集订阅写入必须在事务回调内");
            ((CollectionSubscription) inv.getArgument(0)).setId(10L);
            return 1;
        }).when(subMapper).insert(any(CollectionSubscription.class));
        doAnswer(inv -> {
            assertTrue(tx.active, "合集基线条目写入必须在事务回调内");
            return 1;
        }).when(videoMapper).insertIgnore(any(CollectionVideo.class));
        doAnswer(inv -> {
            assertTrue(tx.active, "合集基线状态更新必须在事务回调内");
            return 1;
        }).when(subMapper).updateById(any(CollectionSubscription.class));
        doAnswer(inv -> {
            assertTrue(tx.active, "合集回填提级必须在事务回调内");
            return 1;
        }).when(videoMapper).promoteToBacklogAt(eq(10L), anyString(), any());
        when(videoMapper.countUnreadNewBySub(anyLong())).thenReturn(0);
        when(videoMapper.countVisible(anyLong())).thenReturn(0);
        when(followTaskService.countCollectionGeneratedTasks(anyLong(), anyLong())).thenReturn(0);

        CollectionDtos.SubVO vo = service.addCollection(UID, new CollectionDtos.AddReq(url, null, null, null, 1));

        assertEquals(10L, vo.id.longValue());
        assertEquals(1, vo.baselineDone);
        verify(probe).resolve(Platforms.BILIBILI, "season", "456", "123", UID);
        verify(videoMapper).promoteToBacklogAt(eq(10L), eq("v2"), any());
        assertFalse(tx.active);
        assertEquals(tx.begun, tx.committed, "所有事务都应提交");
        assertTrue(tx.begun >= 3, "订阅写入、基线写入、回填提级应分别在事务内");
    }

    @Test
    void enrichBilibiliSingleUpdateRunsProbeOutsideAndWriteInsideTransaction() {
        FollowTestTx tx = new FollowTestTx();
        CreatorSubscriptionMapper subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        SubscriptionVideoMapper videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        CreatorListProbe listProbe = Mockito.mock(CreatorListProbe.class);
        FollowPlatformSupport platformSupport = Mockito.mock(FollowPlatformSupport.class);
        BilibiliClient bilibiliClient = Mockito.mock(BilibiliClient.class);
        FollowService service = followService(subMapper, videoMapper, listProbe, platformSupport,
                bilibiliClient, tx);
        CreatorSubscription sub = creatorSub(Platforms.BILIBILI, "mid1");
        when(subMapper.selectById(SUB)).thenReturn(sub);
        when(videoMapper.listMissingDetails(SUB, 5)).thenReturn(List.of("BV1"));
        when(platformSupport.rawCookie(UID, Platforms.BILIBILI)).thenReturn("SESSDATA=x");
        when(bilibiliClient.detailsByBvid(eq("BV1"), eq("SESSDATA=x"))).thenAnswer(inv -> {
            assertFalse(tx.active, "B站详情 HTTP 探测必须在事务回调外");
            return new BilibiliClient.BiliMeta(1L, "BV1", 2L, "标题", 60.0, "cover", "UP", "mid1", 1700000000L, "");
        });
        doAnswer(inv -> {
            assertTrue(tx.active, "单条 updateDetails 必须在事务回调内");
            return 1;
        }).when(videoMapper).updateDetails(anyLong(), anyString(), anyString(), anyString(), any(), any());

        int done = service.enrichMissing(UID, SUB, 5);

        assertEquals(1, done);
        assertFalse(tx.active);
        assertEquals(1, tx.begun);
        assertEquals(1, tx.committed);
    }

    @Test
    void collectionBackfillRunsProbeOutsideTransactionAndWritesInside() {
        FollowTestTx tx = new FollowTestTx();
        CollectionSubscriptionMapper subMapper = Mockito.mock(CollectionSubscriptionMapper.class);
        CollectionVideoMapper videoMapper = Mockito.mock(CollectionVideoMapper.class);
        CollectionListProbe probe = Mockito.mock(CollectionListProbe.class);
        FollowTaskService followTaskService = Mockito.mock(FollowTaskService.class);
        CollectionFollowService service = collectionService(subMapper, videoMapper, probe, followTaskService, tx);
        CollectionSubscription sub = new CollectionSubscription();
        sub.setId(SUB);
        sub.setUserId(UID);
        sub.setPlatform(Platforms.BILIBILI);
        sub.setCollectionType("season");
        sub.setCollectionId("456");
        sub.setOwnerUid("123");
        sub.setBaselineDone(1);
        when(subMapper.selectById(SUB)).thenReturn(sub);
        when(probe.fetch(anyString(), anyString(), anyString(), anyString(), anyLong(), anyInt())).thenAnswer(inv -> {
            assertFalse(tx.active, "合集回填探测必须在事务回调外");
            return new CollectionListProbe.Snapshot(
                    new CollectionListProbe.Meta("合集名", "123", "UP", "https://c/a.jpg", 2),
                    List.of(entry("v1", 0), entry("v2", 1)));
        });
        CollectionVideo existingV2 = new CollectionVideo();
        existingV2.setVideoId("v2");
        existingV2.setState(CollectionVideo.STATE_BASELINE);
        when(videoMapper.listAll(SUB)).thenReturn(List.of(existingV2));
        doAnswer(inv -> {
            assertTrue(tx.active, "合集回填补录必须在事务回调内");
            return 1;
        }).when(videoMapper).insertIgnore(any(CollectionVideo.class));
        doAnswer(inv -> {
            assertTrue(tx.active, "合集回填提级必须在事务回调内");
            return 1;
        }).when(videoMapper).promoteToBacklogAt(eq(SUB), eq("v2"), any());

        CollectionDtos.CheckResult r = service.backfillForUser(UID, SUB, 2);

        assertEquals(2, r.added());
        verify(videoMapper).promoteToBacklogAt(eq(SUB), eq("v2"), any());
        verify(videoMapper).insertIgnore(any(CollectionVideo.class));
        assertFalse(tx.active);
        assertEquals(1, tx.begun);
        assertEquals(1, tx.committed);
    }

    private static CollectionListProbe.Entry entry(String id, int idx) {
        return new CollectionListProbe.Entry(id, "标题" + id, 60.0, "https://c/" + id + ".jpg",
                1700000000L + idx, idx);
    }

    // ==================== YouTube 标题后台校正（2026-12-28 第 4' 轮） ====================

    /** 同步执行器：让后台标题校正就在调用线程跑完，便于断言事务边界 */
    private static final class DirectExecutor extends AbstractExecutorService {
        @Override
        public void execute(Runnable r) { r.run(); }

        @Override
        public void shutdown() { }

        @Override
        public List<Runnable> shutdownNow() { return List.of(); }

        @Override
        public boolean isShutdown() { return false; }

        @Override
        public boolean isTerminated() { return false; }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
    }

    private static FollowService titleFixService(FollowTestTx tx, CreatorSubscriptionMapper subMapper,
                                                 SubscriptionVideoMapper videoMapper, YtDlpClient ytDlp) {
        FollowService service = Mockito.spy(new FollowService(subMapper, videoMapper,
                Mockito.mock(CreatorListProbe.class), Mockito.mock(FollowPlatformSupport.class),
                Mockito.mock(TaskService.class), Mockito.mock(BilibiliClient.class), ytDlp,
                Mockito.mock(FollowTaskService.class), tx));
        ReflectionTestUtils.setField(service, "ytdlpProxy", "http://proxy:1");
        ReflectionTestUtils.setField(service, "titleFixWorker", new DirectExecutor());
        return service;
    }

    private static SubscriptionVideo pendingTitleRow(long id, String videoId) {
        SubscriptionVideo v = new SubscriptionVideo();
        v.setId(id);
        v.setSubscriptionId(SUB);
        v.setVideoId(videoId);
        v.setTitle("list title");
        v.setState(SubscriptionVideo.STATE_NEW);
        v.setTitleVerified(0);
        return v;
    }

    /** 让 listInbox 触发一轮后台校正，且批次只取给定的一条 */
    private static void stubTitleFixTrigger(SubscriptionVideoMapper videoMapper, SubscriptionVideo row) {
        java.util.ArrayDeque<List<SubscriptionVideo>> queue = new java.util.ArrayDeque<>();
        queue.add(List.of(row));
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt())).thenAnswer(inv -> {
            int limit = inv.getArgument(1);
            if (limit == 1) return List.of(row);
            List<SubscriptionVideo> next = queue.poll();
            return next == null ? List.of() : next;
        });
        when(videoMapper.listForInbox(eq(UID), anyInt(), anyInt(), eq(false), eq(false))).thenReturn(List.of());
        when(videoMapper.countSkippedOlderThan(eq(UID), anyInt(), eq(false))).thenReturn(0L);
    }

    @Test
    void youtubeTitleOembedWriteRunsInTransactionProbeOutside() {
        FollowTestTx tx = new FollowTestTx();
        CreatorSubscriptionMapper subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        SubscriptionVideoMapper videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        YtDlpClient ytDlp = Mockito.mock(YtDlpClient.class);
        FollowService service = titleFixService(tx, subMapper, videoMapper, ytDlp);
        CreatorSubscription sub = creatorSub(Platforms.YOUTUBE, "uc35");
        when(subMapper.selectById(SUB)).thenReturn(sub);
        stubTitleFixTrigger(videoMapper, pendingTitleRow(1L, "vid1"));
        Mockito.doAnswer(inv -> {
            assertFalse(tx.active, "oEmbed HTTP 探测必须在事务回调外");
            return new FollowService.OembedMeta("原始标题", "https://t/1.jpg");
        }).when(service).oembedYoutube("vid1");
        doAnswer(inv -> {
            assertTrue(tx.active, "标题写库必须在事务回调内");
            return 1;
        }).when(videoMapper).applyVerifiedTitle(eq(SUB), eq("vid1"), eq("原始标题"), eq("https://t/1.jpg"), isNull(), isNull());

        service.listInbox(UID, 10);

        verify(videoMapper).applyVerifiedTitle(eq(SUB), eq("vid1"), eq("原始标题"), eq("https://t/1.jpg"), isNull(), isNull());
        verify(ytDlp, Mockito.never()).probe(anyString(), any(), any(), anyString());
        assertFalse(tx.active);
        assertEquals(1, tx.begun);
        assertEquals(1, tx.committed);
    }

    @Test
    void youtubeTitleYtDlpFallbackWriteRunsInTransactionProbeOutside() {
        FollowTestTx tx = new FollowTestTx();
        CreatorSubscriptionMapper subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        SubscriptionVideoMapper videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        YtDlpClient ytDlp = Mockito.mock(YtDlpClient.class);
        FollowService service = titleFixService(tx, subMapper, videoMapper, ytDlp);
        when(subMapper.selectById(SUB)).thenReturn(creatorSub(Platforms.YOUTUBE, "uc35"));
        stubTitleFixTrigger(videoMapper, pendingTitleRow(2L, "vid2"));
        Mockito.doAnswer(inv -> {
            assertFalse(tx.active, "oEmbed HTTP 探测必须在事务回调外");
            return null;
        }).when(service).oembedYoutube("vid2");
        when(ytDlp.probe(eq("https://www.youtube.com/watch?v=vid2"), isNull(), isNull(), eq("http://proxy:1")))
                .thenAnswer(inv -> {
                    assertFalse(tx.active, "yt-dlp 视频页探测必须在事务回调外");
                    return new YtDlpClient.ProbeResult("ytdlp 标题", 520.0, "https://i/c.jpg", "Youtube",
                            null, null, null, 1765000123L, "20261209", null);
                });
        doAnswer(inv -> {
            assertTrue(tx.active, "标题写库必须在事务回调内");
            return 1;
        }).when(videoMapper).applyVerifiedTitle(eq(SUB), eq("vid2"), eq("ytdlp 标题"), eq("https://i/c.jpg"), any(), any());

        service.listInbox(UID, 10);

        verify(videoMapper).applyVerifiedTitle(eq(SUB), eq("vid2"), eq("ytdlp 标题"), eq("https://i/c.jpg"), any(), any());
        verify(videoMapper, Mockito.never()).markTitleTried(anyLong(), anyString());
        assertFalse(tx.active);
        assertEquals(1, tx.begun);
        assertEquals(1, tx.committed);
    }

    @Test
    void youtubeTitleFailureMarksTriedInsideTransactionProbeOutside() {
        FollowTestTx tx = new FollowTestTx();
        CreatorSubscriptionMapper subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        SubscriptionVideoMapper videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        YtDlpClient ytDlp = Mockito.mock(YtDlpClient.class);
        FollowService service = titleFixService(tx, subMapper, videoMapper, ytDlp);
        when(subMapper.selectById(SUB)).thenReturn(creatorSub(Platforms.YOUTUBE, "uc35"));
        stubTitleFixTrigger(videoMapper, pendingTitleRow(3L, "vid3"));
        Mockito.doAnswer(inv -> {
            assertFalse(tx.active, "oEmbed HTTP 探测必须在事务回调外");
            return null;
        }).when(service).oembedYoutube("vid3");
        when(ytDlp.probe(eq("https://www.youtube.com/watch?v=vid3"), isNull(), isNull(), eq("http://proxy:1")))
                .thenAnswer(inv -> {
                    assertFalse(tx.active, "yt-dlp 视频页探测必须在事务回调外");
                    return null;
                });
        doAnswer(inv -> {
            assertTrue(tx.active, "记录尝试时间必须在事务回调内");
            return 1;
        }).when(videoMapper).markTitleTried(SUB, "vid3");

        service.listInbox(UID, 10);

        verify(videoMapper).markTitleTried(SUB, "vid3");
        verify(videoMapper, Mockito.never()).applyVerifiedTitle(anyLong(), anyString(), anyString(), any(), any(), any());
        assertFalse(tx.active);
        assertEquals(1, tx.begun);
        assertEquals(1, tx.committed);
    }
}
