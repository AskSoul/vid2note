package com.vid2note.stream;

import com.vid2note.common.exception.BizException;
import com.vid2note.config.AppProperties;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.VideoTask;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 视频合流下载服务：链接任务=平台 CDN 视频流（在线）+ 本地音轨 ffmpeg 拷贝合流，管道输出不落盘。
 * 从 StreamController.download 抽出（逻辑不变），单任务下载与批量打包 zip 共用。
 */
@Service
public class VideoMuxService {

    private static final Logger log = LoggerFactory.getLogger(VideoMuxService.class);

    private final SettingsService settingsService;
    private final StreamResolveService resolveService;
    private final AppProperties props;

    public VideoMuxService(SettingsService settingsService, StreamResolveService resolveService, AppProperties props) {
        this.settingsService = settingsService;
        this.resolveService = resolveService;
        this.props = props;
    }

    /** 合流结果：exitCode 非 0 表示输出可能不完整，stderr 为尾部日志（供上层记录/写入失败说明） */
    public record MuxResult(int exitCode, String stderr) {
    }

    /** 清晰度档位归一：缺省 720P 准高清；0=原画（无高度上限，平台最高可播 H.264 档，2026-11-13 新增）；超档请求回落到最近档（播放流代理与下载合流共用） */
    public static int normalizeQ(Integer q) {
        if (q == null) {
            return 720;
        }
        if (q <= 0) {
            return 0;
        }
        if (q >= 1080) {
            return 1080;
        }
        if (q >= 720) {
            return 720;
        }
        if (q >= 480) {
            return 480;
        }
        return 360;
    }

    /** 视频容器格式归一：mp4/mkv/ts（-c copy 只换容器不重编码，mkv=matroska、ts=mpegts）；非法/缺省回退 mp4 */
    public static String normalizeVideoFmt(String fmt) {
        if ("mkv".equalsIgnoreCase(fmt)) {
            return "mkv";
        }
        if ("ts".equalsIgnoreCase(fmt)) {
            return "ts";
        }
        return "mp4";
    }

    /** 容器 MIME（单任务下载响应头用）；批量 zip 条目扩展名=normalizeVideoFmt 原值 */
    public static String contentTypeOfFmt(String fmt) {
        return switch (normalizeVideoFmt(fmt)) {
            case "mkv" -> "video/x-matroska";
            case "ts" -> "video/mp2t";
            default -> "video/mp4";
        };
    }

    /** 合流前解析 CDN 直链（音轨缺失抛业务异常；解析结果由 StreamResolveService 缓存，随后 muxTo 不会重复解析）。
     *  单独拆出使批量打包可以在写入 zip 条目前完成全部易失败步骤。缺省 720 档。 */
    public String resolveVideoUrl(long userId, VideoTask task) {
        return resolveVideoUrl(userId, task, null);
    }

    /** q=清晰度档位上限（1080/720/480/360，null 走缺省 720）；上传任务不走本方法（源文件直发） */
    public String resolveVideoUrl(long userId, VideoTask task, Integer q) {
        Path audio = task.getFileDir() == null ? null : Path.of(task.getFileDir()).resolve("audio.m4a");
        if (audio == null || !Files.isRegularFile(audio)) {
            throw new BizException("音轨尚未生成，请等任务完成后再下载");
        }
        return resolveService.videoUrlFor(task, cookieFor(userId, task), cookieStrFor(userId, task), normalizeQ(q));
    }

    /** 平台 CDN 回源 Referer：平台自己的主页最稳；generic 等未知站点不发（错误的 Referer 反而可能被 CDN 拒） */
    static String refererFor(VideoTask task) {
        return switch (task.getPlatform() == null ? "" : task.getPlatform()) {
            case "youtube" -> "https://www.youtube.com/";
            case "douyin" -> "https://www.douyin.com/";
            case "weibo" -> "https://weibo.com/";
            case "toutiao" -> "https://www.toutiao.com/";
            case "tiktok" -> "https://www.tiktok.com/";
            case "vimeo" -> "https://vimeo.com/";
            case "twitch" -> "https://www.twitch.tv/";
            case "twitter" -> "https://x.com/";
            case "instagram" -> "https://www.instagram.com/";
            case "facebook" -> "https://www.facebook.com/";
            case "bilibili", "xhs" -> "https://www.bilibili.com/";
            case "wechat_finder" -> "https://channels.weixin.qq.com/";
            case "generic" -> null;
            default -> null;
        };
    }

