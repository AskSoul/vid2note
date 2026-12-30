package com.vid2note.follow;

import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 合集/播放列表链接解析与规范化（2026-12-26 合集订阅）：
 * - B站：space.bilibili.com/{mid}/lists/{id}?type=season|series（缺 type 默认 season）；
 * - YouTube：youtube.com/playlist?list=…… / youtu.be/...?list=……（拒绝 Mix/稍后看/喜欢列表）。
 * 只做纯解析和规范化，不访问网络；实际可访问性由 CollectionListProbe 校验。
 */
public final class CollectionUrlParser {

    private CollectionUrlParser() {
    }

    public record Parsed(String platform, String collectionType, String collectionId,
                         String ownerUid, String sourceUrl) {
    }

    private static final Pattern BILI_LIST = Pattern.compile("space\\.bilibili\\.com/(\\d+)/lists/(\\d+)");
    private static final Pattern BILI_TYPE = Pattern.compile("[?&]type=(season|series)");
    private static final Pattern YT_LIST = Pattern.compile("[?&]list=([A-Za-z0-9_-]+)");

    public static Parsed parse(String rawInput) {
        String raw = rawInput == null ? "" : rawInput.trim();
        if (raw.isEmpty()) {
            throw new BizException("请粘贴合集或播放列表链接");
        }
        String url = Platforms.extractUrl(raw);
        if (url == null || url.isBlank()) {
            throw new BizException("没在输入里找到合集链接");
        }
        String platform = Platforms.detect(url);
        if (Platforms.BILIBILI.equals(platform)) {
            return parseBilibili(url);
        }
        if (Platforms.YOUTUBE.equals(platform)) {
            return parseYoutube(url);
        }
        throw new BizException("暂只支持 B站合集/视频列表与 YouTube 播放列表");
    }

    private static Parsed parseBilibili(String url) {
        Matcher m = BILI_LIST.matcher(url);
        if (!m.find()) {
            throw new BizException("B站合集链接格式请使用 space.bilibili.com/{uid}/lists/{id}?type=season（或 series）");
        }
        String ownerUid = m.group(1);
        String collectionId = m.group(2);
        Matcher tm = BILI_TYPE.matcher(url);
        String type = tm.find() ? tm.group(1) : "season";
        String canonical = "https://space.bilibili.com/" + ownerUid + "/lists/" + collectionId + "?type=" + type;
        return new Parsed(Platforms.BILIBILI, type, collectionId, ownerUid, canonical);
    }

    private static Parsed parseYoutube(String url) {
        String list = queryParam(url, "list");
        if (list == null || !list.matches("[A-Za-z0-9_-]{6,}")) {
            throw new BizException("没在链接里找到 YouTube 播放列表 ID（需要带 ?list=... 的播放列表链接）");
        }
        if (list.startsWith("RD") || list.startsWith("LL") || list.startsWith("WL")) {
            throw new BizException("暂不支持 YouTube Mix / 稍后看 / 喜欢列表，请使用普通播放列表链接");
        }
        String canonical = "https://www.youtube.com/playlist?list=" + list;
        return new Parsed(Platforms.YOUTUBE, "playlist", list, null, canonical);
    }

    private static String queryParam(String url, String name) {
        try {
            String candidate = url.contains("://") ? url : "https://" + url;
            URI uri = URI.create(candidate);
            String query = uri.getRawQuery();
            if (query != null) {
                Matcher m = YT_LIST.matcher("?" + query);
                if (m.find()) return URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            // 回落到正则（兼容非常规 URL 写法）
        }
        Matcher m = YT_LIST.matcher("?" + url);
        if (m.find()) return m.group(1);
        return null;
    }
}
