package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.config.AppProperties;
import com.vid2note.file.FileStorageService;
import com.vid2note.file.SignedUrlService;
import com.vid2note.pipeline.MindmapParser;
import com.vid2note.pipeline.PipelineExecutor;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.LevelService;
import com.vid2note.task.dto.ArtifactHistoryVO;
import com.vid2note.task.dto.CategoryCountsVO;
import com.vid2note.task.dto.CategoryVO;
import com.vid2note.task.dto.HistoryContentVO;
import com.vid2note.task.dto.NoteVO;
import com.vid2note.task.dto.SummarySavedVO;
import com.vid2note.task.dto.TaskProgressEvent;
import com.vid2note.task.dto.TaskVO;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 任务服务：创建/查询/重试/删除/进度/SSE。数据隔离：所有接口强制 owner 校验（F9.5）。
 */
@Service
public class TaskService {

    private static final Logger log = LoggerFactory.getLogger(TaskService.class);

    private final VideoTaskMapper taskMapper;
    private final TaskArtifactMapper artifactMapper;
    private final TaskArtifactHistoryMapper historyMapper;
    private final SettingsService settingsService;
    private final FileStorageService storage;
    private final SignedUrlService signedUrlService;
    private final TaskSseEmitter sse;
    private final YtDlpClient ytDlpClient;
    private final com.vid2note.pipeline.DouyinClient douyinClient;
    private final com.vid2note.pipeline.BilibiliClient bilibiliClient;
    private final com.vid2note.pipeline.WechatFinderClient wechatFinderClient;
    private final TaskGroupMapper groupMapper;
    private final TaskMetadataService metadataService;
    private final TaskStatusService statusService;
    private final TaskHistoryService historyService;
    private final TaskContentService contentService;
    private final TaskTranslationService translationService;
    private final TaskCreationService creationService;
    private final TaskBoardSupport boardSupport;
    private final TaskVoAssembler voMapper;
    /** 订阅创作者 UID 查询（2026-12-06 工作台「隐藏订阅创作者任务」过滤用）。
     *  用 ObjectProvider 延迟取：follow 模块与 task 模块互不依赖，避免循环引用的隐患。 */
    private final org.springframework.beans.factory.ObjectProvider<
            com.vid2note.follow.CreatorSubscriptionMapper> subscriptionMapperProvider;
    private final SummaryTemplateService templateService;
    private final ObjectMapper om;
    private final AppProperties props;
    private final com.vid2note.user.ProviderService providerService;
    private final com.vid2note.learn.SentIdxRemapper sentIdxRemapper;
    private final com.vid2note.learn.LearnSentFavMapper sentFavMapper;
    private final com.vid2note.learn.LearnSentNoteMapper sentNoteMapper;
    private final ObjectProvider<PipelineExecutor> executorProvider;
    private final ThreadPoolTaskExecutor cleanupExecutor;
    private final PlatformContentService platformContentService;
    /** 素材难度分级（docs/07）：note 懒算兜底用 */
    private final LevelService levelService;
    /** #49（2026-12-04）：本地任务封面抽帧（-ss 1 单帧 jpg；纯音频会失败→跳过保留占位） */
    private final com.vid2note.pipeline.FfmpegClient ffmpegClient;
    /** 本地封面补齐串行池：抽帧秒级~分钟级，不阻塞建任务/列表请求 */
    private final ThreadPoolTaskExecutor cleanupExecutorRef;
    /** regen 全部数据库写入的事务模板（文件删除等副作用在提交后执行） */
    private final TransactionTemplate txTemplate;

