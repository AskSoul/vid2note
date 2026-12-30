package com.vid2note.follow;

import com.vid2note.common.exception.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 合集链接解析单测（纯逻辑，不联网）。 */
class CollectionUrlParserTest {

    @Test
    void parsesBilibiliSeasonLinkWithShareText() {
        CollectionUrlParser.Parsed p = CollectionUrlParser.parse(
                "【合集】看看这个 https://space.bilibili.com/12345/lists/67890?type=season&share=1 分享");
        assertEquals("bilibili", p.platform());
        assertEquals("season", p.collectionType());
        assertEquals("67890", p.collectionId());
        assertEquals("12345", p.ownerUid());
        assertEquals("https://space.bilibili.com/12345/lists/67890?type=season", p.sourceUrl());
    }

    @Test
    void parsesBilibiliSeriesAndDefaultsToSeason() {
        CollectionUrlParser.Parsed series = CollectionUrlParser.parse(
                "https://space.bilibili.com/42/lists/7?type=series");
        assertEquals("series", series.collectionType());
        assertEquals("7", series.collectionId());

        CollectionUrlParser.Parsed noType = CollectionUrlParser.parse(
                "https://space.bilibili.com/42/lists/8");
        assertEquals("season", noType.collectionType());
        assertEquals("https://space.bilibili.com/42/lists/8?type=season", noType.sourceUrl());
    }

    @Test
    void rejectsBilibiliNonCollectionLink() {
        BizException ex = assertThrows(BizException.class,
                () -> CollectionUrlParser.parse("https://www.bilibili.com/video/BV1xx411c7mD"));
        assertTrue(ex.getMessage().contains("合集链接格式"));
    }

    @Test
    void parsesYoutubePlaylistFromWatchAndPlaylistLinks() {
        CollectionUrlParser.Parsed p = CollectionUrlParser.parse(
                "https://www.youtube.com/watch?v=abc123&list=PL1234567890&index=2");
        assertEquals("youtube", p.platform());
        assertEquals("playlist", p.collectionType());
        assertEquals("PL1234567890", p.collectionId());
        assertNull(p.ownerUid());
        assertEquals("https://www.youtube.com/playlist?list=PL1234567890", p.sourceUrl());

        CollectionUrlParser.Parsed q = CollectionUrlParser.parse(
                "https://www.youtube.com/playlist?list=UU_xyz-123");
        assertEquals("UU_xyz-123", q.collectionId());
    }

    @Test
    void rejectsYoutubeMixLaterWatchAndLikedLists() {
        for (String id : new String[]{"RDabc123", "LLabc123", "WLabc123"}) {
            BizException ex = assertThrows(BizException.class,
                    () -> CollectionUrlParser.parse("https://www.youtube.com/playlist?list=" + id));
            assertTrue(ex.getMessage().contains("暂不支持"), id);
        }
    }

    @Test
    void rejectsMissingListAndUnsupportedPlatform() {
        assertThrows(BizException.class,
                () -> CollectionUrlParser.parse("https://www.youtube.com/watch?v=abc123"));
        assertThrows(BizException.class,
                () -> CollectionUrlParser.parse("https://www.douyin.com/user/abc"));
        assertThrows(BizException.class, () -> CollectionUrlParser.parse("  "));
        assertThrows(BizException.class, () -> CollectionUrlParser.parse("随便一段文字没有链接"));
    }
}
