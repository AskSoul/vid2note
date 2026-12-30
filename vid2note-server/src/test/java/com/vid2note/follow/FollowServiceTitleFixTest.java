package com.vid2note.follow;

import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.TaskService;
import com.vid2note.user.UserSetting;
import com.vid2note.user.UserSettingMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #86（2026-12-13）：订阅动态 YouTube 条目的标题 / 封面 / 时长取不全。
 *  · 检查 / 回填时把列表自带的时长 / 封面 / 发布时间直接落库，不再写死 NULL；
 *  · 标题以视频页为准（频道列表给的可能是 UP 主另配的英文版、长标题被截到 100 字符），
 *    交给后台任务逐条换，检查请求里不同步访问视频页；
 *  · 没成功的隔一段时间自动重试，连续失败就停一轮；B站 路径不变。
 * 全部用桩，不联网、不连库。
 */
class FollowServiceTitleFixTest {

    private static final long UID = 1L;
    private static final long YT_SUB = 35L;
    private static final long BILI_SUB = 14L;

    private CreatorSubscriptionMapper subMapper;
    private SubscriptionVideoMapper videoMapper;
    private CreatorListProbe listProbe;
    private UserSettingMapper settingMapper;
    private SecretCrypto crypto;
    private TaskService taskService;
    private BilibiliClient bilibiliClient;
    private YtDlpClient ytDlpClient;
    private FollowService service;
    private HoldingExecutor titleFix;
    private CreatorSubscription yt;
    private CreatorSubscription bili;

    /** 可控执行器：任务只攒着不跑——用来断言「检查请求里不同步探测」，再由测试决定何时跑 */
    private static final class HoldingExecutor extends AbstractExecutorService {
        final List<Runnable> queued = new ArrayList<>();
        private boolean shutdown;

        @Override
        public void execute(Runnable r) { queued.add(r); }

        @Override
        public void shutdown() { shutdown = true; }

        @Override
        public List<Runnable> shutdownNow() { shutdown = true; return List.of(); }

        @Override
        public boolean isShutdown() { return shutdown; }

        @Override
        public boolean isTerminated() { return shutdown; }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) { return shutdown; }

