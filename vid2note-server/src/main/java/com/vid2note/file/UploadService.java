package com.vid2note.file;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.kv.KvStore;
import com.vid2note.common.util.SrtUtil;
import com.vid2note.config.AppProperties;
import com.vid2note.file.dto.InitUploadReq;
import com.vid2note.file.dto.InitUploadVO;
import com.vid2note.file.dto.PartVO;
import com.vid2note.task.TaskService;
import com.vid2note.task.dto.TaskVO;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 大文件分片上传（技术文档 §5.9）：8MB/片 → init/part/complete，分片元数据 24h 有效，
 * 断点续传 = 跳过已上传分片。
 */
@Service
public class UploadService {

    private static final Logger log = LoggerFactory.getLogger(UploadService.class);

    private static final long MAX_SIZE = 2L * 1024 * 1024 * 1024;
    /** 服务端强制单分片上限（前端约定 8MB/片，留余量防误判） */
    private static final int MAX_PART_BYTES = 16 * 1024 * 1024;
    private static final Duration META_TTL = Duration.ofHours(24);
    public static final List<String> ALLOWED_EXT = List.of("mp4", "mkv", "mov", "flv", "webm", "mp3", "m4a", "wav");

    private final FileStorageService storage;
    private final TaskService taskService;
    private final com.vid2note.task.VideoTaskMapper videoTaskMapper;
    private final KvStore kv;
    private final ObjectMapper om;
    private final AppProperties props;

    public UploadService(FileStorageService storage, TaskService taskService,
                         com.vid2note.task.VideoTaskMapper videoTaskMapper,
                         KvStore kv, ObjectMapper om, AppProperties props) {
        this.storage = storage;
        this.taskService = taskService;
        this.videoTaskMapper = videoTaskMapper;
        this.kv = kv;
        this.om = om;
        this.props = props;
    }

    private record Meta(long userId, String filename, long size, int totalParts) {
    }

