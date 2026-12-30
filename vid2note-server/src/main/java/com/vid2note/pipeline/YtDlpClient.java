package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.common.util.SrtUtil;
import com.vid2note.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * yt-dlp 子进程封装（技术文档 §5.1）：
 * 元数据探测 -J / 音频流下载 -f ba/b；用户 Cookie 注入（B站充电/抖音风控）；
 * 失败分类（网络/需登录/不支持/风控）。
 */
@Service
public class YtDlpClient {

    private static final Logger log = LoggerFactory.getLogger(YtDlpClient.class);
    private static final Pattern PROGRESS = Pattern.compile("\\[download]\\s+([\\d.]+)%");
    private static final Pattern PERCENT_LINE = Pattern.compile("^\\[download]\\s+([\\d.]+)%");

    private final AppProperties props;
    private final ObjectMapper om;

    public YtDlpClient(AppProperties props, ObjectMapper om) {
        this.props = props;
        this.om = om;
    }

    /** license=来源许可原文（2026-11-16 新增；仅 YouTube 下发「Creative Commons …」或缺失，其余平台 null） */
    /** 元数据探测结果（#60 2026-12-04：补 author/published/description，供播放器「视频信息」页签）。
     *  authorId/uploadDate/description 均可为 null（平台不提供或本地任务）。 */
    public record ProbeResult(String title, Double duration, String thumbnail, String extractor, String license,
                              String authorName, String authorId, Long publishEpoch, String uploadDate,
                              String description) {
    }

    /** 字幕探测结果：bestLang 为选中的最优字幕轨道（无可用字幕时为 null），fromAuto 标记自动字幕 */
    public record CaptionProbe(String title, Double duration, String thumbnail,
                               String language, String bestLang, boolean fromAuto) {
    }

    /**
     * 字幕轨道探测（-J）：返回元数据 + 最优字幕语言。
     * 优先级：人工字幕 > 自动字幕原文 > 翻译轨道；zh > en > 其他；排除弹幕轨道。
     */
    public CaptionProbe probeCaptions(String url, CookieSpec cookie, AtomicBoolean cancel, String proxy) {
        List<String> cmd = baseCmd();
        addCookieArgs(cmd, cookie);
        addProxy(cmd, proxy);
        addPotArgs(cmd, url);
        cmd.add("-J");
        cmd.add("--no-playlist");
        cmd.add(url);

        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        int code = execWithYoutubeFallback(cmd, url, Duration.ofSeconds(props.getPipeline().getMetadataTimeoutSeconds()),
                line -> stdout.append(line).append('\n'), stderr, cancel);
        if (code != 0) {
            throw classify(stderr.toString(), "字幕探测失败");
        }
        try {
            JsonNode json = om.readTree(stdout.toString());
            String language = json.path("language").asText(null);
            String topLang = language == null ? null : stripRegion(language);

            String best = null;
            double bestScore = Double.MAX_VALUE;
            boolean bestAuto = false;
            for (String lang : trackLangs(json.path("subtitles"))) {
                double score = captionScore(lang, topLang, false);
                if (score < bestScore) {
                    bestScore = score;
                    best = lang;
                    bestAuto = false;
                }
            }
            for (String lang : trackLangs(json.path("automatic_captions"))) {
                double score = captionScore(lang, topLang, true);
                if (score < bestScore) {
                    bestScore = score;
                    best = lang;
                    bestAuto = true;
                }
            }
            return new CaptionProbe(json.path("title").asText(null),
                    json.hasNonNull("duration") ? json.get("duration").asDouble() : null,
                    json.path("thumbnail").asText(null), language, best, bestAuto);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("字幕探测解析失败");
        }
    }

