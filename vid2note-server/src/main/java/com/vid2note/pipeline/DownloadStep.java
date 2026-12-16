package com.vid2note.pipeline;

import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * 步骤1：链接解析与音频下载（F4）。上传任务天然跳过（source 产物已登记）。
 * 进度映射：全局 0~55%（全局 0-5 预解析，5-55 下载）。
 */
@Component
@Order(10)
public class DownloadStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(DownloadStep.class);

    private final YtDlpClient ytDlp;
    private final DouyinClient douyinClient;
    private final BilibiliClient bilibiliClient;
    private final com.vid2note.config.AppProperties props;
    private final com.vid2note.drive.DriveService driveService;
    private final com.vid2note.task.TaskService taskService;

    public DownloadStep(YtDlpClient ytDlp, DouyinClient douyinClient, BilibiliClient bilibiliClient,
                        com.vid2note.config.AppProperties props,
                        com.vid2note.drive.DriveService driveService,
                        com.vid2note.task.TaskService taskService) {
        this.ytDlp = ytDlp;
        this.douyinClient = douyinClient;
        this.bilibiliClient = bilibiliClient;
        this.props = props;
        this.driveService = driveService;
        this.taskService = taskService;
    }

    @Override
    public String name() {
        return "download";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        return ctx.ops().hasArtifact(TaskArtifact.SOURCE);
    }

    @Override
    public void run(TaskContext ctx) {
        ctx.checkCancelled();
        ctx.ops().status(TaskStatus.DOWNLOADING, 2, "解析链接…");

        boolean netdisk = Platforms.NETDISK.equals(ctx.getTask().getPlatform());
        boolean douyin = Platforms.DOUYIN.equals(ctx.getTask().getPlatform());
        boolean bilibili = Platforms.BILIBILI.equals(ctx.getTask().getPlatform());

        if (netdisk) {
            downloadNetdisk(ctx);
        } else if (douyin) {
            // 抖音：Argus 风控下 yt-dlp 不可用，走移动端接口拿元数据 + CDN 直链（免 Cookie）
            DouyinClient.DouyinInfo info;
            try {
                info = douyinClient.resolve(ctx.getTask().getSourceUrl());
            } catch (BizException e) {
                log.warn("抖音任务解析失败: taskId={}, reason={}", ctx.taskId(), e.getMessage());
                throw new BizException("抖音解析失败：" + e.getMessage() + "；也可把视频保存到本地后用「上传视频」");
            }
            if (info.title() != null || info.durationSec() != null || info.cover() != null) {
                ctx.ops().updateMeta(info.title(), info.cover(), info.durationSec());
            }
            ctx.checkCancelled();
            ctx.ops().status(TaskStatus.DOWNLOADING, 5, "下载视频流…");
            try {
                ytDlp.downloadAudio(info.videoUrl(), Path.of(ctx.getTask().getFileDir()), null,
                        pct -> ctx.ops().progress(5 + (int) Math.min(50, pct * 0.5), "下载中 " + (int) pct + "%"),
                        ctx.cancelFlag(), null);
            } catch (BizException e) {
                throw new BizException("抖音视频下载失败：CDN 直链可能已过期，请重试任务或改用「上传视频」");
            }
        } else if (bilibili) {
            if (BilibiliClient.isCheeseSeason(ctx.getTask().getSourceUrl())) {
                // 纵深防御：季节链接若混进管线（建任务已拦），抛 BizException 会被下方 catch 当「原生失败」
                // 回退 yt-dlp，而 yt-dlp 对纯播放列表 URL 会整季逐集下载——必须抛非 BizException 直接失败
                log.error("课程季节链接进入下载管线，任务置失败: taskId={}", ctx.taskId());
                throw new IllegalStateException("B 站课程季节链接不能作为单任务下载，请用单集链接（/cheese/play/ep…）重建任务");
            }
            // B 站：风控下 yt-dlp 的 playurl 必被 v_voucher 拦（机器 Cookie 触发），原生接口游客可取流；
            // 原生失败（充电专属/接口变动等）回退 yt-dlp（配了真实用户 Cookie 时仍可通过）
            try {
                downloadBilibiliNative(ctx);
            } catch (BizException e) {
                if ("TASK_CANCELLED".equals(e.getMessage())) {
                    throw e;
                }
                log.warn("B 站原生下载失败，回退 yt-dlp: taskId={}, reason={}", ctx.taskId(), e.getMessage());
                downloadWithYtDlp(ctx);
            }
        } else {
            downloadWithYtDlp(ctx);
        }

        Path source = findSource(Path.of(ctx.getTask().getFileDir()));
        if (source == null) {
            throw new com.vid2note.common.exception.BizException("下载完成但未找到输出文件");
        }
        ctx.ops().addArtifact(TaskArtifact.SOURCE, source.toString());
        if (netdisk) {
            // 网盘任务：完整视频已落盘，按本地上传同路径抽首帧封面（异步，失败不影响任务）
            taskService.scheduleLocalCover(ctx.taskId());
        }
        ctx.ops().status(TaskStatus.DOWNLOADING, 55, "下载完成");
    }

    /** 网盘任务：把完整视频从百度网盘拉到任务目录 source.*（支持断点续传/直链重取/取消） */
    private void downloadNetdisk(TaskContext ctx) {
        String path = parsePanPath(ctx.getTask().getSourceUrl());
        String ext = com.vid2note.drive.BaiduPanClient.extOf(path);
        if (ext.isBlank()) ext = "mp4";
        Path dest = Path.of(ctx.getTask().getFileDir()).resolve("source." + ext);
        ctx.ops().status(TaskStatus.DOWNLOADING, 5, "下载网盘视频…");
        try {
            driveService.downloadToFile(ctx.getTask().getUserId(), path, dest,
                    pct -> ctx.ops().progress(5 + (int) Math.round(pct * 0.5), "下载中 " + pct + "%"),
                    ctx.cancelFlag());
        } catch (BizException e) {
            if ("TASK_CANCELLED".equals(e.getMessage())) throw e;
            throw new BizException("网盘视频下载失败：" + e.getMessage());
        }
    }

    /** 从网盘视频网页链接中取回文件路径（sourceUrl 形如 /pfile/video?path=%2F...） */
    private static String parsePanPath(String sourceUrl) {
        try {
            java.net.URI u = java.net.URI.create(sourceUrl);
            String q = u.getRawQuery();
            if (q != null) {
                for (String kv : q.split("&")) {
                    if (kv.startsWith("path=")) {
                        return java.net.URLDecoder.decode(kv.substring(5), java.nio.charset.StandardCharsets.UTF_8);
                    }
                }
            }
        } catch (Exception ignored) {
            /* fallthrough */
        }
        throw new BizException("网盘任务缺少文件路径");
    }

    /** B 站原生链路：view/playurl 接口拿元数据与音频直链，Java 直接下载（免 Cookie） */
    private void downloadBilibiliNative(TaskContext ctx) {
        String url = ctx.getTask().getSourceUrl();
        String cookie = ctx.cookieForPlatform(ctx.getTask().getPlatform());

        if (!ctx.ops().hasArtifact(TaskArtifact.CUES)) {
            try {
                YtDlpClient.ProbeResult probe = bilibiliClient.probe(url, cookie);
                if (probe != null) {
                    ctx.ops().updateMeta(probe.title(), probe.thumbnail(), probe.duration());
                }
            } catch (Exception e) {
                // 元数据探测失败不阻断，view 接口失败时 playurl 大概率同样失败并由外层回退
            }
        }

        ctx.checkCancelled();
        ctx.ops().status(TaskStatus.DOWNLOADING, 5, "下载音频流…");
        bilibiliClient.downloadAudio(url, Path.of(ctx.getTask().getFileDir()), cookie,
                pct -> ctx.ops().progress(5 + (int) Math.min(50, pct * 0.5), "下载中 " + (int) pct + "%"),
                ctx.cancelFlag());
    }

    /** yt-dlp 链路（YouTube/小红书/B 站回退）：元数据探测 + 音频流下载 */
    private void downloadWithYtDlp(TaskContext ctx) {
        YtDlpClient.CookieSpec cookie = prepareCookie(ctx);
        String url = ytDlp.resolveUrl(ctx.getTask().getSourceUrl());
        String proxy = proxyFor(ctx.getTask().getPlatform());

        // 元数据：标题/封面/时长（F3.2，失败不阻断）；字幕直读任务已由 SubtitleStep 带回，省一次探测
        if (!ctx.ops().hasArtifact(TaskArtifact.CUES)) {
            try {
                YtDlpClient.ProbeResult probe = ytDlp.probe(url, cookie, null, proxy);
                if (probe != null) {
                    ctx.ops().updateMeta(probe.title(), probe.thumbnail(), probe.duration());
                }
            } catch (Exception e) {
                // 探测失败不代表下载失败，继续
            }
        }

        ctx.checkCancelled();
        ctx.ops().status(TaskStatus.DOWNLOADING, 5, "下载音频流…");
        ytDlp.downloadAudio(url, Path.of(ctx.getTask().getFileDir()), cookie,
                pct -> ctx.ops().progress(5 + (int) Math.min(50, pct * 0.5), "下载中 " + (int) pct + "%"),
                ctx.cancelFlag(), proxy);
    }

    /** 用户 Cookie：按平台取（抖音用抖音 Cookie），复用 YtDlpClient 的统一构造（Netscape 文件 / Cookie 头） */
    private YtDlpClient.CookieSpec prepareCookie(TaskContext ctx) {
        return YtDlpClient.buildCookieSpec(ctx.cookieForPlatform(ctx.getTask().getPlatform()), Path.of(ctx.getTask().getFileDir()));
    }

    /** 被墙平台（YouTube/TikTok/Twitch）走代理；其余直连 */
    private String proxyFor(String platform) {
        return Platforms.needsProxy(platform) ? props.getYtdlpProxy() : null;
    }

    static Path findSource(Path dir) {
        try (Stream<Path> list = Files.list(dir)) {
            List<Path> found = list
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("source."))
                    .toList();
            // 目录里可能有多个 source.*（历史残留），取最新的而不是目录序第一个
            return found.stream()
                    .max(java.util.Comparator.comparingLong(p -> p.toFile().lastModified()))
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }
}
