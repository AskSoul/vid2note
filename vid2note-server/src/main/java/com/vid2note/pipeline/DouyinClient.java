package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 抖音移动端接口解析（2026-10）：
 * 抖音 web 端启用 Argus 指纹风控（Cookie/a_bogus/TLS 均拦，实测），yt-dlp 不可用；
 * 但移动端 App 接口 api.amemv.com/aweme/v1/feed/ 国内可达且免签名，
 * 返回标题/时长/封面/带签名的 CDN 直链（下载实测可用，直链有效期约数小时）。
 * dlpanda 等第三方解析站即此原理。
 */
@Service
public class DouyinClient {

    private static final Logger log = LoggerFactory.getLogger(DouyinClient.class);

    private static final String FEED_UA =
            "com.ss.android.ugc.aweme/250401 (Linux; U; Android 12; zh_CN; SM-G973F; Build/PPR1; Cronet/TTNetVersion:6E5A014F)";
    private static final String FEED_URL =
            "https://api.amemv.com/aweme/v1/feed/?aweme_id=%s&version_code=990&app_name=aweme"
                    + "&channel=App+Store&device_platform=iphone&device_type=iPhone13,2&os_version=16.2&aid=1128";
    private static final Pattern AWEME_ID = Pattern.compile("(?:video|note)/(\\d{6,})");
    private static final Pattern GEAR_HEIGHT = Pattern.compile("(\\d{3,4})");

    private final YtDlpClient ytDlp;
    private final ObjectMapper om;

    public DouyinClient(YtDlpClient ytDlp, ObjectMapper om) {
        this.ytDlp = ytDlp;
        this.om = om;
    }

    /** 单个清晰度档位：像素高度 + 带签名的 CDN 视频直链 */
    public record Variant(int height, String url) {
    }

    /** 解析结果：标题 / 时长秒 / 封面（可为 null）/ 默认 CDN 视频直链 / 清晰度档位（高→低，可能为空） */
    /** #60（2026-12-04）：补 authorName/authorId/createTime/desc（抖音 desc 同时承担标题与简介） */
    public record DouyinInfo(String title, Double durationSec, String cover, String videoUrl, List<Variant> variants,
                             String authorName, String authorId, Long createTime, String desc) {

        /**
         * 取不超过 maxH 的最高档（播放清晰度选择）；maxH<=0 = 原画（无高度上限取最高档，2026-11-13）。
         * 全部档位都高于 maxH 时取最低档兜底；无档位数据（bit_rate 缺失）回退默认直链。
         */
        public String urlForHeight(int maxH) {
            if (variants == null || variants.isEmpty()) {
                return videoUrl;
            }
            int cap = maxH > 0 ? maxH : Integer.MAX_VALUE;
            Variant best = null;
            for (Variant v : variants) {
                if (v.height() <= cap && (best == null || v.height() > best.height())) {
                    best = v;
                }
            }
            if (best == null) {
                for (Variant v : variants) {
                    if (best == null || v.height() < best.height()) {
                        best = v;
                    }
                }
            }
            return best.url();
        }
    }

    public String extractId(String url) {
        Matcher m = AWEME_ID.matcher(url);
        return m.find() ? m.group(1) : null;
    }

    /** 短链展开 → 提取 aweme_id → 调移动端 feed 接口 → 取元数据与直链 */
    public DouyinInfo resolve(String url) {
        String expanded = ytDlp.resolveUrl(url);
        String id = extractId(expanded);
        if (id == null) {
            throw new BizException("无法从链接中识别抖音视频 ID");
        }

        JsonNode a;
        try {
            HttpURLConnection conn = (HttpURLConnection) URI.create(String.format(Locale.ROOT, FEED_URL, id)).toURL().openConnection();
            conn.setRequestProperty("User-Agent", FEED_UA);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new BizException("移动端接口返回 " + code);
            }
            byte[] body = conn.getInputStream().readAllBytes();
            conn.disconnect();
            a = om.readTree(new String(body, StandardCharsets.UTF_8)).path("aweme_list").path(0);
            if (!a.isObject() || a.path("aweme_id").asText("").isEmpty()) {
                throw new BizException("接口未返回视频详情（status_code=" + a.path("status_code").asInt(-1) + "）");
            }
        } catch (BizException e) {
            throw e;
        } catch (IOException e) {
            throw new BizException("移动端接口网络异常：" + e.getMessage());
        } catch (Exception e) {
            log.warn("抖音移动端解析异常: {}", e.getMessage());
            throw new BizException("移动端接口响应异常");
        }