    /** 字幕轨道 lang key 列表（排除 B 站弹幕轨道） */
    private static List<String> trackLangs(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node.isObject()) {
            node.fieldNames().forEachRemaining(lang -> {
                if (!"danmaku".equalsIgnoreCase(lang)) {
                    out.add(lang);
                }
            });
        }
        return out;
    }

    /** 字幕轨道打分（越小越优）：翻译轨道 +10，自动字幕 +2，zh +0 / en +0.5 / 其他 +1 */
    private static double captionScore(String lang, String topLang, boolean auto) {
        double score = auto ? 2 : 0;
        if (auto && topLang != null && !sameLanguage(lang, topLang)) {
            score += 10; // 英文视频的 zh-Hans 等机翻轨道，宁要原文交给 LLM 理解
        }
        if (lang.startsWith("zh")) {
            return score;
        }
        return lang.startsWith("en") ? score + 0.5 : score + 1;
    }

    private static boolean sameLanguage(String a, String b) {
        String sa = stripRegion(a);
        String sb = stripRegion(b);
        return sa.startsWith(sb) || sb.startsWith(sa);
    }

    private static String stripRegion(String lang) {
        int i = lang.indexOf('-');
        return i > 0 ? lang.substring(0, i) : lang;
    }

    /** Cookie 注入方式：Netscape 文件（--cookies）或 Cookie 头（--add-headers） */
    public record CookieSpec(Path netscapeFile, String header) {
    }

    // ================= 链接处理 =================

    /** 短链展开（b23.tv / v.douyin.com / xhslink.com 30x 重定向） */
    public String resolveUrl(String url) {
        if (!Platforms.isShortLink(url)) {
            return url;
        }
        try {
            String current = url;
            for (int hop = 0; hop < 5; hop++) {
                HttpURLConnection conn = (HttpURLConnection) URI.create(current).toURL().openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(10_000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)");
                int code = conn.getResponseCode();
                String loc = conn.getHeaderField("Location");
                String hopUrl = conn.getURL().toExternalForm();
                conn.disconnect();
                boolean redirect = (code == 301 || code == 302 || code == 303 || code == 307 || code == 308)
                        && loc != null && !loc.isBlank();
                if (!redirect) {
                    if (hop > 0) {
                        log.info("短链已展开: {} -> {}", url, hopUrl);
                    }
                    return hopUrl;
                }
                current = URI.create(hopUrl).resolve(loc).toString();
            }
            return current;
        } catch (Exception e) {
            log.warn("短链展开失败，使用原链接: {}", e.getMessage());
            return url;
        }
    }

    // ================= 元数据探测 =================

    /** yt-dlp -J：返回标题/时长/封面；失败抛出已分类的异常 */
    private static String firstNonBlank(String... vals) {
        for (String v : vals) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    public ProbeResult probe(String url, CookieSpec cookie, AtomicBoolean cancel, String proxy) {
        List<String> cmd = baseCmd();
        addCookieArgs(cmd, cookie);
        addProxy(cmd, proxy);
        addPotArgs(cmd, url);
        cmd.add("-J");
        cmd.add("--no-playlist");
        cmd.add(url);

        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        int code = execWithYoutubeFallback(cmd, url, Duration.ofSeconds(props.getPipeline().getMetadataTimeoutSeconds()),
                line -> stdout.append(line).append('\n'), stderr, cancel);
        if (code != 0) {
            throw classify(stderr.toString(), "元数据获取失败");
        }
        try {
            JsonNode json = om.readTree(stdout.toString());
            String title = json.path("title").asText(null);
            Double duration = json.hasNonNull("duration") ? json.get("duration").asDouble() : null;
            String thumbnail = json.path("thumbnail").asText(null);
            String extractor = json.path("extractor_key").asText(null);
            String license = json.path("license").asText(null);
            // #60：作者（uploader/channel）、发布时间（timestamp 优先，其次 upload_date yyyyMMdd）、简介
            String authorName = firstNonBlank(json.path("uploader").asText(null),
                    json.path("channel").asText(null), json.path("creator").asText(null));
            String authorId = firstNonBlank(json.path("channel_id").asText(null),
                    json.path("uploader_id").asText(null));
            Long publishEpoch = json.hasNonNull("timestamp") ? json.get("timestamp").asLong() : null;
            String uploadDate = json.path("upload_date").asText(null);
            String description = json.path("description").asText(null);
            return new ProbeResult(title, duration, thumbnail, extractor, license,
                    authorName, authorId, publishEpoch, uploadDate, description);
        } catch (Exception e) {
            throw new BizException("元数据解析失败");
        }
    }

    // ================= 字幕下载 =================

    /**
     * 下载指定语言的字幕原始文件（json3/vtt/平台原生格式），不落视频。
     * 失败返回 null（调用方回退语音转写链路，不判任务失败）。
     */
    public Path downloadSubtitle(String url, Path outDir, String lang, CookieSpec cookie,
                                 AtomicBoolean cancel, String proxy) {
        List<String> cmd = baseCmd();
        addCookieArgs(cmd, cookie);
        addProxy(cmd, proxy);
        addPotArgs(cmd, url);
        cmd.add("--skip-download");
        cmd.add("--write-subs");
        cmd.add("--write-auto-subs");
        cmd.add("--no-playlist");
        cmd.add("--sub-langs");
        cmd.add(lang);
        cmd.add("--sub-format");
        cmd.add("json3/vtt/best");
        cmd.add("-o");
        cmd.add(outDir.resolve("sub.%(ext)s").toString());
        cmd.add(url);

        StringBuilder stderr = new StringBuilder();
        int code = execWithYoutubeFallback(cmd, url,
                Duration.ofSeconds(props.getPipeline().getMetadataTimeoutSeconds()), line -> {
                }, stderr, cancel);
        if (code != 0) {
            log.warn("字幕下载失败: lang={}, stderr={}", lang,
                    SrtUtil.stripAnsi(stderr.toString()).trim());
            return null;
        }
        try (Stream<Path> list = Files.list(outDir)) {
            return list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("sub.")
                            && !p.getFileName().toString().endsWith(".part"))
                    .findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    // ================= 音频下载 =================

    public interface DownloadProgress {
        void onProgress(double percent);
    }

    /**
     * 优先仅下载音频流（F4.2）；不可用时回退整段视频。
     * 超时按时长动态控制；cancel 置位时强杀子进程。
     * 最佳音频流下载失败（个别 CDN 节点不通）时自动降级低码率音频重试一次。
     */
    public void downloadAudio(String url, Path outDir, CookieSpec cookie,
                              DownloadProgress progress, AtomicBoolean cancel, String proxy) {
        List<String> selectors = List.of("ba/b", "ba[abr<=100]/worstaudio/b");
        BizException last = null;
        for (int i = 0; i < selectors.size(); i++) {
            // --no-part 直写最终文件名：上一选择器/上次失败运行可能留下半截 source.*，先清掉，
            // 防止降级选择器成功后目录里同时存在半截与完整文件（findSource 可能取到半截文件转写出缺尾文稿）
            cleanPartials(outDir);
            List<String> cmd = baseCmd();
            addCookieArgs(cmd, cookie);
            addProxy(cmd, proxy);
            addPotArgs(cmd, url);
            cmd.add("-f");
            cmd.add(selectors.get(i));
            cmd.add("--no-playlist");
            cmd.add("--newline");
            cmd.add("--no-part");
            // DASH 分段流（YouTube 等）并发拉分片；单文件流（B站）自动忽略
            cmd.add("--concurrent-fragments");
            cmd.add("4");
            cmd.add("-o");
            cmd.add(outDir.resolve("source.%(ext)s").toString());
            cmd.add(url);

            long timeoutSec = props.getPipeline().getDownloadTimeoutMinutes() * 60L;
            StringBuilder stderr = new StringBuilder();
            int code = execWithYoutubeFallback(cmd, url, Duration.ofSeconds(timeoutSec), line -> {
                String pct = SrtUtil.matchGroup(SrtUtil.stripAnsi(line), PROGRESS);
                if (pct != null && progress != null) {
                    try {
                        progress.onProgress(Double.parseDouble(pct));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }, stderr, cancel);
            if (code == 0) {
                return;
            }
            last = classify(stderr.toString(), "视频下载失败");
            if (i == 0) {
                log.warn("最佳音频流下载失败，降级低码率音频重试: {}", last.getMessage());
            }
        }
        throw last;
    }

    /**
     * 下载最佳视频+音频合流文件（原画档，上架素材本地化用）：无高度上限取平台最高可播 H.264 档
     * （B站/抖音/YouTube 的 avc 档多为 1080P——更高档通常是 HEVC/VP9，进不了选择器），无 avc 平台回退最佳合成档。
     * 输出 video.mp4（--merge-output-format mp4）；不清理目录残留（半截清理由调用方负责，防误删音轨产物）。
     */
    public void downloadBestVideo(String url, Path outDir, CookieSpec cookie, AtomicBoolean cancel, String proxy) {
        List<String> cmd = baseCmd();
        addCookieArgs(cmd, cookie);
        addProxy(cmd, proxy);
        addPotArgs(cmd, url);
        cmd.add("-f");
        cmd.add("bv*[vcodec^=avc]+ba/b");
        cmd.add("--merge-output-format");
        cmd.add("mp4");
        cmd.add("--no-playlist");
        cmd.add("--newline");
        cmd.add("--no-part");
        // DASH 分段流（YouTube 等）并发拉分片；单文件流（B站）自动忽略
        cmd.add("--concurrent-fragments");
        cmd.add("4");
        cmd.add("-o");
        cmd.add(outDir.resolve("video.%(ext)s").toString());
        cmd.add(url);

        long timeoutSec = props.getPipeline().getDownloadTimeoutMinutes() * 60L;
        StringBuilder stderr = new StringBuilder();
        int code = execWithYoutubeFallback(cmd, url, Duration.ofSeconds(timeoutSec),
                line -> { }, stderr, cancel);
        if (code != 0) {
            throw classify(stderr.toString(), "原画视频下载失败");
        }
    }

    private void cleanPartials(Path outDir) {
        try (java.util.stream.Stream<Path> list = Files.list(outDir)) {
            list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("source."))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }

    // ================= 流式播放地址解析（F8 增强：在线播放原视频，不落盘） =================

    public record StreamCandidates(String videoUrl, String audioUrl) {
    }

    /**
     * 解析在线播放流地址：优先 H.264 ≤maxHeight 纯视频流（浏览器兼容）。
     * maxHeight 为清晰度档位上限（360/480/720/1080；0=原画，无高度上限取平台最高可播 H.264 档）；平台无该档位时 yt-dlp 自动回落到最近可用档。
     * B 站为 DASH 分离流（无合成格式），返回 videoUrl（无声）——音频由已下载的本地音轨承担。
     * 若平台存在合成格式（vcodec+acodec），audioUrl 为 null 表示合流。
     */
    public StreamCandidates resolveStream(String url, CookieSpec cookie, AtomicBoolean cancel, String proxy, int maxHeight) {
        List<String> cmd = baseCmd();
        addCookieArgs(cmd, cookie);
        addProxy(cmd, proxy);
        addPotArgs(cmd, url);
        cmd.add("-J");
        cmd.add("--no-playlist");
        cmd.add("-f");
        cmd.add(maxHeight > 0
                ? "bv*[vcodec^=avc][height<=" + maxHeight + "]+ba/b"
                : "bv*[vcodec^=avc]+ba/b");
        cmd.add(url);

        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        int code = execWithYoutubeFallback(cmd, url, Duration.ofSeconds(props.getPipeline().getMetadataTimeoutSeconds()),
                line -> stdout.append(line).append('\n'), stderr, cancel);
        if (code != 0) {
            throw classify(stderr.toString(), "视频流地址解析失败");
        }
        try {
            JsonNode json = om.readTree(stdout.toString());
            JsonNode requested = json.path("requested_formats");
            if (requested.isArray() && requested.size() >= 2) {
                String video = null;
                String audio = null;
                for (JsonNode f : requested) {
                    if (!"none".equals(f.path("vcodec").asText("none")) && video == null) {
                        video = f.path("url").asText(null);
                    } else if (!"none".equals(f.path("acodec").asText("none")) && audio == null) {
                        audio = f.path("url").asText(null);
                    }
                }
                if (video != null) {
                    return new StreamCandidates(video, audio);
                }
            }
            // 合成格式兜底（其他平台）：acodec/vcodec 为 null=元数据未标（头条等不少站点如此，mp4 实际带声），
            // 只有显式 "none" 才算无声/无声频；否则头条这类 muxed mp4 会被误拒（2026-11-09 实测）
            String rootUrl = json.path("url").asText(null);
            String rootV = json.path("vcodec").isNull() || json.path("vcodec").isMissingNode()
                    ? null : json.path("vcodec").asText(null);
            String rootA = json.path("acodec").isNull() || json.path("acodec").isMissingNode()
                    ? null : json.path("acodec").asText(null);
            if (rootUrl != null && !"none".equals(rootV) && !"none".equals(rootA)) {
                return new StreamCandidates(rootUrl, null);
            }
            throw new BizException("未找到可用的视频流格式");
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("视频流地址解析失败");
        }
    }

    /**
     * 构造 Cookie 注入方式：一律落成 Netscape 文件（--cookies）。
     * 关键：yt-dlp 提取器（如 B 站 is_logged_in）从 cookiejar 读 SESSDATA，
     * --add-headers 的 Cookie 头不进 cookiejar → 头格式必须转换为 Cookie 文件，否则充电视频只解析到试看。
     */
    public static CookieSpec buildCookieSpec(String cookie, Path dir) {
        if (cookie == null || cookie.isBlank()) {
            return null;
        }
        try {
            Files.createDirectories(dir);
            Path file = dir.resolve("user_cookies.txt");
            if (cookie.startsWith("# Netscape") || cookie.lines().anyMatch(l -> l.startsWith("# HttpOnly_"))) {
                Files.writeString(file, cookie);
            } else {
                // 头字符串（name=value; ...）→ Netscape 格式，双域写入（B 站/抖音通用）
                StringBuilder sb = new StringBuilder("# Netscape HTTP Cookie File\n");
                long exp = System.currentTimeMillis() / 1000 + 30L * 24 * 3600;
                for (String part : cookie.replace("\r", "").split(";\n?")) {
                    part = part.trim();
                    int eq = part.indexOf('=');
                    if (part.isEmpty() || eq <= 0) {
                        continue;
                    }
                    String name = part.substring(0, eq).trim();
                    String value = part.substring(eq + 1).trim();
                    if (name.isEmpty() || value.isEmpty()) {
                        continue;
                    }
                    sb.append(".bilibili.com\tTRUE\t/\tTRUE\t").append(exp).append('\t')
                            .append(name).append('\t').append(value).append('\n');
                    sb.append(".douyin.com\tTRUE\t/\tTRUE\t").append(exp).append('\t')
                            .append(name).append('\t').append(value).append('\n');
                    // YouTube 风控过验证需要 youtube.com 域；部分会话态 Cookie 在 .google.com
                    sb.append(".youtube.com\tTRUE\t/\tTRUE\t").append(exp).append('\t')
                            .append(name).append('\t').append(value).append('\n');
                    sb.append(".google.com\tTRUE\t/\tTRUE\t").append(exp).append('\t')
                            .append(name).append('\t').append(value).append('\n');
                }
                Files.writeString(file, sb.toString());
            }
            return new CookieSpec(file, null);
        } catch (IOException e) {
            // 写文件失败才退回头注入（功能受限）
            return new CookieSpec(null, cookie.replace("\r", "").replace("\n", "; "));
        }
    }

    // ================= 进程执行 =================

    /** YouTube 免 Cookie：注入 PO Token 提供器（bgutil）参数；未配置或非 YouTube 链接时不加 */
    private void addPotArgs(List<String> cmd, String url) {
        if (!isYoutube(url)) {
            return;
        }
        String potUrl = props.getYtdlpPotUrl();
        if (potUrl == null || potUrl.isBlank()) {
            return;
        }
        cmd.add("--extractor-args");
        cmd.add("youtubepot-bgutilhttp:base_url=" + potUrl.trim());
    }

    /** YouTube 风控兜底：默认客户端被「Sign in to confirm」拦截时改用 android 客户端重试一次
     *  （不走网页 BotGuard 校验；实测时灵时不灵，作为 PO Token 提供器的补充）。 */
    private int execWithYoutubeFallback(List<String> cmd, String url, Duration timeout,
                                        Consumer<String> stdoutLine, StringBuilder stderr, AtomicBoolean cancel) {
        int code = exec(cmd, timeout, stdoutLine, stderr, cancel);
        if (code == 0 || !isYoutube(url) || cmd.contains("youtube:player_client=android")) {
            return code;
        }
        String err = SrtUtil.stripAnsi(stderr.toString()).toLowerCase();
        if (!err.contains("sign in to confirm")) {
            return code;
        }
        log.info("YouTube 风控拦截，改用 android 客户端重试: {}", url);
        List<String> retry = new ArrayList<>(cmd);
        retry.add("--extractor-args");
        retry.add("youtube:player_client=android");
        stderr.setLength(0);
        return exec(retry, timeout, stdoutLine, stderr, cancel);
    }

    private static boolean isYoutube(String url) {
        return url != null && (url.contains("youtube.com") || url.contains("youtu.be"));
    }

    private int exec(List<String> cmd, Duration timeout, Consumer<String> stdoutLine,
                     StringBuilder stderr, AtomicBoolean cancel) {
        log.debug("执行: {}", String.join(" ", cmd));
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            Process p = pb.start();

            Thread errThread = new Thread(() -> pump(p.getErrorStream(), stderr::append));
            errThread.setDaemon(true);
            errThread.start();

            try (BufferedReader out = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = out.readLine()) != null) {
                    if (cancel != null && cancel.get()) {
                        p.destroy();
                        throw new BizException("TASK_CANCELLED");
                    }
                    stdoutLine.accept(line);
                }
            }
            if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                p.destroy();
                if (!p.waitFor(5, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
                throw new BizException("处理超时（" + timeout.toMinutes() + " 分钟），请重试或减小任务规模");
            }
            errThread.join(2000);
            return p.exitValue();
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("处理被中断");
        } catch (Exception e) {
            throw new BizException("无法启动 yt-dlp：" + e.getMessage());
        }
    }

    private static void pump(InputStream in, Consumer<String> sink) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sink.accept(line + "\n");
            }
        } catch (Exception ignored) { /* 行回调失败可忽略 */
        }
    }

    private List<String> baseCmd() {
        List<String> cmd = new ArrayList<>();
        cmd.add(props.getYtdlpBin());
        cmd.add("--no-warnings");
        // 快速失败：个别 CDN 节点不通时 10 次默认重试会卡 5 分钟，缩短暴露时间
        cmd.add("--socket-timeout");
        cmd.add("15");
        cmd.add("--retries");
        cmd.add("3");
        return cmd;
    }

    private void addCookieArgs(List<String> cmd, CookieSpec cookie) {
        if (cookie == null) {
            return;
        }
        if (cookie.netscapeFile() != null && Files.isRegularFile(cookie.netscapeFile())) {
            cmd.add("--cookies");
            cmd.add(cookie.netscapeFile().toString());
        } else if (cookie.header() != null && !cookie.header().isBlank()) {
            cmd.add("--add-headers");
            cmd.add("Cookie: " + cookie.header().replace("\n", " ").trim());
        }
    }

    /** 被墙平台（YouTube 等）经代理访问；proxy 为空则直连 */
    private void addProxy(List<String> cmd, String proxy) {
        if (proxy != null && !proxy.isBlank()) {
            cmd.add("--proxy");
            cmd.add(proxy.trim());
        }
    }

    // ================= 错误分类（F4.3） =================

    public static BizException classify(String stderr, String prefix) {
        String s = SrtUtil.stripAnsi(stderr == null ? "" : stderr).toLowerCase();
        if (s.contains("fresh cookies") || s.contains("cookies are needed") || s.contains("login")
                || s.contains("sign in") || s.contains("sign-in") || s.contains("请登录")) {
            return new BizException(prefix + "：该视频需要登录，请在「设置 → Cookie管理」中配置对应平台的 Cookie 后重试");
        }
        if (s.contains("unsupported url") || s.contains("no video formats") || s.contains("unable to extract")) {
            return new BizException(prefix + "：平台不支持或链接解析失败，可尝试本地下载后上传");
        }
        if (s.contains("429") || s.contains("403") || s.contains("risk") || s.contains("captcha")
                || s.contains("滑动验证") || s.contains("风控")) {
            return new BizException(prefix + "：平台风控拦截，请稍后重试或配置 Cookie");
        }
        if (s.contains("timed out") || s.contains("timeout") || s.contains("connection")
                || s.contains("network") || s.contains("unreachable") || s.contains("resolve")) {
            return new BizException(prefix + "：网络异常，请检查网络后重试");
        }
        String tail = stderr == null ? "" : stderr.trim();
        String last = tail.isEmpty() ? "未知错误" : tail.substring(Math.max(0, tail.length() - 300));
        return new BizException(prefix + "：" + last);
    }
}
