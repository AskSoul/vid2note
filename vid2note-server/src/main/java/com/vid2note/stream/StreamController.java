package com.vid2note.stream;

import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.SrtUtil;
import com.vid2note.config.AppProperties;
import com.vid2note.file.SignedUrlService;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 在线播放流代理（F8 增强）：浏览器 <video> 请求本端签名地址，
 * 后端实时从平台 CDN 拉流转发——不落盘、支持 Range（拖动进度条必需）。
 * 平台 CDN 需要 Referer/UA 头，浏览器无法直连，因此必须经此代理。
 * 清晰度：q 参数指定档位上限（1080/720/480/360，缺省 720），按档位解析并缓存 CDN 直链。
 */
@RestController
public class StreamController {

    private static final Logger log = LoggerFactory.getLogger(StreamController.class);

    private final SignedUrlService signedUrlService;
    private final VideoTaskMapper taskMapper;
    private final StreamResolveService resolveService;
    private final VideoMuxService videoMuxService;
    private final AppProperties props;

    public StreamController(SignedUrlService signedUrlService, VideoTaskMapper taskMapper,
                            StreamResolveService resolveService,
                            VideoMuxService videoMuxService, AppProperties props) {
        this.signedUrlService = signedUrlService;
        this.taskMapper = taskMapper;
        this.resolveService = resolveService;
        this.videoMuxService = videoMuxService;
        this.props = props;
    }

