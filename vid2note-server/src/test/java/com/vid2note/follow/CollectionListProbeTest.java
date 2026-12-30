package com.vid2note.follow;

import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.BilibiliCollectionClient;
import com.vid2note.pipeline.BilibiliCollectionClient.CollectionArchive;
import com.vid2note.pipeline.BilibiliCollectionClient.SeasonPage;
import com.vid2note.pipeline.BilibiliCollectionClient.SeriesMeta;
import com.vid2note.pipeline.BilibiliCollectionClient.SeriesPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** 合集列表探测单测（全桩，不联网）。 */
class CollectionListProbeTest {

    private BilibiliCollectionClient bili;
    private CreatorListProbe listProbe;
    private FollowPlatformSupport support;
    private BilibiliClient biliClient;
    private CollectionListProbe probe;

    @BeforeEach
    void setUp() {
        bili = Mockito.mock(BilibiliCollectionClient.class);
        listProbe = Mockito.mock(CreatorListProbe.class);
        support = Mockito.mock(FollowPlatformSupport.class);
        biliClient = Mockito.mock(BilibiliClient.class);
        probe = new CollectionListProbe(bili, listProbe, support, biliClient);
        when(support.rawCookie(1L, Platforms.BILIBILI)).thenReturn("SESSDATA=x");
        when(biliClient.spaceInfo(anyString(), any())).thenReturn(new BilibiliClient.SpaceInfo("测试UP", ""));
    }

    private static List<CollectionArchive> archives(int from, int count) {
        List<CollectionArchive> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int n = from + i;
            out.add(new CollectionArchive("BV" + String.format("%010d", n), "https://www.bilibili.com/video/BV" + n,
                    "视频" + n, 60.0, "https://c/" + n + ".jpg", 1700000000L + n));
        }
        return out;
    }

    @Test
    void resolveBilibiliSeasonReturnsMetaAndOwnerName() {
        when(bili.seasonArchives(eq("100"), eq("200"), eq(1), eq(1), any()))
                .thenReturn(new SeasonPage("合集名", "https://cover/a.jpg", "100", 12, List.of()));
        var meta = probe.resolve(Platforms.BILIBILI, "season", "200", "100", 1L);
        assertEquals("合集名", meta.name());
        assertEquals("测试UP", meta.ownerName());
        assertEquals("https://cover/a.jpg", meta.cover());
        assertEquals(12, meta.total());
    }

    @Test
    void resolveBilibiliSeriesFallsBackToArchiveCoverAndGenericName() {
        when(bili.findSeriesMeta("100", "300", "SESSDATA=x")).thenReturn(null);
        when(bili.seriesArchives("100", "300", 1, 1, "SESSDATA=x"))
                .thenReturn(new SeriesPage(2, archives(1, 1)));
        var meta = probe.resolve(Platforms.BILIBILI, "series", "300", "100", 1L);
        assertEquals("视频列表 300", meta.name());
        assertEquals("https://c/1.jpg", meta.cover());
        assertEquals(2, meta.total());
    }

    @Test
    void fetchBilibiliSeasonUsesTailPagesAndComputesEntryIndex() {
        // 共 250 条，取 150 条：末页=3，需要 2 页 → 第 2、3 页（index 100..249），不重新拉第 1 页
        when(bili.seasonArchives(eq("100"), eq("200"), anyInt(), anyInt(), any()))
                .thenAnswer(inv -> {
                    int pn = inv.getArgument(2);
                    int ps = inv.getArgument(3);
                    int total = 250;
                    int from = (pn - 1) * ps;
                    int count = Math.max(0, Math.min(ps, total - from));
                    return new SeasonPage("合集", "https://cover/a.jpg", "100", total, archives(from, count));
                });
        var snap = probe.fetch(Platforms.BILIBILI, "season", "200", "100", 1L, 150);
        assertEquals("合集", snap.meta().name());
        assertEquals(150, snap.entries().size());
        assertEquals(100, snap.entries().get(0).entryIndex());
        assertEquals("BV" + String.format("%010d", 100), snap.entries().get(0).videoId());
        assertEquals(249, snap.entries().get(149).entryIndex());
        assertEquals(149, snap.entries().get(149).entryIndex() - 100);
    }

    @Test
    void fetchBilibiliSeriesMergesEntriesWithoutExtraMetaRequest() {
        when(bili.seriesArchives(eq("100"), eq("300"), anyInt(), anyInt(), any()))
                .thenReturn(new SeriesPage(3, archives(1, 3)));
        var snap = probe.fetch(Platforms.BILIBILI, "series", "300", "100", 1L, 10);
        assertEquals("https://c/1.jpg", snap.meta().cover());
        assertEquals(3, snap.entries().size());
        assertEquals(0, snap.entries().get(0).entryIndex());
        assertEquals(2, snap.entries().get(2).entryIndex());
        org.mockito.Mockito.verify(bili, org.mockito.Mockito.never()).findSeriesMeta(anyString(), anyString(), any());
    }

    @Test
    void capIsClampedToMaxEntries() {
        when(bili.seasonArchives(eq("100"), eq("200"), anyInt(), anyInt(), any())).thenAnswer(inv -> {
            int pn = inv.getArgument(2);
            int ps = inv.getArgument(3);
            int total = 900;
            int from = (pn - 1) * ps;
            int count = Math.max(0, Math.min(ps, total - from));
            return new SeasonPage("大合集", "https://cover/a.jpg", "100", total, archives(from, count));
        });
        var snap = probe.fetch(Platforms.BILIBILI, "season", "200", "100", 1L, 9999);
        assertEquals(CollectionListProbe.MAX_ENTRIES, snap.entries().size());
        assertEquals(400, snap.entries().get(0).entryIndex());
        assertEquals(899, snap.entries().get(499).entryIndex());
    }

    @Test
    void fetchYoutubeMapsEntriesWithNaturalIndex() {
        var entries = List.of(
                new CreatorListProbe.PlaylistEntry("yt1", "https://www.youtube.com/watch?v=yt1", "一", 10L, 1700000001L, "https://i.ytimg.com/1.jpg"),
                new CreatorListProbe.PlaylistEntry("yt2", "https://www.youtube.com/watch?v=yt2", "二", null, null, null));
        when(listProbe.probePlaylist(eq("https://www.youtube.com/playlist?list=PLabc"), eq(20), any(), any()))
                .thenReturn(new CreatorListProbe.PlaylistPage(
                        new CreatorListProbe.PlaylistInfo("播放列表名", "UC1", "频道名", "https://cover/y.jpg", 2), entries));
        var snap = probe.fetch(Platforms.YOUTUBE, "playlist", "PLabc", null, 1L, 20);
        assertEquals("播放列表名", snap.meta().name());
        assertEquals("频道名", snap.meta().ownerName());
        assertEquals(2, snap.entries().size());
        assertEquals(10.0, snap.entries().get(0).duration());
        assertEquals(0, snap.entries().get(0).entryIndex());
        assertEquals(1, snap.entries().get(1).entryIndex());
    }

    @Test
    void unsupportedPlatformRejected() {
        assertThrows(BizException.class,
                () -> probe.resolve("douyin", "playlist", "1", null, 1L));
        assertThrows(BizException.class,
                () -> probe.fetch("douyin", "playlist", "1", null, 1L, 10));
        assertTrue(true);
    }
}
