package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.config.AppProperties;
import com.vid2note.file.FileStorageService;
import com.vid2note.pipeline.FfmpegClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.stream.VideoMuxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 上架素材原画视频本地化（2026-11-13）：链接任务上架时异步下载完整视频（无高度上限，avc 优先保浏览器兼容）
 * 存任务目录 video.mp4 并登记 TaskArtifact.VIDEO；note() 对平台任务据此改发本地文件直链（单媒体原画带声，
 * 与 zip 导入/上传任务同路径），下载失败回退 CDN 代理流（重上架可补）。
 * 单线程串行队列：多期上架按序下载，避免并发大文件挤占带宽；重上架幂等（已有产物跳过）。
 * 2026-11-14 改手动触发：上架/启动不再自动下载，入口=管理后台已上架清单「下载」（downloadLocal）。
 */
@Service
public class PlatformVideoFetchService {

    private static final Logger log = LoggerFactory.getLogger(PlatformVideoFetchService.class);

    private final VideoTaskMapper taskMapper;
    private final TaskArtifactMapper artifactMapper;
    private final FileStorageService storage;
    private final YtDlpClient ytDlp;
    private final FfmpegClient ffmpeg;
    private final VideoMuxService videoMux;
    private final AppProperties props;

    /** 串行下载队列（守护线程，随 JVM 退出）+ 入队去重 */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "platform-video-fetch");
        t.setDaemon(true);
        return t;
    });
    private final Set<Long> queued = ConcurrentHashMap.newKeySet();

    public PlatformVideoFetchService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper,
                                     FileStorageService storage, YtDlpClient ytDlp, FfmpegClient ffmpeg,
                                     VideoMuxService videoMux, AppProperties props) {
        this.taskMapper = taskMapper;
        this.artifactMapper = artifactMapper;
        this.storage = storage;
        this.ytDlp = ytDlp;
        this.ffmpeg = ffmpeg;
        this.videoMux = videoMux;
        this.props = props;
    }

    /** 上架后调用：链接任务且缺 VIDEO 产物或缺 cover.jpg 封面时入队串行补齐；返回是否入队（false=非链接任务/已齐/已在队列） */
    public boolean enqueueIfMissing(VideoTask t) {
        if (t == null || t.getTaskType() == null || t.getTaskType() != VideoTask.TYPE_LINK
                || t.getSourceUrl() == null || t.getSourceUrl().isBlank()) {
            return false;
        }
        if ((hasVideoArtifact(t.getId()) && hasCover(t)) || !queued.add(t.getId())) {
            return false;
        }
        worker.execute(() -> {
            try {
                fetch(t.getId());
            } catch (Exception e) {
                log.warn("上架素材原画视频下载失败（播放回退代理流，重上架可补）: taskId={}", t.getId(), e);
            } finally {
                queued.remove(t.getId());
            }
        });
        return true;
    }

    /**
     * 启动自愈（2026-11-14 上午加、同日移除）：被已上架清单「手动下载」替代——上架与启动都不再自动下载，
     * 是否本地化由管理员在清单按需点击（避免启动即全量下载，与「自选是否下载」语义冲突）。
     */

    public boolean hasVideoArtifact(long taskId) {
        return artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, TaskArtifact.VIDEO)
                .last("LIMIT 1")) != null;
    }

    /** 下载队列中（enqueueIfMissing 已入队未跑完）——清单「删除本地视频」据此拦截，防删后 worker 回写产物 */
    public boolean isQueued(long taskId) {
        return queued.contains(taskId);
    }

    /** 删除本地原画（2026-11-14 清单「本地」点击删除）：删 VIDEO 产物行 + video.* 文件（cover.jpg 保留）；
     *  播放回退代理流，可再次入队下载补回。调用方须先 isQueued 拦截（队列中删除会被 worker 回写） */
    public void removeVideoArtifact(long taskId) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null) {
            return;
        }
        artifactMapper.delete(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, TaskArtifact.VIDEO));
        Path dir = storage.taskDir(t.getUserId(), taskId);
        try (var list = Files.list(dir)) {
            list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("video."))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) { /* 删除临时文件失败可忽略 */
                        }
                    });
        } catch (Exception e) {
            log.warn("删除本地原画文件失败（产物行已删，重下载会清理）: taskId={}", taskId, e);
        }
    }

    /** 封面已落盘？（library()/note() 只看 cover.jpg 存在性，无产物登记） */
    private boolean hasCover(VideoTask t) {
        return Files.isRegularFile(storage.taskDir(t.getUserId(), t.getId()).resolve("cover.jpg"));
    }

    private void fetch(long taskId) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || t.getSourceUrl() == null) {
            return;
        }
        boolean needVideo = !hasVideoArtifact(taskId);
        boolean needCover = !hasCover(t);
        if (!needVideo && !needCover) {
            return; // 双保险：排队期间可能已由重上架补齐
        }
        Path dir = storage.ensureTaskDir(t.getUserId(), taskId);
        if (needVideo) {
            cleanVideoPartials(dir);
            YtDlpClient.CookieSpec cookie = videoMux.cookieFor(t.getUserId(), t);
            String proxy = Platforms.needsProxy(t.getPlatform()) ? props.getYtdlpProxy() : null;
            ytDlp.downloadBestVideo(t.getSourceUrl(), dir, cookie, null, proxy);
            Path out = findVideoFile(dir);
            if (out == null) {
                throw new BizException("下载完成但未找到 video.* 产物");
            }
            // mp4 快速流化重排（moov 前置，Range 播放秒开）；失败保留原文件不阻断
            if (out.getFileName().toString().endsWith(".mp4")) {
                try {
                    Path fast = dir.resolve("video-fast.mp4");
                    ffmpeg.remuxFaststart(out, fast);
                    Files.move(fast, out, StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception e) {
                    log.warn("faststart 重排失败，保留原文件: taskId={}", taskId, e);
                }
            }
            upsertArtifact(taskId, out.toString());
            log.info("上架素材原画视频本地化完成: taskId={}, file={}", taskId, out.getFileName());
        }
        if (needCover) {
            fetchCover(t, dir);
        }
    }

    /**
     * 封面落盘（2026-11-13 封面加载优化）：拉取任务登记的 coverUrl 存 cover.jpg（素材库/播放器 poster 全走本地，
     * 浏览器不再直连外站 CDN——YouTube i.ytimg.com 等无代理不可达的封面由此解决）；
     * 拉取失败（无代理/防盗链/超时）且 video.mp4 已存在时 ffmpeg 抽帧兜底；都失败仅告警不影响视频/上架。
     *
     * 2026-12-06 #69 提为 public：CoverThumbService 在生成缩略图时，若任务目录还没有 cover.jpg
     * （存量链接任务/封面落盘失败的任务），先用它补一次原图，再缩放出 cover-s.jpg。
     *
     * @return 是否最终存在 cover.jpg
     */
    public boolean fetchCover(VideoTask t, Path dir) {
        String url = t.getCoverUrl();
        if (url != null && !url.isBlank()) {
            try {
                byte[] img = fetchImage(url.trim(), t.getPlatform());
                if (img != null && img.length > 0) {
                    Files.write(dir.resolve("cover.jpg"), img);
                    log.info("封面落盘成功: taskId={}, bytes={}", t.getId(), img.length);
                    return true;
                }
            } catch (Exception e) {
                log.warn("封面拉取失败（尝试抽帧兜底）: taskId={}, {}", t.getId(), e.getMessage());
            }
        }
        try {
            Path video = dir.resolve("video.mp4");
            if (Files.isRegularFile(video)) {
                ffmpeg.extractCover(video, dir.resolve("cover.jpg"));
                log.info("封面抽帧兜底成功: taskId={}", t.getId());
                return Files.isRegularFile(dir.resolve("cover.jpg"));
            } else {
                log.warn("封面落盘跳过（无远程 URL 且无本地视频）: taskId={}", t.getId());
            }
        } catch (Exception e) {
            log.warn("封面抽帧兜底失败: taskId={}, {}", t.getId(), e);
        }
        return Files.isRegularFile(dir.resolve("cover.jpg"));
    }

    /** 拉取图片字节：needsProxy 平台走 yt-dlp 同款 HTTP 代理（i.ytimg.com 国内直连不通）；
     *  SSRF 防护与 cover-proxy 同口径（拒绝回环/内网地址）；Referer 按平台伪装防盗链 */
    private byte[] fetchImage(String url, String platform) throws Exception {
        java.net.URI uri = java.net.URI.create(url);
        String scheme = uri.getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme) || uri.getHost() == null) {
            return null;
        }
        for (java.net.InetAddress addr : java.net.InetAddress.getAllByName(uri.getHost())) {
            if (addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isAnyLocalAddress()
                    || addr.isLinkLocalAddress()) {
                return null;
            }
        }
        java.net.Proxy proxy = java.net.Proxy.NO_PROXY;
        if (Platforms.needsProxy(platform) && props.getYtdlpProxy() != null && !props.getYtdlpProxy().isBlank()) {
            try {
                java.net.URI p = java.net.URI.create(props.getYtdlpProxy());
                proxy = new java.net.Proxy(java.net.Proxy.Type.HTTP,
                        new java.net.InetSocketAddress(p.getHost(), p.getPort()));
            } catch (Exception e) {
                log.warn("封面代理地址解析失败，直连尝试: {}", e.getMessage());
            }
        }
        HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection(proxy);
        String referer = switch (platform == null ? "" : platform) {
            case "bilibili" -> "https://www.bilibili.com/";
            case "douyin" -> "https://www.douyin.com/";
            case "xhs" -> "https://www.xiaohongshu.com/";
            case "youtube" -> "https://www.youtube.com/";
            default -> "";
        };
        if (!referer.isEmpty()) {
            conn.setRequestProperty("Referer", referer);
        }
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36");
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(15_000);
        conn.setInstanceFollowRedirects(true);
        if (conn.getResponseCode() != 200) {
            return null;
        }
        String contentType = conn.getContentType();
        if (contentType == null || !contentType.startsWith("image/")) {
            return null;
        }
        try (InputStream in = conn.getInputStream();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[32 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1 && total < 10L * 1024 * 1024) {
                out.write(buf, 0, n);
                total += n;
            }
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    /** 清半截残留：上次失败可能留下 video.part / video.f*.mp4 等中间文件 */
    private void cleanVideoPartials(Path dir) {
        try (var list = Files.list(dir)) {
            list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("video."))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) { /* 删除临时文件失败可忽略 */
                        }
                    });
        } catch (Exception e) {
            log.warn("清理 video 残留失败: taskId={}, {}", taskId(dir), e.getMessage());
        }
    }

    private static long taskId(Path dir) {
        try {
            return Long.parseLong(dir.getFileName().toString());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static Path findVideoFile(Path dir) {
        try (var list = Files.list(dir)) {
            return list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("video."))
                    .findFirst().orElse(null);
        } catch (Exception e) {
            throw new BizException("扫描 video 产物失败：" + e.getMessage());
        }
    }

    private void upsertArtifact(long taskId, String path) {
        TaskArtifact existing = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId).eq(TaskArtifact::getType, TaskArtifact.VIDEO));
        if (existing != null) {
            existing.setPath(path);
            artifactMapper.updateById(existing);
        } else {
            TaskArtifact a = new TaskArtifact();
            a.setTaskId(taskId);
            a.setType(TaskArtifact.VIDEO);
            a.setPath(path);
            a.setCreatedAt(LocalDateTime.now());
            artifactMapper.insert(a);
        }
    }
}
