package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.common.util.CacheGuard;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.util.Platforms;
import com.vid2note.config.AppProperties;
import com.vid2note.file.FileStorageService;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.DouyinClient;
import com.vid2note.pipeline.FfmpegClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 任务元数据/本地封面/发布时间回填（2026-12-25 T6 从 TaskService 拆出；行为不变）。
 * 依赖只向下：Mapper / 文件 / 平台探测客户端；不反向依赖 TaskService 实例。
 */
@Service
public class TaskMetadataService {

    private static final Logger log = LoggerFactory.getLogger(TaskMetadataService.class);
    private static final Map<Long, Long> META_PROBE_AT = new ConcurrentHashMap<>();
    private static final long META_PROBE_THROTTLE_MS = 10 * 60 * 1000L;

    private final VideoTaskMapper taskMapper;
    private final TaskArtifactMapper artifactMapper;
    private final FileStorageService storage;
    private final SettingsService settingsService;
    private final BilibiliClient bilibiliClient;
    private final DouyinClient douyinClient;
    private final YtDlpClient ytDlpClient;
    private final FfmpegClient ffmpegClient;
    private final AppProperties props;
    private final ThreadPoolTaskExecutor cleanupExecutor;
    private final ThreadPoolTaskExecutor cleanupExecutorRef;

    private final AtomicReference<TaskService.PubBackfillState> pubBackfillState =
            new AtomicReference<>(new TaskService.PubBackfillState(false, 0, 0, 0, null));

