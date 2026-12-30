package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.config.AppProperties;
import com.vid2note.pipeline.PipelineExecutor;
import com.vid2note.task.dto.TaskProgressEvent;
import com.vid2note.user.ProviderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 任务进度/产物/调度（2026-12-25 T6 从 TaskService 拆出；行为不变）。
 * 保留 TaskService 同名入口委托，调度注解迁移到本类，避免重复调度。
 */
@Service
public class TaskStatusService {

    private static final Logger log = LoggerFactory.getLogger(TaskStatusService.class);

    private final VideoTaskMapper taskMapper;
    private final TaskArtifactMapper artifactMapper;
    private final TaskSseEmitter sse;
    private final AppProperties props;
    private final ObjectProvider<PipelineExecutor> executorProvider;
    private final ProviderService providerService;

    public TaskStatusService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper,
                             TaskSseEmitter sse, AppProperties props,
                             ObjectProvider<PipelineExecutor> executorProvider,
                             ProviderService providerService) {
        this.taskMapper = taskMapper;
        this.artifactMapper = artifactMapper;
        this.sse = sse;
        this.props = props;
        this.executorProvider = executorProvider;
        this.providerService = providerService;
    }

    private Map<String, String> artifactMap(long taskId) {
        Map<String, String> map = new HashMap<>();
        for (TaskArtifact a : artifactMapper.selectList(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId))) {
            map.put(a.getType(), a.getPath());
        }
        return map;
    }

    public String artifactPathOf(long taskId, String type) {
        TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type));
        return a == null ? null : a.getPath();
    }


    public Map<String, String> artifactsOf(long taskId) {
        return artifactMap(taskId);
    }


    public void updateProgress(long taskId, String status, Integer progress, String detail) {
        VideoTask cur = taskMapper.selectById(taskId);
        if (cur == null || TaskStatus.DELETED.equals(cur.getStatus())) {
            return; // 已删除任务不复活（与 markFailed 同守卫）：删除后流水线残余进度写入会把它改回处理态
        }
        VideoTask t = new VideoTask();
        t.setId(taskId);
        t.setStatus(status);
        if (progress != null) {
            t.setProgress(Math.max(0, Math.min(100, progress)));
        }
        t.setStepDetail(truncate(detail, 256));
        t.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(t);
        // ownerId 取重查的 cur（t 是新建的部分字段对象，getUserId 为 null 会让用户级聚合推送被跳过）
        sse.send(taskId, cur.getUserId(), new TaskProgressEvent(taskId, status, t.getProgress(), t.getStepDetail(), null, null));
    }

    public void updateMeta(long taskId, String title, String coverUrl, Double duration) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null) {
            return;
        }
        if (title != null && (t.getTitle() == null || t.getTitle().isBlank())) {
            t.setTitle(truncate(title, 500));
        }
        if (coverUrl != null && t.getCoverUrl() == null) {
            t.setCoverUrl(truncate(coverUrl, 1000));
        }
        if (duration != null && t.getDuration() == null) {
            t.setDuration(java.math.BigDecimal.valueOf(duration));
        }
        t.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(t);
    }

    public void addArtifact(long taskId, String type, String path) {
        TaskArtifact a = new TaskArtifact();
        a.setTaskId(taskId);
        a.setType(type);
        a.setPath(path);
        a.setCreatedAt(LocalDateTime.now());
        try {
            artifactMapper.insert(a);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 重试场景下产物已登记，忽略
        }
    }

    public void markFailed(long taskId, String code, String msg) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || TaskStatus.DELETED.equals(t.getStatus())) {
            return;
        }
        t.setStatus(TaskStatus.FAILED);
        t.setErrorCode(truncate(code, 64));
        t.setErrorMsg(truncate(msg, 500));
        t.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(t);
        sse.send(taskId, t.getUserId(), new TaskProgressEvent(taskId, TaskStatus.FAILED, t.getProgress(),
                t.getStepDetail(), code, msg));
    }

    public void markDone(long taskId) {
        VideoTask cur = taskMapper.selectById(taskId);
        if (cur == null || TaskStatus.DELETED.equals(cur.getStatus())) {
            return;
        }
        // DONE 清空重构选项（失败/中断/取消/重启保留，重试/恢复仍按原重构目标执行）
        taskMapper.update(null, new LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, taskId)
                .set(VideoTask::getStatus, TaskStatus.DONE)
                .set(VideoTask::getProgress, 100)
                .set(VideoTask::getStepDetail, "完成")
                .set(VideoTask::getRegenFlags, null)
                .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
        sse.send(taskId, cur.getUserId(),
                new TaskProgressEvent(taskId, TaskStatus.DONE, 100, "完成", null, null));
    }

    /** ASR 分段进度回调（F5.3）：转写区间映射 62%→90% */
    public void transcribeProgress(long taskId, int done, int total) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || !TaskStatus.TRANSCRIBING.equals(t.getStatus())) {
            return;
        }
        int pct = total <= 0 ? 90 : 62 + (int) (28.0 * done / total);
        updateProgress(taskId, TaskStatus.TRANSCRIBING, Math.min(pct, 90), "转写中 " + done + "/" + total + " 段");
    }

    /** 标记任务已被用户取消（删除时），流水线检测后快速退出 */
    public boolean isDeleted(long taskId) {
        VideoTask t = taskMapper.selectById(taskId);
        return t == null || TaskStatus.DELETED.equals(t.getStatus());
    }

    // ================= 供流水线执行器使用 =================

    public VideoTask getTaskEntity(long taskId) {
        return taskMapper.selectById(taskId);
    }

    public boolean hasArtifact(long taskId, String type) {
        return artifactMapper.selectCount(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type)) > 0;
    }

    public String artifactPath(long taskId, String type) {
        TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type));
        return a == null ? null : a.getPath();
    }

    public String callbackBaseUrl() {
        return props.getPipeline().getCallbackBaseUrl();
    }

    public String internalToken() {
        return props.getPipeline().getInternalToken();
    }


    /**
     * 排队调度（任务 4）：创建不再拒单——任务一律 PENDING 入队，这里周期性按
     * 「每用户并发上限」领取最早的 PENDING 任务提交执行，超出上限的继续排队等待。
     * CAS 领取（PENDING→DOWNLOADING 原子更新）防止重复提交。
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 3000, initialDelay = 5000)
    public void dispatchPendingTasks() {
        List<VideoTask> pending = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getStatus, TaskStatus.PENDING)
                .orderByAsc(VideoTask::getCreatedAt)
                .orderByAsc(VideoTask::getId)); // created_at 秒级精度，批量上传同秒创建时按 id 兜底 FIFO
        if (pending.isEmpty()) {
            return;
        }
        // 每用户并发上限按其语音识别模式区分：云端 ASR（识别走 API，本机不重）放宽，本地 FunASR 保守
        Map<Long, Integer> maxPerUser = new HashMap<>();
        Map<Long, Long> runningPerUser = runningCounts();
        for (VideoTask t : pending) {
            long running = runningPerUser.getOrDefault(t.getUserId(), 0L);
            if (running >= maxPerUser.computeIfAbsent(t.getUserId(), this::runningLimitOf)) {
                continue;
            }
            int claimed = taskMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                            .eq(VideoTask::getId, t.getId())
                            .eq(VideoTask::getStatus, TaskStatus.PENDING)
                            .set(VideoTask::getStatus, TaskStatus.DOWNLOADING)
                            .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
            if (claimed != 1) {
                continue; // 已被其他调度周期领取/删除
            }
            runningPerUser.put(t.getUserId(), running + 1);
            submit(t.getId());
        }
    }

    /** 用户的并发上限：启用中的语音识别为云端 API 时用 cloud 上限，否则（内置 FunASR/未配置）用保守上限 */
    private int runningLimitOf(long userId) {
        int cloud = props.getPipeline().getMaxConcurrentUserTasksCloud();
        int local = props.getPipeline().getMaxConcurrentUserTasks();
        try {
            com.vid2note.user.UserProvider asr = providerService.active(userId, com.vid2note.user.ProviderService.KIND_ASR);
            boolean cloudAsr = asr != null && !com.vid2note.user.ProviderService.PRESET_LOCAL.equals(asr.getPreset());
            return cloudAsr ? Math.max(cloud, local) : local;
        } catch (Exception e) { log.debug("读取语音识别供应商失败，使用本地并发上限: {}", e.getClass().getSimpleName());
            return local;
        }
    }

    /** 各用户「运行中」（不含 PENDING 排队）任务数 */
    private Map<Long, Long> runningCounts() {
        List<VideoTask> running = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .in(VideoTask::getStatus, java.util.List.of(
                        TaskStatus.DOWNLOADING, TaskStatus.TRANSCRIBING, TaskStatus.SUMMARIZING, TaskStatus.MINDMAPPING)));
        Map<Long, Long> out = new HashMap<>();
        for (VideoTask t : running) {
            out.merge(t.getUserId(), 1L, Long::sum);
        }
        return out;
    }


    private void submit(long taskId) {
        PipelineExecutor executor = executorProvider.getIfAvailable();
        if (executor == null) {
            markFailed(taskId, "EXECUTOR_OFFLINE", "流水线执行器未就绪");
            return;
        }
        try {
            executor.submit(taskId);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // 队列满被拒绝：回滚到 PENDING 等下一轮调度领取，避免任务卡在处理态无人认领
            log.warn("流水线队列已满，任务回退排队: taskId={}", taskId);
            taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                    .eq(VideoTask::getId, taskId)
                    .set(VideoTask::getStatus, TaskStatus.PENDING)
                    .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
        }
    }


    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
