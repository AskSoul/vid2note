package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.ResultCode;
import com.vid2note.common.exception.BizException;
import com.vid2note.file.FileStorageService;
import com.vid2note.task.dto.QuickNoteStateVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 随手笔记服务（2026-12-15）：播放器总结区「随记」与字幕页「随手笔记」共用 task_artifact(quick-note)；
 * 空内容 = 删除产物与登记（不参与笔记页聚合/下载）。
 * 从 TaskService 拆出，独立维护读写/聚合逻辑。
 */
@Service
public class TaskNoteService {

    private static final Logger log = LoggerFactory.getLogger(TaskNoteService.class);

    private final VideoTaskMapper taskMapper;
    private final TaskArtifactMapper artifactMapper;
    private final FileStorageService storage;

    public TaskNoteService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper, FileStorageService storage) {
        this.taskMapper = taskMapper;
        this.artifactMapper = artifactMapper;
        this.storage = storage;
    }

    public String quickNote(LoginUser user, long id) {
        mustOwned(user, id);
        return readQuickNote(id);
    }

    /** 自动保存加载：正文 + 内容版本号（空内容返回空串的稳定哈希）。 */
    public QuickNoteStateVO quickNoteState(LoginUser user, long id) {
        mustOwned(user, id);
        String content = readQuickNote(id);
        return new QuickNoteStateVO(content, ContentRevision.of(content));
    }

    /** 旧手动整篇覆盖保存（空内容=删除产物，保持既有调用/探针兼容）。 */
    public String saveQuickNote(LoginUser user, long id, String content) {
        mustOwned(user, id);
        String md = content == null ? "" : content;
        validateNoteLength(md);
        String old = artifactPathOf(id, TaskArtifact.QUICK_NOTE);
        Path dir = storage.taskDir(user.id(), id);
        Path file = old != null ? Path.of(old) : dir.resolve("quick-note.md");
        try {
            if (md.isBlank()) {
                deleteQuickNoteFile(id, old, file);
                return "";
            }
            writeQuickNoteFile(id, old, file, md);
            return md;
        } catch (IOException e) {
            log.error("随手笔记保存失败: taskId={}", id, e);
            throw new BizException("随手笔记保存失败：" + e.getClass().getSimpleName());
        }
    }

    /**
     * 自动保存：带版本冲突检测；空内容只写空草稿并保留产物（避免全选重写时误删），
     * clear=true 才真正删除产物与登记。返回保存后的状态/版本号。
     */
    public QuickNoteStateVO saveQuickNoteAuto(LoginUser user, long id, String content,
                                              String baseRevision, boolean clear) {
        mustOwned(user, id);
        String md = content == null ? "" : content;
        validateNoteLength(md);
        String current = readQuickNote(id);
        if (baseRevision != null && !baseRevision.equals(ContentRevision.of(current))) {
            throw new BizException(ResultCode.CONFLICT, "随记已在其他位置修改，请刷新后重试");
        }
        String old = artifactPathOf(id, TaskArtifact.QUICK_NOTE);
        Path dir = storage.taskDir(user.id(), id);
        Path file = old != null ? Path.of(old) : dir.resolve("quick-note.md");
        try {
            if (clear) {
                deleteQuickNoteFile(id, old, file);
                return new QuickNoteStateVO("", ContentRevision.of(""));
            }
            // 首次自动保存空草稿：没有产物就不创建；已有产物则写空文件保留登记，笔记页按非空过滤
            if (md.isBlank() && old == null) {
                return new QuickNoteStateVO("", ContentRevision.of(""));
            }
            writeQuickNoteFile(id, old, file, md);
            return new QuickNoteStateVO(md, ContentRevision.of(md));
        } catch (IOException e) {
            log.error("随手笔记自动保存失败: taskId={}", id, e);
            throw new BizException("随手笔记保存失败：" + e.getClass().getSimpleName());
        }
    }

    private void validateNoteLength(String md) {
        if (md.length() > 200_000) {
            throw new BizException("随手笔记内容超出长度上限");
        }
    }

    private String readQuickNote(long id) {
        String p = artifactPathOf(id, TaskArtifact.QUICK_NOTE);
        if (p == null) return "";
        try {
            Path f = Path.of(p);
            return Files.exists(f) ? Files.readString(f) : "";
        } catch (IOException e) {
            log.warn("随手笔记读取失败: taskId={}", id, e);
            return "";
        }
    }

    private void writeQuickNoteFile(long id, String old, Path file, String md) throws IOException {
        com.vid2note.common.util.AtomicFiles.writeString(file, md);
        if (old == null) {
            addArtifact(id, TaskArtifact.QUICK_NOTE, file.toString());
            return;
        }
        // 更新时间=最近编辑时间（笔记页「最近动态」用）
        TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, id)
                .eq(TaskArtifact::getType, TaskArtifact.QUICK_NOTE));
        if (a != null) {
            a.setCreatedAt(LocalDateTime.now());
            artifactMapper.updateById(a);
        }
    }

    private void deleteQuickNoteFile(long id, String old, Path file) throws IOException {
        Files.deleteIfExists(file);
        if (old != null) {
            artifactMapper.delete(new LambdaQueryWrapper<TaskArtifact>()
                    .eq(TaskArtifact::getTaskId, id)
                    .eq(TaskArtifact::getType, TaskArtifact.QUICK_NOTE));
        }
    }

    /** 笔记页聚合用：本地用户所有非空随手笔记（taskId → 最近编辑时间） */
    public Map<Long, LocalDateTime> quickNoteTimes(long userId) {
        List<VideoTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED));
        if (tasks.isEmpty()) return Map.of();
        List<Long> ids = tasks.stream().map(VideoTask::getId).toList();
        List<TaskArtifact> arts = artifactMapper.selectList(new LambdaQueryWrapper<TaskArtifact>()
                .in(TaskArtifact::getTaskId, ids)
                .eq(TaskArtifact::getType, TaskArtifact.QUICK_NOTE));
        Map<Long, LocalDateTime> out = new HashMap<>();
        for (TaskArtifact a : arts) {
            try {
                Path f = Path.of(a.getPath());
                if (Files.exists(f) && Files.size(f) > 0 && !Files.readString(f).isBlank()) {
                    out.put(a.getTaskId(), a.getCreatedAt());
                }
            } catch (IOException ignored) {
                // 文件缺失/不可读：视为没有随记
            }
        }
        return out;
    }

    private VideoTask mustOwned(LoginUser user, long id) {
        VideoTask task = taskMapper.selectById(id);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            throw BizException.notFound("任务不存在");
        }
        if (!task.getUserId().equals(user.id())) {
            throw BizException.forbidden("无权访问该任务"); // 越权防护（F9.5）
        }
        return task;
    }

    private String artifactPathOf(long taskId, String type) {
        TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type));
        return a == null ? null : a.getPath();
    }

    private void addArtifact(long taskId, String type, String path) {
        TaskArtifact a = new TaskArtifact();
        a.setTaskId(taskId);
        a.setType(type);
        a.setPath(path);
        a.setCreatedAt(LocalDateTime.now());
        try {
            artifactMapper.insert(a);
        } catch (DuplicateKeyException e) {
            // 重试场景下产物已登记，忽略
        }
    }
}
