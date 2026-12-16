package com.vid2note.follow;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #86（2026-12-13）订阅封面代理的白名单判定：只允许 YouTube 官方图片 CDN 的 https 地址。
 * 这里是 SSRF 的唯一闸门（端点 permitAll），必须严格——多加一个域名都意味着开放任意回源。
 */
class FollowCoverControllerTest {

    @Test
    void 允许YouTube官方图片域名() {
        assertTrue(FollowCoverController.allows("https://i.ytimg.com/vi/orlD09V8O1w/hqdefault.jpg"));
        assertTrue(FollowCoverController.allows("https://i.ytimg.com/vi/xxx/maxresdefault.jpg?sqp=abc"));
        assertTrue(FollowCoverController.allows("https://img.youtube.com/vi/xxx/hqdefault.jpg"));
        assertTrue(FollowCoverController.allows("https://yt3.googleusercontent.com/abc=s900-c-k-c0x00ffffff-no-rj"));
        assertTrue(FollowCoverController.allows("HTTPS://I.YTIMG.COM/vi/x/hqdefault.jpg"), "域名大小写不敏感");
    }

    @Test
    void 拒绝非白名单域名() {
        assertFalse(FollowCoverController.allows("https://evil.example.com/a.jpg"));
        assertFalse(FollowCoverController.allows("https://i0.hdslb.com/bfs/archive/x.jpg"));
        assertFalse(FollowCoverController.allows("https://i.ytimg.com.evil.com/a.jpg"), "后缀混淆");
        assertFalse(FollowCoverController.allows("https://evil.com/?x=https://i.ytimg.com/a.jpg"));
        assertFalse(FollowCoverController.allows("https://localhost/a.jpg"));
        assertFalse(FollowCoverController.allows("https://127.0.0.1/a.jpg"));
        assertFalse(FollowCoverController.allows("https://[::1]/a.jpg"));
    }

    @Test
    void 拒绝非https与非法输入() {
        assertFalse(FollowCoverController.allows("http://i.ytimg.com/vi/x/hqdefault.jpg"), "只看 https");
        assertFalse(FollowCoverController.allows("file:///etc/passwd"));
        assertFalse(FollowCoverController.allows("ftp://i.ytimg.com/x.jpg"));
        assertFalse(FollowCoverController.allows("//i.ytimg.com/x.jpg"), "无 scheme");
        assertFalse(FollowCoverController.allows(""));
        assertFalse(FollowCoverController.allows("   "));
        assertFalse(FollowCoverController.allows(null));
    }
}