    @GetMapping("/api/tasks/{taskId}/stream/{kind}")
    public void stream(@PathVariable long taskId,
                       @PathVariable String kind,
                       @RequestParam(required = false) String token,
                       @RequestParam(required = false) Integer q,
                       @RequestHeader(value = "Range", required = false) String range,
                       HttpServletRequest request,
                       HttpServletResponse response) {
        if (!"video".equals(kind)) {
            response.setStatus(404);
            return;
        }
        Optional<Long> uid = signedUrlService.verify(token, taskId, "stream.video");
        if (uid.isEmpty()) {
            response.setStatus(403);
            return;
        }
        VideoTask task = taskMapper.selectById(taskId);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus()) || task.getSourceUrl() == null) {
            response.setStatus(404);
            return;
        }

        YtDlpClient.CookieSpec cookie = videoMuxService.cookieFor(uid.get(), task);
        String rawCookie = videoMuxService.cookieStrFor(uid.get(), task);
        try {
            proxy(task, cookie, rawCookie, range, request, response, false, kind, normalizeQ(q));
        } catch (BizException e) {
            response.setStatus(502);
        } catch (Exception e) {
            // 客户端中断播放属正常情况
            log.debug("流代理结束: taskId={}, {}", taskId, e.getMessage());
        }
    }

    /** 清晰度档位归一收口到 VideoMuxService（下载合流共用） */
    private static int normalizeQ(Integer q) {
        return VideoMuxService.normalizeQ(q);
    }

    private void proxy(VideoTask task, YtDlpClient.CookieSpec cookie, String rawCookie, String range,
                       HttpServletRequest request, HttpServletResponse response,
                       boolean forceRefresh, String kind, int q) throws Exception {
        String cdnUrl = forceRefresh
                ? forceResolve(task, cookie, rawCookie, q)
                : resolveService.videoUrlFor(task, cookie, rawCookie, q);

        HttpURLConnection conn;
        boolean proxyEgress = com.vid2note.common.util.Platforms.needsProxy(task.getPlatform())
                && props.getYtdlpProxy() != null && !props.getYtdlpProxy().isBlank();
        if (proxyEgress) {
            // 被墙平台（YouTube/TikTok/Twitch）直链可能绑定解析出口 IP，回源也走同一代理
            URI pu = URI.create(props.getYtdlpProxy().trim());
            java.net.Proxy px = new java.net.Proxy(java.net.Proxy.Type.HTTP,
                    new java.net.InetSocketAddress(pu.getHost(), pu.getPort() > 0 ? pu.getPort() : 80));
            conn = (HttpURLConnection) URI.create(cdnUrl).toURL().openConnection(px);
        } else {
            conn = (HttpURLConnection) URI.create(cdnUrl).toURL().openConnection();
        }
        // Referer：平台自己的主页最稳；generic 等未知站点不发 Referer（错误的 Referer 反而可能被 CDN 拒）
        switch (task.getPlatform() == null ? "" : task.getPlatform()) {
            case "youtube" -> conn.setRequestProperty("Referer", "https://www.youtube.com/");
            case "douyin" -> conn.setRequestProperty("Referer", "https://www.douyin.com/");
            case "weibo" -> conn.setRequestProperty("Referer", "https://weibo.com/");
            case "toutiao" -> conn.setRequestProperty("Referer", "https://www.toutiao.com/");
            case "tiktok" -> conn.setRequestProperty("Referer", "https://www.tiktok.com/");
            case "vimeo" -> conn.setRequestProperty("Referer", "https://vimeo.com/");
            case "twitch" -> conn.setRequestProperty("Referer", "https://www.twitch.tv/");
            case "twitter" -> conn.setRequestProperty("Referer", "https://x.com/");
            case "instagram" -> conn.setRequestProperty("Referer", "https://www.instagram.com/");
            case "facebook" -> conn.setRequestProperty("Referer", "https://www.facebook.com/");
            case "wechat_finder" -> conn.setRequestProperty("Referer", "https://channels.weixin.qq.com/");
            case "generic" -> { /* 不发 Referer */ }
            default -> conn.setRequestProperty("Referer", "https://www.bilibili.com/"); // B站/小红书
        }
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36");
        if (range != null && !range.isBlank()) {
            conn.setRequestProperty("Range", range);
        }
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(30_000);
        conn.setInstanceFollowRedirects(true);

        int status = conn.getResponseCode();
        if (status == 403 && !forceRefresh) {
            // 直链过期 → 强制重解析一次
            resolveService.invalidate(task.getId());
            conn.disconnect();
            proxy(task, cookie, rawCookie, range, request, response, true, kind, q);
            return;
        }
        if (status >= 400) {
            response.setStatus(502);
            return;
        }

        response.setStatus(status);
        String contentType = conn.getContentType();
        if ("video".equals(kind) && (contentType == null || contentType.contains("octet-stream"))) {
            contentType = "video/mp4"; // 平台 CDN 返回 octet-stream，<video> 需要明确的媒体类型
        }
        response.setContentType(contentType == null ? "video/mp4" : contentType);
        String contentRange = conn.getHeaderField("Content-Range");
        if (contentRange != null) {
            response.setHeader("Content-Range", contentRange);
        }
        String contentLength = conn.getHeaderField("Content-Length");
        if (contentLength != null) {
            response.setContentLengthLong(Long.parseLong(contentLength));
        }
        response.setHeader("Accept-Ranges", "bytes");

        try (InputStream in = conn.getInputStream(); OutputStream out = response.getOutputStream()) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                out.flush();
            }
        } finally {
            conn.disconnect();
        }
    }

    private String forceResolve(VideoTask task, YtDlpClient.CookieSpec cookie, String rawCookie, int q) {
        resolveService.invalidate(task.getId());
        return resolveService.videoUrlFor(task, cookie, rawCookie, q);
    }

    // ================= 视频下载（合流后管道输出，不落盘） =================

    /**
     * GET /api/tasks/{id}/download/video?token=&q=&fmt=
     * 链接任务：ffmpeg 把平台视频流（在线，q=清晰度档位上限 1080/720/480/360，缺省 720）+ 本地音轨
     * 合流直接管道输出，磁盘零占用；fmt=容器格式 mp4/mkv/ts（-c copy 只换容器不重编码，缺省 mp4）。
     * 上传任务：直接下发本地源文件（固定原画质，q/fmt 不适用）。
     */
    @GetMapping("/api/tasks/{taskId}/download/{kind}")
    public void download(@PathVariable long taskId,
                         @PathVariable String kind,
                         @RequestParam(required = false) String token,
                         @RequestParam(required = false) Integer q,
                         @RequestParam(required = false) String fmt,
                         HttpServletResponse response) throws Exception {
        if (!"video".equals(kind)) {
            response.setStatus(404);
            return;
        }
        Optional<Long> uid = signedUrlService.verify(token, taskId, "download.video");
        if (uid.isEmpty()) {
            response.setStatus(403);
            return;
        }
        VideoTask task = taskMapper.selectById(taskId);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            response.setStatus(404);
            return;
        }
        String videoFmt = VideoMuxService.normalizeVideoFmt(fmt);

        // 上传任务：源文件本身就含音视频，直接下发（扩展名按真实容器，避免 mkv 源被标成 .mp4）
        if (task.getTaskType() != null && task.getTaskType() == VideoTask.TYPE_UPLOAD
                && task.getFileDir() != null) {
            Path source = findSource(Path.of(task.getFileDir()));
            if (source == null) {
                response.setStatus(404);
                return;
            }
            String srcExt = extOf(source.getFileName().toString());
            setDownloadHeaders(task.getTitle(), srcExt, uploadMimeOf(srcExt), response);
            response.setContentLengthLong(Files.size(source));
            try (InputStream in = Files.newInputStream(source)) {
                in.transferTo(response.getOutputStream());
            }
            return;
        }

        // 链接任务：视频流（在线）+ 本地音轨 → ffmpeg 拷贝合流 → 管道输出（逻辑抽到 VideoMuxService，批量打包 zip 共用）
        setDownloadHeaders(task.getTitle(), videoFmt, VideoMuxService.contentTypeOfFmt(videoFmt), response);
        Path audio = task.getFileDir() == null ? null : Path.of(task.getFileDir()).resolve("audio.m4a");
        if (audio == null || !Files.isRegularFile(audio)) {
            response.setStatus(404);
            response.getWriter().write("音轨尚未生成，请等任务完成后再下载");
            return;
        }
        String videoUrl = videoMuxService.resolveVideoUrl(uid.get(), task, normalizeQ(q));
        VideoMuxService.MuxResult r = videoMuxService.muxTo(uid.get(), task, videoUrl, response.getOutputStream(), videoFmt);
        if (r.exitCode() != 0) {
            log.warn("视频下载合流异常: taskId={}, exit={}, stderr={}", taskId, r.exitCode(), r.stderr());
        }
    }

    /** 下载响应头：文件名=任务标题+扩展名，Content-Disposition attachment */
    private static void setDownloadHeaders(String title, String ext, String contentType, HttpServletResponse response) {
        String filename = sanitizeFilename(title) + "." + ext;
        response.setContentType(contentType);
        response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + SrtUtil.urlEncode(filename));
    }

    private static String extOf(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot >= 0 ? filename.substring(dot + 1).toLowerCase() : "";
    }

    /** 上传任务源文件 MIME（扩展名=上传白名单格式） */
    private static String uploadMimeOf(String ext) {
        return switch (ext) {
            case "mp4" -> "video/mp4";
            case "mkv" -> "video/x-matroska";
            case "mov" -> "video/quicktime";
            case "flv" -> "video/x-flv";
            case "webm" -> "video/webm";
            case "ts" -> "video/mp2t";
            case "mp3" -> "audio/mpeg";
            case "m4a" -> "audio/mp4";
            case "wav" -> "audio/wav";
            default -> "application/octet-stream";
        };
    }

    private static Path findSource(Path dir) {
        try (var list = Files.list(dir)) {
            return list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("source."))
                    .findFirst().orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private static String sanitizeFilename(String name) {
        String clean = (name == null || name.isBlank() ? "video" : name)
                .replaceAll("[\\\\/:*?\"<>|\\r\\n]", " ").trim();
        return clean.length() > 80 ? clean.substring(0, 80) : clean;
    }
}
