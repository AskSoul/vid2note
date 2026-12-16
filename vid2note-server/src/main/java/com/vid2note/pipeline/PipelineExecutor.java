package com.vid2note.pipeline;

import com.vid2note.task.TaskService;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 流水线执行器（技术文档 §4）：
 * DOWNLOAD(含抽轨) → TRANSCRIBE → SUMMARIZE → MINDMAP → DONE。
 * 产物已存在的步骤自动跳过（断点重试，F9.3）；失败停在当前步骤可重试；
 * 通过 SSE 推送进度；删除任务通过 cancel 标志快速退出。
 */
@Component
public class PipelineExecutor {

    private static final Logger log = LoggerFactory.getLogger(PipelineExecutor.class);

    private final ThreadPoolTaskExecutor pool;
    private final TaskService taskService;
    private final SettingsService settingsService;
    private final ProviderService providerService;
    private final com.vid2note.learn.SubtitleI18nService subtitleI18nService;
    private final List<PipelineStep> steps;
    private final Map<Long, AtomicBoolean> cancels = new ConcurrentHashMap<>();
    /** 重新生成登记的一次性开关（requestRegen 写入，下次该任务的流水线运行消费即清） */
    private final Map<Long, RegenFlags> regenFlags = new ConcurrentHashMap<>();

    /** 重新生成的强制开关：forceSummary=总结无视「仅生成文稿」；forceAsr=文稿强制语音识别；forceChunks=词块标注无视生成开关 */
    public record RegenFlags(boolean forceSummary, boolean forceAsr, boolean forceChunks) {
    }

    public PipelineExecutor(@Qualifier("pipelinePool") ThreadPoolTaskExecutor pool,
                            TaskService taskService, SettingsService settingsService,
                            ProviderService providerService,
                            com.vid2note.learn.SubtitleI18nService subtitleI18nService,
                            List<PipelineStep> steps) {
        this.pool = pool;
        this.taskService = taskService;
        this.settingsService = settingsService;
        this.providerService = providerService;
        this.subtitleI18nService = subtitleI18nService;
        this.steps = steps;
    }

    /** 重新生成请求登记（任务入队时调用，流水线实际运行时生效） */
    public void requestRegen(long taskId, boolean forceSummary, boolean forceAsr, boolean forceChunks) {
        regenFlags.put(taskId, new RegenFlags(forceSummary, forceAsr, forceChunks));
    }

