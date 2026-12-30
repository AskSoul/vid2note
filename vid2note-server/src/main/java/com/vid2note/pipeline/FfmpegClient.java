package com.vid2note.pipeline;

import com.vid2note.common.exception.BizException;
import com.vid2note.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * ffmpeg 封装（技术文档 §5.2）：抽取 16k 单声道音轨（FunASR 最佳输入）；音频 mp3 转码（下载导出可选格式）。
 */
@Service
public class FfmpegClient {

    private static final Logger log = LoggerFactory.getLogger(FfmpegClient.class);

    private final AppProperties props;

    public FfmpegClient(AppProperties props) {
        this.props = props;
    }

    public void extractAudio(Path input, Path output) {
        if (!Files.isRegularFile(input)) {
            throw new BizException("音视频文件不存在: " + input.getFileName());
        }
        List<String> cmd = List.of(
                props.getFfmpegBin(),
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", input.toString(),
                "-vn", "-ac", "1", "-ar", "16000",
                "-c:a", "aac", "-b:a", "64k",
                output.toString());
        StringBuilder stderr = new StringBuilder();
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            Process p = pb.start();
            Thread err = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        stderr.append(line).append('\n');
                    }
                } catch (Exception ignored) { /* 进程输出读取失败可忽略 */
                }
            });
            err.setDaemon(true);
            err.start();
            if (!p.waitFor(15, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new BizException("音轨抽取超时");
            }
            if (p.exitValue() != 0 || !Files.isRegularFile(output)) {
                throw new BizException("音轨抽取失败：" + stderr);
            }
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("音轨抽取被中断");
        } catch (Exception e) {
            throw new BizException("无法启动 ffmpeg：" + e.getMessage());
        }
    }

    /** 快速流化重排（-c copy 零转码）：moov 前置使 mp4 边下边播秒开；失败抛 BizException，由调用方决定保留原文件 */
    public void remuxFaststart(Path input, Path output) {
        if (!Files.isRegularFile(input)) {
            throw new BizException("视频文件不存在: " + input.getFileName());
        }
        List<String> cmd = List.of(
                props.getFfmpegBin(),
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", input.toString(),
                "-c", "copy", "-movflags", "+faststart",
                output.toString());
        StringBuilder stderr = new StringBuilder();
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            Process p = pb.start();
            Thread err = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        stderr.append(line).append('\n');
                    }
                } catch (Exception ignored) { /* 进程输出读取失败可忽略 */
                }
            });
            err.setDaemon(true);
            err.start();
            if (!p.waitFor(15, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new BizException("快速流化重排超时");
            }
            if (p.exitValue() != 0 || !Files.isRegularFile(output)) {
                throw new BizException("快速流化重排失败：" + stderr);
            }
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("快速流化重排被中断");
        } catch (Exception e) {
            throw new BizException("无法启动 ffmpeg：" + e.getMessage());
        }
    }

    /** 从视频抽一帧存封面（2026-11-13 封面落盘兜底）：-ss 1 跳过片头黑帧、单帧 jpg（-q:v 3 高质量）；
     *  失败抛 BizException 由调用方决定是否留空封面 */
    public void extractCover(Path input, Path output) {
        if (!Files.isRegularFile(input)) {
            throw new BizException("视频文件不存在: " + input.getFileName());
        }
        List<String> cmd = List.of(
                props.getFfmpegBin(),
                "-y", "-hide_banner", "-loglevel", "error",
                "-ss", "1", "-i", input.toString(),
                "-frames:v", "1", "-q:v", "3",
                output.toString());
        StringBuilder stderr = new StringBuilder();
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            Process p = pb.start();
            Thread err = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        stderr.append(line).append('\n');
                    }
                } catch (Exception ignored) { /* 进程输出读取失败可忽略 */
                }
            });
            err.setDaemon(true);
            err.start();
            if (!p.waitFor(2, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new BizException("封面抽帧超时");
            }
            if (p.exitValue() != 0 || !Files.isRegularFile(output)) {
                throw new BizException("封面抽帧失败：" + stderr);
            }
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("封面抽帧被中断");
        } catch (Exception e) {
            throw new BizException("无法启动 ffmpeg：" + e.getMessage());
        }
    }

    /**
     * 生成封面缩略图（2026-12-06 内存专项 #69）：列表卡片显示宽仅 ~228px，而落盘 cover.jpg
     * 常见 1280×720 / 1920×1080（平台原图甚至 5388px 宽），浏览器按原图解码造成约 20 倍过采样。
     * 缩到 480px 宽（卡片 228px × 2x DPR 恰好覆盖），解码像素量降到约 1/16。
     *
     * - 只缩不放：scale=min(targetW,iw) —— 源图宽度已 ≤ 目标时保持原尺寸，避免小图被放大变糊。
     * - 高度自适应（-1 等比），横版 16:9 / 竖版 9:16 都不变形。
     * - 失败抛 BizException，由调用方决定回退到原图（缩略图是优化项，绝不能影响封面可用性）。
     */
    public void scaleCover(Path input, Path output, int targetW) {
        if (!Files.isRegularFile(input)) {
            throw new BizException("封面文件不存在: " + input.getFileName());
        }
        List<String> cmd = List.of(
                props.getFfmpegBin(),
                "-y", "-hide_banner", "-loglevel", "error",
                "-i", input.toString(),
                "-vf", "scale='min(" + targetW + ",iw)':-1",
                "-frames:v", "1",
                "-q:v", "4",
                output.toString());
        StringBuilder stderr = new StringBuilder();
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            Process p = pb.start();
            Thread err = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        stderr.append(line).append('\n');
                    }
                } catch (Exception ignored) { /* 进程输出读取失败可忽略 */
                }
            });
            err.setDaemon(true);
            err.start();
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new BizException("封面缩略图生成超时");
            }
            if (p.exitValue() != 0 || !Files.isRegularFile(output)) {
                throw new BizException("封面缩略图生成失败：" + stderr);
            }
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("封面缩略图生成被中断");
        } catch (Exception e) {
            throw new BizException("无法启动 ffmpeg：" + e.getMessage());
        }
    }

    public static boolean isAudioExt(String ext) {
        return List.of("mp3", "m4a", "wav", "aac", "flac", "ogg").contains(ext.toLowerCase());
    }

    // ================= 音频 mp3 转码（下载导出可选格式；-q:a 2≈VBR 190k，源音质即天花板） =================

    /** 音频转 mp3 泵入输出流（单任务下载 /api/files 管道下发）。失败返回 false 不抛异常（调用方降级），stderr 留日志 */
    public boolean transcodeMp3(Path input, OutputStream out) {
        if (!Files.isRegularFile(input)) {
            return false;
        }
        // 输出选项必须在 -i input 之后（放前面会变成输入解码器指定，m4a 源会被强制按 mp3 解码）
        List<String> cmd = List.of(props.getFfmpegBin(), "-hide_banner", "-loglevel", "error",
                "-i", input.toString(),
                "-vn", "-c:a", "libmp3lame", "-q:a", "2",
                "-f", "mp3", "pipe:1");
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
            drainStderr(p, "mp3 转码");
            try (InputStream in = p.getInputStream()) {
                in.transferTo(out);
            }
            if (!p.waitFor(10, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                log.warn("mp3 转码超时: {}", input);
                return false;
            }
            return p.exitValue() == 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("mp3 转码失败: {} - {}", input, e.getMessage());
            return false;
        }
    }

    /** 音频转 mp3 到文件（批量 zip 条目先落临时文件再拷入，失败不产生坏条目）。失败返回 false 不抛异常 */
    /** #63（2026-12-04）：流式转码为指定音频格式（m4a/wav；mp3 走 transcodeMp3 保持原口径）。
     *  m4a = AAC，**源本身是 AAC 时直接 copy 零损失**（-c:a copy 需要 -f mp4 容器配合）；
     *  wav = PCM s16le 无损。返回是否成功。 */
    public boolean transcodeAudio(Path input, String fmt, OutputStream out) {
        if (!Files.isRegularFile(input)) {
            return false;
        }
        String f = fmt == null ? "" : fmt.toLowerCase();
        if (!f.equals("m4a") && !f.equals("wav")) {
            return false;
        }
        // 源是否为 AAC 容器（决定 m4a 能否 copy）：扩展名与 ffprobe 双判，扩展名够了（平台源流已知）
        boolean srcIsAac = f.equals("m4a") && isAacSource(input);
        List<String> cmd;
        if (f.equals("m4a")) {
            cmd = srcIsAac
                    // 源 AAC 直接封装（零损失）：-c:a copy 到 mp4 容器
                    ? List.of(props.getFfmpegBin(), "-hide_banner", "-loglevel", "error",
                            "-i", input.toString(), "-vn", "-c:a", "copy",
                            "-movflags", "frag_keyframe+empty_moov+default_base_moof",
                            "-f", "mp4", "pipe:1")
                    // 非 AAC（Opus/WebM 等）转 AAC 192k / 48kHz / 保留立体声（只丢一次编码代）
                    : List.of(props.getFfmpegBin(), "-hide_banner", "-loglevel", "error",
                            "-i", input.toString(), "-vn", "-c:a", "aac", "-b:a", "192k",
                            "-ar", "48000", "-ac", "2",
                            "-movflags", "frag_keyframe+empty_moov+default_base_moof",
                            "-f", "mp4", "pipe:1");
        } else {
            cmd = List.of(props.getFfmpegBin(), "-hide_banner", "-loglevel", "error",
                    "-i", input.toString(), "-vn", "-c:a", "pcm_s16le", "-f", "wav", "pipe:1");
        }
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
            drainStderr(p, f + " 转码");
            try (InputStream in = p.getInputStream()) {
                in.transferTo(out);
            }
            if (!p.waitFor(10, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                log.warn("音频转码超时: {} -> {}", input, f);
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception e) {
            log.warn("音频转码失败: {} -> {}: {}", input, f, e.getMessage());
            return false;
        }
    }

    /** 源文件是否为 AAC 编码（m4a 源可 copy 零损失）；扩展名 + 可选 ffprobe 判定，失败按非 AAC 处理 */
    private boolean isAacSource(Path input) {
        String name = input.getFileName().toString().toLowerCase();
        if (name.endsWith(".m4a") || name.endsWith(".aac")) {
            return true;
        }
        if (name.endsWith(".mp4")) {
            // mp4 容器里通常是 AAC；保守按 AAC 处理（copy 失败时下面的退出码检查会兜底报错）
            return true;
        }
        return false;
    }

    /** #64（2026-12-04）：把源流转成 m4a 写到文件（批量打包用，非流式）；源 AAC 时 copy 零损失。 */
    public boolean transcodeM4aToFile(Path input, Path output) {
        if (!Files.isRegularFile(input)) {
            return false;
        }
        boolean srcIsAac = isAacSource(input);
        List<String> cmd = srcIsAac
                ? List.of(props.getFfmpegBin(), "-y", "-hide_banner", "-loglevel", "error",
                        "-i", input.toString(), "-vn", "-c:a", "copy", "-f", "mp4", output.toString())
                : List.of(props.getFfmpegBin(), "-y", "-hide_banner", "-loglevel", "error",
                        "-i", input.toString(), "-vn", "-c:a", "aac", "-b:a", "192k",
                        "-ar", "48000", "-ac", "2", "-f", "mp4", output.toString());
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
            drainStderr(p, "m4a 转码");
            if (!p.waitFor(10, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0 && Files.isRegularFile(output);
        } catch (Exception e) {
            log.warn("m4a 转码写文件失败: {} -> {}: {}", input, output, e.getMessage());
            return false;
        }
    }

    /** #63：转码为 WAV 写文件（批量打包用） */
    public boolean transcodeAudioToFile(Path input, Path output) {
        if (!Files.isRegularFile(input)) {
            return false;
        }
        List<String> cmd = List.of(props.getFfmpegBin(), "-y", "-hide_banner", "-loglevel", "error",
                "-i", input.toString(), "-vn", "-c:a", "pcm_s16le", "-f", "wav", output.toString());
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
            drainStderr(p, "wav 转码");
            if (!p.waitFor(10, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0 && Files.isRegularFile(output);
        } catch (Exception e) {
            log.warn("wav 转码写文件失败: {} -> {}: {}", input, output, e.getMessage());
            return false;
        }
    }

    public boolean transcodeMp3ToFile(Path input, Path output) {
        if (!Files.isRegularFile(input)) {
            return false;
        }
        List<String> cmd = List.of(props.getFfmpegBin(), "-y", "-hide_banner", "-loglevel", "error",
                "-i", input.toString(),
                "-vn", "-c:a", "libmp3lame", "-q:a", "2",
                output.toString());
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
            drainStderr(p, "mp3 转码");
            if (!p.waitFor(10, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                log.warn("mp3 转码超时: {}", input);
                return false;
            }
            return p.exitValue() == 0 && Files.isRegularFile(output);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("mp3 转码失败: {} - {}", input, e.getMessage());
            return false;
        }
    }

    /** stderr 后台排空（防管道阻塞），失败日志按场景标注 */
    private void drainStderr(Process p, String scene) {
        Thread err = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                if (!sb.isEmpty()) {
                    log.warn("{} stderr: {}", scene, sb);
                }
            } catch (Exception ignored) { /* 进程输出读取/关闭失败可忽略 */
            }
        });
        err.setDaemon(true);
        err.start();
    }
}
