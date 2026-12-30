package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.file.FileStorageService;
import com.vid2note.pipeline.PipelineExecutor;
import com.vid2note.pipeline.SummaryPrompts;
import com.vid2note.task.dto.ArtifactHistoryVO;
import com.vid2note.task.dto.HistoryContentVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 产物历史快照/历史版本/任务删除（2026-12-25 T6 从 TaskService 拆出；行为不变）。
 */
@Service
public class TaskHistoryService {

    private static final Logger log = LoggerFactory.getLogger(TaskHistoryService.class);

    private final VideoTaskMapper taskMapper;
    private final TaskArtifactMapper artifactMapper;
    private final TaskArtifactHistoryMapper historyMapper;
    private final FileStorageService storage;
    private final ObjectMapper om;
    private final ObjectProvider<PipelineExecutor> executorProvider;
    private final ThreadPoolTaskExecutor cleanupExecutor;

    public TaskHistoryService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper,
                              TaskArtifactHistoryMapper historyMapper, FileStorageService storage,
                              ObjectMapper om, ObjectProvider<PipelineExecutor> executorProvider,
                              @Qualifier("cleanupPool") ThreadPoolTaskExecutor cleanupExecutor) {
        this.taskMapper = taskMapper;
        this.artifactMapper = artifactMapper;
        this.historyMapper = historyMapper;
        this.storage = storage;
        this.om = om;
        this.executorProvider = executorProvider;
        this.cleanupExecutor = cleanupExecutor;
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

    /** 每任务每类型保留的历史快照上限（超出删最旧的记录+文件） */
    private static final int HISTORY_KEEP = 10;

    /**
     * 重新生成前快照旧产物到任务目录 history/ 下（失败仅告警，不阻塞重新生成）。
     * created_at 沿用原产物生成时间，历史列表按它展示「生成于」。
     */
    void archiveHistory(long taskId, String type, String srcPath, Path dir) {
        if (srcPath == null) {
            return;
        }
        try {
            Path src = Path.of(srcPath);
            if (!Files.exists(src)) {
                return;
            }
            String fn = src.getFileName().toString();
            int dot = fn.lastIndexOf('.');
            Path histDir = dir.resolve("history");
            Files.createDirectories(histDir);
            Path dest = histDir.resolve(System.currentTimeMillis() + "-" + type + (dot >= 0 ? fn.substring(dot) : ""));
            Files.copy(src, dest);
            TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                    .eq(TaskArtifact::getTaskId, taskId).eq(TaskArtifact::getType, type));
            TaskArtifactHistory h = new TaskArtifactHistory();
            h.setTaskId(taskId);
            h.setType(type);
            h.setPath(dest.toString());
            h.setSize(Files.size(dest));
            h.setCreatedAt(a != null && a.getCreatedAt() != null ? a.getCreatedAt() : LocalDateTime.now());
            historyMapper.insert(h);
            trimHistory(taskId, type, histDir);
            log.info("旧产物已快照入历史: taskId={}, type={}, file={}", taskId, type, dest.getFileName());
        } catch (Exception e) {
            log.warn("产物历史快照失败（忽略，继续重新生成）: taskId={}, type={}", taskId, type, e);
        }
    }

    /** 每任务每类型只留最近 HISTORY_KEEP 份快照，超出的删记录并删文件（文件仅限历史目录内） */
    private void trimHistory(long taskId, String type, Path histDir) {
        TaskRegenSupport.FileOps ops = new TaskRegenSupport.FileOps();
        trimHistoryInTx(taskId, type, histDir, ops);
        deleteFiles(ops.deletes);
    }

    /** 事务内：清理超出 HISTORY_KEEP 的历史记录（DB 删除），文件删除收集到提交后执行 */
    private void trimHistoryInTx(long taskId, String type, Path histDir, TaskRegenSupport.FileOps ops) {
        List<TaskArtifactHistory> all = historyMapper.selectList(new LambdaQueryWrapper<TaskArtifactHistory>()
                .eq(TaskArtifactHistory::getTaskId, taskId)
                .eq(TaskArtifactHistory::getType, type)
                .orderByDesc(TaskArtifactHistory::getId));
        for (TaskArtifactHistory h : all.subList(Math.min(HISTORY_KEEP, all.size()), all.size())) {
            historyMapper.deleteById(h.getId());
            try {
                Path p = Path.of(h.getPath());
                if (p.startsWith(histDir)) {
                    ops.deletes.add(p);
                }
            } catch (Exception e) {
                log.warn("历史快照文件路径无效（忽略删除）: taskId={}, type={}, path={}", taskId, type, h.getPath());
            }
        }
    }

    /**
     * 重构事务内归档旧产物：只做 DB 读取/插入/裁剪记录（失败抛出让事务回滚），
     * 文件复制与过期快照文件删除收集到 ops，事务提交后再由 applyFileOps 执行。
     */
    void archiveHistoryInTx(long taskId, String type, String srcPath, Path dir, TaskRegenSupport.FileOps ops) {
        if (srcPath == null) {
            return;
        }
        Path src;
        long size;
        try {
            src = Path.of(srcPath);
            if (!Files.exists(src)) {
                return;
            }
            size = Files.size(src);
        } catch (Exception e) {
            log.warn("产物历史快照文件检查失败（忽略，继续重新生成）: taskId={}, type={}", taskId, type, e);
            return;
        }
        String fn = src.getFileName().toString();
        int dot = fn.lastIndexOf('.');
        Path histDir = dir.resolve("history");
        Path dest = histDir.resolve(System.currentTimeMillis() + "-" + type + (dot >= 0 ? fn.substring(dot) : ""));
        TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId).eq(TaskArtifact::getType, type));
        TaskArtifactHistory h = new TaskArtifactHistory();
        h.setTaskId(taskId);
        h.setType(type);
        h.setPath(dest.toString());
        h.setSize(size);
        h.setCreatedAt(a != null && a.getCreatedAt() != null ? a.getCreatedAt() : LocalDateTime.now());
        historyMapper.insert(h);
        ops.copies.add(new TaskRegenSupport.CopyOp(src, dest));
        trimHistoryInTx(taskId, type, histDir, ops);
    }

    /** 事务提交后执行文件操作：先复制归档快照，再删原产物/过期快照/错误标记（失败仅告警） */
    void applyFileOps(TaskRegenSupport.FileOps ops) {
        for (TaskRegenSupport.CopyOp c : ops.copies) {
            try {
                Files.createDirectories(c.dest().getParent());
                Files.copy(c.src(), c.dest());
                log.info("旧产物已快照入历史: file={}", c.dest().getFileName());
            } catch (Exception e) {
                log.warn("产物历史快照文件复制失败（忽略）: src={}", c.src(), e);
            }
        }
        deleteFiles(ops.deletes);
    }

    private void deleteFiles(List<Path> paths) {
        for (Path p : paths) {
            try {
                Files.deleteIfExists(p);
            } catch (Exception e) {
                log.warn("产物文件删除失败（忽略）: {}", p, e);
            }
        }
    }

    /** 历史版本列表（播放器页「历史版本」弹窗）：新→旧 */
    public List<ArtifactHistoryVO> history(LoginUser user, long id) {
        ownTask(user, id);
        return historyMapper.selectList(new LambdaQueryWrapper<TaskArtifactHistory>()
                        .eq(TaskArtifactHistory::getTaskId, id)
                        .orderByDesc(TaskArtifactHistory::getId))
                .stream()
                .map(h -> new ArtifactHistoryVO(h.getId(), h.getType(), h.getCreatedAt(), h.getSize()))
                .toList();
    }

    /** 历史版本内容：summary→text、cues→cues、map→mapTree、vocab→vocab（其余按文本读） */
    public HistoryContentVO historyContent(LoginUser user, long id, long hid) {
        ownTask(user, id);
        TaskArtifactHistory h = historyMapper.selectById(hid);
        if (h == null || h.getTaskId() != id) {
            throw new BizException("历史版本不存在");
        }
        Path p = Path.of(h.getPath());
        if (!Files.exists(p)) {
            throw new BizException("该历史版本的快照文件已不存在");
        }
        String text = null;
        List<Cue> cues = null;
        Object mapTree = null;
        Object vocab = null;
        try {
            switch (h.getType()) {
                case TaskArtifact.SUMMARY -> text = SummaryPrompts.cleanSummaryOutput(Files.readString(p));
                case TaskArtifact.CUES -> cues = om.readValue(p.toFile(), new TypeReference<List<Cue>>() {
                });
                case TaskArtifact.MAP -> mapTree = om.readValue(p.toFile(), Object.class);
                case TaskArtifact.VOCAB -> vocab = om.readValue(p.toFile(), Object.class);
                default -> {
                    String type = h.getType() == null ? "" : h.getType();
                    if (type.startsWith("summary_trans")) {
                        text = Files.readString(p); // 总结译文历史按 Markdown 只读展示
                    } else if (type.startsWith("map_trans")) {
                        mapTree = om.readValue(p.toFile(), Object.class); // 导图译文历史按树形只读展示
                    } else {
                        text = Files.readString(p);
                    }
                }
            }
        } catch (IOException e) {
            log.warn("历史版本内容读取失败: taskId={}, hid={}, type={}", id, hid, h.getType(), e);
            throw new BizException("历史版本内容读取失败");
        }
        return new HistoryContentVO(h.getId(), h.getType(), h.getCreatedAt(), text, cues, mapTree, vocab);
    }

    /** 事务内删除产物记录；文件删除收集到 ops，事务提交后执行（文件仅限任务目录内，防误删外部路径） */
    void removeArtifactInTx(long taskId, String type, String srcPath, Path dir, TaskRegenSupport.FileOps ops) {
        artifactMapper.delete(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type));
        if (srcPath == null) {
            return;
        }
        try {
            Path p = Path.of(srcPath);
            if (p.startsWith(dir)) {
                ops.deletes.add(p);
            }
        } catch (Exception e) {
            log.warn("产物文件路径无效（忽略删除）: taskId={}, type={}", taskId, type, e);
        }
    }

    /** 删除（F9.4）：标记 DELETED → 取消执行 → 异步清理文件与记录 */
    public void delete(LoginUser user, long id) {
        VideoTask task = ownTask(user, id);
        task.setStatus(TaskStatus.DELETED);
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(task);

        PipelineExecutor executor = executorProvider.getIfAvailable();
        if (executor != null) {
            executor.cancel(id);
        }
        cleanupExecutor.execute(() -> {
            try {
                // 等待流水线线程退出（最多 15s），避免边删边写
                for (int i = 0; i < 30 && executor != null && executor.isRunning(id); i++) {
                    Thread.sleep(500);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            storage.deleteRecursively(storage.taskDir(task.getUserId(), id));
            artifactMapper.delete(new LambdaQueryWrapper<TaskArtifact>().eq(TaskArtifact::getTaskId, id));
            historyMapper.delete(new LambdaQueryWrapper<TaskArtifactHistory>().eq(TaskArtifactHistory::getTaskId, id));
            taskMapper.deleteById(id);
            log.info("任务已删除: taskId={}", id);
        });
    }
}
