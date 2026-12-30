package com.vid2note.task;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.ResultCode;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.AtomicFiles;
import com.vid2note.common.util.SrtUtil;
import com.vid2note.file.FileStorageService;
import com.vid2note.learn.SentIdxRemapper;
import com.vid2note.pipeline.PipelineExecutor;
import com.vid2note.task.dto.SummarySavedVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 任务读取/权限判定/字幕与总结编辑保存（2026-12-25 T6 从 TaskService 拆出；行为不变）。
 * 保留 TaskService 同名入口委托；TaskService.note() 仍留在 TaskService（调用本类只读方法）。
 */
@Service
public class TaskContentService {

    private static final Logger log = LoggerFactory.getLogger(TaskContentService.class);

    private final VideoTaskMapper taskMapper;
    private final FileStorageService storage;
    private final ObjectMapper om;
    private final PlatformContentService platformContentService;
    private final SentIdxRemapper sentIdxRemapper;
    private final ObjectProvider<PipelineExecutor> executorProvider;
    private final TaskStatusService statusService;
    private final TaskHistoryService historyService;
    private final TaskTranslationService translationService;

    public TaskContentService(VideoTaskMapper taskMapper, FileStorageService storage, ObjectMapper om,
                              PlatformContentService platformContentService, SentIdxRemapper sentIdxRemapper,
                              ObjectProvider<PipelineExecutor> executorProvider,
                              TaskStatusService statusService, TaskHistoryService historyService,
                              TaskTranslationService translationService) {
        this.taskMapper = taskMapper;
        this.storage = storage;
        this.om = om;
        this.platformContentService = platformContentService;
        this.sentIdxRemapper = sentIdxRemapper;
        this.executorProvider = executorProvider;
        this.statusService = statusService;
        this.historyService = historyService;
        this.translationService = translationService;
    }

