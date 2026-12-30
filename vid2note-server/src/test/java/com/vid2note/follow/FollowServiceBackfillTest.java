package com.vid2note.follow;

import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.util.Platforms;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.TaskService;
import com.vid2note.user.UserSettingMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #89（2026-12-15）：频道页「回填」逐次推进。
 *
 * 原实现只圈列表最前面 N 条：第一次回填后这 N 条都已收录，第二次点只会提示「无需重复回填」，
 * 更早的历史永远摸不到。现在改为「沿列表自新到老补漏，凑满 N 条新增/提级才停」，
 * 每次点击继续往更早推进；窗口内缺口（未收录 / baseline）优先补，扫到底时提示已全部回填。
 *
 * 全部用桩，不联网、不连库（平台用 YouTube，避开 B站 Cookie 前置）。
 */
class FollowServiceBackfillTest {

    private static final long UID = 1L;
    private static final long SUB = 35L;

    private CreatorSubscriptionMapper subMapper;
    private SubscriptionVideoMapper videoMapper;
    private CreatorListProbe listProbe;
    private FollowService service;
    private CreatorSubscription sub;

    @BeforeEach
    void setUp() {
        subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        listProbe = Mockito.mock(CreatorListProbe.class);
        UserSettingMapper settingMapper = Mockito.mock(UserSettingMapper.class);
        SecretCrypto crypto = Mockito.mock(SecretCrypto.class);
        TaskService taskService = Mockito.mock(TaskService.class);
        BilibiliClient bilibiliClient = Mockito.mock(BilibiliClient.class);
        YtDlpClient ytDlpClient = Mockito.mock(YtDlpClient.class);
        FollowPlatformSupport platformSupport = new FollowPlatformSupport(settingMapper, crypto);
        platformSupport.setYtdlpProxyForTest("http://proxy:1");
        service = new FollowService(subMapper, videoMapper, listProbe, platformSupport,
                taskService, bilibiliClient, ytDlpClient, Mockito.mock(FollowTaskService.class), new FollowTestTx());
        ReflectionTestUtils.setField(service, "ytdlpProxy", "");

        sub = new CreatorSubscription();
        sub.setId(SUB);
        sub.setUserId(UID);
        sub.setPlatform(Platforms.YOUTUBE);
        sub.setCreatorUid("uc35");
        sub.setEnabled(1);
        sub.setBaselineDone(1);

        // YouTube 可不带 Cookie；标题后台任务没有待校正条目（不联网）
        when(settingMapper.selectById(UID)).thenReturn(null);
        when(videoMapper.listPendingTitleFix(eq(UID), anyInt(), anyInt())).thenReturn(List.of());
        when(videoMapper.selectCount(any())).thenReturn(0L);
        when(videoMapper.promoteToBacklog(anyLong(), any())).thenReturn(1);
        when(videoMapper.fillMissingFromList(anyLong(), any(), any(), any(), any())).thenReturn(1);
        when(videoMapper.insertIgnore(anyLong(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
    }

    // ==================== 推进 ====================

    @Test
    void 第二次回填继续往更早历史推进_不再提示无需重复回填() {
        stubExisting(range(1, 10), SubscriptionVideo.STATE_BACKLOG);
        stubList(range(1, 30));

        FollowDtos.CheckResult r = service.backfillRecent(sub, UID, 10);

        assertEquals(10, r.added().intValue(), "已收录的 v1~v10 不占名额，本次补 v11~v20");
        assertTrue(r.message().contains("新增 10 条"), r.message());
        for (int i = 11; i <= 20; i++) {
            verify(videoMapper).insertIgnore(eq(SUB), eq("v" + i), any(), any(), any(), any(), any(),
                    eq(SubscriptionVideo.STATE_BACKLOG));
        }
        verify(videoMapper, never()).insertIgnore(eq(SUB), eq("v21"), any(), any(), any(), any(), any(), any());
        verify(videoMapper, never()).promoteToBacklog(anyLong(), any());
    }

    @Test
    void 窗口里的缺口先补_再继续往更早凑满N条() {
        // v3 缺失（比如上次插入失败），其余 v1~v10 已收录
        List<String> known = new ArrayList<>(range(1, 2));
        known.addAll(range(4, 10));
        stubExisting(known, SubscriptionVideo.STATE_BACKLOG);
        stubList(range(1, 20));

        FollowDtos.CheckResult r = service.backfillRecent(sub, UID, 10);

        assertEquals(10, r.added().intValue());
        verify(videoMapper).insertIgnore(eq(SUB), eq("v3"), any(), any(), any(), any(), any(),
                eq(SubscriptionVideo.STATE_BACKLOG));
        for (int i = 11; i <= 19; i++) {
            verify(videoMapper).insertIgnore(eq(SUB), eq("v" + i), any(), any(), any(), any(), any(),
                    eq(SubscriptionVideo.STATE_BACKLOG));
        }
        verify(videoMapper, never()).insertIgnore(eq(SUB), eq("v20"), any(), any(), any(), any(), any(), any());
    }

    @Test
    void baseline提级同样算本次回填条数() {
        stubExisting(range(1, 10), SubscriptionVideo.STATE_BASELINE);
        stubList(range(1, 12));

        FollowDtos.CheckResult r = service.backfillRecent(sub, UID, 10);

        assertEquals(10, r.added().intValue(), "最新 10 条 baseline 被提级展示");
        verify(videoMapper, times(10)).promoteToBacklog(eq(SUB), any());
        verify(videoMapper, never()).insertIgnore(anyLong(), any(), any(), any(), any(), any(), any(), any());
        assertTrue(r.message().contains("新增 10 条"), r.message());
    }

    // ==================== 到底提示 ====================

    @Test
    void 列表已全部收录时提示已全部回填() {
        stubExisting(range(1, 20), SubscriptionVideo.STATE_BACKLOG);
        stubList(range(1, 20));

        FollowDtos.CheckResult r = service.backfillRecent(sub, UID, 10);

        assertEquals(0, r.added().intValue());
        assertTrue(r.message().contains("都已回填"), r.message());
        verify(videoMapper, never()).insertIgnore(anyLong(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 补到列表末尾且不足N条时明确提示到末尾() {
        stubExisting(range(1, 15), SubscriptionVideo.STATE_BACKLOG);
        stubList(range(1, 18)); // 只有 3 条新的

        FollowDtos.CheckResult r = service.backfillRecent(sub, UID, 10);

        assertEquals(3, r.added().intValue());
        assertTrue(r.message().contains("已到列表末尾"), r.message());
    }

    // ==================== 深度 ====================

    @Test
    void 扫描深度随已收录数量增长_老订阅仍能继续往前() {
        // 已收录 250 条：固定 200 的扫描深度已经摸不到更早的历史
        stubExisting(range(1, 250), SubscriptionVideo.STATE_BACKLOG);
        stubList(range(1, 270));

        FollowDtos.CheckResult r = service.backfillRecent(sub, UID, 10);

        assertEquals(10, r.added().intValue(), "v251~v260 应被补入");
        verify(listProbe).listRecent(eq(Platforms.YOUTUBE), eq("uc35"), eq(280), any(), any());
        verify(videoMapper).insertIgnore(eq(SUB), eq("v251"), any(), any(), any(), any(), any(),
                eq(SubscriptionVideo.STATE_BACKLOG));
        verify(videoMapper).insertIgnore(eq(SUB), eq("v260"), any(), any(), any(), any(), any(),
                eq(SubscriptionVideo.STATE_BACKLOG));
        verify(videoMapper, never()).insertIgnore(eq(SUB), eq("v261"), any(), any(), any(), any(), any(), any());
    }

    // ==================== helpers ====================

    private void stubExisting(List<String> videoIds, String state) {
        List<SubscriptionVideo> rows = new ArrayList<>();
        long id = 1;
        for (String vid : videoIds) {
            SubscriptionVideo v = new SubscriptionVideo();
            v.setId(id++);
            v.setSubscriptionId(SUB);
            v.setVideoId(vid);
            v.setState(state);
            rows.add(v);
        }
        when(videoMapper.selectList(any())).thenReturn(rows);
    }

    private void stubList(List<String> videoIds) {
        List<CreatorListProbe.ListItem> items = new ArrayList<>();
        for (String vid : videoIds) {
            items.add(new CreatorListProbe.ListItem(vid, "https://www.youtube.com/watch?v=" + vid,
                    "title " + vid, 100L, 1765000000L, null));
        }
        when(listProbe.listRecent(any(), any(), anyInt(), any(), any())).thenReturn(items);
    }

    private static List<String> range(int from, int to) {
        List<String> out = new ArrayList<>();
        for (int i = from; i <= to; i++) out.add("v" + i);
        return out;
    }
}