    public InitUploadVO init(LoginUser user, InitUploadReq req) {
        String filename = sanitizeFilename(req.filename());
        String ext = extOf(filename);
        if (!ALLOWED_EXT.contains(ext)) {
            throw new BizException("不支持的文件格式，允许：" + String.join("/", ALLOWED_EXT));
        }
        if (req.size() > MAX_SIZE) {
            throw new BizException("文件超过 2GB 上限");
        }
        // 配额口径（2026-11-21 修正）：只统计上传任务（taskType=2）目录——旧口径 walk 整个用户目录，
        // 链接任务的产物（音频/文稿/原画）全被算进 5GB，员工自用账号 12GB 连 8MB 上传都被拒
        long used = storage.quotaUsedBytes(user.id(), uploadTaskIds(user.id()));
        if (used + req.size() > storage.userQuotaBytes()) {
            throw new BizException("超出磁盘配额（单用户 " + props.getFile().getUserQuotaGb() + "GB）");
        }
        String uploadId = UUID.randomUUID().toString().replace("-", "");
        Meta meta = new Meta(user.id(), filename, req.size(), req.totalParts());
        try {
            kv.set(metaKey(uploadId), om.writeValueAsString(meta), META_TTL);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        log.info("分片上传初始化: uid={}, file={}, parts={}", user.id(), filename, req.totalParts());
        return new InitUploadVO(uploadId, req.totalParts());
    }

    public PartVO part(LoginUser user, String uploadId, int partNo, HttpServletRequest request) {
        Meta meta = mustMeta(user, uploadId);
        if (partNo < 1 || partNo > meta.totalParts()) {
            throw new BizException("分片序号超出范围");
        }
        String cl = request.getHeader("Content-Length");
        if (cl != null) {
            try {
                if (Long.parseLong(cl.trim()) > MAX_PART_BYTES) {
                    throw new BizException("单分片超过大小上限（" + (MAX_PART_BYTES / 1024 / 1024) + "MB）");
                }
            } catch (NumberFormatException ignored) {
                // 非数字按无长度头处理，走有界读取
            }
        }
        Path dir = storage.ensureTmpDir(uploadId);
        byte[] buf;
        try (InputStream in = request.getInputStream()) {
            buf = in.readNBytes(MAX_PART_BYTES + 1); // 有界读取：直灌超大 body 不再整段进内存
        } catch (IOException e) {
            throw new BizException("分片读取失败");
        }
        if (buf.length > MAX_PART_BYTES) {
            throw new BizException("单分片超过大小上限（" + (MAX_PART_BYTES / 1024 / 1024) + "MB）");
        }
        if (buf.length == 0) {
            throw new BizException("分片内容为空");
        }
        try {
            Files.write(dir.resolve("part_" + partNo), buf);
        } catch (IOException e) {
            throw new IllegalStateException("分片写入失败", e);
        }
        kv.set(partKey(uploadId, partNo), "1", META_TTL);
        return new PartVO(receivedParts(uploadId, meta.totalParts()), meta.totalParts());
    }

    public TaskVO complete(LoginUser user, String uploadId, String md5, Long templateId, Long groupId) {
        Meta meta = mustMeta(user, uploadId);
        int received = receivedParts(uploadId, meta.totalParts());
        if (received < meta.totalParts()) {
            throw new BizException("分片不完整（" + received + "/" + meta.totalParts() + "），请续传缺失分片");
        }
        Path dir = storage.ensureTmpDir(uploadId);
        Path merged = dir.resolve("merged." + extOf(meta.filename()));
        try (OutputStream out = Files.newOutputStream(merged)) {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            for (int i = 1; i <= meta.totalParts(); i++) {
                byte[] bytes = Files.readAllBytes(dir.resolve("part_" + i));
                digest.update(bytes);
                out.write(bytes);
            }
            if (md5 != null && !md5.isBlank()) {
                String actual = hex(digest.digest());
                if (!actual.equalsIgnoreCase(md5.trim())) {
                    throw new BizException("文件校验失败（MD5 不一致），请重新上传");
                }
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("合并分片失败", e);
        }
        // 幂等闸门（合并成功后、建任务前）：客户端超时重放 complete 不再创建重复任务
        if (!kv.setIfAbsent(doneKey(uploadId), "1", META_TTL)) {
            throw new BizException("该上传已处理完成，请勿重复提交");
        }
        // 建任务并接管文件（移入任务目录后流水线异步启动）
        TaskVO task = taskService.createUploadTask(user, meta.filename(), merged, templateId, groupId);
        storage.deleteRecursively(dir);
        return task;
    }

    // ---------- 定时清理：/data/tmp >24h ----------

    /** 当前用户全部上传任务的 id（配额统计范围） */
    private java.util.List<Long> uploadTaskIds(long userId) {
        return videoTaskMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.vid2note.task.VideoTask>()
                .eq(com.vid2note.task.VideoTask::getUserId, userId)
                .eq(com.vid2note.task.VideoTask::getTaskType, com.vid2note.task.VideoTask.TYPE_UPLOAD)
                .select(com.vid2note.task.VideoTask::getId))
                .stream().map(com.vid2note.task.VideoTask::getId).toList();
    }

    @Scheduled(fixedDelay = 3600_000, initialDelay = 600_000)
    public void sweepTmp() {
        Path tmp = storage.tmpDir();
        if (!Files.isDirectory(tmp)) {
            return;
        }
        long cutoff = System.currentTimeMillis() - META_TTL.toMillis();
        try (Stream<Path> dirs = Files.list(tmp)) {
            dirs.filter(Files::isDirectory).forEach(d -> {
                try {
                    if (Files.getLastModifiedTime(d).toMillis() < cutoff) {
                        storage.deleteRecursively(d);
                        log.info("已清理过期临时目录: {}", d.getFileName());
                    }
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    // ---------- 工具 ----------

    private Meta mustMeta(LoginUser user, String uploadId) {
        String json = kv.get(metaKey(uploadId));
        if (json == null) {
            throw new BizException("上传会话不存在或已过期，请重新初始化");
        }
        Meta meta;
        try {
            meta = om.readValue(json, Meta.class);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        if (meta.userId() != user.id()) {
            throw new BizException("无权操作该上传会话");
        }
        return meta;
    }

    private int receivedParts(String uploadId, int total) {
        int n = 0;
        for (int i = 1; i <= total; i++) {
            if (kv.has(partKey(uploadId, i))) {
                n++;
            }
        }
        return n;
    }

    private static String doneKey(String uploadId) {
        return "v2n:upload:done:" + uploadId;
    }

    private static String metaKey(String uploadId) {
        return "v2n:up:" + uploadId;
    }

    private static String partKey(String uploadId, int partNo) {
        return "v2n:up:" + uploadId + ":p" + partNo;
    }

    private static String sanitizeFilename(String name) {
        String clean = name.replace("\\", "/").substring(name.replace("\\", "/").lastIndexOf('/') + 1);
        clean = clean.replaceAll("[\\r\\n\\t]", "").trim();
        if (clean.length() > 180) {
            String ext = extOf(clean);
            clean = clean.substring(0, 180 - ext.length() - 1) + "." + ext;
        }
        return clean.isBlank() ? "video" : clean;
    }

    private static String extOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append("%02x".formatted(b));
        }
        return sb.toString();
    }
}
