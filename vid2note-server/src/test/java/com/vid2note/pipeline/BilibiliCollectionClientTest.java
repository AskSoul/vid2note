package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B站合集/视频列表原生响应解析单测（不联网）。 */
class BilibiliCollectionClientTest {

    private static final ObjectMapper OM = new ObjectMapper();

    @Test
    void parsesSeasonPageMetaAndArchives() throws Exception {
        JsonNode data = OM.readTree("""
                {"meta":{"name":"合集·示例","title":"示例","cover":"http://i0.hdslb.com/a.jpg","mid":12345,"total":3},
                 "page":{"page_num":1,"page_size":100,"total":3},
                 "archives":[
                   {"bvid":"BV1aaaaaaaaa","title":"第一集","duration":120,"pubdate":1700000000,"pic":"//i1.hdslb.com/b.jpg"},
                   {"bvid":"BV1bbbbbbbbb","title":"第二集","duration":0,"ctime":1700000100,"pic":"https://i2.hdslb.com/c.jpg"},
                   {"bvid":"","title":"无效"}
                 ]}
                """);
        var page = BilibiliCollectionClient.parseSeasonPage(data);
        assertEquals("合集·示例", page.name());
        assertEquals("https://i0.hdslb.com/a.jpg", page.cover());
        assertEquals("12345", page.ownerUid());
        assertEquals(3, page.total());
        assertEquals(2, page.archives().size());
        var a = page.archives().get(0);
        assertEquals("BV1aaaaaaaaa", a.videoId());
        assertEquals("https://www.bilibili.com/video/BV1aaaaaaaaa", a.url());
        assertEquals("第一集", a.title());
        assertEquals(120.0, a.duration());
        assertEquals("https://i1.hdslb.com/b.jpg", a.cover());
        assertEquals(1700000000L, a.publishEpoch());
        var b = page.archives().get(1);
        assertNull(b.duration());
        assertEquals(1700000100L, b.publishEpoch());
    }

    @Test
    void parsesSeriesPageAndMeta() throws Exception {
        JsonNode pageData = OM.readTree("""
                {"page":{"num":1,"size":100,"total":25},
                 "archives":[{"bvid":"BV1ccccccccc","title":"X","duration":60,"pubdate":1700000200,"pic":"http://i0.hdslb.com/d.jpg"}]}
                """);
        var page = BilibiliCollectionClient.parseSeriesPage(pageData);
        assertEquals(25, page.total());
        assertEquals(1, page.archives().size());
        assertEquals("https://i0.hdslb.com/d.jpg", page.archives().get(0).cover());

        JsonNode listData = OM.readTree("""
                {"items_lists":{"series_list":[
                  {"meta":{"series_id":1,"name":"别的"}},
                  {"meta":{"series_id":4684427,"name":"青春旅行团","cover":"http://i0.hdslb.com/s.jpg","mid":546195,"total":13}}
                ]}}
                """);
        var meta = BilibiliCollectionClient.parseSeriesMeta(listData, "4684427");
        assertNotNull(meta);
        assertEquals("青春旅行团", meta.name());
        assertEquals("https://i0.hdslb.com/s.jpg", meta.cover());
        assertEquals("546195", meta.ownerUid());
        assertEquals(13, meta.total());
        assertNull(BilibiliCollectionClient.parseSeriesMeta(listData, "999"));
    }

    @Test
    void seriesPageTotalFallsBackToArchiveCount() throws Exception {
        JsonNode data = OM.readTree("""
                {"archives":[{"bvid":"BV1ddddddddd","title":"A","pubdate":1},{"bvid":"BV1eeeeeeeee","title":"B"}]}
                """);
        var page = BilibiliCollectionClient.parseSeriesPage(data);
        assertEquals(2, page.total());
        assertTrue(page.archives().get(1).publishEpoch() == null);
    }

    @Test
    void normalizeCoverHandlesProtocolRelativeAndHttp() {
        assertEquals("https://i0.hdslb.com/a.jpg", BilibiliCollectionClient.normalizeCover("//i0.hdslb.com/a.jpg"));
        assertEquals("https://i0.hdslb.com/a.jpg", BilibiliCollectionClient.normalizeCover("http://i0.hdslb.com/a.jpg"));
        assertEquals("https://i0.hdslb.com/a.jpg", BilibiliCollectionClient.normalizeCover("https://i0.hdslb.com/a.jpg"));
        assertNull(BilibiliCollectionClient.normalizeCover("  "));
    }
}
