package com.vid2note.task;

import com.vid2note.pipeline.YtDlpClient;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** 平台 probe 结果写入任务字段（原 TaskService.applyProbe，纯字段映射，无依赖；拆出供创建/元数据 Service 共用）。 */
final class TaskProbeFields {

    private TaskProbeFields() {
    }

    static void apply(VideoTask task, YtDlpClient.ProbeResult probe) {
        applyBasic(task, probe);
        applyMetadata(task, probe);
    }

    private static void applyBasic(VideoTask task, YtDlpClient.ProbeResult probe) {
        if (probe.title() != null && !probe.title().isBlank()) {
            task.setTitle(truncate(probe.title(), 500));
        }
        if (probe.thumbnail() != null) {
            task.setCoverUrl(truncate(probe.thumbnail(), 1000));
        }
        if (probe.duration() != null) {
            task.setDuration(java.math.BigDecimal.valueOf(probe.duration()));
        }
        // 许可采集（2026-11-16）：license 有值才落库（B 站/抖音 probe 恒 null=不覆盖）；CC 署名=可商用
        if (probe.license() != null && !probe.license().isBlank()) {
            task.setLicense(truncate(probe.license(), 120));
            task.setCommercialOk(probe.license().contains("Creative Commons"));
        }
    }

    private static void applyMetadata(VideoTask task, YtDlpClient.ProbeResult probe) {
        // #60（2026-12-04）视频信息：作者/作者ID/发布时间/简介——只填 null 字段，避免覆盖已有值
        if (task.getAuthorName() == null && probe.authorName() != null) {
            task.setAuthorName(truncate(probe.authorName(), 200));
        }
        if (task.getAuthorId() == null && probe.authorId() != null) {
            task.setAuthorId(truncate(probe.authorId(), 200));
        }
        if (task.getPublishedAt() == null) {
            LocalDateTime pub = parsePublishedAt(probe);
            if (pub != null) {
                task.setPublishedAt(pub);
            }
        }
        if (task.getDescription() == null && probe.description() != null && !probe.description().isBlank()) {
            task.setDescription(truncate(probe.description().trim(), 2000));
        }
    }

    private static LocalDateTime parsePublishedAt(YtDlpClient.ProbeResult probe) {
        if (probe.publishEpoch() != null && probe.publishEpoch() > 0) {
            return LocalDateTime.ofInstant(Instant.ofEpochSecond(probe.publishEpoch()), ZoneId.systemDefault());
        }
        if (probe.uploadDate() != null && probe.uploadDate().matches("\\d{8}")) {
            try {
                return LocalDate.parse(probe.uploadDate(), DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay();
            } catch (Exception ignored) { /* 上传日期解析失败返回 null */
                return null;
            }
        }
        return null;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