        Double durationSec = null;
        double ms = a.path("duration").asDouble(0);
        if (ms > 0) {
            durationSec = ms / 1000.0;
        }
        String cover = pickImageUrl(a.path("video").path("origin_cover"));
        if (cover == null) {
            cover = pickImageUrl(a.path("video").path("cover"));
        }
        String videoUrl = firstUrl(a.path("video").path("play_addr_h264"));
        if (videoUrl == null) {
            videoUrl = firstUrl(a.path("video").path("play_addr"));
        }
        if (videoUrl == null) {
            videoUrl = firstUrl(a.path("video").path("download_addr"));
        }
        if (videoUrl == null) {
            throw new BizException("接口未返回可用的视频地址");
        }
        // #60：作者（author.nickname/uid）、发布时间（create_time 秒级）、简介/标题
        JsonNode author = a.path("author");
        String authorName = author.path("nickname").asText(null);
        String authorId = author.hasNonNull("sec_uid") ? author.path("sec_uid").asText()
                : (author.hasNonNull("uid") ? author.path("uid").asText() : null);
        Long createTime = a.hasNonNull("create_time") ? a.get("create_time").asLong() : null;
        // 2026-12-24：feed 的 desc 约 100 字处会截断并附加「……版本过低，升级后可展示全部信息」；
        // share_info.share_title / caption 保留完整正文与话题，优先取它们作为标题和简介，不再截断到 60 字。
        // （卡片/标题栏由前端自行省略，数据库仍由 TaskService truncate 500 兜底）
        String descRaw = textOrNull(a.path("desc"));
        String caption = textOrNull(a.path("caption"));
        String shareTitle = textOrNull(a.path("share_info").path("share_title"));
        String fullText = firstNonBlank(shareTitle, caption, descRaw);
        String title = fullText == null ? null : fullText.replaceAll("\\s+", " ").trim();
        String descFull = fullText;
        return new DouyinInfo(title, durationSec, cover, videoUrl, parseVariants(a),
                authorName, authorId, createTime, descFull);
    }

    /**
     * 清晰度档位（video.bit_rate 数组，gear_name 形如 adaptive_1080_0）。
     * 同档多编解码时优先 h264 直链（浏览器兼容）；解析不出高度的档位丢弃。
     */
    private List<Variant> parseVariants(JsonNode aweme) {
        List<Variant> out = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (JsonNode br : aweme.path("video").path("bit_rate")) {
            if (!br.isObject()) {
                continue;
            }
            int h = gearHeight(br.path("gear_name").asText(""));
            if (h <= 0 || !seen.add(h)) {
                continue;
            }
            String u = firstUrl(br.path("play_addr_h264"));
            if (u == null) {
                u = firstUrl(br.path("play_addr"));
            }
            if (u != null) {
                out.add(new Variant(h, u));
            }
        }
        out.sort((x, y) -> y.height() - x.height());
        return out;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String s = node.asText(null);
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    /** gear_name 中的像素高度（adaptive_1080_0 → 1080），解析不出返回 0 */
    private static int gearHeight(String gearName) {
        Matcher m = GEAR_HEIGHT.matcher(gearName == null ? "" : gearName);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** 从 url_list 中挑浏览器可显示的图片（封面默认 heic，浏览器不支持，签名的直链也不可换扩展名） */
    private String pickImageUrl(JsonNode node) {
        JsonNode list = node.path("url_list");
        if (!list.isArray()) {
            return null;
        }
        for (JsonNode u : list) {
            String s = u.asText("");
            String low = s.toLowerCase(Locale.ROOT);
            int q = low.indexOf('?');
            String path = q > 0 ? low.substring(0, q) : low;
            if (path.endsWith(".jpeg") || path.endsWith(".jpg") || path.endsWith(".webp") || path.endsWith(".png")) {
                return s;
            }
        }
        return null;
    }

    private String firstUrl(JsonNode node) {
        JsonNode list = node.path("url_list");
        return list.isArray() && list.size() > 0 ? list.get(0).asText(null) : null;
    }

    /** 元数据探测（预解析用），与 YtDlpClient.ProbeResult 对齐 */
    public YtDlpClient.ProbeResult probe(String url) {
        DouyinInfo info = resolve(url);
        String desc = info.desc() != null && !info.desc().isBlank() ? info.desc()
                : (info.title() != null && info.title().length() > 40 ? info.title() : null);
        return new YtDlpClient.ProbeResult(info.title(), info.durationSec(), info.cover(), "douyin_mobile", null,
                info.authorName(), info.authorId(), info.createTime(), null, desc); // 抖音无 license 概念
    }

    /** 下载时长控制：与 yt-dlp 元数据超时对齐 */
    public Duration timeout() {
        return Duration.ofSeconds(20);
    }
}
