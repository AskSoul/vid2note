package com.vid2note.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformsTest {

    @Test
    void detectsNewCuratedPlatforms() {
        // 双层支持模型（2026-11-09）精选平台（西瓜/快手实测不可用：yt-dlp 无 extractor / SSR 结构变更）
        assertEquals(Platforms.WEIBO, Platforms.detect("https://weibo.com/tv/show/1034:abc"));
        assertEquals(Platforms.WEIBO, Platforms.detect("https://t.cn/A6abcdef"));
        assertEquals(Platforms.TOUTIAO, Platforms.detect("https://www.toutiao.com/video/712345/"));
        assertEquals(Platforms.TIKTOK, Platforms.detect("https://www.tiktok.com/@user/video/712345"));
        assertEquals(Platforms.TIKTOK, Platforms.detect("https://vm.tiktok.com/ZMabcdef/"));
        assertEquals(Platforms.VIMEO, Platforms.detect("https://vimeo.com/76979871"));
        assertEquals(Platforms.TWITCH, Platforms.detect("https://www.twitch.tv/videos/123456789"));
        assertEquals(Platforms.TWITTER, Platforms.detect("https://x.com/user/status/123456"));
        assertEquals(Platforms.TWITTER, Platforms.detect("https://twitter.com/user/status/123456"));
        assertEquals(Platforms.INSTAGRAM, Platforms.detect("https://www.instagram.com/reel/CabcDEF/"));
        assertEquals(Platforms.FACEBOOK, Platforms.detect("https://www.facebook.com/watch/?v=123456"));
        assertEquals(Platforms.FACEBOOK, Platforms.detect("https://fb.watch/abcdef/"));
        // 短链识别
        assertTrue(Platforms.isShortLink("https://t.cn/A6abcdef"));
        assertTrue(Platforms.isShortLink("https://vm.tiktok.com/ZMabcdef/"));
        assertTrue(Platforms.isShortLink("https://fb.watch/abcdef/"));
    }

    @Test
    void unavailablePlatformsFallToGeneric() {
        // 快手/西瓜实测不可用（详见 docs/04）：识别层放行走 generic 试探，创建时给友好报错
        assertNull(Platforms.detect("https://www.kuaishou.com/short-video/3xabc"));
        assertNull(Platforms.detect("https://v.kuaishou.com/AbCdEf"));
        assertNull(Platforms.detect("https://www.ixigua.com/7123456789012"));
    }

    @Test
    void shortDomainsDoNotMisMatchLongerDomains() {
        // x.com / t.co 按 host 边界匹配，不能误伤包含同样子串的域名
        assertNull(Platforms.detect("https://www.box.com/some/file"));
        assertNull(Platforms.detect("https://wix.com/abc"));
        assertNull(Platforms.detect("https://cat.com/abc"));
        assertEquals(Platforms.TWITTER, Platforms.detect("https://help.x.com/abc"));
    }

    @Test
    void drmSitesAreBlocked() {
        assertTrue(Platforms.isDrmBlocked("https://www.iqiyi.com/v_abc.html"));
        assertTrue(Platforms.isDrmBlocked("https://v.qq.com/x/cover/abc.html"));
        assertTrue(Platforms.isDrmBlocked("https://www.youku.com/v/abc"));
        assertTrue(Platforms.isDrmBlocked("https://www.mgtv.com/b/123456.html"));
        // 微信域名不属于腾讯视频 DRM 名单
        assertTrue(!Platforms.isDrmBlocked("https://weixin.qq.com/sph/AbOHJzAxlH"));
        assertFalse(Platforms.isDrmBlocked("https://www.bilibili.com/video/BV1x"));
    }

    @Test
    void unknownUrlStaysNullForGenericFallback() {
        // 未识别域名返回 null（上层转 generic 试探），不再在识别层拒绝
        assertNull(Platforms.detect("https://www.acfun.cn/v/abc123"));
        assertNull(Platforms.detect("https://tv.cctv.com/2026/11/09/abc.shtml"));
    }

    @Test
    void extractsUrlFromMixedShareText() {
        String text = "【完整流程】女大学生低成本制作一集AI漫剧｜从剧本到成片 适合小白 "
                + "https://www.bilibili.com/video/BV1gtY461ETa/?share_source=copy_web&vd_source=abc 复制这条信息";
        assertEquals("https://www.bilibili.com/video/BV1gtY461ETa/?share_source=copy_web&vd_source=abc",
                Platforms.extractUrl(text));
    }

    @Test
    void extractsDouyinShareTextWithCjkDirectlyAfterUrl() {
        // 抖音分享：链接后直接跟中文（无空格），不能把中文吞进 URL
        String text = "9.99 复制打开抖音，看看【作品】https://v.douyin.com/iAbcdef/ 教程来了";
        assertEquals("https://v.douyin.com/iAbcdef/", Platforms.extractUrl(text));
    }

    @Test
    void prefersSupportedPlatformWhenMultipleUrls() {
        String text = "推广页 https://example.com/some 先看这个 https://www.bilibili.com/video/BV1xx411c7XX";
        assertEquals("https://www.bilibili.com/video/BV1xx411c7XX", Platforms.extractUrl(text));
    }

    @Test
    void bareShortLinkGetsScheme() {
        assertEquals("https://b23.tv/abCdEf", Platforms.extractUrl("b23.tv/abCdEf"));
    }

    @Test
    void trimsTrailingPunctuation() {
        assertEquals("https://www.bilibili.com/video/BV1x",
                Platforms.extractUrl("（https://www.bilibili.com/video/BV1x）"));
    }

    @Test
    void pureUrlUnchanged() {
        assertEquals("https://www.xiaohongshu.com/explore/abc",
                Platforms.extractUrl("https://www.xiaohongshu.com/explore/abc"));
    }

    @Test
    void detectsWechatFinderShortLinkAndPreviewPage() {
        assertEquals(Platforms.WECHAT_FINDER,
                Platforms.detect("https://weixin.qq.com/sph/AbOHJzAxlH"));
        assertEquals(Platforms.WECHAT_FINDER,
                Platforms.detect("https://channels.weixin.qq.com/finder-preview/pages/sph?id=AbOHJzAxlH"));
        assertTrue(Platforms.isShortLink("https://weixin.qq.com/sph/AbOHJzAxlH"));
        // 公众号文章不属于视频号入口，不误判
        assertNull(Platforms.detect("https://mp.weixin.qq.com/s/abc123"));
    }

    @Test
    void returnsNullWhenNoUrl() {
        assertNull(Platforms.extractUrl("今天天气不错"));
        assertNull(Platforms.extractUrl("  "));
        assertNull(Platforms.extractUrl(null));
    }
}
