package com.vid2note.task;

import com.vid2note.file.FileStorageService;
import com.vid2note.pipeline.FfmpegClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 封面缩略图（2026-12-06 内存专项 #69）。
 *
 * 问题：图文/列表卡片显示宽仅 ~228px，而后端落盘的 cover.jpg 普遍是平台原图
 * （实测 1280×720 / 1920×1080，最大 5388px 宽）。浏览器对 &lt;img&gt; 按 naturalWidth 解码，
 * 293 张卡滚完累计解码 405MP 像素，renderer 私有内存净增 76MB——整站内存里最大也最纯粹的
 * 一笔浪费（纯过采样，视觉上毫无收益；实测卡片显示宽 228px、DPR=1）。
 *
 * 方案：同目录生成 {@code cover-s.jpg}（480px 宽，覆盖 2x DPR 且留余量），
 * **惰性生成 + 落盘缓存**——第一次请求时用 ffmpeg 缩放，之后静态命中。
 * 播放器 poster 仍用原图 cover.jpg（大图清晰度不受影响）。
 *
 * 为什么惰性而不是落盘时一并生成：存量任务（含已上架平台内容）都没有缩略图，
 * 一次性回填要遍历十几 GB 任务目录；惰性生成让「实际被浏览过的封面」才付成本，
 * 生成失败只回退原图，不影响可用性。
 */
@Service
public class CoverThumbService {

    private static final Logger log = LoggerFactory.getLogger(CoverThumbService.class);

    /** 缩略图目标宽度：卡片显示宽 228px（桌面）/ ~170px（手机两列），480 覆盖 2x DPR 且留余量 */
    public static final int THUMB_W = 480;
    /** 缩略图文件名（与原图同目录） */
    public static final String THUMB_NAME = "cover-s.jpg";

    private final FileStorageService storage;
    private final FfmpegClient ffmpeg;
    /** 延迟取，避免与 PlatformVideoFetchService 形成循环依赖（它本身依赖 storage/ffmpeg） */
    private final org.springframework.beans.factory.ObjectProvider<PlatformVideoFetchService> fetchProvider;

    public CoverThumbService(FileStorageService storage, FfmpegClient ffmpeg,
                            org.springframework.beans.factory.ObjectProvider<PlatformVideoFetchService> fetchProvider) {
        this.storage = storage;
        this.ffmpeg = ffmpeg;
        this.fetchProvider = fetchProvider;
    }

    /**
     * 取（必要时生成）任务缩略图。按顺序尝试三条来源：
     *   ① 已有 cover-s.jpg → 直接返回（最常见路径，零成本）
     *   ② 有本地 cover.jpg → 缩放出缩略图
     *   ③ 只有远程 coverUrl（281/293 个存量任务属于此类）→ 先回源落盘 cover.jpg 再缩放
     *
     * @param task 任务实体（调用方已按权限校验过）；为 null 时只做 ① ②
     * @return 缩略图路径；全部路径都失败时返回 null（调用方回退原图代理通道）
     */
    public Path thumbFor(VideoTask task) {
        if (task == null) return null;
        Path dir = storage.taskDir(task.getUserId(), task.getId());
        Path thumb = dir.resolve(THUMB_NAME);
        if (Files.isRegularFile(thumb)) {
            return thumb;
        }
        Path src = dir.resolve("cover.jpg");
        boolean hasSrc = Files.isRegularFile(src);
        if (!hasSrc) {
            // 回源一次；成功后 cover.jpg 常驻任务目录，后续不再走网络
            PlatformVideoFetchService fetch = fetchProvider.getIfAvailable();
            if (fetch != null) {
                try {
                    hasSrc = fetch.fetchCover(task, dir);
                } catch (Exception e) {
                    log.warn("缩略图回源失败（回退原图通道）: taskId={}, {}", task.getId(), e.getMessage());
                    return null;
                }
            }
        }
        if (!hasSrc || !Files.isRegularFile(src)) {
            return null;
        }
        try {
            ffmpeg.scaleCover(src, thumb, THUMB_W);
            return Files.isRegularFile(thumb) ? thumb : null;
        } catch (Exception e) {
            // 纯优化项：失败只记日志并回退原图，绝不影响封面可用性
            log.warn("封面缩略图生成失败（回退原图）: taskId={}, {}", task.getId(), e.getMessage());
            return null;
        }
    }

    /** 缩略图是否已就绪（不触发生成；供列表 VO 选择缩略图/原图 URL） */
    public boolean thumbExists(long ownerUid, long taskId) {
        return Files.isRegularFile(storage.taskDir(ownerUid, taskId).resolve(THUMB_NAME));
    }
}