    public TaskMetadataService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper,
                               FileStorageService storage, SettingsService settingsService,
                               BilibiliClient bilibiliClient, DouyinClient douyinClient,
                               YtDlpClient ytDlpClient, FfmpegClient ffmpegClient, AppProperties props,
                               @Qualifier("cleanupPool") ThreadPoolTaskExecutor cleanupExecutor,
                               @Qualifier("cleanupPool") ThreadPoolTaskExecutor cleanupExecutorRef) {
        this.taskMapper = taskMapper;
        this.artifactMapper = artifactMapper;
        this.storage = storage;
        this.settingsService = settingsService;
        this.bilibiliClient = bilibiliClient;
        this.douyinClient = douyinClient;
        this.ytDlpClient = ytDlpClient;
        this.ffmpegClient = ffmpegClient;
        this.props = props;
        this.cleanupExecutor = cleanupExecutor;
        this.cleanupExecutorRef = cleanupExecutorRef;
    }

    // ================= 懒补元数据（#60） =================

    private static boolean metaComplete(VideoTask t) {
        return t.getAuthorName() != null && t.getPublishedAt() != null && t.getDescription() != null;
    }

    private static boolean eligibleLazyFill(VideoTask t, LoginUser user) {
        return t != null && Objects.equals(t.getUserId(), user.id())
                && t.getTaskType() != null && t.getTaskType() == VideoTask.TYPE_LINK
                && t.getSourceUrl() != null && !t.getSourceUrl().isBlank();
    }

    private static boolean lazyThrottled(long taskId) {
        long now = System.currentTimeMillis();
        Long last = META_PROBE_AT.get(taskId);
        return last != null && now - last < META_PROBE_THROTTLE_MS;
    }

    public void lazyFillMetadata(LoginUser user, long taskId) {
        VideoTask t = taskMapper.selectById(taskId);
        if (!eligibleLazyFill(t, user) || metaComplete(t) || lazyThrottled(taskId)) {
            return;
        }
        CacheGuard.clearIfOver(META_PROBE_AT, 2000);
        META_PROBE_AT.put(taskId, System.currentTimeMillis());
        cleanupExecutor.execute(() -> runLazyProbe(user, taskId, t));
    }

    private void runLazyProbe(LoginUser user, long taskId, VideoTask t) {
        try {
            YtDlpClient.ProbeResult probe = probeLazy(t, user);
            if (probe != null) {
                VideoTask fresh = taskMapper.selectById(taskId);
                if (fresh != null) {
                    TaskProbeFields.apply(fresh, probe);
                    taskMapper.updateById(fresh);
                    log.info("视频元数据懒补完成: taskId={}, author={}", taskId, fresh.getAuthorName());
                }
            }
        } catch (Exception e) {
            log.info("视频元数据懒补跳过: taskId={}, {}", taskId, e.getMessage());
        }
    }

    private YtDlpClient.ProbeResult probeLazy(VideoTask t, LoginUser user) {
        String platform = t.getPlatform();
        if (Platforms.BILIBILI.equals(platform)) {
            return bilibiliClient.probe(t.getSourceUrl(),
                    settingsService.decryptCookie(settingsService.loadSetting(user.id())));
        }
        if (Platforms.DOUYIN.equals(platform)) {
            return douyinClient.probe(t.getSourceUrl());
        }
        return ytDlpClient.probe(t.getSourceUrl(), null, null,
                Platforms.needsProxy(platform) ? props.getYtdlpProxy() : null);
    }

    // ================= 本地任务封面（#49） =================

    public void scheduleLocalCover(long taskId) {
        cleanupExecutorRef.execute(() -> {
            try {
                generateLocalCover(taskId);
            } catch (Exception e) {
                log.warn("本地封面抽帧失败（保留占位，不影响任务）: taskId={}, {}", taskId, e.getMessage());
            }
        });
    }

    public boolean generateLocalCover(long taskId) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || t.getFileDir() == null) {
            return false;
        }
        Path dir = Path.of(t.getFileDir());
        Path cover = dir.resolve("cover.jpg");
        if (Files.isRegularFile(cover)) {
            return true;
        }
        String source = sourceArtifactPath(taskId);
        Path src = source != null ? Path.of(source) : null;
        if (src == null || !Files.isRegularFile(src)) {
            return false;
        }
        if (isAudioFile(src.getFileName().toString().toLowerCase(Locale.ROOT))) {
            return false;
        }
        try {
            ffmpegClient.extractCover(src, cover);
            return Files.isRegularFile(cover);
        } catch (Exception e) {
            log.info("本地任务无可用视频帧（音频/损坏），保留占位: taskId={}, {}", taskId, e.getMessage());
            return false;
        }
    }

    private String sourceArtifactPath(long taskId) {
        TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId).eq(TaskArtifact::getType, TaskArtifact.SOURCE));
        return a == null ? null : a.getPath();
    }

    private static boolean isAudioFile(String name) {
        return name.endsWith(".mp3") || name.endsWith(".m4a") || name.endsWith(".wav") || name.endsWith(".aac")
                || name.endsWith(".flac") || name.endsWith(".ogg");
    }

    public int backfillLocalCovers(long userId) {
        List<VideoTask> list = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .eq(VideoTask::getPlatform, Platforms.LOCAL)
                .ne(VideoTask::getStatus, TaskStatus.DELETED));
        int done = 0;
        for (VideoTask t : list) {
            try {
                if (t.getFileDir() == null) {
                    continue;
                }
                Path cover = Path.of(t.getFileDir()).resolve("cover.jpg");
                if (Files.isRegularFile(cover)) {
                    continue;
                }
                if (generateLocalCover(t.getId())) {
                    done++;
                }
            } catch (Exception e) {
                log.warn("本地封面回填失败: taskId={}", t.getId(), e);
            }
        }
        return done;
    }

    // ================= 发布时间/元数据回填 =================

    private Path backfillCookieDir(VideoTask t) {
        try {
            if (t.getFileDir() != null) return Path.of(t.getFileDir());
            return storage.ensureTaskDir(t.getUserId(), t.getId());
        } catch (Exception e) { log.debug("解析任务目录失败，回退临时目录: {}", e.getClass().getSimpleName());
            return Path.of(System.getProperty("java.io.tmpdir"));
        }
    }

    public TaskService.PubBackfillState pubBackfillStatus() {
        return pubBackfillState.get();
    }

    public TaskService.PubBackfillState startBackfillPublishedAt(LoginUser user, int limit) {
        TaskService.PubBackfillState cur = pubBackfillState.get();
        if (cur.running()) return cur;
        int max = Math.min(Math.max(limit, 1), 100);
        long total = taskMapper.selectCount(incompleteQuery(user.id()));
        int plan = (int) Math.min(total, max);
        if (plan == 0) {
            TaskService.PubBackfillState idle = new TaskService.PubBackfillState(false, 0, 0, 0, null);
            pubBackfillState.set(idle);
            return idle;
        }
        pubBackfillState.set(new TaskService.PubBackfillState(true, 0, 0, plan, null));
        final LoginUser u = user;
        try {
            cleanupExecutor.execute(() -> runBackfillBackground(u, plan));
        } catch (Exception e) {
            pubBackfillState.set(new TaskService.PubBackfillState(false, 0, 0, plan, LocalDateTime.now().toString()));
            log.warn("发布时间回填提交失败: {}", e.getMessage());
        }
        return pubBackfillState.get();
    }

    private void runBackfillBackground(LoginUser u, int plan) {
        int done = 0;
        try {
            done = backfillPublishedAt(u, plan);
        } catch (Exception e) {
            log.warn("发布时间回填异常结束: {}", e.getMessage());
        } finally {
            pubBackfillState.set(new TaskService.PubBackfillState(false, done, 0, plan, LocalDateTime.now().toString()));
        }
    }

    private LambdaQueryWrapper<VideoTask> incompleteQuery(long userId) {
        return new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .ne(VideoTask::getPlatform, Platforms.LOCAL)
                .isNotNull(VideoTask::getSourceUrl)
                .and(w -> w.isNull(VideoTask::getPublishedAt)
                        .or(o -> o.isNull(VideoTask::getAuthorName))
                        .or(o -> o.isNull(VideoTask::getAuthorId))
                        .or(o -> o.isNull(VideoTask::getDescription))
                        .or(o -> o.isNull(VideoTask::getDuration)));
    }

    public int backfillPublishedAt(LoginUser user, int limit) {
        int max = Math.min(Math.max(limit, 1), 100);
        List<VideoTask> list = taskMapper.selectList(incompleteQuery(user.id())
                .orderByDesc(VideoTask::getId).last("LIMIT " + max));
        int done = 0;
        for (VideoTask t : list) {
            if (tryBackfillOne(user, t)) {
                done++;
            }
        }
        return done;
    }

    private boolean tryBackfillOne(LoginUser user, VideoTask t) {
        try {
            int before = metaFieldCount(t);
            YtDlpClient.ProbeResult probe = probeForBackfill(user, t);
            if (probe == null) {
                log.info("元数据回填跳过（probe 无结果）: taskId={}, platform={}", t.getId(), t.getPlatform());
                return false;
            }
            TaskProbeFields.apply(t, probe);
            if (metaFieldCount(t) <= before) {
                log.info("元数据回填跳过（探针成功但无新字段）: taskId={}, before={}", t.getId(), before);
                return false;
            }
            taskMapper.updateById(t);
            return true;
        } catch (Exception e) {
            log.warn("元数据回填失败（跳过该条）: taskId={}, reason={}", t.getId(), e.getMessage());
            return false;
        }
    }

    private YtDlpClient.ProbeResult probeForBackfill(LoginUser user, VideoTask t) {
        Path dir = backfillCookieDir(t);
        YtDlpClient.CookieSpec cookie = creationCookieFor(user, t.getPlatform(), dir);
        String probeUrl = ytDlpClient.resolveUrl(t.getSourceUrl());
        if (Platforms.DOUYIN.equals(t.getPlatform())) {
            return douyinClient.probe(probeUrl);
        }
        if (Platforms.BILIBILI.equals(t.getPlatform())) {
            return bilibiliProbe(user, probeUrl, cookie);
        }
        return ytDlpClient.probe(probeUrl, cookie, null,
                Platforms.needsProxy(t.getPlatform()) ? props.getYtdlpProxy() : null);
    }

    private YtDlpClient.CookieSpec creationCookieFor(LoginUser user, String platform, Path dir) {
        UserSetting setting = settingsService.loadSetting(user.id());
        String raw = null;
        if (Platforms.YOUTUBE.equals(platform)) {
            raw = settingsService.decryptYoutubeCookie(setting);
        } else if (Platforms.TWITTER.equals(platform)) {
            raw = settingsService.decryptTwitterCookie(setting);
        } else if (Platforms.INSTAGRAM.equals(platform)) {
            raw = settingsService.decryptInstagramCookie(setting);
        } else if (Platforms.FACEBOOK.equals(platform)) {
            raw = settingsService.decryptFacebookCookie(setting);
        } else {
            return null;
        }
        return YtDlpClient.buildCookieSpec(raw, dir);
    }

    private YtDlpClient.ProbeResult bilibiliProbe(LoginUser user, String url, YtDlpClient.CookieSpec probeCookie) {
        try {
            UserSetting setting = settingsService.loadSetting(user.id());
            String biliCookie = setting == null ? null : settingsService.decryptCookie(setting);
            return bilibiliClient.probe(url, biliCookie);
        } catch (Exception e) {
            log.info("B 站原生预解析未成功，回退 yt-dlp: {}", e.getMessage());
            return ytDlpClient.probe(url, probeCookie, null, null);
        }
    }

    private static int metaFieldCount(VideoTask t) {
        int n = 0;
        if (t.getPublishedAt() != null) n++;
        if (t.getAuthorName() != null) n++;
        if (t.getAuthorId() != null) n++;
        if (t.getDescription() != null) n++;
        if (t.getDuration() != null) n++;
        return n;
    }
}
