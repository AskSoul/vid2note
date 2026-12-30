package com.vid2note.task;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.auth.LoginUser;
import com.vid2note.file.SignedUrlService;
import com.vid2note.pipeline.SummaryPrompts;
import com.vid2note.pipeline.TranscribeStep;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** 播放器页 NoteVO 组装支撑（2026-12-27 从 TaskService.note 拆出，保持原行为，控制单函数阈值）。 */
final class TaskNoteReadSupport {

    private static final Logger log = LoggerFactory.getLogger(TaskNoteReadSupport.class);

    private TaskNoteReadSupport() {
    }

    record MediaData(String mediaUrl, String coverFileUrl, String srtUrl,
                     String streamVideoUrl, String downloadVideoUrl) {
    }

    record SummaryMeta(String mapError, String summaryMode, String summaryFallbackReason) {
    }

    record SummaryData(String summaryMd, Object mapTree, String revision,
                       boolean summaryStale, boolean mapStale, SummaryMeta meta) {
        String mapError() { return meta.mapError(); }
        String summaryMode() { return meta.summaryMode(); }
        String summaryFallbackReason() { return meta.summaryFallbackReason(); }
    }

    record LevelData(VideoTask task, Object levelMetrics) {
    }

    static MediaData resolveMedia(LoginUser user, long id, VideoTask task,
                                  Map<String, String> artifacts, SignedUrlService signedUrlService) {
        String mediaUrl = null;
        if (artifacts.containsKey(TaskArtifact.SOURCE)) {
            String fn = Path.of(artifacts.get(TaskArtifact.SOURCE)).getFileName().toString();
            mediaUrl = signedUrlService.url(user.id(), id, fn);
        }
        String coverFileUrl = null;
        if (task.getFileDir() != null) {
            Path cover = Path.of(task.getFileDir()).resolve("cover.jpg");
            if (Files.isRegularFile(cover)) {
                coverFileUrl = signedUrlService.url(user.id(), id, "cover.jpg");
            }
        }
        String srtUrl = artifacts.containsKey(TaskArtifact.SRT)
                ? signedUrlService.url(user.id(), id, "subtitle.srt") : null;
        String streamVideoUrl = null;
        String downloadVideoUrl = null;
        if (task.getTaskType() != null && task.getTaskType() == VideoTask.TYPE_LINK
                && task.getSourceUrl() != null) {
            streamVideoUrl = "/api/tasks/" + id + "/stream/video?token="
                    + signedUrlService.sign(user.id(), id, "stream.video");
            downloadVideoUrl = "/api/tasks/" + id + "/download/video?token="
                    + signedUrlService.sign(user.id(), id, "download.video");
        }
        return new MediaData(mediaUrl, coverFileUrl, srtUrl, streamVideoUrl, downloadVideoUrl);
    }

    static List<Cue> readCues(ObjectMapper om, String cuesPath, long id) {
        if (cuesPath == null) return List.of();
        try {
            List<Cue> cues = om.readValue(Path.of(cuesPath).toFile(), new TypeReference<List<Cue>>() {
            });
            // 存量任务按现行单行/合并标准兜底规整（阈值收紧或合并规则调整前生成的长句/碎片句，幂等）
            return TranscribeStep.normalize(cues);
        } catch (IOException e) {
            log.warn("cues.json 读取失败: taskId={}", id, e);
            return List.of();
        }
    }

    /**
     * 读取总结/导图与过期指纹（2026-12-28，#107 起导图指纹改为文稿）：
     * - summaryStale：summary.meta.json 记录的源文稿哈希 ≠ 当前 cues.json 哈希（文稿已更新）；
     * - mapStale（新导图，带 sourceCuesRev）：比 sourceCuesRev 与当前 cues.json 哈希；编辑总结不再令导图过期；
     * - mapStale（旧导图，只有 sourceSummaryRevision 或旧任务无指纹）：保持旧逻辑（sourceSummaryRevision ≠ 当前总结哈希，
     *   或上游 summaryStale / 已存在 summary.meta.json），总结实际不存在时不判过期，避免误报；
     * - mapError：导图缺失时读取 map.error.json（LLM 导图失败原因占位）。
     */
    static SummaryData readSummary(ObjectMapper om, String summaryPath, String mapPath, String cuesPath, long id) {
        String raw = readText(summaryPath);
        String md = SummaryPrompts.cleanSummaryOutput(raw);
        boolean hasSummary = md != null && !md.isBlank();
        String revision = ContentRevision.of(raw == null ? "" : raw);
        Path dir = dirOf(summaryPath, mapPath);
        MapInfo map = readMapInfo(om, mapPath, id);
        boolean summaryStale = isSummaryStale(hasSummary, dir, cuesPath);
        boolean mapStale = isMapStale(map, revision, summaryStale, hasSummary, dir, cuesPath);
        String mapError = map.tree() == null ? ArtifactMetaSupport.readMapError(dir) : null;
        ArtifactMetaSupport.SummaryRunInfo runInfo = ArtifactMetaSupport.readSummaryRunInfo(dir);
        return new SummaryData(md, map.tree(), revision, summaryStale, mapStale,
                new SummaryMeta(mapError, runInfo.summaryMode(), runInfo.fallbackReason()));
    }