    /** 把合流后的流写入 out（流式泵送，含网络超时与看门狗）；exitCode 非 0 不抛异常，由调用方决定处置。
     *  videoFmt=输出容器（mp4/mkv/ts，经 normalizeVideoFmt 归一；缺省 mp4 兼容旧调用） */
    public MuxResult muxTo(long userId, VideoTask task, String videoUrl, OutputStream out, String videoFmt) throws Exception {
        Path audio = Path.of(task.getFileDir()).resolve("audio.m4a");

        List<String> cmd = new ArrayList<>();
        cmd.add(props.getFfmpegBin());
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        // CDN 直链 TCP 停滞时 ffmpeg 单次 IO 30s 超时自动报错退出（微秒），请求线程不再被 in.read 永久阻塞
        cmd.add("-rw_timeout");
        cmd.add("30000000");
        String referer = refererFor(task);
        if (referer != null) {
            cmd.add("-headers");
            cmd.add("Referer: " + referer + "\r\nUser-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36\r\n");
        } else {
            cmd.add("-headers");
            cmd.add("User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36\r\n");
        }
        cmd.add("-i");
        cmd.add(videoUrl);
        cmd.add("-i");
        cmd.add(audio.toString());
        cmd.add("-map");
        cmd.add("0:v:0");
        cmd.add("-map");
        cmd.add("1:a:0");
        cmd.add("-c:v");
        cmd.add("copy");
        cmd.add("-c:a");
        cmd.add("copy");
        // 容器随格式：mp4 需 frag 分片才可流式管道输出；mkv/ts 本身流式友好（仅换容器不重编码）
        String fmt = normalizeVideoFmt(videoFmt);
        if ("mkv".equals(fmt)) {
            cmd.add("-f");
            cmd.add("matroska");
        } else if ("ts".equals(fmt)) {
            cmd.add("-f");
            cmd.add("mpegts");
        } else {
            cmd.add("-movflags");
            cmd.add("frag_keyframe+empty_moov");
            cmd.add("-f");
            cmd.add("mp4");
        }
        cmd.add("pipe:1");

        Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
        StringBuilder stderr = new StringBuilder();
        Thread errThread = new Thread(() -> {
            try (java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    stderr.append(line).append('\n');
                }
            } catch (Exception ignored) {
            }
        });
        errThread.setDaemon(true);
        errThread.start();
        // 看门狗兜底：rw_timeout 只管网络 IO，本地读停滞等极端情况超 30 分钟强杀
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(30 * 60_000L);
                p.destroyForcibly();
            } catch (InterruptedException ignored) {
            }
        });
        watchdog.setDaemon(true);
        watchdog.start();

        try (InputStream in = p.getInputStream()) {
            in.transferTo(out);
            out.flush();
        } finally {
            watchdog.interrupt();
            if (!p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
            }
        }
        int exit = p.exitValue();
        String tail = stderr.length() > 400
                ? stderr.substring(stderr.length() - 400) : stderr.toString();
        return new MuxResult(exit, tail.toLowerCase());
    }

    /** 用户 Cookie 原始串（未配置为 null）；只发往对应平台站点，B 站原生接口透传用（小红书沿用 B 站存位） */
    public String cookieStrFor(long uid, VideoTask task) {
        try {
            UserSetting s = settingsService.loadSetting(uid);
            if (s == null) {
                return null;
            }
            String p = task.getPlatform();
            if (com.vid2note.common.util.Platforms.YOUTUBE.equals(p)) {
                return settingsService.decryptYoutubeCookie(s);
            }
            if (com.vid2note.common.util.Platforms.DOUYIN.equals(p)) {
                return settingsService.decryptDouyinCookie(s);
            }
            if (com.vid2note.common.util.Platforms.TWITTER.equals(p)) {
                return settingsService.decryptTwitterCookie(s);
            }
            if (com.vid2note.common.util.Platforms.INSTAGRAM.equals(p)) {
                return settingsService.decryptInstagramCookie(s);
            }
            if (com.vid2note.common.util.Platforms.FACEBOOK.equals(p)) {
                return settingsService.decryptFacebookCookie(s);
            }
            // B 站/小红书沿用 B 站 Cookie；generic 等其它平台不发 Cookie
            return com.vid2note.common.util.Platforms.BILIBILI.equals(p)
                    || com.vid2note.common.util.Platforms.XHS.equals(p)
                    ? settingsService.decryptCookie(s) : null;
        } catch (Exception e) {
            return null;
        }
    }

    public YtDlpClient.CookieSpec cookieFor(long uid, VideoTask task) {
        String raw = cookieStrFor(uid, task);
        Path dir = task.getFileDir() == null ? Path.of(".") : Path.of(task.getFileDir());
        return YtDlpClient.buildCookieSpec(raw, dir);
    }

    static String sanitizeFilename(String name) {
        String clean = (name == null || name.isBlank() ? "video" : name)
                .replaceAll("[\\\\/:*?\"<>|\\r\\n]", " ").trim();
        return clean.length() > 80 ? clean.substring(0, 80) : clean;
    }
}
