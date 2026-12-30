package com.vid2note.follow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.config.AppProperties;
import com.vid2note.pipeline.YtDlpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 创作者主页视频列表探测（#47，flat 列表 diff 用）。
 *
 * 为什么不复用建任务→下载链：现有 yt-dlp 调用全部硬编码 --no-playlist + 单文件输出模板
 * （纯列表 URL 会逐集下载互相覆盖），关注检查只需要「有哪些视频」这条轻量信息。
 *
 * 平台可行性（2026-12-05 容器内实测）：
 *  · B站：BilibiliSpaceVideo 可用，但**匿名连续请求必被风控**（同 UP 主第一次成功、第二次即 352/412）；
 *    必须带用户 Cookie + 限频 + 失败退避，且在页面入口引导去 Cookie 管理重新扫码。
 *  · YouTube：频道列表最稳，通常免 Cookie；被墙环境走配置的代理。
 *  · 抖音/小红书主页列表 yt-dlp 支持不可靠，不承诺；快手/视频号无可靠接口，不做。
 */
@Service
public class CreatorListProbe {

    private static final Logger log = LoggerFactory.getLogger(CreatorListProbe.class);

    private final AppProperties props;
    private final ObjectMapper om;

    public CreatorListProbe(AppProperties props, ObjectMapper om) {
        this.props = props;
        this.om = om;
    }

    /** 列表条目。
     *
     * 2026-12-06：加 duration / publishEpoch —— 用户反馈「YouTube 回填的视频没有时长和发布时间」。
     * 实测发现 **YouTube 的 flat 列表自带 duration**（B站 不带），原来 ListItem 只有 id/url/title，
     * 这个信息被丢掉了，只能靠后面逐条 probe 补，而 YouTube 的 probe 走代理极慢（实测 2 条 34 秒），
     * 于是代码干脆跳过了 → YouTube 的时长/发布时间恒为 NULL。
     * 现在把 flat 里能拿到的直接带出来存库，不再额外请求。
     * B站 flat 两者都没有（duration=-1/0，timestamp 无），仍由 enrichDetails 逐条补。 */
    public record ListItem(String videoId, String url, String title, Long duration, Long publishEpoch,
                          String cover) {
        /** 兼容旧调用（无时长/时间时用） */
        public ListItem(String videoId, String url, String title) {
            this(videoId, url, title, null, null, null);
        }
        public ListItem(String videoId, String url, String title, Long duration, Long publishEpoch) {
            this(videoId, url, title, duration, publishEpoch, null);
        }
    }