    public TaskService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper,
                       TaskArtifactHistoryMapper historyMapper,
                       SettingsService settingsService, FileStorageService storage,
                       SignedUrlService signedUrlService, TaskSseEmitter sse, YtDlpClient ytDlpClient,
                       com.vid2note.pipeline.DouyinClient douyinClient,
                       com.vid2note.pipeline.BilibiliClient bilibiliClient,
                       com.vid2note.pipeline.WechatFinderClient wechatFinderClient,
                       TaskGroupMapper groupMapper, SummaryTemplateService templateService,
                       ObjectMapper om, AppProperties props,
                       com.vid2note.user.ProviderService providerService,
                       com.vid2note.learn.SentIdxRemapper sentIdxRemapper,
                       com.vid2note.learn.LearnSentFavMapper sentFavMapper,
                       com.vid2note.learn.LearnSentNoteMapper sentNoteMapper,
                       ObjectProvider<PipelineExecutor> executorProvider,
                       @Qualifier("cleanupPool") ThreadPoolTaskExecutor cleanupExecutor,
                       PlatformContentService platformContentService,
                       LevelService levelService,
                       com.vid2note.pipeline.FfmpegClient ffmpegClient,
                       org.springframework.beans.factory.ObjectProvider<
                               com.vid2note.follow.CreatorSubscriptionMapper> subscriptionMapperProvider,
                       TaskMetadataService metadataService, TaskStatusService statusService,
                       TaskHistoryService historyService, TaskContentService contentService,
                       TaskTranslationService translationService,
                       TaskCreationService creationService, TaskBoardSupport boardSupport, TaskVoAssembler voMapper,
                       PlatformTransactionManager txManager) {
        this.taskMapper = taskMapper;
        this.artifactMapper = artifactMapper;
        this.historyMapper = historyMapper;
        this.settingsService = settingsService;
        this.storage = storage;
        this.signedUrlService = signedUrlService;
        this.sse = sse;
        this.ytDlpClient = ytDlpClient;
        this.douyinClient = douyinClient;
        this.bilibiliClient = bilibiliClient;
        this.wechatFinderClient = wechatFinderClient;
        this.groupMapper = groupMapper;
        this.templateService = templateService;
        this.om = om;
        this.props = props;
        this.providerService = providerService;
        this.sentIdxRemapper = sentIdxRemapper;
        this.sentFavMapper = sentFavMapper;
        this.sentNoteMapper = sentNoteMapper;
        this.executorProvider = executorProvider;
        this.cleanupExecutor = cleanupExecutor;
        this.platformContentService = platformContentService;
        this.levelService = levelService;
        this.ffmpegClient = ffmpegClient;
        this.cleanupExecutorRef = cleanupExecutor;
        this.subscriptionMapperProvider = subscriptionMapperProvider;
        this.metadataService = metadataService;
        this.statusService = statusService;
        this.historyService = historyService;
        this.contentService = contentService;
        this.translationService = translationService;
        this.creationService = creationService;
        this.boardSupport = boardSupport;
        this.voMapper = voMapper;
        this.txTemplate = new TransactionTemplate(txManager);
    }

    // ================= 创建（委托 TaskCreationService，保留原入口） =================

    public TaskVO createLinkTask(LoginUser user, String rawUrl, Long templateId, Long groupId) {
        return creationService.createLinkTask(user, rawUrl, templateId, groupId);
    }

    public TaskVO createLinkTask(LoginUser user, String rawUrl, Long templateId, Long groupId, String subLang) {
        return creationService.createLinkTask(user, rawUrl, templateId, groupId, subLang);
    }

    public TaskVO createLinkTask(LoginUser user, String rawUrl, Long templateId, Long groupId, String subLang,
                                 Boolean skipSummary) {
        return creationService.createLinkTask(user, rawUrl, templateId, groupId, subLang, skipSummary);
    }

    /** 订阅来源任务创建（2026-12-26）：origin=channel/collection */
    public TaskVO createFollowLinkTask(LoginUser user, String rawUrl, Long templateId, String taskOrigin) {
        return creationService.createFollowLinkTask(user, rawUrl, templateId, taskOrigin);
    }

    public TaskVO createUploadTask(LoginUser user, String filename, Path uploadedFile, Long templateId, Long groupId) {
        return creationService.createUploadTask(user, filename, uploadedFile, templateId, groupId);
    }

    public TaskVO createNetdiskTask(LoginUser user, String path, String title, Long templateId) {
        return creationService.createNetdiskTask(user, path, title, templateId);
    }

    public TaskVO createLocalRefTask(LoginUser user, String windowsPath, Path containerFile,
                                     Long templateId, Long groupId) {
        return creationService.createLocalRefTask(user, windowsPath, containerFile, templateId, groupId);
    }

    int layerExtremeOrder(long userId, Long groupId, boolean max) {
        return boardSupport.layerExtremeOrder(userId, groupId, max);
    }

    int layerExtremeOrder(long userId, Long groupId, boolean max, String scopeIn) {
        return boardSupport.layerExtremeOrder(userId, groupId, max, scopeIn);
    }

    // ================= 视频元数据懒补（#60 2026-12-04） =================

    /** 打开播放器时若缺作者/发布时间/简介，按任务平台探测一次并补写（失败静默，不阻断播放）。
     *  仅链接任务、仅补 null 字段；同任务 10 分钟内不重复探测（内存节流）。 */
    // ================= 元数据/封面/发布时间回填（2026-12-25 T6 拆到 TaskMetadataService，保留原入口委托） =================

    /** 发布时间回填的后台状态（对外 DTO，原内部 record 保留在此以兼容 TaskController/前端轮询类型） */
    public record PubBackfillState(boolean running, int done, int failed, int total, String finishedAt) {
    }

    public void lazyFillMetadata(LoginUser user, long taskId) {
        metadataService.lazyFillMetadata(user, taskId);
    }

    public void scheduleLocalCover(long taskId) {
        metadataService.scheduleLocalCover(taskId);
    }

    public boolean generateLocalCover(long taskId) {
        return metadataService.generateLocalCover(taskId);
    }

    public int backfillLocalCovers(long userId) {
        return metadataService.backfillLocalCovers(userId);
    }

    public PubBackfillState pubBackfillStatus() {
        return metadataService.pubBackfillStatus();
    }

    public PubBackfillState startBackfillPublishedAt(LoginUser user, int limit) {
        return metadataService.startBackfillPublishedAt(user, limit);
    }

    public int backfillPublishedAt(LoginUser user, int limit) {
        return metadataService.backfillPublishedAt(user, limit);
    }

    // ================= 查询（TaskQueryService 承载，TaskController 直连） =================

    public TaskVO getOwned(LoginUser user, long id) {
        return toVO(mustOwned(user, id));
    }

    // ================= 归档（列表默认只看未归档） =================

    public TaskVO setArchived(LoginUser user, long id, boolean archived) {
        VideoTask t = mustOwned(user, id);
        t.setArchived(archived ? 1 : 0);
        // 序号单行落库：归档=沉到所在层末尾（层内最大序号+1，归档视图排最后），
        // 取消归档=回到所在层最前（层内最小序号-1）——都不依赖前端全量固化
        t.setBoardOrder(layerExtremeOrder(user.id(), t.getGroupId(), true) + (archived ? 1 : -1));
        t.setUpdatedAt(java.time.LocalDateTime.now());
        taskMapper.updateById(t);
        return toVO(t);
    }

    // ================= 笔记分组（工作台/笔记页各自独立的分组树） =================

    /* ---------- 分组作用域（2026-12-06 用户需求：「笔记页的分组和解散分组与工作台没有联系」） ----------
     * 原来两页共用 task_group + video_task.group_id，任一页操作都会串到另一页。
     * 现在按 scope 分域，**同一套看板排序算法跑两条链路**（不复制一份，避免两份逻辑漂移）：
     *   · scope=workbench（默认/存量）→ 组看 task_group.scope='workbench'，任务归属看 video_task.group_id
     *   · scope=notes                → 组看 task_group.scope='notes'，     任务归属看 video_task.notes_group_id
     * 下面几个小工具把所有「按 scope 取列/写列」的分叉收敛到一处：
     *   groupScopeConds()  给 LambdaQueryWrapper 加 scope 条件
     *   setGroupRef()      写任务归属（按 scope 落到对应列）
     *   groupRefColName()  SQL 列名（给 setSql 等原生片段用）
     * 注意：group_id 与 notes_group_id 互为独立列 → 同一视频可在工作台 A 组、同时在笔记页 B 组。 */

    /** 规范化 scope 入参：缺省/null → workbench（老前端调用不带 scope 时保持原行为） */
    static String normScope(String scope) {
        return TaskBoardSupport.normScope(scope);
    }

    /** 任务归属列名（scope=notes → notes_group_id，其余 → group_id） */
    static com.baomidou.mybatisplus.core.toolkit.support.SFunction<VideoTask, Long> taskGroupRefCol(String scope) {
        return TaskBoardSupport.taskGroupRefCol(scope);
    }

    /** 写任务归属（按 scope 落对应列） */
    void setGroupRef(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask> w,
                     String scope, Long groupId) {
        boardSupport.setGroupRef(w, scope, groupId);
    }

    TaskGroup mustOwnedGroup(LoginUser user, long id) {
        return boardSupport.mustOwnedGroup(user, id);
    }

    /** scope 版（2026-12-06 分组隔离）：还要求分组属于该作用域，防止把任务挂到另一页的分组上 */
    TaskGroup mustOwnedGroup(LoginUser user, long id, String scopeIn) {
        return boardSupport.mustOwnedGroup(user, id, scopeIn);
    }


    /** 封面代理用：校验归属后返回任务（含 platform/coverUrl，供控制器转发平台封面转同源） */
    public VideoTask ownedTask(LoginUser user, long id) {
        return mustOwned(user, id);
    }

    /** 播放器页数据包（F8）：媒体/字幕签名 URL + cues + 总结 + 导图。
     *  C 端平台内容：已上架任务放行任意登录用户——买家全量或试看（过期仅前 N 句，总结/导图/词汇/下载全部屏蔽）。 */
    public NoteVO note(LoginUser user, long id) {
        ReadAccess ra = readAccess(user, id);
        VideoTask task = ra.task();
        // #60（2026-12-04）：缺作者/发布时间/简介时后台补采一次（异步，不阻塞本次响应；前端下次打开可见）
        try {
            lazyFillMetadata(user, id);
        } catch (Exception ignored) { log.debug("懒加载任务元数据失败，忽略: {}", ignored.getClass().getSimpleName());
        }
        Map<String, String> artifacts = artifactMap(id);
        TaskNoteReadSupport.MediaData media =
                TaskNoteReadSupport.resolveMedia(user, id, task, artifacts, signedUrlService);
        String mediaUrl = media.mediaUrl();
        String streamVideoUrl = media.streamVideoUrl();
        String downloadVideoUrl = media.downloadVideoUrl();
        String srtUrl = media.srtUrl();
        List<Cue> cues = TaskNoteReadSupport.readCues(om, artifacts.get(TaskArtifact.CUES), id);
        TaskNoteReadSupport.SummaryData summary = TaskNoteReadSupport.readSummary(
                om, artifacts.get(TaskArtifact.SUMMARY), artifacts.get(TaskArtifact.MAP),
                artifacts.get(TaskArtifact.CUES), id);
        String summaryMd = summary.summaryMd();
        String summaryRevision = summary.revision();
        String summaryMode = summary.summaryMode(), summaryFallbackReason = summary.summaryFallbackReason();
        Object mapTree = summary.mapTree();
        boolean summaryStale = summary.summaryStale(), mapStale = summary.mapStale();
        String mapError = summary.mapError();
        boolean hasSummary = summaryMd != null && !summaryMd.isBlank();
        Double duration = task.getDuration() == null ? null : task.getDuration().doubleValue();
        if (duration == null && !cues.isEmpty()) {
            duration = cues.get(cues.size() - 1).e();
        }
        Object vocab = readVocabJson(artifacts.get(TaskArtifact.VOCAB));
        Object chunks = readVocabJson(artifacts.get(TaskArtifact.CHUNKS));
        // 平台内容访问控制（后端闸门，C 端素材库）：试看=截前 N 句并屏蔽总结/导图/词汇；
        // 买家一律不给 srt 与视频下载链路（导出收窄为生词本 PDF + 单篇文稿）
        String access = null;
        Integer previewLimit = null;
        // 上架素材原画视频本地化：已上架任务（含属主自己查看）改用本地 VIDEO 产物
        if (artifacts.containsKey(TaskArtifact.VIDEO)
                && (ra.platform() || platformContentService.isPlatformPublished(ra.task()))) {
            String videoFn = Path.of(artifacts.get(TaskArtifact.VIDEO)).getFileName().toString();
            mediaUrl = signedUrlService.url(user.id(), id, videoFn);
            streamVideoUrl = null;
        }
        if (ra.platform()) {
            downloadVideoUrl = null;
            srtUrl = null;
            if (ra.full()) {
                access = "full";
            } else {
                previewLimit = platformContentService.previewLimit(task);
                if (cues.size() > previewLimit) {
                    cues = cues.subList(0, previewLimit);
                }
                summaryMd = null;
                hasSummary = false;
                summaryRevision = null;
                summaryMode = null; summaryFallbackReason = null;
                mapTree = null;
                summaryStale = false;
                mapStale = false;
                mapError = null;
                vocab = null;
                chunks = null;
                access = "preview";
            }
        }
        // 难度懒算兜底（docs/07 B4）：未定级且文稿存在时同步补算
        TaskNoteReadSupport.LevelData level = resolveNoteLevel(task, id, artifacts);
        task = level.task();
        com.vid2note.task.dto.TranslationStateVO translation = translationStateOf(ra, task);
        return new NoteVO(id, task.getTitle(), duration, task.getCoverUrl(), media.coverFileUrl(),
                mediaUrl, streamVideoUrl, downloadVideoUrl, srtUrl, cues, summaryMd, mapTree,
                task.getTemplateId(), task.getSourceUrl(), vocab, chunks, access, previewLimit, level.levelMetrics(),
                // #60（2026-12-04）：视频信息页签字段
                task.getAuthorName(), task.getAuthorId(),
                task.getPublishedAt() == null ? null : task.getPublishedAt().format(
                        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")),
                task.getDescription(), task.getPlatform(), summaryRevision, summaryMode, summaryFallbackReason,
                summaryStale, mapStale, mapError, hasSummary, translation);
    }

    /** 翻译状态（#105）：正常读取返回，平台试看屏蔽（含语言切换/源变化失效快照历史） */
    private com.vid2note.task.dto.TranslationStateVO translationStateOf(ReadAccess ra, VideoTask task) {
        return ra.platform() && !ra.full() ? null : translationService.stateForTask(task);
    }

    private TaskNoteReadSupport.LevelData resolveNoteLevel(VideoTask task, long id, Map<String, String> artifacts) {
        return TaskNoteReadSupport.resolveLevel(taskMapper, levelService, om, task, id,
                artifacts.containsKey(TaskArtifact.CUES));
    }

    /** 按任务属主定位任务目录文件（2026-11-13 修复）：平台内容签名 URL 的 token uid=查看者（≠属主），
     *  FileController 按 token uid 拼目录会 404（买家看平台上架任务封面/本地原画视频全命中）——
     *  own 任务走 token uid 快路径，未命中再按属主目录兜底；无权校验仍由签名 token（taskId+filename）承担 */
    /** 读权限判定（C 端平台内容）：own 任务恒可读；platform+published 放行任意登录用户（过期由 note 裁剪试看） */
    public record ReadAccess(VideoTask task, boolean platform, boolean full) {
    }

    /** 封面代理稳定 token 通道（2026-11-13）：无 JWT 的签名 <img> 请求用——own 或 platform+published 放行
     *  （与 readAccess 同口径）；不通过返回 null 由调用方给 403，不走 BizException（图片端点静默失败） */
    public Path taskFileOf(long taskId, String filename) {
        return contentService.taskFileOf(taskId, filename);
    }

    public VideoTask readableTaskByUid(long uid, long id) {
        return contentService.readableTaskByUid(uid, id);
    }

    public ReadAccess readAccess(LoginUser user, long id) {
        return contentService.readAccess(user, id);
    }

    public VideoTask readableTask(LoginUser user, long id) {
        return contentService.readableTask(user, id);
    }

    private Object readVocabJson(String path) {
        return contentService.readVocabJson(path);
    }

    // ================= 操作 =================

    /** 从失败步骤重试（F9.3）：已有产物的步骤自动跳过 */
    public TaskVO retry(LoginUser user, long id) {
        VideoTask task = mustOwned(user, id);
        if (!TaskStatus.FAILED.equals(task.getStatus())) {
            throw new BizException("仅失败任务可重试");
        }
        int retryCount = (task.getRetryCount() == null ? 0 : task.getRetryCount()) + 1;
        // LambdaUpdateWrapper 显式置空错误字段（updateById 会跳过 null 字段，清不掉旧错误信息）
        taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, id)
                .set(VideoTask::getStatus, TaskStatus.PENDING)
                .set(VideoTask::getProgress, 0)
                .set(VideoTask::getErrorCode, null)
                .set(VideoTask::getErrorMsg, null)
                .set(VideoTask::getStepDetail, "等待重试")
                .set(VideoTask::getRetryCount, retryCount)
                .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
        task.setStatus(TaskStatus.PENDING);
        task.setErrorMsg(null);
        task.setRetryCount(retryCount);
        // 重试同样入队排队，由调度器领取
        return toVO(task);
    }

    // ================= 重新生成（播放器页按产物触发） =================

    /**
     * 重新生成指定产物（2026-12-28 三产物解耦）：不再级联删除下游，关联下游由调用方显式组合 targets。
     * - 文稿 transcript：强制语音识别（当前「语音识别」设置，不用平台字幕）；只删文稿及其派生缓存（字幕/词汇/译文/IPA/词块）；
     * - 总结 summary：按当前 LLM 设置重新生成；只删总结；
     * - 导图 mindmap：按当前总结调 LLM 生成；只删导图；
     * - vocab / chunks：只删对应派生产物。
     * templateId 可选：仅 targets 含 summary 时生效（null=沿用任务当前模板）。
     * 实现：删除目标产物（可回看产物先归档历史）→ PENDING 入队；流水线按 regen 目标只执行被选中的 LLM 步骤。
     */
    public TaskVO regen(LoginUser user, long id, List<String> targets, Long templateId, Boolean clearLearn) {
        // 前置读取（归属/空闲/产物/LLM 校验）与全部 DB 写入放进同一事务；入队 UPDATE 以状态为条件原子抢占，
        // 并发时只有一方能成功，失败方回滚全部事务写入且提交后文件操作不执行。
        RegenOutcome out = txTemplate.execute(status -> {
            VideoTask task = mustOwned(user, id);
            ensureRegenIdle(task, id);
            Set<String> want = TaskRegenSupport.normalizeTargets(targets);
            Map<String, String> artifacts = artifactMap(id);
            boolean hasLlm = providerService.active(user.id(), com.vid2note.user.ProviderService.KIND_LLM) != null;
            TaskRegenSupport.validate(want, artifacts, hasLlm);
            Path dir = storage.taskDir(task.getUserId(), id);
            String flagsJson = TaskRegenSupport.encodeRegenFlags(TaskRegenSupport.flagsForTargets(want));
            // 产物文件删除与历史快照复制收集到 FileOps，提交后才执行
            TaskRegenSupport.FileOps fileOps = new TaskRegenSupport.FileOps();
            removeRegenArtifactsInTx(id, artifacts, TaskRegenSupport.doomedArtifacts(want), dir, fileOps);
            if (want.contains(TaskRegenSupport.TRANSCRIPT) && Boolean.TRUE.equals(clearLearn)) {
                clearLearnOnTranscriptRegen(user, id);
            }
            if (want.contains(TaskRegenSupport.SUMMARY) && templateId != null) {
                applyRegenTemplate(user, task, templateId);
            }
            enqueueRegen(task, flagsJson);
            return new RegenOutcome(task, want, fileOps);
        });
        if (out != null) {
            historyService.applyFileOps(out.ops());
            translationService.invalidateForRegen(id, out.want());
            log.info("重新生成入队: taskId={}, targets={}", id, out.want());
            return toVO(out.task());
        }
        throw new BizException("重新生成事务未执行");
    }

    private record RegenOutcome(VideoTask task, Set<String> want, TaskRegenSupport.FileOps ops) {
    }

    private void ensureRegenIdle(VideoTask task, long id) {
        if (TaskStatus.isProcessing(task.getStatus())) {
            throw new BizException("任务正在处理中，请等完成后再重新生成");
        }
        PipelineExecutor executor = executorProvider.getIfAvailable();
        if (executor != null && executor.isRunning(id)) {
            throw new BizException("任务正在处理中，请等完成后再重新生成");
        }
    }

    /** 事务内删除目标产物记录并登记文件操作：可回看产物归档历史行；派生缓存不入历史；导图失败标记提交后删 */
    private void removeRegenArtifactsInTx(long id, Map<String, String> artifacts, Set<String> doomed,
                                          Path dir, TaskRegenSupport.FileOps ops) {
        for (String type : doomed) {
            if (TaskRegenSupport.isSnapshotWorthy(type)) {
                historyService.archiveHistoryInTx(id, type, artifacts.get(type), dir, ops);
            }
            historyService.removeArtifactInTx(id, type, artifacts.get(type), dir, ops);
        }
        if (dir != null && (doomed.contains(TaskArtifact.MAP) || doomed.contains(TaskArtifact.SUMMARY))) {
            ops.deletes.add(dir.resolve(ArtifactMetaSupport.MAP_ERROR_FILE));
        }
    }

    /** 重新生成文稿时按用户选择清空该视频的句子收藏与笔记（不清空时 SentIdxRemapper 按开始时间就近重映射） */
    private void clearLearnOnTranscriptRegen(LoginUser user, long id) {
        int favs = sentFavMapper.delete(new LambdaQueryWrapper<com.vid2note.learn.LearnSentFav>()
                .eq(com.vid2note.learn.LearnSentFav::getUserId, user.id())
                .eq(com.vid2note.learn.LearnSentFav::getTaskId, id));
        int notes = sentNoteMapper.delete(new LambdaQueryWrapper<com.vid2note.learn.LearnSentNote>()
                .eq(com.vid2note.learn.LearnSentNote::getUserId, user.id())
                .eq(com.vid2note.learn.LearnSentNote::getTaskId, id));
        if (favs + notes > 0) {
            log.info("重新生成文稿，已清空该视频的句子收藏/笔记: taskId={}, favs={}, notes={}", id, favs, notes);
        }
    }

    private void applyRegenTemplate(LoginUser user, VideoTask task, Long templateId) {
        Long newTemplateId = templateService.resolveTemplateId(user, templateId);
        taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, task.getId())
                .set(VideoTask::getTemplateId, newTemplateId));
        task.setTemplateId(newTemplateId);
    }

    private void enqueueRegen(VideoTask task, String flagsJson) {
        long id = task.getId();
        // 任务行是重构选项唯一来源：regen_flags 与 PENDING 同一条 UPDATE 原子写入，消除调度器先看到 PENDING
        // 而选项未落库的窗口；DONE 时由 TaskStatusService.markDone 清空，失败/中断/取消/重启保留，
        // 重试/恢复仍按原重构目标与强制开关执行；再次 regen 覆盖旧值；普通任务保持 NULL。
        // 以状态非处理中/非已删为条件原子更新：并发重构/调度器领取导致条件不满足时影响 0 行并回滚事务。
        int updated = taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, id)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .notIn(VideoTask::getStatus, TaskStatus.PROCESSING)
                .set(VideoTask::getStatus, TaskStatus.PENDING)
                .set(VideoTask::getProgress, 0)
                .set(VideoTask::getErrorCode, null)
                .set(VideoTask::getErrorMsg, null)
                .set(VideoTask::getStepDetail, "等待重新生成")
                .set(VideoTask::getRegenFlags, flagsJson)
                .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
        if (updated == 0) {
            throw new BizException("任务正在处理中，请等完成后再重新生成");
        }
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setErrorMsg(null);
        task.setStepDetail("等待重新生成");
        task.setRegenFlags(flagsJson);
    }

    public List<ArtifactHistoryVO> history(LoginUser user, long id) {
        return historyService.history(user, id);
    }

    public HistoryContentVO historyContent(LoginUser user, long id, long hid) {
        return historyService.historyContent(user, id, hid);
    }

    public void delete(LoginUser user, long id) {
        historyService.delete(user, id);
    }

    // ================= 进度与状态（供执行器/回调使用） =================

    // ================= 状态/产物/调度（委托 TaskStatusService） =================

    public void updateProgress(long taskId, String status, Integer progress, String detail) {
        statusService.updateProgress(taskId, status, progress, detail);
    }

    public void updateMeta(long taskId, String title, String coverUrl, Double duration) {
        statusService.updateMeta(taskId, title, coverUrl, duration);
    }

    public void addArtifact(long taskId, String type, String path) {
        statusService.addArtifact(taskId, type, path);
    }

    public void markFailed(long taskId, String code, String msg) {
        statusService.markFailed(taskId, code, msg);
    }

    public void markDone(long taskId) {
        statusService.markDone(taskId);
    }

    public void transcribeProgress(long taskId, int done, int total) {
        statusService.transcribeProgress(taskId, done, total);
    }

    public boolean isDeleted(long taskId) {
        return statusService.isDeleted(taskId);
    }

    public VideoTask getTaskEntity(long taskId) {
        return statusService.getTaskEntity(taskId);
    }

    public boolean hasArtifact(long taskId, String type) {
        return statusService.hasArtifact(taskId, type);
    }

    public String artifactPath(long taskId, String type) {
        return statusService.artifactPath(taskId, type);
    }

    public String callbackBaseUrl() {
        return statusService.callbackBaseUrl();
    }

    public String internalToken() {
        return statusService.internalToken();
    }

    public void dispatchPendingTasks() {
        statusService.dispatchPendingTasks();
    }

    // ================= 内部 =================

    VideoTask mustOwned(LoginUser user, long id) {
        VideoTask task = taskMapper.selectById(id);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            throw BizException.notFound("任务不存在");
        }
        if (!task.getUserId().equals(user.id())) {
            throw BizException.forbidden("无权访问该任务"); // 越权防护（F9.5）
        }
        return task;
    }

    private Map<String, String> artifactMap(long taskId) {
        Map<String, String> map = new HashMap<>();
        for (TaskArtifact a : artifactMapper.selectList(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId))) {
            map.put(a.getType(), a.getPath());
        }
        return map;
    }

    /** 指定产物文件路径（无该产物返回 null）；供学习模块读词汇表等产物文件 */
    /** 批量下载用：任务全部产物登记（type → 磁盘路径；无登记返回空表） */
    public String artifactPathOf(long taskId, String type) {
        return statusService.artifactPathOf(taskId, type);
    }

    public Map<String, String> artifactsOf(long taskId) {
        return statusService.artifactsOf(taskId);
    }

    public String ownedArtifactPath(LoginUser user, long taskId, String type) {
        return contentService.ownedArtifactPath(user, taskId, type);
    }

    public void saveCues(LoginUser user, long id, List<Cue> cues) {
        contentService.saveCues(user, id, cues);
    }

    public SummarySavedVO saveSummary(LoginUser user, long id, String md) {
        return contentService.saveSummary(user, id, md);
    }

    /** 总结自动保存：snapshot 控制是否归档旧版本，baseRevision 做冲突校验。 */
    public SummarySavedVO saveSummary(LoginUser user, long id, String md, boolean snapshot, String baseRevision) {
        return contentService.saveSummary(user, id, md, snapshot, baseRevision);
    }

    private static String readText(String path) {
        if (path == null) {
            return null;
        }
        try {
            return Files.readString(Path.of(path));
        } catch (IOException e) {
            return null;
        }
    }

    TaskVO toVO(VideoTask t) {
        return voMapper.toVO(t);
    }
}
