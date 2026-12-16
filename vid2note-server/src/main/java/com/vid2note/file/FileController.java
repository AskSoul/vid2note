package com.vid2note.file;

import com.vid2note.pipeline.FfmpegClient;
import com.vid2note.task.TaskArtifact;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * 文件下发：签名 URL 鉴权 + Range 分段（视频拖动进度条必需）。
 * 该端点 permitAll，安全性由签名 URL 保证（只有任务属主能取得签名）。
 * 直接流式写出（ResourceRegion 转换器对 audio/mp4 等预设类型支持不全）。
 * 附加 fmt=mp3 参数（不参与签名，与视频下载 q 同模式）：音频转码下发，播放器「音频」下载用。
 */
@RestController
public class FileController {

    private static final Logger log = LoggerFactory.getLogger(FileController.class);

    private final FileStorageService storage;
    private final SignedUrlService signedUrlService;
    private final com.vid2note.task.TaskService taskService;
    private final FfmpegClient ffmpegClient;

    private static final Map<String, String> MEDIA_TYPES = Map.ofEntries(
            Map.entry("mp4", "video/mp4"),
            Map.entry("mkv", "video/x-matroska"),
            Map.entry("mov", "video/quicktime"),
            Map.entry("webm", "video/webm"),
            Map.entry("flv", "video/x-flv"),
            Map.entry("m4a", "audio/mp4"),
            Map.entry("mp3", "audio/mpeg"),
            Map.entry("wav", "audio/wav"),
            Map.entry("srt", "application/x-subrip"),
            Map.entry("json", "application/json"),
            Map.entry("md", "text/markdown"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("png", "image/png"),
            Map.entry("webp", "image/webp"),
            Map.entry("gif", "image/gif"),
            Map.entry("vtt", "text/vtt"));

    public FileController(FileStorageService storage, SignedUrlService signedUrlService,
                          com.vid2note.task.TaskService taskService, FfmpegClient ffmpegClient) {
        this.storage = storage;
        this.signedUrlService = signedUrlService;
        this.taskService = taskService;
        this.ffmpegClient = ffmpegClient;
    }

    @GetMapping("/api/files/{taskId}/{filename}")
    public void serve(@PathVariable long taskId,
                      @PathVariable String filename,
                      @RequestParam(required = false) String token,
                      @RequestParam(required = false) String fmt,
                      @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                      HttpServletRequest request,
                      HttpServletResponse response) throws IOException {
        if (filename.contains("/") || filename.contains("\\") || filename.contains("..")) {
            response.sendError(400, "bad filename");
            return;
        }
        Optional<Long> uid = signedUrlService.verify(token, taskId, filename);
        if (uid.isEmpty()) {
            response.sendError(403, "invalid token");
            return;
        }
        Path path = storage.taskDir(uid.get(), taskId).resolve(filename).normalize();
        if (!Files.isRegularFile(path)) {
            // 平台内容（2026-11-13 修复）：签名 token 的 uid=查看者（买家看平台上架任务），任务文件在属主目录——
            // 按 token uid 拼路径必然 404（封面 cover.jpg / 本地原画 video.mp4 全命中），改按属主目录兜底
            Path byOwner = taskService.taskFileOf(taskId, filename);
            if (byOwner != null && Files.isRegularFile(byOwner)) {
                path = byOwner;
            }
        }
        if (!Files.isRegularFile(path)) {
            // 本地媒体库引用模式（2026-10-25）：source 产物登记在挂载目录内（不复制入任务目录，
            // 文件名为原始文件名而非 source.ext），任务目录找不到且与 SOURCE 产物同名时按登记路径下发；
            // 签名 token 仍按 taskId+filename 校验归属
            String src = taskService.artifactPathOf(taskId, TaskArtifact.SOURCE);
            if (src != null && Path.of(src).getFileName().toString().equals(filename)
                    && Files.isRegularFile(Path.of(src))) {
                path = Path.of(src);
            }
        }
        if (!Files.isRegularFile(path)) {
            response.sendError(404);
            return;
        }

        // fmt=mp3|m4a|wav（#63 2026-12-04 扩展；附加参数不参与签名，与视频下载 q 同模式）：
        // 音频转码下发，源扩展名与目标一致时直接下发（零转码）。
        // 转码输出长度未知不支持 Range（下载场景浏览器不发 Range）；转码失败输出可能截断，与视频合流同为流式产物
        String targetFmt = fmt == null ? "" : fmt.toLowerCase();
        boolean isAudioFmt = targetFmt.equals("mp3") || targetFmt.equals("m4a") || targetFmt.equals("wav");
        if (isAudioFmt && !targetFmt.equals(ext(filename))) {
            String mime = MEDIA_TYPES.getOrDefault(targetFmt, MediaType.APPLICATION_OCTET_STREAM_VALUE);
            response.setContentType(mime);
            boolean ok;
            if (targetFmt.equals("mp3")) {
                ok = ffmpegClient.transcodeMp3(path, response.getOutputStream());
            } else {
                ok = ffmpegClient.transcodeAudio(path, targetFmt, response.getOutputStream());
            }
            if (!ok) {
                log.warn("音频 {} 转码下发异常: taskId={}, file={}", targetFmt, taskId, filename);
            }
            return;
        }

        long length = Files.size(path);
        String type = MEDIA_TYPES.getOrDefault(ext(filename), MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setContentType(type);
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        if (filename.toLowerCase().endsWith(".srt")) {
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"subtitle.srt\"");
        }
        // 图片类（封面等）加缓存头 + ETag 协商（2026-11-13 封面加载优化）：签名 URL 已按 1h 网格稳定，
        // 浏览器缓存 1h 内直接命中；跨网格用 ETag 弱校验回 304，不再全量回源
        if (type.startsWith("image/") && range == null) {
            String etag = "\"" + Files.getLastModifiedTime(path).toMillis() + "-" + length + "\"";
            response.setHeader(HttpHeaders.ETAG, etag);
            response.setHeader(HttpHeaders.CACHE_CONTROL, "private, max-age=3600");
            if (etag.equals(request.getHeader(HttpHeaders.IF_NONE_MATCH))) {
                response.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
                return;
            }
        }

        Optional<long[]> opt = parseRange(range, length);
        if (opt.isPresent()) {
            long start = opt.get()[0];
            long end = opt.get()[1];
            response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + length);
            response.setContentLengthLong(end - start + 1);
            try (InputStream in = Files.newInputStream(path)) {
                in.skipNBytes(start);
                copy(in, response.getOutputStream(), end - start + 1);
            }
        } else {
            response.setContentLengthLong(length);
            Files.copy(path, response.getOutputStream());
        }
    }

    private static void copy(InputStream in, OutputStream out, long len) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long remaining = len;
        while (remaining > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n < 0) {
                break;
            }
            out.write(buf, 0, n);
            remaining -= n;
        }
    }

    /** 解析 Range 头；无效/无 Range 返回 empty（整文件下发） */
    private static Optional<long[]> parseRange(String range, long length) {
        if (range == null || !range.startsWith("bytes=") || length == 0) {
            return Optional.empty();
        }
        try {
            String spec = range.substring("bytes=".length());
            int dash = spec.indexOf('-');
            if (dash < 0) {
                return Optional.empty();
            }
            String s = spec.substring(0, dash).trim();
            String e = spec.substring(dash + 1).trim();
            long start;
            long end;
            if (s.isEmpty()) {
                // bytes=-N：末尾 N 字节
                start = Math.max(0, length - Long.parseLong(e));
                end = length - 1;
            } else {
                start = Long.parseLong(s);
                end = e.isEmpty() ? length - 1 : Long.parseLong(e);
            }
            end = Math.min(end, length - 1);
            if (start < 0 || start > end) {
                return Optional.empty();
            }
            return Optional.of(new long[]{start, end});
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    private static String ext(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase();
    }
}
