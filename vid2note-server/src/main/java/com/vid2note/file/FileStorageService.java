package com.vid2note.file;

import com.vid2note.config.AppProperties;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * 文件存储（技术文档 §5.8）：
 * {root}/{userId}/{taskId}/source.* audio.m4a subtitle.srt cues.json summary.md map.json
 * {root-sibling}/tmp/   上传分片与临时文件，定时清理 >24h
 */
@Service
public class FileStorageService {

    private final AppProperties props;

    public FileStorageService(AppProperties props) {
        this.props = props;
    }

    public Path root() {
        return Paths.get(props.getFile().getRoot()).toAbsolutePath().normalize();
    }

    /** {root-sibling}/tmp，即 /data/files → /data/tmp */
    public Path tmpDir() {
        return root().getParent() == null
                ? root().resolveSibling("tmp")
                : root().getParent().resolve("tmp");
    }

    public Path taskDir(long userId, long taskId) {
        return root().resolve(String.valueOf(userId)).resolve(String.valueOf(taskId));
    }

    public Path ensureTaskDir(long userId, long taskId) {
        try {
            Path dir = taskDir(userId, taskId);
            Files.createDirectories(dir);
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException("创建任务目录失败", e);
        }
    }

    public Path ensureTmpDir(String sub) {
        try {
            Path dir = tmpDir().resolve(sub);
            Files.createDirectories(dir);
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException("创建临时目录失败", e);
        }
    }

    /** 单用户磁盘用量（字节），用于配额校验（§5.8：默认 5GB） */
    public long quotaUsedBytes(long userId) {
        Path userDir = root().resolve(String.valueOf(userId));
        if (!Files.isDirectory(userDir)) {
            return 0;
        }
        try (Stream<Path> walk = Files.walk(userDir)) {
            return walk.filter(Files::isRegularFile).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * 上传配额口径（2026-11-21 修正）：只统计上传任务（taskType=2）目录的占用。
     * 旧口径 walk 整个用户目录——链接任务的产物（音频/文稿/原画等）全被算进配额，
     * 员工自用账号 228 个任务累计 12GB 远超 5GB，连 8MB 上传都被拒（实测踩坑）。
     * 本地媒体库引用不占配额的语义同源：配额限制的是「上传副本」，不是流水线产物。
     */
    public long quotaUsedBytes(long userId, java.util.Collection<Long> uploadTaskIds) {
        Path userDir = root().resolve(String.valueOf(userId));
        if (!Files.isDirectory(userDir) || uploadTaskIds == null || uploadTaskIds.isEmpty()) {
            return 0;
        }
        long total = 0;
        for (Long taskId : uploadTaskIds) {
            Path dir = userDir.resolve(String.valueOf(taskId));
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(dir)) {
                total += walk.filter(Files::isRegularFile).mapToLong(p -> {
                    try {
                        return Files.size(p);
                    } catch (IOException e) {
                        return 0;
                    }
                }).sum();
            } catch (IOException e) {
                // 单目录失败跳过不中断
            }
        }
        return total;
    }

    public void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 尽力删除
                }
            });
        } catch (IOException ignored) {
            // 尽力删除
        }
    }

    public long userQuotaBytes() {
        return (long) props.getFile().getUserQuotaGb() * 1024L * 1024L * 1024L;
    }
}