    /**
     * 拉取创作者主页最近的视频列表（flat，不下载）。
     *
     * @param platform bilibili / youtube
     * @param creatorUid B站=uid；YouTube=channelId(@handle 亦可)
     * @param limit 最多取多少条（回填条数；日常检查用较小值即可）
     * @param cookie yt-dlp Cookie（B站必需，YouTube 可选）
     * @param proxy 代理（YouTube 被墙环境用）
     */
    public List<ListItem> listRecent(String platform, String creatorUid, int limit,
                                     YtDlpClient.CookieSpec cookie, String proxy) {
        String url = creatorHomeUrl(platform, creatorUid);
        List<String> cmd = new ArrayList<>();
        cmd.add(cmdBinary());
        cmd.add("--flat-playlist");
        cmd.add("-J");
        cmd.add("--playlist-end");
        cmd.add(String.valueOf(Math.max(1, limit)));
        if (cookie != null && cookie.netscapeFile() != null) {
            cmd.add("--cookies");
            cmd.add(cookie.netscapeFile().toString());
        }
        if (proxy != null && !proxy.isBlank()) {
            cmd.add("--proxy");
            cmd.add(proxy.trim());
        }
        // ★2026-12-06：让 YouTube 的 flat 列表带上发布时间。
        // 默认 flat 的 timestamp/upload_date 恒为 null（只有 duration），要拿时间就得逐条访问视频页，
        // 而 YouTube 走代理极慢（实测 2 条 34 秒）——这是「YouTube 回填的视频没有发布时间」的根因。
        // 实测加 youtubetab:approximate_date 后 flat 直接给出 timestamp（按天精度的近似值），
        // 零额外请求。注意：该参数只对 youtubetab 提取器有效，B站 加了会被忽略（无副作用）。
        if (Platforms.YOUTUBE.equals(platform)) {
            cmd.add("--extractor-args");
            cmd.add("youtubetab:approximate_date");
        }
        cmd.add("--no-warnings");
        cmd.add(url);

        StringBuilder out = new StringBuilder();
        StringBuilder err = new StringBuilder();
        int code = exec(cmd, out, err);
        if (code != 0) {
            String e = err.toString();
            // 风控/登录失效给可操作的提示（关注页会直接展示这句话）
            if (e.contains("412") || e.contains("Request is blocked")) {
                throw new BizException("B站风控拦截（412），请稍后再试或在 Cookie 管理里重新扫码登录");
            }
            if (e.contains("352")) {
                throw new BizException("B站风控拦截（352），请稍后再试");
            }
            if (e.toLowerCase().contains("sign in") || e.contains("login")) {
                throw new BizException("需要登录 Cookie，请到 Cookie 管理里扫码登录后重试");
            }
            // 2026-12-06：把两类最常见的「环境性失败」翻成人话——原来都落到「获取创作者视频列表失败：」+原始
            // stderr 首行，被卡片截断成「ER...」，用户看不出是代理没开还是网络问题（实测截图即此现象）。
            String low = e.toLowerCase();
            if (low.contains("proxy") || low.contains("tunnel connection failed")
                    || low.contains("connection refused") || low.contains("failed to connect")) {
                throw new BizException("网络代理不可用（YouTube 需代理），请确认代理已开启后重试");
            }
            if (low.contains("timed out") || low.contains("timeout")) {
                throw new BizException("请求超时，请稍后重试");
            }
            throw new BizException("获取创作者视频列表失败：" + firstLine(e));
        }
        try {
            JsonNode root = om.readTree(out.toString());
            List<ListItem> items = new ArrayList<>();
            JsonNode entries = root.path("entries");
            if (!entries.isArray()) {
                return items;
            }
            for (JsonNode en : entries) {
                String id = en.path("id").asText(null);
                if (id == null || id.isBlank()) continue;
                String u = en.path("url").asText(null);
                if (u == null || u.isBlank()) u = videoUrl(platform, id);
                // flat 条目多数无 title（B站 flat 也没有）；有就用，没有留空由调用方补
                String t = en.path("title").asText(null);
                if (t != null && ("[Private video]".equals(t) || "[Deleted video]".equals(t))) continue;
                // YouTube flat 自带 duration（秒）；timestamp/upload_date 在 flat 里通常为 null，
                // 所以发布时间这里多半仍是 null，由调用方决定是否补。
                Long dur = null;
                JsonNode dj = en.path("duration");
                if (dj.isNumber() && dj.asLong() > 0) dur = dj.asLong();
                Long pub = null;
                JsonNode ts = en.path("timestamp");
                if (ts.isNumber() && ts.asLong() > 0) pub = ts.asLong();
                else {
                    JsonNode rt = en.path("release_timestamp");
                    if (rt.isNumber() && rt.asLong() > 0) pub = rt.asLong();
                    else {
                        // 兜底：upload_date "20261128" 形态
                        String ud = en.path("upload_date").asText(null);
                        if (ud != null && ud.length() == 8) {
                            try {
                                java.time.LocalDate d = java.time.LocalDate.parse(ud,
                                        java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
                                pub = d.atStartOfDay(java.time.ZoneId.systemDefault())
                                        .toEpochSecond();
                            } catch (Exception ignored) { /* 发布时间解析失败保持默认值 */
                            }
                        }
                    }
                }
                // 2026-12-06：YouTube flat 自带缩略图（实测每条约 2 张：360x202 / 720x404），
                // 取最大尺寸那张。B站 flat 通常没有（有也是低质），交给 enrichDetails 补。
                String cover = null;
                JsonNode thumbsArr = en.path("thumbnails");
                if (thumbsArr.isArray() && thumbsArr.size() > 0) {
                    JsonNode best = null;
                    int bestArea = 0;
                    for (JsonNode th : thumbsArr) {
                        String tu = th.path("url").asText(null);
                        if (tu == null || tu.isBlank()) continue;
                        int area = th.path("width").asInt(0) * th.path("height").asInt(0);
                        if (area >= bestArea) { best = th; bestArea = area; }
                    }
                    if (best != null) cover = best.path("url").asText(null);
                }
                items.add(new ListItem(id, u, t, dur, pub, cover));
            }
            return items;
        } catch (Exception ex) {
            throw new BizException("创作者视频列表解析失败");
        }
    }

    /** 播放列表条目（2026-12-26 合集订阅）：entryIndex 为播放列表自然顺序（0-based）。 */
    public record PlaylistEntry(String videoId, String url, String title, Long duration, Long publishEpoch,
                                String cover) {
    }

    /** 播放列表元信息 */
    public record PlaylistInfo(String title, String ownerUid, String ownerName, String cover, Integer total) {
    }

    public record PlaylistPage(PlaylistInfo info, List<PlaylistEntry> entries) {
    }

    /** 拉取 YouTube 播放列表（flat，不下载，按播放列表自然顺序，最多 limit 条）。 */
    public PlaylistPage probePlaylist(String listUrl, int limit, YtDlpClient.CookieSpec cookie, String proxy) {
        List<String> cmd = new ArrayList<>();
        cmd.add(cmdBinary());
        cmd.add("--flat-playlist");
        cmd.add("-J");
        cmd.add("--playlist-end");
        cmd.add(String.valueOf(Math.max(1, limit)));
        if (cookie != null && cookie.netscapeFile() != null) {
            cmd.add("--cookies");
            cmd.add(cookie.netscapeFile().toString());
        }
        if (proxy != null && !proxy.isBlank()) {
            cmd.add("--proxy");
            cmd.add(proxy.trim());
        }
        cmd.add("--no-warnings");
        cmd.add(listUrl);
        StringBuilder out = new StringBuilder();
        StringBuilder err = new StringBuilder();
        int code = exec(cmd, out, err);
        if (code != 0) {
            throw new BizException(playlistFailMessage(err.toString()));
        }
        try {
            JsonNode root = om.readTree(out.toString());
            return parsePlaylistPage(root);
        } catch (Exception ex) {
            throw new BizException("播放列表解析失败");
        }
    }

    private String playlistFailMessage(String e) {
        String low = e == null ? "" : e.toLowerCase();
        if (low.contains("412") || low.contains("request is blocked")) {
            return "B站风控拦截（412），请稍后再试或在 Cookie 管理里重新扫码登录";
        }
        if (low.contains("352")) return "B站风控拦截（352），请稍后再试";
        if (low.contains("sign in") || low.contains("login")) {
            return "需要登录 Cookie，请到 Cookie 管理里扫码登录后重试";
        }
        if (low.contains("proxy") || low.contains("tunnel connection failed")
                || low.contains("connection refused") || low.contains("failed to connect")) {
            return "网络代理不可用（YouTube 需代理），请确认代理已开启后重试";
        }
        if (low.contains("timed out") || low.contains("timeout")) return "请求超时，请稍后重试";
        return "获取播放列表失败：" + firstLine(e);
    }

    private PlaylistPage parsePlaylistPage(JsonNode root) {
        List<PlaylistEntry> entries = new ArrayList<>();
        JsonNode arr = root.path("entries");
        if (arr.isArray()) {
            for (JsonNode en : arr) {
                PlaylistEntry entry = parsePlaylistEntry(en);
                if (entry != null) entries.add(entry);
            }
        }
        String name = root.path("title").asText(null);
        String ownerName = firstNonBlank(root.path("channel").asText(null),
                root.path("uploader").asText(null), root.path("creator").asText(null));
        String ownerUid = firstNonBlank(root.path("channel_id").asText(null),
                root.path("uploader_id").asText(null));
        String cover = firstNonBlank(root.path("thumbnail").asText(null),
                bestThumb(root.path("thumbnails")));
        if (cover == null && !entries.isEmpty()) cover = entries.get(0).cover();
        int total = root.path("playlist_count").asInt(0);
        if (total <= 0) total = entries.size();
        PlaylistInfo info = new PlaylistInfo(name, ownerUid, ownerName, cover, total);
        return new PlaylistPage(info, entries);
    }

    private PlaylistEntry parsePlaylistEntry(JsonNode en) {
        String id = en.path("id").asText(null);
        if (id == null || id.isBlank()) return null;
        String title = en.path("title").asText(null);
        if ("[Private video]".equals(title) || "[Deleted video]".equals(title)) return null;
        String url = firstNonBlank(en.path("url").asText(null), videoUrl(Platforms.YOUTUBE, id));
        Long duration = null;
        JsonNode dj = en.path("duration");
        if (dj.isNumber() && dj.asLong() > 0) duration = dj.asLong();
        Long publishEpoch = parsePlaylistEpoch(en);
        String cover = bestThumb(en.path("thumbnails"));
        return new PlaylistEntry(id, url, title, duration, publishEpoch, cover);
    }

    private Long parsePlaylistEpoch(JsonNode en) {
        JsonNode ts = en.path("timestamp");
        if (ts.isNumber() && ts.asLong() > 0) return ts.asLong();
        JsonNode rt = en.path("release_timestamp");
        if (rt.isNumber() && rt.asLong() > 0) return rt.asLong();
        String ud = en.path("upload_date").asText(null);
        if (ud == null || ud.length() != 8) return null;
        try {
            return java.time.LocalDate.parse(ud, java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                    .atStartOfDay(java.time.ZoneId.systemDefault()).toEpochSecond();
        } catch (Exception ignored) { log.debug("解析发布日期失败: {}", ignored.getClass().getSimpleName());
            return null;
        }
    }

    private String bestThumb(JsonNode thumbs) {
        if (thumbs == null || !thumbs.isArray() || thumbs.size() == 0) return null;
        String best = null;
        int bestArea = 0;
        for (JsonNode th : thumbs) {
            String url = th.path("url").asText(null);
            if (url == null || url.isBlank()) continue;
            int area = th.path("width").asInt(0) * th.path("height").asInt(0);
            if (area >= bestArea) { best = url; bestArea = area; }
        }
        return best;
    }

    private static String firstNonBlank(String... vals) {
        for (String v : vals) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    /** 频道/创作者元信息（#47 2026-12-05-6：粘贴主页链接时补全名称）。
     *  只读 flat 列表顶层的 channel/channel_id，不碰视频条目，最轻。 */
    public record CreatorInfo(String name, String uid, String avatar) {
    }

    /** 拉创作者主页的「人」信息（YouTube 频道名在 flat JSON 顶层；B站走 spaceInfo 另行处理） */
    public CreatorInfo probeCreator(String platform, String creatorUid, YtDlpClient.CookieSpec cookie, String proxy) {
        if (!Platforms.YOUTUBE.equals(platform)) {
            return null; // B站由 BilibiliClient.spaceInfo 负责
        }
        String url = creatorHomeUrl(platform, creatorUid);
        List<String> cmd = new ArrayList<>();
        cmd.add(cmdBinary());
        cmd.add("--flat-playlist");
        cmd.add("-J");
        cmd.add("--playlist-end");
        cmd.add("1");
        if (cookie != null && cookie.netscapeFile() != null) {
            cmd.add("--cookies");
            cmd.add(cookie.netscapeFile().toString());
        }
        if (proxy != null && !proxy.isBlank()) {
            cmd.add("--proxy");
            cmd.add(proxy.trim());
        }
        cmd.add("--no-warnings");
        cmd.add(url);
        StringBuilder out = new StringBuilder();
        StringBuilder err = new StringBuilder();
        if (exec(cmd, out, err) != 0) {
            return null;
        }
        try {
            JsonNode root = om.readTree(out.toString());
            String name = root.path("channel").asText(null);
            String id = root.path("channel_id").asText(null);
            // ★2026-12-06 修正：原来取 thumbnails[0]，那是**频道横幅（banner）**而不是头像！
            // 实测 @madmoneylabs 的 flat JSON：thumbnails[0..5] 是 1060x175 ~ 2560x424 的横幅图，
            // [6] 无宽高，[7] 才是 900x900 的方形头像（URL 特征 s900-c-k-c0x00ffffff-no-rj）。
            // 用户截图里的「头像拿到是背景图」正是此因。
            //
            // 选择规则（从后往前找方形图）：
            //   ① 优先 width==height 且 >= 88（头像典型 176/900；88 是 YouTube 最小头像档）
            //   ② 其次看 URL 里是否带头像专属签名片段（-c-k-c0x00ffffff-no-rj / =s<pixel>）
            //   ③ 都找不到时退回最后一个条目（数组末尾通常是头像，横幅在前）
            // 注意：`channel_thumbnail` 字段恒为 NA，别用。
            String avatar = null;
            JsonNode thumbs = root.path("thumbnails");
            if (thumbs.isArray() && thumbs.size() > 0) {
                JsonNode square = null;
                JsonNode byUrlHint = null;
                for (JsonNode t : thumbs) {
                    String u = t.path("url").asText("");
                    int w = t.path("width").asInt(0);
                    int h = t.path("height").asInt(0);
                    if (w > 0 && w == h && w >= 88) square = t; // 保留最后一个（最大尺寸）
                    if (byUrlHint == null && (u.contains("-no-rj") || u.contains("=s176")
                            || u.contains("=s900"))) {
                        byUrlHint = t;
                    }
                }
                if (square != null) avatar = square.path("url").asText(null);
                else if (byUrlHint != null) avatar = byUrlHint.path("url").asText(null);
                else avatar = thumbs.get(thumbs.size() - 1).path("url").asText(null);
            }
            if (name == null && id == null) return null;
            return new CreatorInfo(name, id != null ? id : creatorUid, avatar);
        } catch (Exception e) { log.debug("解析创作者信息失败: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    /** 创作者主页 URL：B站用 /video 子页（只要投稿视频，不含动态/收藏） */
    public static String creatorHomeUrl(String platform, String creatorUid) {
        if (Platforms.BILIBILI.equals(platform)) {
            return "https://space.bilibili.com/" + creatorUid + "/video";
        }
        if (Platforms.YOUTUBE.equals(platform)) {
            // channelId（UC 开头）走 /channel/，@handle 直接拼
            return creatorUid.startsWith("UC")
                    ? "https://www.youtube.com/channel/" + creatorUid + "/videos"
                    : "https://www.youtube.com/" + creatorUid + "/videos";
        }
        throw new BizException("暂不支持的平台：" + platform);
    }

    private static String videoUrl(String platform, String videoId) {
        if (Platforms.BILIBILI.equals(platform)) {
            return videoId.startsWith("BV")
                    ? "https://www.bilibili.com/video/" + videoId
                    : "https://www.bilibili.com/video/av" + videoId;
        }
        if (Platforms.YOUTUBE.equals(platform)) {
            return "https://www.youtube.com/watch?v=" + videoId;
        }
        return videoId;
    }

    private String cmdBinary() {
        String bin = props.getYtdlpBin();
        return bin == null || bin.isBlank() ? "yt-dlp" : bin;
    }

    private int exec(List<String> cmd, StringBuilder out, StringBuilder err) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().put("PYTHONIOENCODING", "utf-8");
            Process p = pb.start();
            Thread t1 = new Thread(() -> pump(p.getInputStream(), out));
            Thread t2 = new Thread(() -> pump(p.getErrorStream(), err));
            t1.start();
            t2.start();
            int timeoutSec = props.getPipeline() == null ? 60 : Math.max(30, props.getPipeline().getMetadataTimeoutSeconds());
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                err.append("\n[超时] 列表获取超过 ").append(timeoutSec).append("s");
                return -1;
            }
            t1.join(2000);
            t2.join(2000);
            return p.exitValue();
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            err.append(e.getMessage());
            return -1;
        }
    }

    private static void pump(java.io.InputStream in, StringBuilder sb) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        } catch (IOException ignored) {
            /* 进程被杀时读流会抛，忽略 */
        }
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        for (String line : s.split("\\R")) {
            if (!line.isBlank()) return line.length() > 160 ? line.substring(0, 160) : line;
        }
        return "";
    }
}