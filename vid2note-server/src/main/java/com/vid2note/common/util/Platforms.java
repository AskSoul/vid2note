package com.vid2note.common.util;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 平台识别（F3.1）：双层支持模型（2026-11-09）。
 * <ul>
 *   <li>精选平台：B站（含 BV/av/短链 b23.tv）、抖音分享短链、小红书、YouTube、微信视频号、
 *       微博、今日头条、TikTok、Vimeo、Twitch、Twitter/X、Instagram、Facebook
 *       （西瓜视频/快手实测不可用已移除，见 docs/04 §5.2；TikTok/Vimeo/Twitch/X/IG/FB 需代理）</li>
 *   <li>通用兜底（generic）：未识别域名不再直接拒绝，由创建方先 yt-dlp 试探取流（DRM 站先行拦截），
 *       试探通过则建任务走通用 yt-dlp 链路（实验性支持，不承诺稳定）</li>
 * </ul>
 * 同时支持从任意分享文本中提取链接（用户常直接粘贴"标题 + 链接 + 推广语"的混合文本）。
 */
public final class Platforms {

    private Platforms() {
    }

    public static final String BILIBILI = "bilibili";
    public static final String DOUYIN = "douyin";
    public static final String XHS = "xhs";
    public static final String YOUTUBE = "youtube";
    public static final String WECHAT_FINDER = "wechat_finder";
    public static final String LOCAL = "local";
    // 精选平台（2026-11-09 扩展；逐个真实 URL 实测结果见 docs/04 §5.2。快手/西瓜实测不可用不设常量）
    public static final String WEIBO = "weibo";
    public static final String TOUTIAO = "toutiao";
    public static final String TIKTOK = "tiktok";
    public static final String VIMEO = "vimeo";
    public static final String TWITCH = "twitch";
    public static final String TWITTER = "twitter";
    public static final String INSTAGRAM = "instagram";
    public static final String FACEBOOK = "facebook";
    /** 通用兜底（yt-dlp 试探通过的未识别站点） */
    public static final String GENERIC = "generic";
    /** 网盘来源（#87 M2 2026-12-15）：百度网盘文件生成笔记；下载走网盘适配器，不走 yt-dlp */
    public static final String NETDISK = "netdisk";

    /** DRM/封闭流站点：不浪费试探直接拦截，引导改用本地媒体库/res-downloader 抓流 */
    private static final String[] DRM_HOSTS = {
            "iqiyi.com", "v.qq.com", "youku.com", "mgtv.com",
    };

    /** URL 字符集：排除空白与 CJK（分享文本中链接常与中文直接相连，无空格分隔） */
    private static final Pattern URL_IN_TEXT =
            Pattern.compile("https?://[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]+");
    /** 无协议裸链接（如 b23.tv/xxxx、www.bilibili.com/xxx）——整段输入就是链接时 */
    private static final Pattern BARE_URL =
            Pattern.compile("^[A-Za-z0-9.-]+\\.(tv|com|cn|net|org|top|xyz)(/\\S*)?$");

    public static String detect(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        if (u.contains("bilibili.com") || u.contains("b23.tv")) {
            return BILIBILI;
        }
        if (u.contains("douyin.com") || u.contains("iesdouyin.com")) {
            return DOUYIN;
        }
        // 2026-11-13：新版分享短链换成 xhslink.cn（旧 .com 保留）；短链展开落点是 rednote.com（国际版域名）
        if (u.contains("xiaohongshu.com") || u.contains("xhslink.com") || u.contains("xhslink.cn")
                || u.contains("rednote.com")) {
            return XHS;
        }
        if (u.contains("youtube.com") || u.contains("youtu.be")) {
            return YOUTUBE;
        }
        // 视频号：sph 分享短链与 finder-preview 页（不含 mp.weixin.qq.com 公众号，那属于其它入口）
        if (u.contains("weixin.qq.com/sph") || u.contains("channels.weixin.qq.com")) {
            return WECHAT_FINDER;
        }
        if (u.contains("kuaishou.com")) {
            return null; // 快手：yt-dlp 无 extractor，实测不可用（不写专用客户端），走 generic 试探给友好报错
        }
        if (u.contains("weibo.com") || u.contains("weibo.cn") || hostIs(u, "t.cn")) {
            return WEIBO;
        }
        if (u.contains("ixigua.com")) {
            return null; // 西瓜：yt-dlp extractor 与现网 SSR 结构不匹配（加游客 Cookie 仍失败），实测不可用
        }
        if (u.contains("toutiao.com")) {
            return TOUTIAO;
        }
        if (u.contains("tiktok.com")) {
            return TIKTOK;
        }
        if (u.contains("vimeo.com")) {
            return VIMEO;
        }
        if (u.contains("twitch.tv")) {
            return TWITCH;
        }
        if (u.contains("twitter.com") || hostIs(u, "x.com") || hostIs(u, "t.co")) {
            return TWITTER;
        }
        if (u.contains("instagram.com")) {
            return INSTAGRAM;
        }
        if (u.contains("facebook.com") || u.contains("fb.watch")) {
            return FACEBOOK;
        }
        return null;
    }

    /** 短域名按 host 边界匹配（x.com 不能误伤 box.com，t.co 不能误伤 cat.com） */
    private static boolean hostIs(String url, String domain) {
        return url.matches(".*(^|//|\\.)" + Pattern.quote(domain) + "(/|\\?|#|$).*");
    }

    /** DRM/封闭流站点（爱奇艺/腾讯视频/优酷/芒果TV）：视频流加密或客户端下发，在线解析必然失败 */
    public static boolean isDrmBlocked(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        for (String host : DRM_HOSTS) {
            if (u.contains(host)) {
                return true;
            }
        }
        return false;
    }

    /** 取流需走代理的被墙平台（国内直连不通；海外站含 Twitter/Instagram/Facebook 亦被墙） */
    public static boolean needsProxy(String platform) {
        return YOUTUBE.equals(platform) || TIKTOK.equals(platform) || TWITCH.equals(platform)
                || VIMEO.equals(platform) || TWITTER.equals(platform)
                || INSTAGRAM.equals(platform) || FACEBOOK.equals(platform);
    }

    /** 需要展开 30x 重定向的短链域名 */
    public static boolean isShortLink(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        return u.contains("b23.tv") || u.contains("v.douyin.com")
                || u.contains("xhslink.com") || u.contains("xhslink.cn")
                || u.contains("weixin.qq.com/sph")
                || hostIs(u, "t.cn")
                || u.contains("vm.tiktok.com") || u.contains("vt.tiktok.com")
                || u.contains("fb.watch");
    }

    /**
     * 从任意粘贴文本中提取第一条（优先受支持平台的）链接。
     * 纯 URL 原样返回；找不到时返回 null。
     */
    public static String extractUrl(String input) {
        if (input == null) {
            return null;
        }
        String text = input.trim();
        if (text.isEmpty()) {
            return null;
        }
        String first = null;
        Matcher m = URL_IN_TEXT.matcher(text);
        while (m.find()) {
            String cand = trimTrailingPunct(m.group());
            if (first == null) {
                first = cand;
            }
            if (detect(cand) != null) {
                return cand;
            }
        }
        if (first != null) {
            return first;
        }
        if (BARE_URL.matcher(text).matches()) {
            return "https://" + trimTrailingPunct(text);
        }
        return null;
    }

    private static String trimTrailingPunct(String url) {
        return url.replaceAll("[),.;!?'\"\\]]+$", "");
    }
}
