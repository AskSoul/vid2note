package com.vid2note.follow;

import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.user.UserSetting;
import com.vid2note.user.UserSettingMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 订阅平台凭据/代理公共支撑（创作者订阅与合集订阅共用，2026-12-26）：
 * - B站 Cookie 解密与临时 CookieSpec（B站列表/合集必须登录 Cookie；YouTube 可选）；
 * - YouTube 代理（VID2NOTE_YTDLP_PROXY）。
 * 保持既有返回/异常文案不变，供 FollowService 与 CollectionFollowService 复用。
 */
@Component
public class FollowPlatformSupport {

    private final UserSettingMapper settingMapper;
    private final SecretCrypto crypto;

    /** 优先读环境变量 VID2NOTE_YTDLP_PROXY，未设置时回落 application.yml 的 vid2note.ytdlp-proxy */
    @Value("${VID2NOTE_YTDLP_PROXY:${vid2note.ytdlp-proxy:}}")
    private String ytdlpProxy;

    public FollowPlatformSupport(UserSettingMapper settingMapper, SecretCrypto crypto) {
        this.settingMapper = settingMapper;
        this.crypto = crypto;
    }

    /** B站必需 Cookie（匿名必被风控）；YouTube 有就带、没有也能用 */
    public YtDlpClient.CookieSpec cookieFor(String platform, long userId) {
        UserSetting st = settingMapper.selectById(userId);
        if (st == null) {
            if (Platforms.BILIBILI.equals(platform)) {
                throw new BizException("检查 B站 关注需要登录 Cookie，请到「Cookie 管理」扫码登录后重试");
            }
            return null;
        }
        byte[] enc = null;
        if (Platforms.BILIBILI.equals(platform)) enc = st.getBilibiliCookieEnc();
        else if (Platforms.YOUTUBE.equals(platform)) enc = st.getYoutubeCookieEnc();
        String raw = enc == null ? null : crypto.decrypt(enc);
        if (raw == null || raw.isBlank()) {
            if (Platforms.BILIBILI.equals(platform)) {
                throw new BizException("检查 B站 关注需要登录 Cookie，请到「Cookie 管理」扫码登录后重试");
            }
            return null;
        }
        Path dir;
        try {
            dir = Files.createTempDirectory("v2n-follow-cookie");
        } catch (java.io.IOException e) {
            throw new BizException("Cookie 临时文件创建失败");
        }
        return YtDlpClient.buildCookieSpec(raw, dir);
    }

    /** 代理：仅 YouTube 需要（被墙）；B站直连 */
    public String proxyFor(String platform) {
        return Platforms.YOUTUBE.equals(platform) ? ytdlpProxy : null;
    }

    /** 明文 Cookie（反查创作者/合集元信息用；无则 null） */
    public String rawCookie(long userId, String platform) {
        UserSetting st = settingMapper.selectById(userId);
        if (st == null) return null;
        byte[] enc = Platforms.BILIBILI.equals(platform) ? st.getBilibiliCookieEnc() : st.getYoutubeCookieEnc();
        return enc == null ? null : crypto.decrypt(enc);
    }

    /** CookieSpec 版本（YouTube yt-dlp 需要文件形式） */
    public YtDlpClient.CookieSpec cookieSpec(long userId, String platform) {
        String raw = rawCookie(userId, platform);
        if (raw == null || raw.isBlank()) return null;
        try {
            return YtDlpClient.buildCookieSpec(raw, Files.createTempDirectory("v2n-resolve-cookie"));
        } catch (java.io.IOException e) {
            return null;
        }
    }

    public String ytdlpProxy() {
        return ytdlpProxy;
    }

    public void setYtdlpProxyForTest(String value) {
        this.ytdlpProxy = value;
    }
}
