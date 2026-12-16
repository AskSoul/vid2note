package com.vid2note.drive;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #87 网盘 M1：不联网的纯解析/清洗单测。 */
class DriveUnitTest {

    @Test
    void cookie清洗_保留合法项并要求BDUSS() {
        String raw = "Cookie: BAIDUID=abc; STOKEN=xyz; BDUSS=bduss-value; bad name=1; EMPTY=;";
        String c = DriveService.sanitizeCookie(raw);
        assertTrue(c != null);
        assertTrue(c.contains("BAIDUID=abc"));
        assertTrue(c.contains("STOKEN=xyz"));
        assertTrue(c.contains("BDUSS=bduss-value"));
        assertTrue(!c.contains("bad name"));
        assertTrue(!c.contains("EMPTY="));
        assertNull(DriveService.sanitizeCookie("STOKEN=xyz"), "没有 BDUSS 必须判无效");
        assertNull(DriveService.sanitizeCookie("   "));
        assertNull(DriveService.sanitizeCookie(null));
    }

    @Test
    void 目录规范化与父目录与扩展名() {
        assertEquals("/", BaiduPanClient.normalizeDir(null));
        assertEquals("/", BaiduPanClient.normalizeDir(""));
        assertEquals("/a/b", BaiduPanClient.normalizeDir("a/b/"));
        assertEquals("/a/b", BaiduPanClient.normalizeDir("/a//b/"));
        assertNull(BaiduPanClient.parentOf("/"));
        assertEquals("/", BaiduPanClient.parentOf("/a"));
        assertEquals("/a", BaiduPanClient.parentOf("/a/b"));
        assertEquals("mp4", BaiduPanClient.extOf("A.MP4"));
        assertEquals("", BaiduPanClient.extOf("noext"));
        assertEquals("", BaiduPanClient.extOf("trailing."));
    }

    @Test
    void JSONP解析_兼容JSON与callback包裹() {
        JsonNode a = BaiduQrLoginService.parseJsonp("{\"errno\":0,\"sign\":\"s1\"}");
        assertEquals(0, a.path("errno").asInt());
        assertEquals("s1", a.path("sign").asText());

        JsonNode b = BaiduQrLoginService.parseJsonp("cb({\"errno\":0,\"channel_v\":\"{\\\"status\\\":0}\"})");
        assertEquals(0, b.path("errno").asInt());
        assertEquals("{\"status\":0}", b.path("channel_v").asText());
    }

    @Test
    void 视频扩展名集合覆盖常见格式() {
        assertTrue(BaiduPanClient.isVideoName("x.WEBM"));
        assertTrue(BaiduPanClient.isVideoName("电影.MP4"));
        assertTrue(BaiduPanClient.isVideoName("a.mkv"));
        assertTrue(!BaiduPanClient.isVideoName("封面.jpg"));
        assertTrue(!BaiduPanClient.isVideoName("说明.txt"));
        assertTrue(!BaiduPanClient.isVideoName("noext"));
    }
}