    private record MapInfo(Object tree, String sourceRev, String sourceCuesRev) {
    }

    private static MapInfo readMapInfo(ObjectMapper om, String mapPath, long id) {
        if (mapPath == null) return new MapInfo(null, null, null);
        try {
            com.fasterxml.jackson.databind.JsonNode root = om.readTree(Path.of(mapPath).toFile());
            if (root != null && root.isObject()) {
                String rev = root.path("sourceSummaryRevision").asText("");
                String cuesRev = root.path("sourceCuesRev").asText("");
                return new MapInfo(root, rev.isBlank() ? null : rev, cuesRev.isBlank() ? null : cuesRev);
            }
        } catch (IOException e) {
            log.warn("map.json 读取失败: taskId={}", id, e);
        }
        return new MapInfo(null, null, null);
    }

    private static boolean isSummaryStale(boolean hasSummary, Path dir, String cuesPath) {
        if (!hasSummary) return false;
        String summaryRevMeta = ArtifactMetaSupport.readSummarySourceRev(dir);
        String cuesRaw = ArtifactMetaSupport.readFileString(cuesPath);
        return summaryRevMeta != null && cuesRaw != null && !summaryRevMeta.equals(ContentRevision.of(cuesRaw));
    }

    private static boolean isMapStale(MapInfo map, String revision, boolean summaryStale,
                                      boolean hasSummary, Path dir, String cuesPath) {
        if (map.tree() == null) return false;
        if (map.sourceCuesRev() != null) {
            String cuesRaw = ArtifactMetaSupport.readFileString(cuesPath);
            return cuesRaw != null && !map.sourceCuesRev().equals(ContentRevision.of(cuesRaw));
        }
        // 旧导图（只有 sourceSummaryRevision 或无指纹）：保持旧逻辑；总结缺失时不误报
        if (!hasSummary) return false;
        if (summaryStale) return true;
        if (map.sourceRev() != null) return !map.sourceRev().equals(revision);
        return ArtifactMetaSupport.hasSummaryMeta(dir);
    }

    private static Path dirOf(String summaryPath, String mapPath) {
        if (summaryPath != null) {
            Path p = Path.of(summaryPath).getParent();
            if (p != null) {
                return p;
            }
        }
        if (mapPath != null) {
            return Path.of(mapPath).getParent();
        }
        return null;
    }

    static LevelData resolveLevel(VideoTaskMapper taskMapper, LevelService levelService, ObjectMapper om,
                                  VideoTask task, long id, boolean hasCues) {
        VideoTask current = task;
        if (current.getLangLevel() == null && hasCues) {
            try {
                levelService.computeForTask(id, false);
                VideoTask fresh = taskMapper.selectById(id);
                if (fresh != null) current = fresh;
            } catch (Exception e) {
                log.warn("难度懒算失败（不影响笔记返回）: taskId={} -> {}", id, e.getMessage());
            }
        }
        Object levelMetrics = null;
        if (current.getLevelMetrics() != null && !current.getLevelMetrics().isBlank()) {
            try {
                levelMetrics = om.readTree(current.getLevelMetrics());
            } catch (Exception e) {
                log.warn("level_metrics 解析失败: taskId={}", id);
            }
        }
        return new LevelData(current, levelMetrics);
    }

    private static String readText(String path) {
        if (path == null) return null;
        try {
            return Files.readString(Path.of(path));
        } catch (IOException e) {
            return null;
        }
    }
}