    public void submit(long taskId) {
        // 判重 + 抢占合一：putIfAbsent 新插入时返回 null（不是新值本身！）——
        // 若把返回值当标志位传给 worker，worker 一启动就 NPE（2026-10-25 17:57 三任务卡死根因）。
        // 故先建实例再抢占：只有 putIfAbsent 返回 null（=我们新建的这条被放入）才启动 worker。
        if (cancels.get(taskId) != null) {
            log.info("任务已有 worker 在跑，忽略重复提交: taskId={}", taskId);
            return;
        }
        AtomicBoolean cancel = new AtomicBoolean(false);
        if (cancels.putIfAbsent(taskId, cancel) != null) {
            log.info("任务已有 worker 在跑，忽略重复提交: taskId={}", taskId);
            return;
        }
        try {
            pool.execute(() -> {
                try {
                    run(taskId, cancel);
                } finally {
                    cancels.remove(taskId);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // 队列满被拒绝：回收标志位，否则 isRunning 永真、任务永久卡住无法 regen/删除
            cancels.remove(taskId);
            throw e;
        }
    }

    public void cancel(long taskId) {
        AtomicBoolean c = cancels.get(taskId);
        if (c != null) {
            c.set(true);
        }
    }

    public boolean isRunning(long taskId) {
        return cancels.containsKey(taskId);
    }

    private void run(long taskId, AtomicBoolean cancel) {
        VideoTask task = taskService.getTaskEntity(taskId);
        if (task == null) {
            return;
        }
        UserSetting setting = settingsService.loadSetting(task.getUserId());
        // 各平台用户 Cookie 只发往对应站点（2026-11-09 扩展 Twitter/Instagram/Facebook；
        // 未配置平台不进 Map，generic 等未知站点不携带任何 Cookie）
        java.util.Map<String, String> platformCookies = new java.util.HashMap<>();
        if (setting != null) {
            String bilibiliCookie = settingsService.decryptCookie(setting);
            if (bilibiliCookie != null) {
                platformCookies.put(com.vid2note.common.util.Platforms.BILIBILI, bilibiliCookie);
            }
            String douyinCookie = settingsService.decryptDouyinCookie(setting);
            if (douyinCookie != null) {
                platformCookies.put(com.vid2note.common.util.Platforms.DOUYIN, douyinCookie);
            }
            String youtubeCookie = settingsService.decryptYoutubeCookie(setting);
            if (youtubeCookie != null) {
                platformCookies.put(com.vid2note.common.util.Platforms.YOUTUBE, youtubeCookie);
            }
            String twitterCookie = settingsService.decryptTwitterCookie(setting);
            if (twitterCookie != null) {
                platformCookies.put(com.vid2note.common.util.Platforms.TWITTER, twitterCookie);
            }
            String instagramCookie = settingsService.decryptInstagramCookie(setting);
            if (instagramCookie != null) {
                platformCookies.put(com.vid2note.common.util.Platforms.INSTAGRAM, instagramCookie);
            }
            String facebookCookie = settingsService.decryptFacebookCookie(setting);
            if (facebookCookie != null) {
                platformCookies.put(com.vid2note.common.util.Platforms.FACEBOOK, facebookCookie);
            }
        }

        // 大模型：启用中的供应商（无 → 仅生成文稿）；关闭深度思考为用户级行为开关
        com.vid2note.user.UserProvider llmProvider = providerService.active(task.getUserId(), ProviderService.KIND_LLM);
        boolean noThinking = setting != null && setting.getLlmNoThinking() != null && setting.getLlmNoThinking() == 1;
        TaskContext.LlmConfig llm = llmProvider == null ? null : new TaskContext.LlmConfig(
                llmProvider.getBaseUrl(), llmProvider.getModel(), providerService.decryptKey(llmProvider), noThinking);

        // 语音识别：启用中的供应商（local/无 → 内置 FunASR 本地转写）
        com.vid2note.user.UserProvider asrProvider = providerService.active(task.getUserId(), ProviderService.KIND_ASR);
        TaskContext.CloudAsr cloudAsr = providerService.cloudAsrOf(asrProvider);

        RegenFlags regen = regenFlags.remove(taskId);
        TaskContext ctx = new TaskContext(
                task, setting, llm, platformCookies,
                cloudAsr,
                new CtxOps(taskId),
                cancel,
                regen != null && regen.forceSummary(),
                regen != null && regen.forceAsr(),
                regen != null && regen.forceChunks());
        try {
            for (PipelineStep step : steps) {
                if (cancel.get() || taskService.isDeleted(taskId)) {
                    log.info("任务已取消，流水线退出: taskId={}", taskId);
                    return;
                }
                if (step.skip(ctx)) {
                    log.info("跳过步骤 {} (taskId={})", step.name(), taskId);
                    continue;
                }
                step.run(ctx);
            }
            if (!cancel.get()) {
                taskService.markDone(taskId);
                // 「视频加载双语字幕」开启时后台预生成另一语言译文（fire-and-forget，不影响任务状态）
                subtitleI18nService.autoGenerateForTask(task);
            }
        } catch (TaskContext.CancelledException e) {
            log.info("任务已被取消: taskId={}", taskId);
        } catch (Exception e) {
            if (cancel.get() || taskService.isDeleted(taskId)) {
                log.info("任务已取消（异常退出）: taskId={}", taskId);
                return;
            }
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.error("任务失败: taskId={}, step error={}", taskId, msg);
            taskService.markFailed(taskId, "PIPELINE_FAILED", msg);
        }
    }

    /** 执行器提供给步骤的任务操作集 */
    class CtxOps implements TaskContext.Ops {

        private final long taskId;
        private long lastProgressAt = 0;

        CtxOps(long taskId) {
            this.taskId = taskId;
        }

        @Override
        public boolean isCancelled() {
            AtomicBoolean c = cancels.get(taskId);
            return (c != null && c.get()) || taskService.isDeleted(taskId);
        }

        @Override
        public void status(String status, int progress, String detail) {
            taskService.updateProgress(taskId, status, progress, detail);
        }

        @Override
        public void progress(int progress, String detail) {
            // 节流：500ms 内只更新一次（下载进度解析很密集）
            long now = System.currentTimeMillis();
            if (now - lastProgressAt < 500) {
                return;
            }
            lastProgressAt = now;
            taskService.updateProgress(taskId, currentStatus(), progress, detail);
        }

        private String currentStatus() {
            VideoTask t = taskService.getTaskEntity(taskId);
            return t == null ? TaskStatus.PENDING : t.getStatus();
        }

        @Override
        public void updateMeta(String title, String coverUrl, Double duration) {
            taskService.updateMeta(taskId, title, coverUrl, duration);
        }

        @Override
        public boolean hasArtifact(String type) {
            return taskService.hasArtifact(taskId, type);
        }

        @Override
        public String artifactPath(String type) {
            return taskService.artifactPath(taskId, type);
        }

        @Override
        public void addArtifact(String type, String path) {
            taskService.addArtifact(taskId, type, path);
        }

        @Override
        public String progressCallbackUrl() {
            String base = taskService.callbackBaseUrl();
            if (base == null || base.isBlank()) {
                return null;
            }
            return base + "/internal/asr/progress?taskId=" + taskId
                    + "&token=" + taskService.internalToken();
        }
    }
}