    private VideoTask ownTask(LoginUser user, long id) {
        VideoTask task = taskMapper.selectById(id);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            throw BizException.notFound("任务不存在");
        }
        if (!task.getUserId().equals(user.id())) {
            throw BizException.forbidden("无权访问该任务");
        }
        return task;
    }

    public Path taskFileOf(long taskId, String filename) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || t.getUserId() == null) {
            return null;
        }
        return storage.taskDir(t.getUserId(), taskId).resolve(filename);
    }


    public VideoTask readableTaskByUid(long uid, long id) {
        VideoTask task = taskMapper.selectById(id);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            return null;
        }
        boolean own = task.getUserId().equals(uid);
        if (!own && !platformContentService.isPlatformPublished(task)) {
            return null;
        }
        return task;
    }

    public TaskService.ReadAccess readAccess(LoginUser user, long id) {
        VideoTask task = taskMapper.selectById(id);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            throw BizException.notFound("任务不存在");
        }
        boolean own = task.getUserId().equals(user.id());
        boolean platform = !own && platformContentService.isPlatformPublished(task);
        if (!own && !platform) {
            throw BizException.forbidden("无权访问该任务"); // 越权防护（F9.5）
        }
        return new TaskService.ReadAccess(task, platform, own || platformContentService.hasFullAccess(user));
    }

    /** 封面代理/SSE 等只读旁路：own 或 platform+published（不检查时长，过期买家也可见封面与进度） */
    public VideoTask readableTask(LoginUser user, long id) {
        return readAccess(user, id).task();
    }

    /** 读取预生成词汇表（无产物/读取失败返回 null，前端按未生成处理） */
    Object readVocabJson(String path) {
        if (path == null) {
            return null;
        }
        try {
            return om.readValue(Path.of(path).toFile(), Object.class);
        } catch (IOException e) {
            log.warn("vocab.json 读取失败: {}", path, e);
            return null;
        }
    }


    /** 任务归属 + 产物路径（不存在/无产物抛业务异常）；供学习模块读产物 */
    public String ownedArtifactPath(LoginUser user, long taskId, String type) {
        ownTask(user, taskId);
        String p = statusService.artifactPathOf(taskId, type);
        if (p == null) {
            throw new BizException("该内容尚未生成");
        }
        return p;
    }

    /**
     * 字幕编辑回写：整表覆盖 cues.json 并同步重写 subtitle.srt。
     * 总结/导图/词汇基于旧文稿不自动重生成，可在播放器页手动重新生成。
     */
    private void ensureEditableCues(long id) {
        // 与流水线互斥：转写/重新生成进行中直写 cues.json 会与流水线并发写同一文件造成损坏
        PipelineExecutor executor = executorProvider.getIfAvailable();
        VideoTask cur = taskMapper.selectById(id);
        if (cur != null && TaskStatus.isProcessing(cur.getStatus())) {
            throw new BizException("任务正在处理中，请等完成后再编辑字幕");
        }
        if (executor != null && executor.isRunning(id)) {
            throw new BizException("任务正在处理中，请等完成后再编辑字幕");
        }
    }

    private static void validateCues(List<Cue> cues) {
        if (cues == null || cues.isEmpty()) {
            throw new BizException("字幕不能为空");
        }
        if (cues.size() > 20000) {
            throw new BizException("字幕条数超出上限");
        }
        for (Cue c : cues) {
            if (c == null || c.t() == null || c.t().isBlank()) {
                throw new BizException("存在空字幕行，请检查后保存");
            }
            if (c.e() < c.s()) {
                throw new BizException("存在结束时间早于开始时间的字幕行，请检查后保存");
            }
        }
    }

    public void saveCues(LoginUser user, long id, List<Cue> cues) {
        ownTask(user, id);
        ensureEditableCues(id);
        validateCues(cues);
        Path dir = storage.taskDir(user.id(), id);
        Path cuesPath = dir.resolve("cues.json");
        List<Cue> oldCues = readCuesFile(cuesPath);
        try {
            com.vid2note.common.util.AtomicFiles.writeString(cuesPath, om.writeValueAsString(cues));
            com.vid2note.common.util.AtomicFiles.writeString(dir.resolve("subtitle.srt"),
                    com.vid2note.common.util.SrtUtil.toSrt(cues));
        } catch (IOException e) {
            log.error("字幕保存失败: taskId={}", id, e);
            throw new BizException("字幕保存失败：" + e.getClass().getSimpleName());
        }
        Path srtPath = dir.resolve("subtitle.srt");
        if (statusService.artifactPathOf(id, TaskArtifact.CUES) == null) {
            statusService.addArtifact(id, TaskArtifact.CUES, cuesPath.toString());
        }
        if (statusService.artifactPathOf(id, TaskArtifact.SRT) == null) {
            statusService.addArtifact(id, TaskArtifact.SRT, srtPath.toString());
        }
        // 行集变化（编辑删/增行）时把按 sentIdx 持久化的收藏/笔记重映射到新下标，防止错位
        sentIdxRemapper.remap(user.id(), id, oldCues, cues);
        boolean changed = oldCues == null || !oldCues.equals(cues);
        if (changed) {
            translationService.onCuesEdited(id, user.id());
        }
        log.info("字幕已编辑保存: taskId={}, cues={}", id, cues.size());
    }

    /** 旧手动保存入口（缺省归档一次旧总结历史，保持历史恢复等既有调用兼容）。 */
    public SummarySavedVO saveSummary(LoginUser user, long id, String md) {
        return saveSummary(user, id, md, true, null);
    }

    /**
     * 总结编辑保存（自动保存复用）：整篇覆盖 summary.md；#107 起导图由文稿生成，编辑总结不再令导图过期
     * （仅写总结指纹，返回现有导图与 mapStale=false）。
     * snapshot=true 才归档旧总结历史（自动保存一次编辑会话只首次传 true，避免高频快照）；
     * baseRevision 非空时校验当前 summary.md 内容版本，冲突返回 40901。
     */
    public SummarySavedVO saveSummary(LoginUser user, long id, String md, boolean snapshot, String baseRevision) {
        VideoTask task = ownTask(user, id);
        ensureSummaryEditable(task, id, md);
        String oldSummary = statusService.artifactPathOf(id, TaskArtifact.SUMMARY);
        if (baseRevision != null && !baseRevision.equals(summaryRevisionOf(oldSummary))) {
            throw new BizException(ResultCode.CONFLICT, "总结已在其他位置修改，请刷新后重试");
        }
        Path dir = storage.taskDir(user.id(), id);
        Path summaryPath = oldSummary != null ? Path.of(oldSummary) : dir.resolve("summary.md");
        if (oldSummary != null) {
            if (snapshot) historyService.archiveHistory(id, TaskArtifact.SUMMARY, oldSummary, dir);
        } else {
            // 手写总结：任务尚无总结产物（未跑 LLM 总结），直接创建并登记
            statusService.addArtifact(id, TaskArtifact.SUMMARY, summaryPath.toString());
        }
        try {
            com.vid2note.common.util.AtomicFiles.writeString(summaryPath, md);
        } catch (IOException e) {
            log.error("总结编辑保存失败: taskId={}", id, e);
            throw new BizException("总结保存失败：" + e.getClass().getSimpleName());
        }
        // 过期指纹：保存后的总结基于当前文稿；导图由文稿生成，编辑总结不再标 mapStale；
        // 译文同步状态更新原文最后修改时间并随响应下发
        ArtifactMetaSupport.writeSummaryMeta(dir, statusService.artifactPathOf(id, TaskArtifact.CUES));
        var translation = translationService.afterSummaryEdited(task, dir);
        String newRevision = ContentRevision.of(md);
        Object mapTree = readExistingMapTree(id);
        log.info("总结已编辑保存（导图不因总结过期）: taskId={}, chars={}, snapshot={}", id, md.length(), snapshot);
        return new SummarySavedVO(mapTree, newRevision, false, translation);
    }

    private void ensureSummaryEditable(VideoTask task, long id, String md) {
        // 与流水线互斥：总结/导图再生进行中覆写产物文件会与流水线并发写同一文件造成损坏
        PipelineExecutor executor = executorProvider.getIfAvailable();
        if (task != null && TaskStatus.isProcessing(task.getStatus())) {
            throw new BizException("任务正在处理中，请等完成后再编辑总结");
        }
        if (executor != null && executor.isRunning(id)) {
            throw new BizException("任务正在处理中，请等完成后再编辑总结");
        }
        if (md == null || md.isBlank()) {
            throw new BizException("总结内容不能为空");
        }
        if (md.length() > 200_000) {
            throw new BizException("总结内容超出长度上限");
        }
    }

    private String summaryRevisionOf(String path) {
        if (path == null) return ContentRevision.of("");
        try {
            Path f = Path.of(path);
            return ContentRevision.of(Files.exists(f) ? Files.readString(f) : "");
        } catch (IOException e) {
            log.warn("总结版本读取失败，按空内容处理: path={}", path, e);
            return ContentRevision.of("");
        }
    }

    /** 读取现有导图树（不自动重建；无产物/读取失败返回 null） */
    private Object readExistingMapTree(long id) {
        String mapPath = statusService.artifactPathOf(id, TaskArtifact.MAP);
        if (mapPath == null) {
            return null;
        }
        try {
            return om.readValue(Path.of(mapPath).toFile(), Object.class);
        } catch (IOException e) {
            log.warn("map.json 读取失败（总结保存响应）: taskId={}", id, e);
            return null;
        }
    }

    
    private List<Cue> readCuesFile(Path p) {
        try {
            if (!Files.exists(p)) {
                return null;
            }
            return om.readValue(p.toFile(), new com.fasterxml.jackson.core.type.TypeReference<List<Cue>>() {
            });
        } catch (Exception e) { log.debug("读取任务文稿失败: {}", e.getClass().getSimpleName());
            return null;
        }
    }


}