        void runAll() {
            while (!queued.isEmpty()) queued.remove(0).run();
        }
    }

    @BeforeEach
    void setUp() {
        subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        listProbe = Mockito.mock(CreatorListProbe.class);
        settingMapper = Mockito.mock(UserSettingMapper.class);
        crypto = Mockito.mock(SecretCrypto.class);
        taskService = Mockito.mock(TaskService.class);
        bilibiliClient = Mockito.mock(BilibiliClient.class);
        ytDlpClient = Mockito.mock(YtDlpClient.class);
        FollowPlatformSupport platformSupport = new FollowPlatformSupport(settingMapper, crypto);
        platformSupport.setYtdlpProxyForTest("http://proxy:1");
        // spy：默认让 oEmbed 返回 null（单测不联网，走 yt-dlp 分支；yt-dlp 本身已被桩）。
        // 走 oEmbed 的用例单独 doReturn 覆盖。
        service = Mockito.spy(new FollowService(subMapper, videoMapper, listProbe, platformSupport,
                taskService, bilibiliClient, ytDlpClient, Mockito.mock(FollowTaskService.class), new FollowTestTx()));
        Mockito.doReturn(null).when(service).oembedYoutube(Mockito.anyString());
        ReflectionTestUtils.setField(service, "ytdlpProxy", "http://proxy:1");
        titleFix = new HoldingExecutor();
        ReflectionTestUtils.setField(service, "titleFixWorker", titleFix);

        yt = sub(YT_SUB, Platforms.YOUTUBE);
        bili = sub(BILI_SUB, Platforms.BILIBILI);
        when(subMapper.selectById(YT_SUB)).thenReturn(yt);
        when(subMapper.selectById(BILI_SUB)).thenReturn(bili);
        // 该用户没配 Cookie（YouTube 可不带；B站 用例里单独给）
        when(settingMapper.selectById(UID)).thenReturn(null);
        // 默认：没有待校正的条目
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt())).thenReturn(List.of());
    }

    private static CreatorSubscription sub(long id, String platform) {
        CreatorSubscription s = new CreatorSubscription();
        s.setId(id);
        s.setUserId(UID);
        s.setPlatform(platform);
        s.setCreatorUid("uc" + id);
        s.setEnabled(1);
        s.setBaselineDone(1);
        return s;
    }

    private static SubscriptionVideo row(long id, long subId, String videoId, String state) {
        SubscriptionVideo v = new SubscriptionVideo();
        v.setId(id);
        v.setSubscriptionId(subId);
        v.setVideoId(videoId);
        v.setTitle("list title " + videoId);
        v.setState(state);
        v.setTitleVerified(0);
        return v;
    }

    private static YtDlpClient.ProbeResult probeResult(String title) {
        return new YtDlpClient.ProbeResult(title, 520.0, "https://i.ytimg.com/vi/maxres.jpg",
                "Youtube", null, null, null, 1765000123L, "20261209", null);
    }

    /** 让一次检查成为「合法的可执行检查」：列表、已知集合、已处理集合都给桩 */
    private void stubCheck(long subId, List<CreatorListProbe.ListItem> items, List<String> known) {
        when(listProbe.listRecent(anyString(), anyString(), anyInt(), any(), any())).thenReturn(items);
        when(videoMapper.listKnownVideoIds(subId)).thenReturn(known);
        when(videoMapper.listIncompleteVideoIds(subId)).thenReturn(List.of());
        when(videoMapper.listHandled(subId)).thenReturn(List.of());
    }

    /** 后台任务取待校正条目的桩。后台任务分两步查：入队前预检查（limit=1，只判有没有）、
     *  任务里分批取（limit=6）。预检查永远回「第一条」，分批按给定顺序出队、出完给空。 */
    @SafeVarargs
    private void stubBatches(List<SubscriptionVideo>... batches) {
        java.util.ArrayDeque<List<SubscriptionVideo>> queue = new java.util.ArrayDeque<>(java.util.Arrays.asList(batches));
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt())).thenAnswer(inv -> {
            int limit = inv.getArgument(1);
            if (limit == 1) {
                for (List<SubscriptionVideo> b : batches) {
                    if (!b.isEmpty()) return List.of(b.get(0));
                }
                return List.of();
            }
            List<SubscriptionVideo> next = queue.poll();
            return next == null ? List.of() : next;
        });
    }

    // ==================== 检查路径 ====================

    @Test
    void 检查新发现的视频直接存列表自带的封面时长发布时间_且不同步访问视频页() {
        long epoch = 1765000000L;
        CreatorListProbe.ListItem fresh = new CreatorListProbe.ListItem("A", "https://www.youtube.com/watch?v=A",
                "English title from list", 520L, epoch, "https://i.ytimg.com/vi/A/hq.jpg");
        stubCheck(YT_SUB, List.of(fresh), List.of("B"));
        when(videoMapper.insertIgnore(eq(YT_SUB), eq("A"), anyString(), anyString(), any(), any(), any(), anyString()))
                .thenReturn(1);
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt()))
                .thenReturn(List.of(row(1613L, YT_SUB, "A", SubscriptionVideo.STATE_NEW)));

        FollowDtos.CheckResult r = service.checkOne(UID, YT_SUB);

        assertEquals(1, r.added().intValue(), "发现 1 个新视频");
        verify(videoMapper).insertIgnore(YT_SUB, "A", "https://www.youtube.com/watch?v=A", "English title from list",
                BigDecimal.valueOf(520L), "https://i.ytimg.com/vi/A/hq.jpg",
                LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch), ZoneId.systemDefault()),
                SubscriptionVideo.STATE_NEW);
        verify(ytDlpClient, never()).probe(anyString(), any(), any(), anyString());
        assertEquals(1, titleFix.queued.size(), "标题交给后台任务（这里只入队，没跑）");
    }

    @Test
    void 后台任务把标题换成视频页原始标题() {
        SubscriptionVideo a = row(1613L, YT_SUB, "A", SubscriptionVideo.STATE_NEW);
        stubBatches(List.of(a), List.of());
        when(ytDlpClient.probe(eq("https://www.youtube.com/watch?v=A"), isNull(), isNull(), eq("http://proxy:1")))
                .thenReturn(probeResult("2027 海外联盟营销怎么赚钱？从零开始，项目、流量、佣金一次讲清楚"));
        stubCheck(YT_SUB, List.of(), List.of());

        service.checkOne(UID, YT_SUB);
        assertEquals(1, titleFix.queued.size());
        titleFix.runAll();

        verify(ytDlpClient, times(1)).probe(eq("https://www.youtube.com/watch?v=A"), isNull(), isNull(), eq("http://proxy:1"));
        verify(videoMapper).applyVerifiedTitle(YT_SUB, "A",
                "2027 海外联盟营销怎么赚钱？从零开始，项目、流量、佣金一次讲清楚",
                "https://i.ytimg.com/vi/maxres.jpg", BigDecimal.valueOf(520.0),
                LocalDateTime.ofInstant(Instant.ofEpochSecond(1765000123L), ZoneId.systemDefault()));
        verify(videoMapper, never()).markTitleTried(anyLong(), anyString());
    }

    @Test
    void 视频页没给封面或时长时传空_不盖掉列表已有的值() {
        SubscriptionVideo a = row(1613L, YT_SUB, "A", SubscriptionVideo.STATE_NEW);
        stubBatches(List.of(a), List.of());
        when(ytDlpClient.probe(anyString(), isNull(), isNull(), anyString())).thenReturn(
                new YtDlpClient.ProbeResult("原始标题", 0.0, "", "Youtube", null, null, null, null, null, null));
        stubCheck(YT_SUB, List.of(), List.of());

        service.checkOne(UID, YT_SUB);
        titleFix.runAll();

        verify(videoMapper).applyVerifiedTitle(eq(YT_SUB), eq("A"), eq("原始标题"), isNull(), isNull(), isNull());
    }

    // ==================== 失败与重试 ====================

    @Test
    void 连续失败两条就停一轮_只记尝试时间_冷却期内再触发也不跑() {
        SubscriptionVideo a = row(1L, YT_SUB, "va", SubscriptionVideo.STATE_NEW);
        SubscriptionVideo b = row(2L, YT_SUB, "vb", SubscriptionVideo.STATE_BACKLOG);
        SubscriptionVideo c = row(3L, YT_SUB, "vc", SubscriptionVideo.STATE_BACKLOG);
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt())).thenReturn(List.of(a, b, c));
        when(ytDlpClient.probe(anyString(), isNull(), isNull(), anyString()))
                .thenThrow(new BizException("网络代理不可用"));
        stubCheck(YT_SUB, List.of(), List.of());

        service.checkOne(UID, YT_SUB);
        assertEquals(1, titleFix.queued.size());
        titleFix.runAll();

        verify(ytDlpClient, times(2)).probe(anyString(), isNull(), isNull(), anyString());
        verify(videoMapper).markTitleTried(YT_SUB, "va");
        verify(videoMapper).markTitleTried(YT_SUB, "vb");
        verify(videoMapper, never()).markTitleTried(YT_SUB, "vc");
        verify(videoMapper, never()).applyVerifiedTitle(anyLong(), anyString(), anyString(), any(), any(), any());

        // 冷却期内：再次检查会走到触发点，但不应再排任务
        service.checkOne(UID, YT_SUB, true);
        assertEquals(0, titleFix.queued.size(), "连续失败后的冷却期内不再触发");
        verify(ytDlpClient, times(2)).probe(anyString(), isNull(), isNull(), anyString());
    }

    @Test
    void 单条失败不打断_成功一条连续计数清零_分批把待校正的都处理完() {
        SubscriptionVideo a = row(1L, YT_SUB, "va", SubscriptionVideo.STATE_NEW);
        SubscriptionVideo b = row(2L, YT_SUB, "vb", SubscriptionVideo.STATE_BACKLOG);
        SubscriptionVideo c = row(3L, YT_SUB, "vc", SubscriptionVideo.STATE_BACKLOG);
        SubscriptionVideo d = row(4L, YT_SUB, "vd", SubscriptionVideo.STATE_SKIPPED);
        SubscriptionVideo e = row(5L, YT_SUB, "ve", SubscriptionVideo.STATE_SKIPPED);
        stubBatches(List.of(a, b, c), List.of(d, e), List.of());
        when(ytDlpClient.probe(eq("https://www.youtube.com/watch?v=va"), isNull(), isNull(), anyString()))
                .thenReturn(null);
        when(ytDlpClient.probe(eq("https://www.youtube.com/watch?v=vc"), isNull(), isNull(), anyString()))
                .thenThrow(new BizException("元数据获取失败"));
        when(ytDlpClient.probe(eq("https://www.youtube.com/watch?v=vb"), isNull(), isNull(), anyString()))
                .thenReturn(probeResult("b 的原始标题"));
        when(ytDlpClient.probe(eq("https://www.youtube.com/watch?v=vd"), isNull(), isNull(), anyString()))
                .thenReturn(probeResult("d 的原始标题"));
        when(ytDlpClient.probe(eq("https://www.youtube.com/watch?v=ve"), isNull(), isNull(), anyString()))
                .thenReturn(probeResult("e 的原始标题"));
        stubCheck(YT_SUB, List.of(), List.of());

        service.checkOne(UID, YT_SUB);
        titleFix.runAll();

        verify(ytDlpClient, times(5)).probe(anyString(), isNull(), isNull(), anyString());
        verify(videoMapper).applyVerifiedTitle(eq(YT_SUB), eq("vb"), eq("b 的原始标题"), any(), any(), any());
        verify(videoMapper).applyVerifiedTitle(eq(YT_SUB), eq("vd"), eq("d 的原始标题"), any(), any(), any());
        verify(videoMapper).applyVerifiedTitle(eq(YT_SUB), eq("ve"), eq("e 的原始标题"), any(), any(), any());
        verify(videoMapper).markTitleTried(YT_SUB, "va");
        verify(videoMapper).markTitleTried(YT_SUB, "vc");
    }

    @Test
    void 视频页没返回标题也算失败() {
        SubscriptionVideo a = row(1L, YT_SUB, "va", SubscriptionVideo.STATE_NEW);
        SubscriptionVideo b = row(2L, YT_SUB, "vb", SubscriptionVideo.STATE_NEW);
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt())).thenReturn(List.of(a, b));
        when(ytDlpClient.probe(anyString(), isNull(), isNull(), anyString())).thenReturn(probeResult("  "));
        stubCheck(YT_SUB, List.of(), List.of());

        service.checkOne(UID, YT_SUB);
        titleFix.runAll();

        verify(videoMapper, never()).applyVerifiedTitle(anyLong(), anyString(), anyString(), any(), any(), any());
        verify(videoMapper).markTitleTried(YT_SUB, "va");
        verify(videoMapper).markTitleTried(YT_SUB, "vb");
    }

    @Test
    void oEmbed优先_拿到原始标题就不再调yt_dlp_并用缩略图补封面() {
        SubscriptionVideo a = row(1612L, YT_SUB, "A", SubscriptionVideo.STATE_NEW);
        stubBatches(List.of(a), List.of());
        Mockito.doReturn(new FollowService.OembedMeta(
                "2027 海外联盟营销怎么赚钱？从零开始，项目、流量、佣金一次讲清楚",
                "https://i.ytimg.com/vi/A/oembed.jpg")).when(service).oembedYoutube("A");
        stubCheck(YT_SUB, List.of(), List.of());

        service.checkOne(UID, YT_SUB);
        titleFix.runAll();

        verify(videoMapper).applyVerifiedTitle(YT_SUB, "A",
                "2027 海外联盟营销怎么赚钱？从零开始，项目、流量、佣金一次讲清楚",
                "https://i.ytimg.com/vi/A/oembed.jpg", null, null);
        verify(ytDlpClient, never()).probe(anyString(), any(), any(), anyString());
        verify(videoMapper, never()).markTitleTried(anyLong(), anyString());
    }

    @Test
    void oEmbed失败时退回yt_dlp_两者都失败才算失败() {
        SubscriptionVideo a = row(1612L, YT_SUB, "A", SubscriptionVideo.STATE_NEW);
        SubscriptionVideo b = row(1611L, YT_SUB, "B", SubscriptionVideo.STATE_NEW);
        SubscriptionVideo c = row(1602L, YT_SUB, "C", SubscriptionVideo.STATE_NEW);
        stubBatches(List.of(a, b, c));
        Mockito.doReturn(new FollowService.OembedMeta("oEmbed 标题A", "https://t/A.jpg")).when(service).oembedYoutube("A");
        Mockito.doReturn(null).when(service).oembedYoutube("B");
        Mockito.doReturn(null).when(service).oembedYoutube("C");
        when(ytDlpClient.probe(eq("https://www.youtube.com/watch?v=B"), isNull(), isNull(), anyString()))
                .thenReturn(probeResult("yt-dlp 标题B"));
        when(ytDlpClient.probe(eq("https://www.youtube.com/watch?v=C"), isNull(), isNull(), anyString()))
                .thenReturn(null);
        stubCheck(YT_SUB, List.of(), List.of());

        service.checkOne(UID, YT_SUB);
        titleFix.runAll();

        verify(videoMapper).applyVerifiedTitle(eq(YT_SUB), eq("A"), eq("oEmbed 标题A"), eq("https://t/A.jpg"), isNull(), isNull());
        verify(ytDlpClient, never()).probe(eq("https://www.youtube.com/watch?v=A"), any(), any(), anyString());
        verify(videoMapper).applyVerifiedTitle(eq(YT_SUB), eq("B"), eq("yt-dlp 标题B"),
                eq("https://i.ytimg.com/vi/maxres.jpg"), any(), any());
        verify(videoMapper).markTitleTried(YT_SUB, "C");
    }

    // ==================== 读取路径触发重试 + 返回待校正标记 ====================

    @Test
    void 检查时对已在库但缺封面时长时间的条目用列表字段补齐() {
        long epoch = 1765000000L;
        // 两条都在 known 里（早就在库），1612 缺三项、1601 完整
        CreatorListProbe.ListItem incompleteItem = new CreatorListProbe.ListItem("P", "https://www.youtube.com/watch?v=P",
                "P list title", 520L, epoch, "https://i.ytimg.com/vi/P/hq.jpg");
        CreatorListProbe.ListItem completeItem = new CreatorListProbe.ListItem("Q", "https://www.youtube.com/watch?v=Q",
                "Q list title", 300L, epoch, "https://i.ytimg.com/vi/Q/hq.jpg");
        stubCheck(YT_SUB, List.of(incompleteItem, completeItem), List.of("P", "Q"));
        when(videoMapper.listIncompleteVideoIds(YT_SUB)).thenReturn(List.of("P"));

        FollowDtos.CheckResult r = service.checkOne(UID, YT_SUB);

        assertEquals(0, r.added().intValue(), "没有新视频");
        verify(videoMapper).fillMissingFromList(YT_SUB, "P", "https://i.ytimg.com/vi/P/hq.jpg",
                BigDecimal.valueOf(520L), LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch), ZoneId.systemDefault()));
        verify(videoMapper, never()).fillMissingFromList(eq(YT_SUB), eq("Q"), any(), any(), any());
        verify(videoMapper, never()).insertIgnore(anyLong(), anyString(), anyString(), anyString(), any(), any(), any(), anyString());
    }
    @Test
    void 读动态收件箱时触发后台校正_条目带待校正标记() {
        SubscriptionVideo pending = row(1612L, YT_SUB, "P", SubscriptionVideo.STATE_NEW);
        SubscriptionVideo done = row(1601L, YT_SUB, "D", SubscriptionVideo.STATE_SKIPPED);
        done.setTitleVerified(1);
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt())).thenReturn(List.of(pending));
        when(videoMapper.listForInbox(eq(UID), anyInt(), anyInt(), eq(false), eq(false))).thenReturn(List.of(pending, done));
        when(videoMapper.countSkippedOlderThan(eq(UID), anyInt(), eq(false))).thenReturn(0L);

        FollowDtos.InboxVO inbox = service.listInbox(UID, 300);

        assertEquals(2, inbox.items().size());
        assertTrue(inbox.items().get(0).titlePending(), "没校正过的 YouTube 条目：待校正");
        assertFalse(inbox.items().get(1).titlePending(), "已校正的条目：不再待校正");
        assertEquals(1, titleFix.queued.size(), "读收件箱触发一次后台校正");
    }

    @Test
    void 已校正过的条目不再访问视频页() {
        SubscriptionVideo verified = row(1L, YT_SUB, "vx", SubscriptionVideo.STATE_BACKLOG);
        verified.setTitleVerified(1);
        SubscriptionVideo unverified = row(2L, YT_SUB, "vy", SubscriptionVideo.STATE_BACKLOG);
        SubscriptionVideo fresh = row(2L, YT_SUB, "vy", SubscriptionVideo.STATE_BACKLOG);
        fresh.setTitle("vy 的原始标题");
        fresh.setTitleVerified(1);
        when(videoMapper.listMissingDetails(YT_SUB, 10)).thenReturn(List.of("vx", "vy"));
        when(videoMapper.selectOne(any())).thenReturn(verified, unverified);
        when(ytDlpClient.probe(eq("https://www.youtube.com/watch?v=vy"), isNull(), isNull(), anyString()))
                .thenReturn(probeResult("vy 的原始标题"));
        when(videoMapper.selectById(2L)).thenReturn(fresh);

        int ok = service.enrichMissing(UID, YT_SUB, 10);

        assertEquals(2, ok);
        verify(ytDlpClient, times(1)).probe(anyString(), isNull(), isNull(), anyString());
        assertEquals("vy 的原始标题", unverified.getTitle());
    }

    // ==================== 回填路径 ====================

    @Test
    void 回填_新条目存列表字段_基线提级时补齐空缺_YouTube不同步探测() {
        long epoch = 1765000000L;
        CreatorListProbe.ListItem promoted = new CreatorListProbe.ListItem("X", "https://www.youtube.com/watch?v=X",
                "X list title", 300L, epoch, "https://i.ytimg.com/vi/X/hq.jpg");
        CreatorListProbe.ListItem added = new CreatorListProbe.ListItem("Y", "https://www.youtube.com/watch?v=Y",
                "Y list title", 400L, epoch + 60, "https://i.ytimg.com/vi/Y/hq.jpg");
        CreatorListProbe.ListItem kept = new CreatorListProbe.ListItem("Z", "https://www.youtube.com/watch?v=Z",
                "Z list title", 500L, epoch + 120, "https://i.ytimg.com/vi/Z/hq.jpg");
        when(listProbe.listRecent(eq(Platforms.YOUTUBE), anyString(), anyInt(), any(), any()))
                .thenReturn(List.of(promoted, added, kept));
        when(videoMapper.listKnownVideoIds(YT_SUB)).thenReturn(List.of("X", "Z"));
        when(videoMapper.selectList(any())).thenReturn(List.of(
                row(10L, YT_SUB, "X", SubscriptionVideo.STATE_BASELINE),
                row(11L, YT_SUB, "Z", SubscriptionVideo.STATE_BACKLOG)));
        when(videoMapper.insertIgnore(eq(YT_SUB), eq("Y"), anyString(), anyString(), any(), any(), any(), anyString()))
                .thenReturn(1);
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt()))
                .thenReturn(List.of(row(12L, YT_SUB, "Y", SubscriptionVideo.STATE_BACKLOG)));
        when(videoMapper.selectCount(any())).thenReturn(2L);

        FollowDtos.CheckResult r = service.backfillForUser(UID, YT_SUB, 10);

        // 基线提级成回填条目：用列表自带的封面/时长/发布时间补空缺
        verify(videoMapper).promoteToBacklog(YT_SUB, "X");
        verify(videoMapper).fillMissingFromList(YT_SUB, "X", "https://i.ytimg.com/vi/X/hq.jpg",
                BigDecimal.valueOf(300L), LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch), ZoneId.systemDefault()));
        // 新条目：列表字段直接落库
        verify(videoMapper).insertIgnore(YT_SUB, "Y", "https://www.youtube.com/watch?v=Y", "Y list title",
                BigDecimal.valueOf(400L), "https://i.ytimg.com/vi/Y/hq.jpg",
                LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch + 60), ZoneId.systemDefault()),
                SubscriptionVideo.STATE_BACKLOG);
        // 已是回填条目的：不动
        verify(videoMapper, never()).fillMissingFromList(eq(YT_SUB), eq("Z"), any(), any(), any());
        assertEquals(2, r.added().intValue());
        assertTrue(r.message().contains("新增 2 条"), r.message());
        assertFalse(r.message().contains("已补全"), "列表已给标题，不再提示「已补全标题」：" + r.message());
        verify(ytDlpClient, never()).probe(anyString(), any(), any(), anyString());
        assertEquals(1, titleFix.queued.size(), "原始标题交给后台任务");
    }

    // ==================== B站 不变 ====================

    @Test
    void B站检查照旧_列表不带的字段留空并同步补详情_不排标题校正任务() throws Exception {
        UserSetting st = new UserSetting();
        st.setUserId(UID);
        st.setBilibiliCookieEnc(new byte[]{1, 2, 3});
        when(settingMapper.selectById(UID)).thenReturn(st);
        when(crypto.decrypt(any())).thenReturn("SESSDATA=abc");
        CreatorListProbe.ListItem fresh = new CreatorListProbe.ListItem("BV1x", "https://www.bilibili.com/video/BV1x", null);
        stubCheck(BILI_SUB, List.of(fresh), List.of());
        when(videoMapper.insertIgnore(eq(BILI_SUB), eq("BV1x"), anyString(), isNull(), isNull(), isNull(), isNull(),
                anyString())).thenReturn(1);
        when(bilibiliClient.detailsByBvid(eq("BV1x"), eq("SESSDATA=abc"))).thenReturn(new BilibiliClient.BiliMeta(
                1L, "BV1x", 2L, "B站标题", 61.5, "https://cover.bilivideo.com/a.jpg", null, null, 1765000000000L, null));
        when(videoMapper.updateDetails(eq(BILI_SUB), eq("BV1x"), anyString(), anyString(), any(), any())).thenReturn(1);

        FollowDtos.CheckResult r = service.checkOne(UID, BILI_SUB);

        assertEquals(1, r.added().intValue(), "发现 1 个新视频");
        verify(videoMapper).insertIgnore(BILI_SUB, "BV1x", "https://www.bilibili.com/video/BV1x", null,
                null, null, null, SubscriptionVideo.STATE_NEW);
        verify(videoMapper).updateDetails(BILI_SUB, "BV1x", "B站标题", "https://cover.bilivideo.com/a.jpg",
                BigDecimal.valueOf(61.5),
                LocalDateTime.ofInstant(Instant.ofEpochMilli(1765000000000L), ZoneId.systemDefault()));
        assertEquals(0, titleFix.queued.size(), "B站 没有标题校正任务");
        verify(ytDlpClient, never()).probe(anyString(), any(), any(), anyString());
    }

    // ==================== DTO ====================

    @Test
    void 待校正标记只对没校正过的YouTube条目为真() {
        SubscriptionVideo unverified = row(1L, YT_SUB, "va", SubscriptionVideo.STATE_NEW);
        SubscriptionVideo verified = row(2L, YT_SUB, "vb", SubscriptionVideo.STATE_NEW);
        verified.setTitleVerified(1);
        SubscriptionVideo legacy = row(3L, YT_SUB, "vc", SubscriptionVideo.STATE_NEW);
        legacy.setTitleVerified(null);
        SubscriptionVideo biliRow = row(4L, BILI_SUB, "BV1", SubscriptionVideo.STATE_NEW);

        assertTrue(FollowDtos.VideoVO.of(unverified, yt).titlePending());
        assertTrue(FollowDtos.VideoVO.of(legacy, yt).titlePending(), "旧数据没有标记：按待校正处理");
        assertFalse(FollowDtos.VideoVO.of(verified, yt).titlePending());
        assertFalse(FollowDtos.VideoVO.of(biliRow, bili).titlePending(), "B站 条目恒为 false");
    }
}
