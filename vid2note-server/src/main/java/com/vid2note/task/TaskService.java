package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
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
import com.vid2note.pipeline.TranscribeStep;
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
    private final TaskCategoryMapper categoryMapper;
    private final TaskGroupMapper groupMapper;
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

    public TaskService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper,
                       TaskArtifactHistoryMapper historyMapper,
                       SettingsService settingsService, FileStorageService storage,
                       SignedUrlService signedUrlService, TaskSseEmitter sse, YtDlpClient ytDlpClient,
                       com.vid2note.pipeline.DouyinClient douyinClient,
                       com.vid2note.pipeline.BilibiliClient bilibiliClient,
                       com.vid2note.pipeline.WechatFinderClient wechatFinderClient,
                       TaskCategoryMapper categoryMapper,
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
                               com.vid2note.follow.CreatorSubscriptionMapper> subscriptionMapperProvider) {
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
        this.categoryMapper = categoryMapper;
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
    }

    // ================= 创建 =================

    /**
     * 链接任务（F3.1/F3.2）：识别平台 → 并发/配额校验 → 同步预解析标题封面（尽力）→ 异步流水线。
     * templateId：null/0=默认模板，-1=灵活总结，>0=自定义模板。
     * groupId：null=未分组；非空=直接创建到该分组内。
     */
    public TaskVO createLinkTask(LoginUser user, String rawUrl, Long templateId, Long groupId) {
        return createLinkTask(user, rawUrl, templateId, groupId, null);
    }

    /** subLang：字幕轨语言偏好（2026-11-16 B 站英文素材选轨）——素材批量创建入口传 'en'，个人创建不传=auto 现行为 */
    public TaskVO createLinkTask(LoginUser user, String rawUrl, Long templateId, Long groupId, String subLang) {
        // 支持直接粘贴分享文本（"标题 + 链接 + 推广语"混合），自动提取链接
        String url = Platforms.extractUrl(rawUrl);
        if (url == null) {
            throw new BizException("未在输入中找到有效链接，请粘贴视频链接或包含链接的分享文本");
        }
        String platform = Platforms.detect(url);
        if (platform == null) {
            // 双层支持模型（2026-11-09）：未识别域名不再直接拒绝——DRM/封闭流站先行拦截，
            // 其余先 yt-dlp 试探取流，能成就建任务（平台记 generic，通用 yt-dlp 链路，实验性支持）
            if (Platforms.isDrmBlocked(url)) {
                throw new BizException("该站点（爱奇艺/腾讯视频/优酷/芒果TV）视频流有 DRM 加密或仅向自家客户端下发，"
                        + "无法在线解析。可把视频保存到本地后用「上传视频」创建任务，"
                        + "或用 res-downloader 等抓流工具配合「本地媒体库」");
            }
            platform = Platforms.GENERIC;
        }
        if (Platforms.WECHAT_FINDER.equals(platform)) {
            // 视频号：微信仅向自家客户端下发视频流（纯链接解析取不到，业界工具均需客户端抓流），
            // 不建任务、创建时即给出识别结果与替代路径（2026-11-21 复核：免 Cookie 接口无视频流字段、
            // 浏览器打开分享页网络层只有封面无媒体请求、yt-dlp 无 extractor 仅 feature request #17162，
            // 公开工具全部是「PC 客户端注入 / 本地代理抓流」两条路）
            throw new BizException(wechatFinderClient.describe(url)
                    + "微信视频号暂不支持纯链接生成：视频流只下发给微信客户端，无法在线解析。"
                    + "可先用开源工具下载原视频：推荐 res-downloader（本地代理抓流）或 wx_channels_download（微信 PC 端注入式下载，可选清晰度），"
                    + "下载完成通过「上传视频」或「本地媒体库」创建任务——转写/总结/词汇等后续功能全量可用");
        }
        if (Platforms.BILIBILI.equals(platform)
                && com.vid2note.pipeline.BilibiliClient.isCheeseSeason(url)) {
            // B 站付费课程（cheese）：季节页是一整门课的多集列表，当单任务处理会元数据错乱
            // （probe 返回播放列表 JSON）且下载步会整季逐集覆盖——创建时即拦截引导用单集链接
            // （单集 ep 链接全链路可用：yt-dlp 回退 + 用户 Cookie 付费解锁，2026-11-12 实测）
            throw new BizException(com.vid2note.pipeline.BilibiliClient.CHEESE_SEASON_MSG);
        }
        if (Platforms.GENERIC.equals(platform)) {
            // 通用兜底试探：有超时上限（元数据探测 30s）避免任务卡死；成功即建任务，失败给友好报错
            YtDlpClient.ProbeResult genericProbe;
            try {
                genericProbe = ytDlpClient.probe(url, null, null, null);
            } catch (BizException e) {
                String msg = String.valueOf(e.getMessage());
                log.info("通用兜底试探失败: url={}, reason={}", url, msg);
                if (msg.contains("需要登录") || msg.contains("登录") || msg.contains("Cookie")) {
                    throw new BizException("该站点需要登录或 Cookie 才能取流，暂无法在线解析。"
                            + "可把视频保存到本地后用「上传视频」创建任务");
                }
                throw new BizException("该站点暂无法在线解析（可能不是视频页或平台未开放）。"
                        + "可把视频保存到本地后用「上传视频」创建任务");
            }
            // 平台识别留档：generic 任务记录实际命中的 extractor，便于把高频站点升级为精选平台
            log.info("通用兜底试探成功: url={}, extractor={}, title={}",
                    url, genericProbe.extractor(), genericProbe.title());
        }

        VideoTask task = new VideoTask();
        task.setUserId(user.id());
        task.setTaskType(VideoTask.TYPE_LINK);
        task.setPlatform(platform);
        task.setSourceUrl(url);
        task.setSubLang(subLang != null && !subLang.isBlank() ? subLang.trim().toLowerCase() : null);
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setRetryCount(0);
        task.setTemplateId(templateService.resolveTemplateId(user, templateId));
        applyCreateGroup(user, task, groupId);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(task);

        task.setFileDir(storage.ensureTaskDir(user.id(), task.getId()).toString());
        taskMapper.updateById(task);

        // 同步预解析（能取到则返回标题/封面；失败不阻断，下载阶段再取）。
        // 抖音走移动端接口，B 站走原生 view 接口（风控下 yt-dlp 探测大概率失败，失败仍回退 yt-dlp 兜底），
        // YouTube/TikTok/Twitch 走代理，需登录态的精选平台带各自 Cookie。
        try {
            YtDlpClient.CookieSpec probeCookie = creationCookieFor(user, platform, Path.of(task.getFileDir()));
            YtDlpClient.ProbeResult probe;
            if (Platforms.DOUYIN.equals(platform)) {
                probe = douyinClient.probe(url);
            } else if (Platforms.BILIBILI.equals(platform)) {
                probe = bilibiliProbe(user, url, probeCookie);
            } else {
                probe = ytDlpClient.probe(url, probeCookie, null,
                        Platforms.needsProxy(platform) ? props.getYtdlpProxy() : null);
            }
            if (probe != null) {
                applyProbe(task, probe);
                taskMapper.updateById(task);
            }
        } catch (Exception e) {
            log.info("预解析未成功（不影响任务创建）: platform={}, reason={}", platform, e.getMessage());
        }

        // 不直接提交：PENDING 入队，由调度器按「每用户并发上限」领取（超出排队等待）
        return toVO(task);
    }

    /** 创建预解析用的 Cookie：需登录态的精选平台（YouTube/Twitter/Instagram/Facebook）带各自 Cookie，其余 null */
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

    /** B 站预解析：原生 view 接口优先（透传用户 Cookie），失败回退 yt-dlp（配 Cookie 的充电/番剧场景兜底） */
    private YtDlpClient.ProbeResult bilibiliProbe(LoginUser user, String url,
                                                  YtDlpClient.CookieSpec probeCookie) {
        try {
            UserSetting setting = settingsService.loadSetting(user.id());
            String biliCookie = setting == null ? null : settingsService.decryptCookie(setting);
            return bilibiliClient.probe(url, biliCookie);
        } catch (Exception e) {
            log.info("B 站原生预解析未成功，回退 yt-dlp: {}", e.getMessage());
            return ytDlpClient.probe(url, probeCookie, null, null);
        }
    }

    /** 上传任务：文件已由 UploadService 合并到临时目录，此处移入任务目录并建 source 产物 */
    public TaskVO createUploadTask(LoginUser user, String filename, Path uploadedFile, Long templateId, Long groupId) {
        String title = filename;
        int dot = title.lastIndexOf('.');
        if (dot > 0) {
            title = title.substring(0, dot);
        }

        VideoTask task = new VideoTask();
        task.setUserId(user.id());
        task.setTaskType(VideoTask.TYPE_UPLOAD);
        task.setPlatform(Platforms.LOCAL);
        task.setTitle(title);
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setRetryCount(0);
        task.setStepDetail("排队等待生成");
        task.setTemplateId(templateService.resolveTemplateId(user, templateId));
        applyCreateGroup(user, task, groupId);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(task);

        Path dir = storage.ensureTaskDir(user.id(), task.getId());
        task.setFileDir(dir.toString());
        taskMapper.updateById(task);

        String ext = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        Path dest = dir.resolve("source." + ext);
        try {
            Files.move(uploadedFile, dest);
        } catch (IOException e) {
            throw new IllegalStateException("归档上传文件失败", e);
        }
        addArtifact(task.getId(), TaskArtifact.SOURCE, dest.toString());
        scheduleLocalCover(task.getId()); // #49：本地视频抽首帧作封面（音频自动跳过）

        // 与链接任务同款排队语义：保持 PENDING 入队（不直连提交——直连会绕过每用户并发上限，
        // 且 3s 调度器会把同一任务再领取一遍 → 双 worker），由调度器按并发上限 CAS 领取；
        // source 产物已在，领取后流水线自动跳过下载环节
        return toVO(task);
    }

    /**
     * #87 M2（2026-12-15）：从百度网盘文件创建「生成笔记」任务。
     * 不在创建时下载：任务以 PENDING 入队，DownloadStep 的 netdisk 分支负责把完整视频拉到
     * 任务目录 `source.*`，之后转写/总结/词汇/导图全部复用现有管线；SOURCE 落盘后播放器
     * 按「本地上传」同路径使用（mediaUrl 指向 source 文件）。
     */
    public TaskVO createNetdiskTask(LoginUser user, String path, String title, Long templateId) {
        String p = path == null ? "" : path.trim();
        if (!p.startsWith("/") || !com.vid2note.drive.BaiduPanClient.isVideoName(p)) {
            throw new BizException("只支持网盘里的视频文件生成笔记");
        }
        String name = p.substring(p.lastIndexOf('/') + 1);
        String t = title == null || title.isBlank() ? name : title.trim();
        int dot = t.lastIndexOf('.');
        if (dot > 0) t = t.substring(0, dot);
        if (t.length() > 512) t = t.substring(0, 512);
        String web = com.vid2note.drive.BaiduPanClient.webUrl(p);

        // 一个网盘文件只保留一个活跃任务：已 DONE 直接复用（前端此时按钮是「打开」）；
        // FAILED 原地重置重试（保留 fileDir/断点续传文件）；PENDING/处理中复用避免重复下载。
        java.util.List<VideoTask> existing = taskMapper.selectList(
                new LambdaQueryWrapper<VideoTask>()
                        .eq(VideoTask::getUserId, user.id())
                        .eq(VideoTask::getPlatform, Platforms.NETDISK)
                        .ne(VideoTask::getStatus, TaskStatus.DELETED)
                        .orderByDesc(VideoTask::getId));
        for (VideoTask e : existing) {
            if (!p.equals(com.vid2note.drive.BaiduPanClient.pathOfUrl(e.getSourceUrl()))) continue;
            if (TaskStatus.FAILED.equals(e.getStatus())) {
                e.setStatus(TaskStatus.PENDING);
                e.setProgress(0);
                e.setStepDetail("排队等待生成");
                e.setErrorCode(null);
                e.setErrorMsg(null);
                e.setRetryCount(e.getRetryCount() == null ? 1 : e.getRetryCount() + 1);
                e.setTemplateId(templateService.resolveTemplateId(user, templateId));
                e.setUpdatedAt(LocalDateTime.now());
                taskMapper.updateById(e);
            }
            return toVO(e);
        }

        VideoTask task = new VideoTask();
        task.setUserId(user.id());
        task.setTaskType(VideoTask.TYPE_NETDISK);
        task.setPlatform(Platforms.NETDISK);
        task.setSourceUrl(web);
        task.setTitle(t);
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setRetryCount(0);
        task.setStepDetail("排队等待生成");
        task.setTemplateId(templateService.resolveTemplateId(user, templateId));
        applyCreateGroup(user, task, null);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(task);
        task.setFileDir(storage.ensureTaskDir(user.id(), task.getId()).toString());
        taskMapper.updateById(task);
        // 封面等 source 落盘后由 DownloadStep 调 scheduleLocalCover（现在抽不到帧）
        return toVO(task);
    }

    /**
     * 创建时单行落卡片序号（不再依赖前端创建后按渲染序全量固化——全量固化曾把新任务焊死在中间位置）：
     * groupId=null（顶层）→ 当前层最小序号-1（严格小于层内所有现有卡，永远置顶，不与任何序号撞号）；
     * groupId 非空 → 组内层并集最小-1（组最前）——2026-11-18 用户口径统一：组内创建与移入（setTaskGroup）同语义，
     * 新任务出现在分组最前面（原「组尾=创建顺序」口径废除）
     */
    private void applyCreateGroup(LoginUser user, VideoTask task, Long groupId) {
        if (groupId == null) {
            task.setBoardOrder(layerExtremeOrder(user.id(), null, false) - 1);
            return;
        }
        mustOwnedGroup(user, groupId);
        task.setGroupId(groupId);
        task.setBoardOrder(layerExtremeOrder(user.id(), groupId, false) - 1);
    }

    /**
     * 某层（groupId=null=顶层未分组）非删除卡片序号极值；层为空或全 null 时返回 0。
     * 分组卡与笔记卡共用一个序号空间（工作台混排比较器按同一 board_order 升序插排），
     * 极值必须跨 task_group + video_task 两表取并集——只看笔记卡会让新建任务落在组卡之后（「后移」）。
     * 归档卡与未归档卡共用同一序号空间（归档=尾号、取消归档=置顶都按层内极值落）。
     */
    private int layerExtremeOrder(long userId, Long groupId, boolean max) {
        return layerExtremeOrder(userId, groupId, max, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离）：notes 作用域下按 notes_group_id 取极值、且只数 notes 分组树的组卡 */
    private int layerExtremeOrder(long userId, Long groupId, boolean max, String scopeIn) {
        String scope = normScope(scopeIn);
        var refCol = taskGroupRefCol(scope);
        Integer best = null;
        for (java.util.List<? extends Object> rows : java.util.List.of(
                taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                        .eq(VideoTask::getUserId, userId)
                        .ne(VideoTask::getStatus, TaskStatus.DELETED)
                        .isNull(groupId == null, refCol)
                        .eq(groupId != null, refCol, groupId)),
                groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                        .eq(TaskGroup::getUserId, userId)
                        .eq(TaskGroup::getScope, scope)
                        .isNull(groupId == null, TaskGroup::getParentId)
                        .eq(groupId != null, TaskGroup::getParentId, groupId)))) {
            for (Object row : rows) {
                Integer o = row instanceof VideoTask t ? t.getBoardOrder()
                        : row instanceof TaskGroup g ? g.getBoardOrder() : null;
                if (o == null) {
                    continue;
                }
                best = best == null ? o : (max ? Math.max(best, o) : Math.min(best, o));
            }
        }
        return best == null ? 0 : best;
    }

    /**
     * 本地媒体库引用任务（2026-10-25）：不复制文件，source 产物直接登记挂载目录内的原文件
     * （容器内路径）。配额不校验（无副本产生）；任务删除/产物删除的现有守卫只清理任务目录
     * 内文件，引用的原文件不受影响。PENDING 入队由调度器领取，与上传/链接任务同款排队。
     */
    public TaskVO createLocalRefTask(LoginUser user, String windowsPath, Path containerFile,
                                     Long templateId, Long groupId) {
        String filename = containerFile.getFileName().toString();
        String title = filename;
        int dot = title.lastIndexOf('.');
        if (dot > 0) {
            title = title.substring(0, dot);
        }

        VideoTask task = new VideoTask();
        task.setUserId(user.id());
        task.setTaskType(VideoTask.TYPE_UPLOAD);
        task.setPlatform(Platforms.LOCAL);
        task.setTitle(truncate(title, 500));
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setRetryCount(0);
        task.setStepDetail("排队等待生成");
        task.setTemplateId(templateService.resolveTemplateId(user, templateId));
        applyCreateGroup(user, task, groupId);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(task);

        task.setFileDir(storage.ensureTaskDir(user.id(), task.getId()).toString());
        taskMapper.updateById(task);

        addArtifact(task.getId(), TaskArtifact.SOURCE, containerFile.toString());
        scheduleLocalCover(task.getId()); // #49：本地引入视频抽首帧作封面（音频自动跳过）
        return toVO(task);
    }

    // ================= 视频元数据懒补（#60 2026-12-04） =================

    /** 打开播放器时若缺作者/发布时间/简介，按任务平台探测一次并补写（失败静默，不阻断播放）。
     *  仅链接任务、仅补 null 字段；同任务 10 分钟内不重复探测（内存节流）。 */
    private static final Map<Long, Long> META_PROBE_AT = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long META_PROBE_THROTTLE_MS = 10 * 60 * 1000L;

    public void lazyFillMetadata(LoginUser user, long taskId) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || !java.util.Objects.equals(t.getUserId(), user.id())
                || t.getTaskType() == null || t.getTaskType() != VideoTask.TYPE_LINK
                || t.getSourceUrl() == null || t.getSourceUrl().isBlank()) {
            return;
        }
        if (t.getAuthorName() != null && t.getPublishedAt() != null && t.getDescription() != null) {
            return; // 已齐
        }
        long now = System.currentTimeMillis();
        Long last = META_PROBE_AT.get(taskId);
        if (last != null && now - last < META_PROBE_THROTTLE_MS) {
            return;
        }
        META_PROBE_AT.put(taskId, now);
        cleanupExecutor.execute(() -> {
            try {
                YtDlpClient.ProbeResult probe = null;
                String platform = t.getPlatform();
                if (Platforms.BILIBILI.equals(platform)) {
                    probe = bilibiliClient.probe(t.getSourceUrl(), settingsService.decryptCookie(settingsService.loadSetting(user.id())));
                } else if (Platforms.DOUYIN.equals(platform)) {
                    probe = douyinClient.probe(t.getSourceUrl());
                } else {
                    probe = ytDlpClient.probe(t.getSourceUrl(), null, null,
                            Platforms.needsProxy(platform) ? props.getYtdlpProxy() : null);
                }
                if (probe != null) {
                    VideoTask fresh = taskMapper.selectById(taskId);
                    if (fresh != null) {
                        applyProbe(fresh, probe);
                        taskMapper.updateById(fresh);
                        log.info("视频元数据懒补完成: taskId={}, author={}", taskId, fresh.getAuthorName());
                    }
                }
            } catch (Exception e) {
                log.info("视频元数据懒补跳过: taskId={}, {}", taskId, e.getMessage());
            }
        });
    }

    // ================= 本地任务封面（#49 2026-12-04） =================

    /** 本地任务封面抽帧：source 落位后异步对含视频流的文件抽首帧存 cover.jpg（-ss 1 跳过黑帧）。
     *  纯音频（mp3/m4a/wav/webm-opus）ffmpeg 会失败，静默跳过保留占位；已有 cover.jpg 幂等跳过。
     *  工作台 TaskVO.hasCover/coverFileUrl 依赖该文件存在性。 */
    public void scheduleLocalCover(long taskId) {
        cleanupExecutorRef.execute(() -> {
            try {
                generateLocalCover(taskId);
            } catch (Exception e) {
                log.warn("本地封面抽帧失败（保留占位，不影响任务）: taskId={}, {}", taskId, e.getMessage());
            }
        });
    }

    /** 同步生成（内部/回填用）：返回是否生成了 cover.jpg */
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
        // source 产物路径（扩展名跟随源：webm/m4a/mp4…）
        String source = artifactMap(taskId).get(TaskArtifact.SOURCE);
        Path src = source != null ? Path.of(source) : null;
        if (src == null || !Files.isRegularFile(src)) {
            return false;
        }
        String name = src.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".mp3") || name.endsWith(".m4a") || name.endsWith(".wav") || name.endsWith(".aac")
                || name.endsWith(".flac") || name.endsWith(".ogg")) {
            return false; // 纯音频：无视频流，保留占位
        }
        try {
            ffmpegClient.extractCover(src, cover);
            return Files.isRegularFile(cover);
        } catch (Exception e) {
            log.info("本地任务无可用视频帧（音频/损坏），保留占位: taskId={}, {}", taskId, e.getMessage());
            return false;
        }
    }

    /** 存量本地任务封面回填（#49）：仅有 SOURCE 且无 cover.jpg 的 LOCAL 任务，逐个抽帧；返回回填条数 */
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

    /**
     * 存量任务回填「视频发布时间」（2026-12-08）：设置「卡片时间」默认显示视频发布时间，
     * 但 2026-12-04（#60 视频信息采集上线）之前创建的任务 published_at 为空，卡片只能回退创建时间。
     * 这里按平台 probe 一次补上（只补 null，不覆盖已有值；本地任务跳过——没有平台发布时间）。
     *
     * @param limit 单次最多处理条数（每条约 1 次平台请求，默认 20，避免一次拉爆）
     * @return 实际补上的条数
     */
    /** 回填用的 Cookie 目录：任务 fileDir 缺失时退回临时目录（buildCookieSpec 会用 Files.createDirectories，
     *  null 会 NPE——老任务极少数没有 fileDir，不能因此中断整轮回填）。 */
    private Path backfillCookieDir(VideoTask t) {
        try {
            if (t.getFileDir() != null) return Path.of(t.getFileDir());
            return storage.ensureTaskDir(t.getUserId(), t.getId());
        } catch (Exception e) {
            return Path.of(System.getProperty("java.io.tmpdir"));
        }
    }

    /** 发布时间回填的后台状态（2026-12-08）：实测每条 probe 约 5s，同步执行 20 条要 1m47s，
     *  用户点「补全 20 条」不能干等两分钟 → 改后台线程 + 前端轮询本状态。 */
    public record PubBackfillState(boolean running, int done, int failed, int total, String finishedAt) {
    }

    private final java.util.concurrent.atomic.AtomicReference<PubBackfillState> pubBackfillState =
            new java.util.concurrent.atomic.AtomicReference<>(new PubBackfillState(false, 0, 0, 0, null));

    public PubBackfillState pubBackfillStatus() {
        return pubBackfillState.get();
    }

    /** 异步回填：立即返回（total=本次计划处理条数，0=没有待补条目），实际进度看 pubBackfillStatus()。
     *  同一时刻只允许一个回填在跑（重复点击直接返回当前状态）。 */
    public PubBackfillState startBackfillPublishedAt(LoginUser user, int limit) {
        PubBackfillState cur = pubBackfillState.get();
        if (cur.running()) return cur;
        int max = Math.min(Math.max(limit, 1), 100);
        long total = taskMapper.selectCount(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .ne(VideoTask::getPlatform, Platforms.LOCAL)
                .isNotNull(VideoTask::getSourceUrl)
                // 与 backfillPublishedAt 的判据严格一致（缺任一元数据即算待补）
                .and(w -> w.isNull(VideoTask::getPublishedAt)
                        .or(o -> o.isNull(VideoTask::getAuthorName))
                        .or(o -> o.isNull(VideoTask::getAuthorId))
                        .or(o -> o.isNull(VideoTask::getDescription))
                        .or(o -> o.isNull(VideoTask::getDuration))));
        int plan = (int) Math.min(total, max);
        if (plan == 0) {
            PubBackfillState idle = new PubBackfillState(false, 0, 0, 0, null);
            pubBackfillState.set(idle);
            return idle;
        }
        pubBackfillState.set(new PubBackfillState(true, 0, 0, plan, null));
        final LoginUser u = user;
        try {
            cleanupExecutor.execute(() -> {
                int done = 0;
                int failed = 0;
                try {
                    done = backfillPublishedAt(u, plan);
                    // ★2026-12-08 修正统计口径：done = 「本次真的有字段被补上」的条数，
                    // 而 plan - done 里绝大多数是「探针拿到了数据但字段本来就齐」或「平台不提供该字段」，
                    // 这些是正常的跳过，不是失败。原来一律记 failed，导致 10/10 全「失败」的假警报。
                    // 真正的失败（抛异常）已在单条循环里 log 并计入 skipped，这里不再重复估算。
                    failed = 0;
                } catch (Exception e) {
                    log.warn("发布时间回填异常结束: {}", e.getMessage());
                } finally {
                    pubBackfillState.set(new PubBackfillState(false, done, failed, plan,
                            LocalDateTime.now().toString()));
                }
            });
        } catch (Exception e) {
            pubBackfillState.set(new PubBackfillState(false, 0, 0, plan, LocalDateTime.now().toString()));
            log.warn("发布时间回填提交失败: {}", e.getMessage());
        }
        return pubBackfillState.get();
    }

    public int backfillPublishedAt(LoginUser user, int limit) {
        int max = Math.min(Math.max(limit, 1), 100);
        // 2026-12-08 扩展（原 #60 尾巴「存量任务元数据懒补需逐条打开播放器触发，无全库回填」）：
        // 判据从「只缺发布时间」放宽为「缺发布时间/作者/作者ID/简介/时长 任意一项」——
        // 都是同一次 probe 拿到的数据，一次请求补齐全部缺失字段（applyProbe 只填 null，不覆盖已有值）。
        List<VideoTask> list = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .ne(VideoTask::getPlatform, Platforms.LOCAL)
                .isNotNull(VideoTask::getSourceUrl)
                .and(w -> w.isNull(VideoTask::getPublishedAt)
                        .or(o -> o.isNull(VideoTask::getAuthorName))
                        .or(o -> o.isNull(VideoTask::getAuthorId))
                        .or(o -> o.isNull(VideoTask::getDescription))
                        .or(o -> o.isNull(VideoTask::getDuration)))
                .orderByDesc(VideoTask::getId)
                .last("LIMIT " + max));
        int done = 0;
        for (VideoTask t : list) {
            try {
                int before = metaFieldCount(t);
                Path dir = backfillCookieDir(t);
                YtDlpClient.CookieSpec cookie = creationCookieFor(user, t.getPlatform(), dir);
                // ★2026-12-08 修复：先展开短链（b23.tv / v.douyin.com / xhslink.com）。
                // 实测回填 20 条全是 b23.tv 短链时 done=0——原生 view 接口按 BV 号取数，
                // 短链解不出 BV 就整条跳过（日志只有「短链已展开」，无实际探测结果）。
                String probeUrl = ytDlpClient.resolveUrl(t.getSourceUrl());
                YtDlpClient.ProbeResult probe;
                if (Platforms.DOUYIN.equals(t.getPlatform())) {
                    probe = douyinClient.probe(probeUrl);
                } else if (Platforms.BILIBILI.equals(t.getPlatform())) {
                    probe = bilibiliProbe(user, probeUrl, cookie);
                } else {
                    probe = ytDlpClient.probe(probeUrl, cookie, null,
                            Platforms.needsProxy(t.getPlatform()) ? props.getYtdlpProxy() : null);
                }
                if (probe == null) {
                    log.info("元数据回填跳过（probe 无结果）: taskId={}, platform={}, url={}", t.getId(),
                            t.getPlatform(), probeUrl == null ? null : probeUrl.substring(0, Math.min(80, probeUrl.length())));
                    continue;
                }
                applyProbe(t, probe);
                // 只有真的补到了字段才写库（避免无变化的 update 刷 updated_at）
                int after = metaFieldCount(t);
                if (after > before) {
                    taskMapper.updateById(t);
                    done++;
                } else {
                    log.info("元数据回填跳过（探针成功但无新字段）: taskId={}, before={}, after={}", t.getId(), before, after);
                }
            } catch (Exception e) {
                log.warn("元数据回填失败（跳过该条）: taskId={}, reason={}", t.getId(), e.getMessage());
            }
        }
        return done;
    }

    /** 元数据完整度计数（回填判「这次是否真的补到了东西」用）：发布时间/作者/作者ID/简介/时长 各计 1 */
    private int metaFieldCount(VideoTask t) {
        int n = 0;
        if (t.getPublishedAt() != null) n++;
        if (t.getAuthorName() != null) n++;
        if (t.getAuthorId() != null) n++;
        if (t.getDescription() != null) n++;
        if (t.getDuration() != null) n++;
        return n;
    }

    // ================= 查询 =================

    /** 分类下拉计数（2026-12-04 #48）：按当前视图条件（状态/平台/归档档位）聚合，**忽略 categoryId 自身**——
     *  选中某分类时其余分类计数不归零；未分类（categoryId=null）单独给 none 桶。
     *  status=PROCESSING 为前端虚拟档（五态并集），platforms 为逗号分隔多选（空/全选=不限，由前端控制）。
     *  authorId（2026-12-08）：频道页（订阅创作者任务页）只统计该创作者的任务——否则下拉数字是全账号口径。 */
    public CategoryCountsVO categoryCounts(LoginUser user, String status, Boolean archived, String platforms) {
        return categoryCounts(user, status, archived, platforms, null, false);
    }

    public CategoryCountsVO categoryCounts(LoginUser user, String status, Boolean archived, String platforms,
                                          String authorId) {
        return categoryCounts(user, status, archived, platforms, authorId, false);
    }

    public CategoryCountsVO categoryCounts(LoginUser user, String status, Boolean archived, String platforms,
                                          String authorId, boolean excludeSubscribedCreators) {
        LambdaQueryWrapper<VideoTask> qw = new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .ne(VideoTask::getStatus, TaskStatus.DELETED);
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            if ("PROCESSING".equals(status)) {
                qw.in(VideoTask::getStatus, "PENDING", "DOWNLOADING", "TRANSCRIBING", "SUMMARIZING", "MINDMAPPING");
            } else {
                qw.eq(VideoTask::getStatus, status);
            }
        }
        if (archived != null) {
            qw.eq(VideoTask::getArchived, Boolean.TRUE.equals(archived) ? 1 : 0);
        }
        if (platforms != null && !platforms.isBlank()) {
            List<String> list = java.util.Arrays.stream(platforms.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList();
            if (!list.isEmpty()) {
                qw.in(VideoTask::getPlatform, list);
            }
        }
        if (authorId != null && !authorId.isBlank()) {
            qw.eq(VideoTask::getAuthorId, authorId); // 频道页：只统计该创作者
        }
        if (excludeSubscribedCreators) {
            applyExcludeSubscribed(qw, user.id());
        }
        List<VideoTask> rows = taskMapper.selectList(qw);
        Map<Long, Long> counts = new java.util.HashMap<>();
        long none = 0;
        for (VideoTask t : rows) {
            if (t.getCategoryId() == null) {
                none++;
            } else {
                counts.merge(t.getCategoryId(), 1L, Long::sum);
            }
        }
        return new CategoryCountsVO(counts, none, rows.size());
    }

    /** authorId（2026-12-05-7 订阅频道专属任务页）：非空时只返回该创作者的任务。
     *  与 task() 的完整工作台查询共用，频道页因此天然复用同一套笔记体系（归档/分类/排序/状态全通用）。 */
    public Page<TaskVO> page(LoginUser user, String status, int page, int size,
                             Boolean archived, Long categoryId, String authorId) {
        return page(user, status, page, size, archived, categoryId, authorId, false);
    }

    /**
     * @param excludeSubscribedCreators 2026-12-06 工作台「显示订阅创作者的任务」开关（默认关=隐藏）。
     *   为 true 时把「author_id 命中该用户任一订阅创作者」的任务排除在结果外。
     *   **纯查询过滤，不改数据**——任务的 group_id/category_id/archived/board_order 全部原样保留，
     *   开关来回切不丢分组与排序（用户明确要求）。
     *
     *   为什么用 author_id 而不是 subscription_video.task_id：后者只记录「从订阅页点生成」的任务
     *   （实测 5 条），会漏掉用户手动粘贴该创作者链接建的任务；author_id 命中 12 条，更符合语义。
     */
    public Page<TaskVO> page(LoginUser user, String status, int page, int size,
                             Boolean archived, Long categoryId, String authorId,
                             boolean excludeSubscribedCreators) {
        if (page == 1) {
            normalizeBoardIfNeeded(user.id()); // 读取自愈：客户端拿到的永远是修好的棋盘（序号服务端权威）
        }
        LambdaQueryWrapper<VideoTask> qw = new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .orderByDesc(VideoTask::getCreatedAt);
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            qw.eq(VideoTask::getStatus, status);
        }
        if (archived != null) {
            // null=不筛归档（全部）；false=仅未归档；true=仅归档（工作台「显示已归档」开=拉全部）
            qw.eq(VideoTask::getArchived, Boolean.TRUE.equals(archived) ? 1 : 0);
        }
        if (categoryId != null) {
            if (categoryId == -1) {
                qw.isNull(VideoTask::getCategoryId); // -1 = 未分类
            } else {
                qw.eq(VideoTask::getCategoryId, categoryId);
            }
        }
        if (authorId != null && !authorId.isBlank()) {
            qw.eq(VideoTask::getAuthorId, authorId); // 订阅频道页：只看这个创作者的任务
        }
        // 工作台默认隐藏订阅创作者的任务（2026-12-06 用户需求；channel 模式下 authorId 已限定单创作者，
        // 不叠加排除，否则频道页会被开关影响成空列表）
        if (excludeSubscribedCreators) {
            applyExcludeSubscribed(qw, user.id());
        }
        Page<VideoTask> p = taskMapper.selectPage(new Page<>(page, Math.min(size, 100)), qw);
        Page<TaskVO> out = new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        out.setRecords(p.getRecords().stream().map(this::toVO).toList());
        return out;
    }

    /**
     * 「工作台显示订阅创作者的任务」开关（默认关=隐藏）的查询级排除（NULL 安全）：
     * 列表（page）与分类下拉计数（categoryCounts）共用，保证两者口径一致（2026-12-14 用户 bug 修复：
     * 下拉计数原先没套这个开关，列表隐藏了订阅创作者的任务、计数却仍包含 → 数字偏大）。
     * ★不能直接 notIn：SQL 三值逻辑下 `NULL NOT IN (...)` 结果是 NULL（不是 TRUE），整行被过滤掉；
     * 老任务大量 author_id 为 NULL（上传任务、早期未采集作者信息的任务），必须 `IS NULL OR NOT IN (...)`。
     */
    private void applyExcludeSubscribed(LambdaQueryWrapper<VideoTask> qw, long userId) {
        com.vid2note.follow.CreatorSubscriptionMapper sm = subscriptionMapperProvider.getIfAvailable();
        java.util.List<String> subscribed = sm == null ? java.util.List.of() : sm.listCreatorUids(userId);
        if (subscribed.isEmpty()) return;
        final java.util.List<String> subs = subscribed;
        qw.and(w -> w.isNull(VideoTask::getAuthorId)
                .or(o -> o.notIn(VideoTask::getAuthorId, subs)));
    }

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

    // ================= 自定义分类 =================

    /** 用户分类列表（含各分类任务数，不含已删除任务） */
    public java.util.List<CategoryVO> categories(LoginUser user) {
        java.util.List<TaskCategory> cats = categoryMapper.selectList(
                new LambdaQueryWrapper<TaskCategory>().eq(TaskCategory::getUserId, user.id())
                        .orderByAsc(TaskCategory::getId));
        Map<Long, Long> counts = new java.util.HashMap<>();
        taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                        .eq(VideoTask::getUserId, user.id()).ne(VideoTask::getStatus, TaskStatus.DELETED)
                        .isNotNull(VideoTask::getCategoryId))
                .forEach(t -> counts.merge(t.getCategoryId(), 1L, Long::sum));
        return cats.stream().map(c -> new CategoryVO(c.getId(), c.getName(), counts.getOrDefault(c.getId(), 0L))).toList();
    }

    public CategoryVO createCategory(LoginUser user, String name) {
        String n = name.trim();
        if (n.isEmpty()) {
            throw new BizException("分类名不能为空");
        }
        Long dup = categoryMapper.selectCount(new LambdaQueryWrapper<TaskCategory>()
                .eq(TaskCategory::getUserId, user.id()).eq(TaskCategory::getName, n));
        if (dup > 0) {
            throw new BizException("分类「" + n + "」已存在");
        }
        TaskCategory c = new TaskCategory();
        c.setUserId(user.id());
        c.setName(n);
        c.setCreatedAt(java.time.LocalDateTime.now());
        categoryMapper.insert(c);
        return new CategoryVO(c.getId(), c.getName(), 0);
    }

    public CategoryVO renameCategory(LoginUser user, long id, String name) {
        TaskCategory c = mustOwnedCategory(user, id);
        String n = name.trim();
        if (n.isEmpty()) {
            throw new BizException("分类名不能为空");
        }
        Long dup = categoryMapper.selectCount(new LambdaQueryWrapper<TaskCategory>()
                .eq(TaskCategory::getUserId, user.id()).eq(TaskCategory::getName, n).ne(TaskCategory::getId, id));
        if (dup > 0) {
            throw new BizException("分类「" + n + "」已存在");
        }
        c.setName(n);
        categoryMapper.updateById(c);
        return new CategoryVO(c.getId(), c.getName(), 0);
    }

    public void deleteCategory(LoginUser user, long id) {
        mustOwnedCategory(user, id);
        categoryMapper.clearCategoryRef(id); // 任务置为未分类
        categoryMapper.deleteById(id);
    }

    /** 设置/移出分类（categoryId 可为 null；updateById 跳过 null 列清不掉，需显式 set） */
    public TaskVO setCategory(LoginUser user, long id, Long categoryId) {
        VideoTask t = mustOwned(user, id);
        if (categoryId != null) {
            mustOwnedCategory(user, categoryId); // 校验分类归属
        }
        taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, id)
                .set(VideoTask::getCategoryId, categoryId)
                .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now()));
        t.setCategoryId(categoryId);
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
    private static String normScope(String scope) {
        return TaskGroup.SCOPE_NOTES.equals(scope) ? TaskGroup.SCOPE_NOTES : TaskGroup.SCOPE_WORKBENCH;
    }

    /** 任务归属列名（scope=notes → notes_group_id，其余 → group_id） */
    private static com.baomidou.mybatisplus.core.toolkit.support.SFunction<VideoTask, Long> taskGroupRefCol(String scope) {
        return TaskGroup.SCOPE_NOTES.equals(normScope(scope))
                ? VideoTask::getNotesGroupId
                : VideoTask::getGroupId;
    }

    /** 写任务归属（按 scope 落对应列） */
    private void setGroupRef(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask> w,
                             String scope, Long groupId) {
        if (TaskGroup.SCOPE_NOTES.equals(normScope(scope))) {
            w.set(VideoTask::getNotesGroupId, groupId);
        } else {
            w.set(VideoTask::getGroupId, groupId);
        }
    }

    /** 用户分组列表（含组内笔记数，不含已删除任务）；scope 分域 */
    public java.util.List<com.vid2note.task.dto.GroupVO> groups(LoginUser user, String scopeIn) {
        String scope = normScope(scopeIn);
        // 与任务列表同样先自愈：两个接口并发取数时若只有一边自愈，会拿到「组卡=0 / 任务=0」这类
        // 一半新一半旧的序号（撞号并列 → 组卡在前），前端渲染就会看起来错位一轮
        normalizeBoardIfNeeded(user.id(), scope);
        java.util.List<TaskGroup> gs = groupMapper.selectList(
                new LambdaQueryWrapper<TaskGroup>().eq(TaskGroup::getUserId, user.id())
                        .eq(TaskGroup::getScope, scope)
                        .orderByAsc(TaskGroup::getId));
        Map<Long, Long> counts = new java.util.HashMap<>();
        taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                        .eq(VideoTask::getUserId, user.id()).ne(VideoTask::getStatus, TaskStatus.DELETED)
                        .isNotNull(taskGroupRefCol(scope)))
                .forEach(t -> {
                    Long gid = TaskGroup.SCOPE_NOTES.equals(scope) ? t.getNotesGroupId() : t.getGroupId();
                    if (gid != null) counts.merge(gid, 1L, Long::sum);
                });
        boolean notesScope = TaskGroup.SCOPE_NOTES.equals(scope);
        return gs.stream().map(g -> new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(),
                counts.getOrDefault(g.getId(), 0L),
                notesScope ? g.getNotesBoardOrder() : g.getBoardOrder(), g.getParentId())).toList();
    }

    /** 兼容旧调用（工作台） */
    public java.util.List<com.vid2note.task.dto.GroupVO> groups(LoginUser user) {
        return groups(user, TaskGroup.SCOPE_WORKBENCH);
    }

    /** 创建分组（可同时移入若干笔记，用于拖拽卡片合并建组；组排到该层最前） */
    public com.vid2note.task.dto.GroupVO createGroup(LoginUser user, String name, java.util.List<Long> taskIds) {
        return createGroup(user, name, taskIds, null);
    }

    public com.vid2note.task.dto.GroupVO createGroup(LoginUser user, String name, java.util.List<Long> taskIds,
                                                     Long parentGroupId) {
        return createGroup(user, name, taskIds, parentGroupId, TaskGroup.SCOPE_WORKBENCH);
    }

    /** 创建分组（可同时移入若干笔记；parentGroupId 非空 = 在该分组内建子分组，嵌套分组） */
    public com.vid2note.task.dto.GroupVO createGroup(LoginUser user, String name,
                                                     java.util.List<Long> taskIds, Long parentGroupId,
                                                     String scopeIn) {
        String scope = normScope(scopeIn);
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new BizException("分组名不能为空");
        }
        // 重名校验只在同 scope 内（两页可以各有一个「LevelUp」）
        Long dup = groupMapper.selectCount(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, user.id()).eq(TaskGroup::getScope, scope).eq(TaskGroup::getName, n));
        if (dup > 0) {
            throw new BizException("分组「" + n + "」已存在");
        }
        TaskGroup g = new TaskGroup();
        g.setUserId(user.id());
        g.setScope(scope);
        g.setName(n);
        if (parentGroupId != null) {
            mustOwnedGroup(user, parentGroupId, scope); // 校验父分组归属与存在（同 scope）
            g.setParentId(parentGroupId);
        }
        g.setCreatedAt(java.time.LocalDateTime.now());
        groupMapper.insert(g);

        synchronized (boardLock(user.id())) {
            // 新组卡落位（2026-11-18 用户口径）：卡片合并建组时，组卡落在「合并发生的位置」——取被移入卡片
            // 的最小序号作锚点，该层序号 ≥ 锚点的卡整体 +1 让位，组卡占锚点；随后稠密落库压实。
            // 无移入卡片（分组管理里新建空组）保持原语义=层内最前（min-1）。
            java.util.List<VideoTask> moving = new java.util.ArrayList<>();
            Integer anchor = null;
            if (taskIds != null) {
                boolean isNotes = TaskGroup.SCOPE_NOTES.equals(scope);
                for (Long tid : taskIds) {
                    VideoTask mt = mustOwned(user, tid);
                    moving.add(mt);
                    Integer bo = isNotes ? mt.getNotesBoardOrder() : mt.getBoardOrder();
                    if (bo != null && (anchor == null || bo < anchor)) {
                        anchor = bo;
                    }
                }
            }
            boolean notesScope = TaskGroup.SCOPE_NOTES.equals(scope);
            if (!moving.isEmpty() && anchor != null) {
                shiftLayerOrders(user.id(), parentGroupId, anchor, 1, scope);
                if (notesScope) g.setNotesBoardOrder(anchor); else g.setBoardOrder(anchor);
                groupMapper.updateById(g);
            } else {
                // 空组/无序卡片兜底：层内最前（同层既有组卡与任务卡整体 +1 顺延；序号=移位后并集最小-1，
                // 不能硬编码 0：创建型序号是 min-1 可为负，硬编码 0 会与 +1 后的 -1 撞号）
                shiftLayerOrders(user.id(), parentGroupId, Integer.MIN_VALUE, 1, scope);
                int ord = layerExtremeOrder(user.id(), parentGroupId, false, scope) - 1;
                if (notesScope) g.setNotesBoardOrder(ord); else g.setBoardOrder(ord);
                groupMapper.updateById(g);
            }

            int order = 0;
            for (VideoTask mt : moving) {
                var uw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                        .eq(VideoTask::getId, mt.getId())
                        .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
                // 顺序列按 scope 分开写（notes 只写 notes_board_order，不动工作台 board_order）
                if (notesScope) {
                    uw.set(VideoTask::getNotesBoardOrder, order++);
                } else {
                    uw.set(VideoTask::getBoardOrder, order++);
                }
                setGroupRef(uw, scope, g.getId()); // 按 scope 写 group_id / notes_group_id
                taskMapper.update(null, uw);
            }
            // 稠密化该层（被移入的卡离开本层留下空洞、腾位后的间隔一并压实）
            writeBoardSeq(user.id(), boardCanonical(user.id(), parentGroupId, scope));
            return new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(), moving.size(),
                    notesScope ? g.getNotesBoardOrder() : g.getBoardOrder(), g.getParentId());
        }
    }

    public com.vid2note.task.dto.GroupVO renameGroup(LoginUser user, long id, String name) {
        TaskGroup g = mustOwnedGroup(user, id);
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new BizException("分组名不能为空");
        }
        // 重名只在同 scope 内判重（两页可各有一个同名分组）
        Long dup = groupMapper.selectCount(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, user.id())
                .eq(TaskGroup::getScope, normScope(g.getScope()))
                .eq(TaskGroup::getName, n).ne(TaskGroup::getId, id));
        if (dup > 0) {
            throw new BizException("分组「" + n + "」已存在");
        }
        g.setName(n);
        groupMapper.updateById(g);
        boolean rgNotes = TaskGroup.SCOPE_NOTES.equals(normScope(g.getScope()));
        return new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(), 0,
                rgNotes ? g.getNotesBoardOrder() : g.getBoardOrder(), g.getParentId());
    }

    /**
     * 删除分组（两种语义）：
     * - 解散（deleteTasks=false）：该组及所有后代子组一并删除；全部笔记回到「该组所在的上一层」（父分组，顶级组则回未分组），笔记本身不受影响；
     * - 真删（deleteTasks=true）：该组及所有后代子组连同组内全部笔记（含子分组内）永久删除（复用单任务删除：软删+取消流水线+异步清理文件与产物）。
     */
    public void deleteGroup(LoginUser user, long id, boolean deleteTasks) {
        TaskGroup g = mustOwnedGroup(user, id);
        // 作用域从被删分组自身取（前端不需要传）：解散只作用于该组所属的那棵分组树。
        // ★2026-12-06 分组隔离的关键点——在笔记页「解散分组」绝不会动工作台的分组与归属。
        String scope = normScope(g.getScope());
        // 递归收集自身 + 所有后代组
        java.util.List<Long> doomed = new java.util.ArrayList<>();
        doomed.add(id);
        collectDescendants(user.id(), id, doomed);
        var refCol = taskGroupRefCol(scope);
        if (deleteTasks) {
            java.util.List<VideoTask> victims = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                    .eq(VideoTask::getUserId, user.id()).in(refCol, doomed));
            for (VideoTask t : victims) {
                delete(user, t.getId());
            }
        } else {
            // 解散（2026-11-18 用户口径）：组内笔记落在「被解散分组原来的位置」——以组卡序号为锚点，
            // 目标层序号 ≥ 锚点的卡整体让位（+笔记数），笔记从锚点起连续编号（父组笔记在前、后代组次之，组内按序号序），
            // 不再清空序号跑到层首
            Long target = g.getParentId();
            java.util.List<VideoTask> release = new java.util.ArrayList<>();
            for (Long gid : doomed) {
                java.util.List<VideoTask> notes = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                        .eq(refCol, gid));
                notes.sort((a, b) -> {
                    int oa = a.getBoardOrder() == null ? Integer.MAX_VALUE : a.getBoardOrder();
                    int ob = b.getBoardOrder() == null ? Integer.MAX_VALUE : b.getBoardOrder();
                    return oa != ob ? oa - ob : Long.compare(b.getId(), a.getId());
                });
                release.addAll(notes);
            }
            Integer gOrder = TaskGroup.SCOPE_NOTES.equals(scope) ? g.getNotesBoardOrder() : g.getBoardOrder();
            int base = gOrder == null ? 0 : gOrder;
            boolean relNotes = TaskGroup.SCOPE_NOTES.equals(scope);
            if (!release.isEmpty()) {
                shiftLayerOrders(user.id(), target, base, release.size(), scope);
                int cursor = base;
                for (VideoTask t2 : release) {
                    var uw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                            .eq(VideoTask::getId, t2.getId())
                            .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
                    // 顺序列按 scope 分开写（notes 只写 notes_board_order）
                    if (relNotes) {
                        uw.set(VideoTask::getNotesBoardOrder, cursor++);
                    } else {
                        uw.set(VideoTask::getBoardOrder, cursor++);
                    }
                    setGroupRef(uw, scope, target); // 按 scope 落回上一层（另一页的归属完全不动）
                    taskMapper.update(null, uw);
                }
            }
        }
        for (Long gid : doomed) {
            groupMapper.deleteById(gid); // 解散：笔记已显式迁移到上一层，不再 clearGroupRef（那会把笔记清回未分组）
        }
        if (!deleteTasks) {
            // 解散后目标层稠密化（子分组卡删除后的空洞、让位后的间隔一并压实）
            writeBoardSeq(user.id(), boardCanonical(user.id(), g.getParentId(), scope));
        }
    }

    private void collectDescendants(long userId, long parentId, java.util.List<Long> out) {
        java.util.List<TaskGroup> children = groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId).eq(TaskGroup::getParentId, parentId));
        for (TaskGroup c : children) {
            out.add(c.getId());
            collectDescendants(userId, c.getId(), out);
        }
    }

    /**
     * 移动分组到指定父层（文件系统式拖拽）：
     * parentGroupId=null 升为顶级；= 某分组 id 则挂为它的子分组；
     * 拖出子分组时前端传「当前所在分组的父 id」即可实现“只上移一层”。
     * 禁止移入自身或自身的后代分组（防成环）。
     */
    public com.vid2note.task.dto.GroupVO moveGroup(LoginUser user, long id, Long parentGroupId) {
        TaskGroup g = mustOwnedGroup(user, id);
        String scope = normScope(g.getScope()); // 分组在自己那棵树里移动，不会跨到另一页
        if (parentGroupId == null) {
            g.setParentId(null);
            // 移出到顶层：排顶层最前（与笔记移出同语义；拖拽移出后前端会用 move 意图精确定位）
            int topOrder = layerExtremeOrder(user.id(), null, false, scope) - 1;
            if (TaskGroup.SCOPE_NOTES.equals(scope)) g.setNotesBoardOrder(topOrder); else g.setBoardOrder(topOrder);
            groupMapper.updateById(g);
            return new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(), 0, topOrder, null);
        }
        if (parentGroupId.longValue() == id) {
            throw new BizException("不能把分组移入它自己");
        }
        mustOwnedGroup(user, parentGroupId, scope); // 父分组必须同 scope（防跨页挂载）
        java.util.List<Long> descendants = new java.util.ArrayList<>();
        collectDescendants(user.id(), id, descendants);
        if (descendants.contains(parentGroupId)) {
            throw new BizException("不能把分组移入它的子分组");
        }
        g.setParentId(parentGroupId);
        // 挂为子分组：排该分组层最前（子分组卡与组内笔记卡共用序号空间，取并集最小-1）
        int childOrder = layerExtremeOrder(user.id(), parentGroupId, false, scope) - 1;
        if (TaskGroup.SCOPE_NOTES.equals(scope)) g.setNotesBoardOrder(childOrder); else g.setBoardOrder(childOrder);
        groupMapper.updateById(g);
        return new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(), 0, childOrder, parentGroupId);
    }

    /** 移入/移出分组：一律排目标层最前（层内并集最小-1，笔记卡与子分组卡共用同一序号空间）；
     *  移出后如需精确落位（如拖到返回条插到原分组卡之前），前端再发 move 意图覆盖。
     *  2026-12-06：加 scope 参数——笔记页传 notes 时只改 notes_group_id，工作台归属不受影响。 */
    public TaskVO setTaskGroup(LoginUser user, long id, Long groupId) {
        return setTaskGroup(user, id, groupId, TaskGroup.SCOPE_WORKBENCH);
    }

    public TaskVO setTaskGroup(LoginUser user, long id, Long groupId, String scopeIn) {
        String scope = normScope(scopeIn);
        boolean notes = TaskGroup.SCOPE_NOTES.equals(scope);
        VideoTask t = mustOwned(user, id);
        if (groupId != null) {
            mustOwnedGroup(user, groupId, scope); // 校验分组归属（且必须同 scope）
        }
        Integer finalOrder = layerExtremeOrder(user.id(), groupId, false, scope) - 1;
        var uw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, id)
                .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
        // ★顺序列必须按 scope 分开写（2026-12-06）：notes 只写 notes_board_order，
        // 否则笔记页移组会把工作台的 board_order 一起改掉（实测踩过）
        if (notes) {
            uw.set(VideoTask::getNotesBoardOrder, finalOrder);
        } else {
            uw.set(VideoTask::getBoardOrder, finalOrder);
        }
        setGroupRef(uw, scope, groupId);
        taskMapper.update(null, uw);
        if (notes) {
            t.setNotesGroupId(groupId);
            t.setNotesBoardOrder(finalOrder);
        } else {
            t.setGroupId(groupId);
            t.setBoardOrder(finalOrder);
        }
        return toVO(t);
    }

    // ================= 文件夹批量建组（2026-11-08 文件夹上传/引入） =================

    /**
     * 文件夹路径 → 分组：每个文件夹映射一个分组、子文件夹映射子分组（路径段以 / 分隔）。
     * - 逐层 BFS 创建（同层内按名倒序建：createGroup 语义是新组占层内最前，倒序建最终板面呈 A,B,C 正序）
     * - 同名复用：同父层下同名分组直接复用（重复引入同一文件夹=增量并入，新任务落组尾）；
     *   名字被其他层占用时依次尝试「名 (2)」「名 (3)」直到可用（分组名用户级全局唯一）
     * - 返回 归一化文件夹路径 → 分组 id
     */
    public LinkedHashMap<String, Long> ensureFolderGroups(LoginUser user, Long rootParentId,
                                                           Collection<String> folderPaths) {
        // 归一化并展开中间层：入参只含「有文件的文件夹」，其祖先目录也要建组
        Set<String> all = new HashSet<>();
        for (String raw : folderPaths) {
            String p = normalizeFolderPath(raw);
            if (p == null) {
                continue;
            }
            StringBuilder acc = new StringBuilder();
            for (String seg : p.split("/")) {
                if (acc.length() > 0) {
                    acc.append('/');
                }
                acc.append(seg);
                all.add(acc.toString());
            }
        }
        if (all.isEmpty()) {
            return new LinkedHashMap<>();
        }
        // 按深度分层（树深优先于层内排序：父组 id 必须先建出来）
        TreeMap<Integer, List<String>> byDepth = new TreeMap<>();
        for (String p : all) {
            byDepth.computeIfAbsent(p.split("/").length, k -> new ArrayList<>()).add(p);
        }
        LinkedHashMap<String, Long> ids = new LinkedHashMap<>();
        for (List<String> layer : byDepth.values()) {
            layer.sort(String.CASE_INSENSITIVE_ORDER.reversed());
            for (String p : layer) {
                int slash = p.lastIndexOf('/');
                String parentPath = slash < 0 ? null : p.substring(0, slash);
                String name = slash < 0 ? p : p.substring(slash + 1);
                Long parentGroup = parentPath == null ? rootParentId : ids.get(parentPath);
                ids.put(p, ensureLeafGroup(user, parentGroup, name));
            }
        }
        return ids;
    }

    /** 文件夹路径归一：/ 或 \ 分段、去空段、段去首尾空格；空返回 null（散文件无文件夹归属） */
    public static String normalizeFolderPath(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String seg : raw.split("[/\\\\]+")) {
            String t = seg.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(t);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 同父层同名分组复用（含历史后缀名：S1 已存在时再引入先试复用 S1 (2)）；被其他层占用则依次试「(2)」「(3)」… */
    private Long ensureLeafGroup(LoginUser user, Long parentGroupId, String name) {
        String candidate = name;
        int i = 2;
        for (;;) {
            // 同父层同名 → 复用（重复引入同一文件夹=增量并入）
            LambdaQueryWrapper<TaskGroup> same = new LambdaQueryWrapper<TaskGroup>()
                    .eq(TaskGroup::getUserId, user.id())
                    .eq(TaskGroup::getName, candidate);
            if (parentGroupId == null) {
                same.isNull(TaskGroup::getParentId);
            } else {
                same.eq(TaskGroup::getParentId, parentGroupId);
            }
            TaskGroup existing = groupMapper.selectList(same).stream().findFirst().orElse(null);
            if (existing != null) {
                return existing.getId();
            }
            // 候选名全局空闲 → 新建；被其他层占用 → 换下一个候选
            if (groupMapper.selectCount(new LambdaQueryWrapper<TaskGroup>()
                    .eq(TaskGroup::getUserId, user.id()).eq(TaskGroup::getName, candidate)) == 0) {
                return createGroup(user, candidate, null, parentGroupId).id();
            }
            candidate = name + " (" + i++ + ")";
        }
    }

    /** 文件夹建组后批量归位：taskIds 顺序即组内顺序（boardOrder=0..n，与 createGroup 的 taskIds 循环同款落序） */
    public void assignTasksToGroup(LoginUser user, Long groupId, List<Long> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return;
        }
        if (groupId != null) {
            mustOwnedGroup(user, groupId);
        }
        int order = 0;
        for (Long tid : taskIds) {
            mustOwned(user, tid);
            taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                    .eq(VideoTask::getId, tid)
                    .set(VideoTask::getGroupId, groupId)
                    .set(VideoTask::getBoardOrder, order++)
                    .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
        }
    }

    /** 文件夹上传批量建组+归位（上传副本页签上传完成后调用）：返回归入分组的任务数 */
    public int assignFolderGroups(LoginUser user, com.vid2note.task.dto.GroupFolderTreeReq req) {
        List<com.vid2note.task.dto.GroupFolderTreeReq.FolderItem> items = req.items();
        List<String> paths = new ArrayList<>();
        for (var it : items) {
            String p = normalizeFolderPath(it.path());
            if (p != null) {
                paths.add(p);
            }
        }
        LinkedHashMap<String, Long> ids = ensureFolderGroups(user, req.rootParentId(), paths);
        int grouped = 0;
        for (var it : items) {
            Long gid = ids.get(normalizeFolderPath(it.path()));
            if (gid == null || it.taskIds() == null || it.taskIds().isEmpty()) {
                continue;
            }
            assignTasksToGroup(user, gid, it.taskIds());
            grouped += it.taskIds().size();
        }
        return grouped;
    }

    /**
     * ================= 工作台卡片序号（服务端权威） =================
     * 分组卡与笔记卡共用一个 board_order 整数空间，显示顺序=层内升序（并列时组卡在前、新建在前）。
     * 序号的唯一写入方是服务端：拖拽走「意图接口」（move/groupOrder，事务内重读整层、稠密落库），
     * 读取时自愈（normalizeBoardIfNeeded）——前端任何页签都不再整层写序号，多页签并发不再互相踩。
     */

    /** 每用户序号写入锁：自愈/移动/组卡重排都拿同一把锁，防止两个并发请求各算各的规范序互相覆盖（会话内静态，用户量小无争用） */
    private static final java.util.concurrent.ConcurrentMap<Long, Object> BOARD_LOCKS = new java.util.concurrent.ConcurrentHashMap<>();

    private static Object boardLock(long userId) {
        return BOARD_LOCKS.computeIfAbsent(userId, k -> new Object());
    }

    /** 层内卡片引用（type: group/task） */
    private record BoardCard(String type, long id) {
        boolean isGroup() {
            return "group".equals(type);
        }
    }

    /** 某层（layerGroupId=null=顶层）的规范卡片序列：组卡+未归档笔记卡，按与前端 cmpCard 一致的比较器排序 */
    private java.util.List<BoardCard> boardCanonical(long userId, Long layerGroupId) {
        return boardCanonical(userId, layerGroupId, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离）：notes 作用域只看 notes 分组树 + notes_group_id 归属 */
    private java.util.List<BoardCard> boardCanonical(long userId, Long layerGroupId, String scopeIn) {
        String scope = normScope(scopeIn);
        var refCol = taskGroupRefCol(scope);
        java.util.List<TaskGroup> groups = groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId)
                .eq(TaskGroup::getScope, scope)
                .isNull(layerGroupId == null, TaskGroup::getParentId)
                .eq(layerGroupId != null, TaskGroup::getParentId, layerGroupId));
        java.util.List<VideoTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .eq(VideoTask::getArchived, 0));
        // 归档卡按其现有序号接在层尾：归档视图也要能拖拽（move 要在序列里找得到目标卡），
        // 非归档卡在前所以不影响主视图下标语义
        java.util.List<VideoTask> archivedTasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .eq(VideoTask::getArchived, 1));
        record Item(int kind, Integer order, long id, java.time.LocalDateTime createdAt) {
        }
        java.util.List<Item> items = new java.util.ArrayList<>();
        boolean notesScope = TaskGroup.SCOPE_NOTES.equals(scope);
        for (TaskGroup g : groups) {
            // scope=notes 读 notes_board_order，工作台读 board_order（两列独立，2026-12-06 分组隔离）
            Integer ord = notesScope ? g.getNotesBoardOrder() : g.getBoardOrder();
            items.add(new Item(0, ord, g.getId(), null)); // kind 0=组卡（并列时在前）
        }
        for (VideoTask t : tasks) {
            Integer ord = notesScope ? t.getNotesBoardOrder() : t.getBoardOrder();
            items.add(new Item(1, ord, t.getId(), t.getCreatedAt()));
        }
        // 与前端 cmpCard 对齐：序号升序（null 最前）→ 组卡在前 → 组卡 id 降序 / 笔记 createdAt 降序+id 降序
        items.sort((a, b) -> {
            int oa = a.order() == null ? -1 : a.order();
            int ob = b.order() == null ? -1 : b.order();
            if (oa != ob) return oa - ob;
            if (a.kind() != b.kind()) return a.kind() - b.kind();
            if (a.kind() == 0) return Long.compare(b.id(), a.id());
            int c = b.createdAt().compareTo(a.createdAt());
            return c != 0 ? c : Long.compare(b.id(), a.id());
        });
        java.util.List<BoardCard> seq = new java.util.ArrayList<>();
        for (Item it : items) {
            seq.add(new BoardCard(it.kind() == 0 ? "group" : "task", it.id()));
        }
        archivedTasks.sort((a, b) -> {
            Integer oa = notesScope ? a.getNotesBoardOrder() : a.getBoardOrder();
            Integer ob = notesScope ? b.getNotesBoardOrder() : b.getBoardOrder();
            int ia = oa == null ? Integer.MAX_VALUE : oa;
            int ib = ob == null ? Integer.MAX_VALUE : ob;
            return ia != ib ? ia - ib : Long.compare(b.getId(), a.getId());
        });
        for (VideoTask t : archivedTasks) {
            seq.add(new BoardCard("task", t.getId()));
        }
        return seq;
    }

    /** 层内序号腾位/让位：该层（组卡+笔记卡）board_order ≥ fromOrder 的整体 +delta（插入卡时让位） */
    private void shiftLayerOrders(long userId, Long layerGroupId, int fromOrder, int delta) {
        shiftLayerOrders(userId, layerGroupId, fromOrder, delta, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06）：notes 作用域只推移 notes 分组树的组卡 + notes_group_id 归属的卡片 */
    private void shiftLayerOrders(long userId, Long layerGroupId, int fromOrder, int delta, String scopeIn) {
        if (delta == 0) {
            return;
        }
        String scope = normScope(scopeIn);
        var refCol = taskGroupRefCol(scope);
        boolean notes = TaskGroup.SCOPE_NOTES.equals(scope);
        String gOrderCol = notes ? "notes_board_order" : "board_order";
        String tOrderCol = notes ? "notes_board_order" : "board_order";
        groupMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId)
                .eq(TaskGroup::getScope, scope)
                .isNull(layerGroupId == null, TaskGroup::getParentId)
                .eq(layerGroupId != null, TaskGroup::getParentId, layerGroupId)
                .ge(notes ? TaskGroup::getNotesBoardOrder : TaskGroup::getBoardOrder, fromOrder)
                .setSql(gOrderCol + " = " + gOrderCol + " + " + delta));
        taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .ge(notes ? VideoTask::getNotesBoardOrder : VideoTask::getBoardOrder, fromOrder)
                .setSql(tOrderCol + " = " + tOrderCol + " + " + delta));
    }

    /** 稠密落库一层序列（值未变化的行跳写） */
    private void writeBoardSeq(long userId, java.util.List<BoardCard> seq) {
        writeBoardSeq(userId, seq, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06）：notes 作用域写 notes_board_order，不碰工作台的 board_order */
    private void writeBoardSeq(long userId, java.util.List<BoardCard> seq, String scopeIn) {
        String scope = normScope(scopeIn);
        boolean notes = TaskGroup.SCOPE_NOTES.equals(scope);
        int i = 0;
        for (BoardCard card : seq) {
            final int order = i;
            if (card.isGroup()) {
                var gw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<TaskGroup>()
                        .eq(TaskGroup::getId, card.id());
                if (notes) {
                    gw.and(w -> w.ne(TaskGroup::getNotesBoardOrder, order).or().isNull(TaskGroup::getNotesBoardOrder))
                            .set(TaskGroup::getNotesBoardOrder, order);
                } else {
                    gw.and(w -> w.ne(TaskGroup::getBoardOrder, order).or().isNull(TaskGroup::getBoardOrder))
                            .set(TaskGroup::getBoardOrder, order);
                }
                groupMapper.update(null, gw);
            } else {
                var tw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                        .eq(VideoTask::getId, card.id());
                if (notes) {
                    tw.and(w -> w.ne(VideoTask::getNotesBoardOrder, order).or().isNull(VideoTask::getNotesBoardOrder))
                            .set(VideoTask::getNotesBoardOrder, order)
                            .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
                } else {
                    tw.and(w -> w.ne(VideoTask::getBoardOrder, order).or().isNull(VideoTask::getBoardOrder))
                            .set(VideoTask::getBoardOrder, order)
                            .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
                }
                taskMapper.update(null, tw);
            }
            i++;
        }
    }

    /** 读取自愈：任一层存在 null 序号或撞号（组卡+未归档笔记卡之间）→ 按规范序重稠密化整层（归档任务排层尾）。
     *  在工作台列表读取时调用——服务端是序号唯一写入方，客户端拿到的永远是修好的棋盘。 */
    public void normalizeBoardIfNeeded(long userId) {
        normalizeBoardIfNeeded(userId, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离）：两棵分组树各自自愈，互不干扰 */
    public void normalizeBoardIfNeeded(long userId, String scopeIn) {
        synchronized (boardLock(userId)) {
            normalizeBoardLocked(userId, normScope(scopeIn));
        }
    }

    private void normalizeBoardLocked(long userId, String scope) {
        boolean notes = TaskGroup.SCOPE_NOTES.equals(scope);
        var refCol = taskGroupRefCol(scope);
        java.util.List<TaskGroup> groups = groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId)
                .eq(TaskGroup::getScope, scope));
        // 只取属于本作用域分组的任务（notes 用 notes_group_id / 工作台用 group_id）
        java.util.Set<Long> scopeGroupIds = new java.util.HashSet<>();
        for (TaskGroup g : groups) scopeGroupIds.add(g.getId());
        java.util.List<VideoTask> allTasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .isNotNull(refCol));
        java.util.List<VideoTask> tasks = new java.util.ArrayList<>();
        for (VideoTask t : allTasks) {
            Long gid = notes ? t.getNotesGroupId() : t.getGroupId();
            if (scopeGroupIds.contains(gid)) tasks.add(t);
        }
        // 未分组层（groupId=null）也要纳入自愈：两页的顶层未分组卡同样共用序号空间
        java.util.List<VideoTask> ungrouped = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .isNull(refCol));
        tasks.addAll(ungrouped);
        java.util.Map<Long, java.util.List<TaskGroup>> groupsByLayer = new java.util.HashMap<>();
        for (TaskGroup g : groups) {
            groupsByLayer.computeIfAbsent(g.getParentId() == null ? -1L : g.getParentId(), k -> new java.util.ArrayList<>()).add(g);
        }
        java.util.Map<Long, java.util.List<VideoTask>> tasksByLayer = new java.util.HashMap<>();
        for (VideoTask t : tasks) {
            Long gid = notes ? t.getNotesGroupId() : t.getGroupId();
            tasksByLayer.computeIfAbsent(gid == null ? -1L : gid, k -> new java.util.ArrayList<>()).add(t);
        }
        java.util.Set<Long> layers = new java.util.HashSet<>();
        layers.addAll(groupsByLayer.keySet());
        layers.addAll(tasksByLayer.keySet());
        for (Long layer : layers) {
            Long layerGroupId = layer == -1L ? null : layer;
            // 不变量：层内全部卡片（组卡+笔记卡，含归档）的序号构成 0..n-1 的排列。
            // 违反=null / 撞号 / 有洞（删除卡后留下空缺）任一种 → 按规范序稠密重排。
            int total = groupsByLayer.getOrDefault(layer, java.util.List.of()).size()
                    + tasksByLayer.getOrDefault(layer, java.util.List.of()).size();
            java.util.Set<Integer> seen = new java.util.HashSet<>();
            boolean anomalous = false;
            for (TaskGroup g : groupsByLayer.getOrDefault(layer, java.util.List.of())) {
                Integer o = notes ? g.getNotesBoardOrder() : g.getBoardOrder();
                if (o == null || !seen.add(o)) {
                    anomalous = true;
                    break;
                }
            }
            if (!anomalous) {
                for (VideoTask t : tasksByLayer.getOrDefault(layer, java.util.List.of())) {
                    Integer o = notes ? t.getNotesBoardOrder() : t.getBoardOrder();
                    if (o == null || !seen.add(o)) {
                        anomalous = true;
                        break;
                    }
                }
            }
            if (!anomalous && seen.size() == total) {
                for (int k = 0; k < total; k++) {
                    if (!seen.contains(k)) {
                        anomalous = true; // 有洞（如删除任务/卡片后留下的空缺序号）
                        break;
                    }
                }
            }
            if (!anomalous) {
                continue;
            }
            writeBoardSeq(userId, boardCanonical(userId, layerGroupId, scope), scope);
            log.info("序号自愈(服务端): scope={}, layer={}, cards={}", scope, layerGroupId, total);
        }
    }

    /** 拖拽落位（意图）：把卡片从规范序列移除后插到 index 位，事务内稠密落库 */
        /** 旧口径（绝对 index）——保留给内部调用；新调用方请用 BoardMoveReq 锚点版 */
    public void moveBoardCard(LoginUser user, Long layerGroupId, String type, long id, Integer index) {
        moveBoardCard(user, layerGroupId, type, id, index, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离）：笔记页拖拽只在自己那棵树的序列里重排 */
    public void moveBoardCard(LoginUser user, Long layerGroupId, String type, long id, Integer index, String scopeIn) {
        String scope = normScope(scopeIn);
        synchronized (boardLock(user.id())) {
            moveBoardCardLocked(user, layerGroupId, type, id, index, scope);
        }
    }

    /** ★ 2026-12-08 锚点口径（唯一推荐路径）：只描述「插到哪张卡旁边」，与可见性过滤无关 */
    public void moveBoardCard(LoginUser user, com.vid2note.task.dto.BoardMoveReq req, String scopeIn) {
        if (req == null || req.type() == null || req.id() == null) {
            throw new BizException("移动参数不完整");
        }
        String scope = normScope(scopeIn);
        synchronized (boardLock(user.id())) {
            moveBoardCardByAnchor(user, req, scope);
        }
    }

    /**
     * 按相对锚点落位（2026-12-08 重构核心）。
     *
     * 问题背景（为什么不再用绝对下标）：前端可见序列受筛选影响（实测同一用户的未分组卡：
     * 前端可见 10 张 / 服务端规范序列 23 张），两边下标空间不同；前端传 index=3 表示
     * 「可见序列第 3 位」，服务端却插到全量序列第 3 位，落点是另一张卡旁边 → 排序乱套。
     * 锚点语义只依赖「相邻卡片是谁」，因此在任何可见性过滤下都成立。
     *
     * 落位规则：
     *   anchorSide=before → 插到 anchor 之前；anchor 为 null → 该层最前
     *   anchorSide=after  → 插到 anchor 之后；anchor 为 null → 该层最后
     * 锚点找不到（已被删/挪到别的层）→ 回退到末尾并记录日志，便于排查。
     */
    private void moveBoardCardByAnchor(LoginUser user, com.vid2note.task.dto.BoardMoveReq req, String scope) {
        Long layerGroupId = req.layerGroupId();
        String type = req.type();
        long id = req.id();
        if (layerGroupId != null) {
            mustOwnedGroup(user, layerGroupId, scope);
        }
        var refCol = taskGroupRefCol(scope);
        java.util.List<BoardCard> seq = boardCanonical(user.id(), layerGroupId, scope);

        BoardCard target = null;
        for (java.util.Iterator<BoardCard> it = seq.iterator(); it.hasNext(); ) {
            BoardCard c = it.next();
            if (c.type().equals(type) && c.id() == id) {
                target = c;
                it.remove();
                break;
            }
        }
        if (target == null) {
            throw new BizException("卡片不在当前层，请刷新后重试");
        }

        VideoTask targetTask = target.isGroup() ? null : taskMapper.selectById(target.id());
        boolean archivedTarget = targetTask != null && targetTask.getArchived() != null && targetTask.getArchived() == 1;

        String anchorType = req.anchorType();
        Long anchorId = req.anchorId();
        String side = req.anchorSide();
        int insertAt;
        boolean anchorResolved = false;

        if (anchorId != null && anchorType != null) {
            int anchorPos = -1;
            for (int i = 0; i < seq.size(); i++) {
                BoardCard c = seq.get(i);
                if (c.type().equals(anchorType) && c.id() == anchorId) {
                    anchorPos = i;
                    break;
                }
            }
            if (anchorPos >= 0) {
                anchorResolved = true;
                insertAt = "before".equalsIgnoreCase(side) ? anchorPos : anchorPos + 1;
            } else {
                // 锚点已失效（被删/被移到别的层）：回退末尾，不打乱前段
                log.warn("拖拽锚点失效，回退末尾: userId={}, scope={}, layer={}, anchor={}:{}",
                        user.id(), scope, layerGroupId, anchorType, anchorId);
                insertAt = seq.size();
            }
        } else {
            // 无锚点：before=最前 / after（或未指定）=最后
            insertAt = "before".equalsIgnoreCase(side) ? 0 : seq.size();
        }

        // 兼容旧口径：无锚点且给了 index 时按原意解释（移除自身后的序列下标）
        if (!anchorResolved && (anchorType == null || anchorId == null) && req.index() != null) {
            insertAt = Math.max(0, Math.min(req.index(), Math.max(0, seq.size() - 1)));
        }

        // 归档段落约束：归档卡必须落在层尾归档段落内；未归档卡不得插进归档段落
        long archivedCount = taskMapper.selectCount(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .eq(VideoTask::getArchived, 1));
        int archStart = Math.max(0, seq.size() - (int) archivedCount);
        if (archivedTarget) {
            insertAt = Math.max(archStart, Math.min(insertAt, seq.size()));
        } else {
            insertAt = Math.max(0, Math.min(insertAt, archStart));
        }

        seq.add(Math.min(insertAt, seq.size()), target);
        writeBoardSeq(user.id(), seq, scope);
    }

    /** 旧口径实现（绝对 index）：保留供内部/兼容调用，新代码走 moveBoardCardByAnchor */
    private void moveBoardCardLocked(LoginUser user, Long layerGroupId, String type, long id, Integer index) {
        moveBoardCardLocked(user, layerGroupId, type, id, index, TaskGroup.SCOPE_WORKBENCH);
    }

    private void moveBoardCardLocked(LoginUser user, Long layerGroupId, String type, long id, Integer index, String scope) {
        if (layerGroupId != null) {
            mustOwnedGroup(user, layerGroupId, scope);
        }
        var refCol = taskGroupRefCol(scope);
        java.util.List<BoardCard> seq = boardCanonical(user.id(), layerGroupId, scope);
        BoardCard target = null;
        for (java.util.Iterator<BoardCard> it = seq.iterator(); it.hasNext(); ) {
            BoardCard c = it.next();
            if (c.type().equals(type) && c.id() == id) {
                target = c;
                it.remove();
                break;
            }
        }
        if (target == null) {
            throw new BizException("卡片不在当前层，请刷新后重试");
        }
        VideoTask targetTask = target.isGroup() ? null : taskMapper.selectById(target.id());
        boolean archivedTarget = targetTask != null && targetTask.getArchived() != null && targetTask.getArchived() == 1;
        long archivedCount = taskMapper.selectCount(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .eq(VideoTask::getArchived, 1));
        int offset = archivedTarget ? (int) (seq.size() - archivedCount) : 0;
        int span = archivedTarget ? (int) archivedCount : seq.size();
        int idx = offset + Math.max(0, Math.min(index == null ? span : index, span - 1));
        seq.add(Math.min(idx, seq.size()), target);
        writeBoardSeq(user.id(), seq, scope);
    }

/** 时间排序组卡重排（意图）：组卡新序合并进规范序列的组卡槽位（槽位保留、笔记卡不动），事务内稠密落库 */
    public void saveBoardGroupOrder(LoginUser user, Long layerGroupId, java.util.List<Long> groupIds) {
        saveBoardGroupOrder(user, layerGroupId, groupIds, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离） */
    public void saveBoardGroupOrder(LoginUser user, Long layerGroupId, java.util.List<Long> groupIds, String scopeIn) {
        String scope = normScope(scopeIn);
        synchronized (boardLock(user.id())) {
            saveBoardGroupOrderLocked(user, layerGroupId, groupIds, scope);
        }
    }

    private void saveBoardGroupOrderLocked(LoginUser user, Long layerGroupId, java.util.List<Long> groupIds) {
        saveBoardGroupOrderLocked(user, layerGroupId, groupIds, TaskGroup.SCOPE_WORKBENCH);
    }

    private void saveBoardGroupOrderLocked(LoginUser user, Long layerGroupId, java.util.List<Long> groupIds, String scope) {
        if (layerGroupId != null) {
            mustOwnedGroup(user, layerGroupId, scope);
        }
        java.util.List<BoardCard> seq = boardCanonical(user.id(), layerGroupId, scope);
        java.util.List<BoardCard> groupSlots = new java.util.ArrayList<>();
        for (BoardCard c : seq) {
            if (c.isGroup()) {
                groupSlots.add(c);
            }
        }
        java.util.List<BoardCard> queue = new java.util.ArrayList<>();
        java.util.Set<Long> used = new java.util.HashSet<>();
        for (Long gid : groupIds) {
            for (BoardCard c : groupSlots) {
                if (c.id() == gid && used.add(gid)) {
                    queue.add(c);
                    break;
                }
            }
        }
        for (BoardCard c : groupSlots) {
            if (used.add(c.id())) {
                queue.add(c);
            }
        }
        int qi = 0;
        for (int i = 0; i < seq.size(); i++) {
            if (seq.get(i).isGroup()) {
                seq.set(i, queue.get(qi++));
            }
        }
        writeBoardSeq(user.id(), seq, scope);
    }

    /**
     * @deprecated 旧版「前端整层顺序全量保存」已废弃：序号权威收归服务端后，任何客户端都不再整层写序号。
     * 保留端点返回成功是为了旧页签不报错（其写入本就会造成跨页签序号踩踏）。
     */
    public void saveBoardOrder(LoginUser user, java.util.List<com.vid2note.task.dto.BoardOrderReq.BoardOrderItem> items) {
        log.info("忽略旧版整层顺序保存（序号权威已收归服务端），items={}", items == null ? 0 : items.size());
    }


    private TaskGroup mustOwnedGroup(LoginUser user, long id) {
        TaskGroup g = groupMapper.selectById(id);
        if (g == null || g.getUserId() != user.id()) {
            throw new BizException("分组不存在");
        }
        return g;
    }

    /** scope 版（2026-12-06 分组隔离）：还要求分组属于该作用域，防止把任务挂到另一页的分组上 */
    private TaskGroup mustOwnedGroup(LoginUser user, long id, String scopeIn) {
        TaskGroup g = mustOwnedGroup(user, id);
        if (!normScope(scopeIn).equals(normScope(g.getScope()))) {
            throw new BizException("分组不属于当前页面，请刷新后重试");
        }
        return g;
    }


    private TaskCategory mustOwnedCategory(LoginUser user, long id) {
        TaskCategory c = categoryMapper.selectById(id);
        if (c == null || c.getUserId() != user.id()) {
            throw new BizException("分类不存在");
        }
        return c;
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
        } catch (Exception ignored) {
        }
        Map<String, String> artifacts = artifactMap(id);

        String mediaUrl = null;
        if (artifacts.containsKey(TaskArtifact.SOURCE)) {
            String fn = Path.of(artifacts.get(TaskArtifact.SOURCE)).getFileName().toString();
            mediaUrl = signedUrlService.url(user.id(), id, fn);
        }
        // 封面本地直链（2026-11-13 封面优化）：上架素材落盘的 cover.jpg 优先——播放器 poster 稳定可显示
        // （远程封面如 YouTube i.ytimg.com 无代理不可达时 poster 黑屏），签名 URL 1h 网格稳定可缓存
        String coverFileUrl = null;
        if (task.getFileDir() != null) {
            Path cover = Path.of(task.getFileDir()).resolve("cover.jpg");
            if (Files.isRegularFile(cover)) {
                coverFileUrl = signedUrlService.url(user.id(), id, "cover.jpg");
            }
        }
        String srtUrl = artifacts.containsKey(TaskArtifact.SRT)
                ? signedUrlService.url(user.id(), id, "subtitle.srt") : null;

        List<Cue> cues = List.of();
        if (artifacts.containsKey(TaskArtifact.CUES)) {
            try {
                cues = om.readValue(Path.of(artifacts.get(TaskArtifact.CUES)).toFile(),
                        new TypeReference<List<Cue>>() {
                        });
                // 存量任务按现行单行/合并标准兜底规整（阈值收紧或合并规则调整前生成的长句/碎片句，幂等）
                cues = TranscribeStep.normalize(cues);
            } catch (IOException e) {
                log.warn("cues.json 读取失败: taskId={}", id, e);
            }
        }
        String summaryMd = readText(artifacts.get(TaskArtifact.SUMMARY));
        Object mapTree = null;
        if (artifacts.containsKey(TaskArtifact.MAP)) {
            try {
                mapTree = om.readValue(Path.of(artifacts.get(TaskArtifact.MAP)).toFile(), Object.class);
            } catch (IOException e) {
                log.warn("map.json 读取失败: taskId={}", id, e);
            }
        }
        Double duration = task.getDuration() == null ? null : task.getDuration().doubleValue();
        if (duration == null && !cues.isEmpty()) {
            duration = cues.get(cues.size() - 1).e();
        }
        // 链路任务提供在线视频流代理地址（无声视频轨 + 本地音轨双元素播放）；失败/上传任务为 null
        String streamVideoUrl = null;
        String downloadVideoUrl = null;
        if (task.getTaskType() != null && task.getTaskType() == VideoTask.TYPE_LINK
                && task.getSourceUrl() != null) {
            streamVideoUrl = "/api/tasks/" + id + "/stream/video?token="
                    + signedUrlService.sign(user.id(), id, "stream.video");
            downloadVideoUrl = "/api/tasks/" + id + "/download/video?token="
                    + signedUrlService.sign(user.id(), id, "download.video");
        }
        Object vocab = readVocabJson(artifacts.get(TaskArtifact.VOCAB));
        Object chunks = readVocabJson(artifacts.get(TaskArtifact.CHUNKS));
        // 平台内容访问控制（后端闸门，C 端素材库）：试看=截前 N 句并屏蔽总结/导图/词汇；
        // 买家一律不给 srt 与视频下载链路（导出收窄为生词本 PDF + 单篇文稿）
        String access = null;
        Integer previewLimit = null;
        // 上架素材原画视频本地化（2026-11-13）：已上架任务（含属主自己查看——readAccess.platform 仅对非属主为真）
        // 链接任务已下载完整视频（video.mp4）→ 播放源切本地文件单媒体（zip/上传任务同路径，买家已验证）；
        // zip/上传任务无 VIDEO 产物自然跳过，普通员工任务不受影响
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
                mapTree = null;
                vocab = null;
                chunks = null;
                access = "preview";
            }
        }
        // 难度懒算兜底（docs/07 B4）：未定级且文稿存在时同步补算（纯本地毫秒级；词频未就绪时内部跳过不阻塞）
        Object levelMetrics = null;
        if (task.getLangLevel() == null && artifacts.containsKey(TaskArtifact.CUES)) {
            try {
                levelService.computeForTask(id, false);
                VideoTask fresh = taskMapper.selectById(id);
                if (fresh != null) {
                    task = fresh;
                }
            } catch (Exception e) {
                log.warn("难度懒算失败（不影响笔记返回）: taskId={} -> {}", id, e.getMessage());
            }
        }
        if (task.getLevelMetrics() != null && !task.getLevelMetrics().isBlank()) {
            try {
                levelMetrics = om.readTree(task.getLevelMetrics());
            } catch (Exception e) {
                log.warn("level_metrics 解析失败: taskId={}", id);
            }
        }
        return new NoteVO(id, task.getTitle(), duration, task.getCoverUrl(), coverFileUrl,
                mediaUrl, streamVideoUrl, downloadVideoUrl, srtUrl, cues, summaryMd, mapTree,
                task.getTemplateId(), task.getSourceUrl(), vocab, chunks, access, previewLimit, levelMetrics,
                // #60（2026-12-04）：视频信息页签字段
                task.getAuthorName(), task.getAuthorId(),
                task.getPublishedAt() == null ? null : task.getPublishedAt().format(
                        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")),
                task.getDescription(), task.getPlatform());
    }

    /** 按任务属主定位任务目录文件（2026-11-13 修复）：平台内容签名 URL 的 token uid=查看者（≠属主），
     *  FileController 按 token uid 拼目录会 404（买家看平台上架任务封面/本地原画视频全命中）——
     *  own 任务走 token uid 快路径，未命中再按属主目录兜底；无权校验仍由签名 token（taskId+filename）承担 */
    public Path taskFileOf(long taskId, String filename) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || t.getUserId() == null) {
            return null;
        }
        return storage.taskDir(t.getUserId(), taskId).resolve(filename);
    }

    /** 读权限判定（C 端平台内容）：own 任务恒可读；platform+published 放行任意登录用户（过期由 note 裁剪试看） */
    public record ReadAccess(VideoTask task, boolean platform, boolean full) {
    }

    /** 封面代理稳定 token 通道（2026-11-13）：无 JWT 的签名 <img> 请求用——own 或 platform+published 放行
     *  （与 readAccess 同口径）；不通过返回 null 由调用方给 403，不走 BizException（图片端点静默失败） */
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

    public ReadAccess readAccess(LoginUser user, long id) {
        VideoTask task = taskMapper.selectById(id);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            throw BizException.notFound("任务不存在");
        }
        boolean own = task.getUserId().equals(user.id());
        boolean platform = !own && platformContentService.isPlatformPublished(task);
        if (!own && !platform) {
            throw BizException.forbidden("无权访问该任务"); // 越权防护（F9.5）
        }
        return new ReadAccess(task, platform, own || platformContentService.hasFullAccess(user));
    }

    /** 封面代理/SSE 等只读旁路：own 或 platform+published（不检查时长，过期买家也可见封面与进度） */
    public VideoTask readableTask(LoginUser user, long id) {
        return readAccess(user, id).task();
    }

    /** 读取预生成词汇表（无产物/读取失败返回 null，前端按未生成处理） */
    private Object readVocabJson(String path) {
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
     * 重新生成指定产物。语义：
     * - 文稿 transcript：强制语音识别（用当前「语音识别」设置，不用平台字幕），音频复用不重新下载；
     *   总结/导图基于旧文稿会失真，已存在时一并删除再生（按当前「大模型」设置）。
     * - 总结 summary：按当前 LLM 设置重新生成，导图联动再生（显式请求优先于「仅生成文稿」开关）。
     * - 导图 mindmap：根据现有总结本地重新解析，秒级。
     * templateId 可选：换模板重新总结（null=沿用任务当前模板）。
     * 实现：删除目标产物及其下游派生产物 → PENDING 入队；流水线按「产物缺失自动只跑缺失环节」续跑。
     */
    public TaskVO regen(LoginUser user, long id, List<String> targets, Long templateId, Boolean clearLearn) {
        VideoTask task = mustOwned(user, id);
        if (TaskStatus.isProcessing(task.getStatus())) {
            throw new BizException("任务正在处理中，请等完成后再重新生成");
        }
        PipelineExecutor executor = executorProvider.getIfAvailable();
        if (executor != null && executor.isRunning(id)) {
            throw new BizException("任务正在处理中，请等完成后再重新生成");
        }
        Set<String> want = new java.util.HashSet<>();
        if (targets != null) {
            for (String t : targets) {
                if (t != null && !t.isBlank()) {
                    want.add(t.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        want.retainAll(List.of("transcript", "summary", "mindmap", "vocab", "chunks"));
        if (want.isEmpty()) {
            throw new BizException("请指定要重新生成的内容（transcript / summary / mindmap / vocab / chunks）");
        }

        Map<String, String> artifacts = artifactMap(id);
        boolean hasCues = artifacts.containsKey(TaskArtifact.CUES);
        boolean hasSummary = artifacts.containsKey(TaskArtifact.SUMMARY);
        boolean wantTranscript = want.contains("transcript");
        boolean wantSummary = want.contains("summary");
        boolean wantMindmap = want.contains("mindmap");
        boolean wantVocab = want.contains("vocab");
        boolean wantChunks = want.contains("chunks");

        if (wantTranscript && !artifacts.containsKey(TaskArtifact.AUDIO)
                && !artifacts.containsKey(TaskArtifact.SOURCE)) {
            throw new BizException("本地没有已下载的音视频文件，无法重新生成文稿（请改用「重试」重新下载）");
        }
        if (!wantTranscript && (wantSummary || wantMindmap) && !hasCues) {
            throw new BizException("缺少文稿，请先重新生成文稿");
        }
        if (wantMindmap && !wantSummary && !hasSummary) {
            throw new BizException("缺少内容总结，请先重新生成总结");
        }
        if (wantVocab && !wantTranscript && !hasCues) {
            throw new BizException("缺少文稿，请先重新生成文稿");
        }
        if (wantChunks && !wantTranscript && !hasCues) {
            throw new BizException("缺少文稿，请先重新生成文稿");
        }
        // 词块标注依赖大模型（2026-11-17 按需补标入口）：未配置时直接报错，避免入队跑一趟静默无产物
        if (wantChunks && providerService.active(user.id(), com.vid2note.user.ProviderService.KIND_LLM) == null) {
            throw new BizException("未配置大模型，无法标注词块（请先在设置→大模型板块配置并启用）");
        }

        // 派生联动删除；显式要求总结或原本已有总结（文稿再生联动）时强制生成总结
        boolean forceSummary = wantSummary;
        Set<String> doomed = new java.util.LinkedHashSet<>();
        if (wantTranscript) {
            doomed.add(TaskArtifact.CUES);
            doomed.add(TaskArtifact.SRT);
            // 词汇表基于文稿词频派生：文稿再生后词汇一并重出
            doomed.add(TaskArtifact.VOCAB);
            // 字幕译文按文稿整表派生：文稿再生后译文缓存一并失效（下次选用时重新翻译）
            doomed.add(TaskArtifact.CUES_I18N);
            // 整句 IPA 按文稿逐词拼派生：文稿再生后音标一并重出
            doomed.add(TaskArtifact.IPA);
            // 词块高亮按文稿逐句标注派生：文稿再生后一并重标
            doomed.add(TaskArtifact.CHUNKS);
            if (hasSummary) {
                forceSummary = true;
                doomed.add(TaskArtifact.SUMMARY);
                doomed.add(TaskArtifact.MAP);
            }
        }
        if (wantSummary) {
            doomed.add(TaskArtifact.SUMMARY);
            doomed.add(TaskArtifact.MAP);
        }
        if (wantMindmap) {
            doomed.add(TaskArtifact.MAP);
        }
        if (wantVocab) {
            doomed.add(TaskArtifact.VOCAB);
        }
        if (wantChunks) {
            doomed.add(TaskArtifact.CHUNKS);
        }
        Path dir = storage.taskDir(task.getUserId(), id);
        for (String type : doomed) {
            // srt 由 cues 派生（不单独展示）、cues-i18n/ipa/chunks 为派生缓存（可重出），入历史没意义，快照可回看的四类产物
            if (!TaskArtifact.SRT.equals(type) && !TaskArtifact.CUES_I18N.equals(type) && !TaskArtifact.IPA.equals(type)
                    && !TaskArtifact.CHUNKS.equals(type)) {
                archiveHistory(id, type, artifacts.get(type), dir);
            }
            removeArtifact(id, type, dir);
        }

        // 重新生成文稿时按用户选择清空该视频的句子收藏与笔记（前端按设置+确认弹窗决定传参；
        // 不清空时 SentIdxRemapper 会按开始时间把收藏/笔记重映射到新文稿）
        if (wantTranscript && Boolean.TRUE.equals(clearLearn)) {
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

        // 换模板重新总结：显式携带 templateId 时更新任务模板（下次总结生效）
        if (templateId != null) {
            Long newTemplateId = templateService.resolveTemplateId(user, templateId);
            taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                    .eq(VideoTask::getId, id)
                    .set(VideoTask::getTemplateId, newTemplateId));
            task.setTemplateId(newTemplateId);
        }

        // 登记先行：调度器 3s 内可能领取并启动流水线（regenFlags.remove 消费一次性开关），
        // 若先置 PENDING 再登记，快速领取会拿到 null → forceAsr/forceSummary 静默丢失
        if (executor != null) {
            executor.requestRegen(id, forceSummary, wantTranscript, wantChunks);
        }
        // PENDING 入队由调度器领取
        taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, id)
                .set(VideoTask::getStatus, TaskStatus.PENDING)
                .set(VideoTask::getProgress, 0)
                .set(VideoTask::getErrorCode, null)
                .set(VideoTask::getErrorMsg, null)
                .set(VideoTask::getStepDetail, "等待重新生成")
                .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
        log.info("重新生成入队: taskId={}, targets={}, cascade={}", id, want, doomed);
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setErrorMsg(null);
        task.setStepDetail("等待重新生成");
        return toVO(task);
    }

    /** 每任务每类型保留的历史快照上限（超出删最旧的记录+文件） */
    private static final int HISTORY_KEEP = 10;

    /**
     * 重新生成前快照旧产物到任务目录 history/ 下（失败仅告警，不阻塞重新生成）。
     * created_at 沿用原产物生成时间，历史列表按它展示「生成于」。
     */
    private void archiveHistory(long taskId, String type, String srcPath, Path dir) {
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
        List<TaskArtifactHistory> all = historyMapper.selectList(new LambdaQueryWrapper<TaskArtifactHistory>()
                .eq(TaskArtifactHistory::getTaskId, taskId)
                .eq(TaskArtifactHistory::getType, type)
                .orderByDesc(TaskArtifactHistory::getId));
        for (TaskArtifactHistory h : all.subList(Math.min(HISTORY_KEEP, all.size()), all.size())) {
            historyMapper.deleteById(h.getId());
            try {
                Path p = Path.of(h.getPath());
                if (p.startsWith(histDir)) {
                    Files.deleteIfExists(p);
                }
            } catch (Exception e) {
                log.warn("历史快照文件删除失败（忽略）: taskId={}, type={}, path={}", taskId, type, h.getPath(), e);
            }
        }
    }

    /** 历史版本列表（播放器页「历史版本」弹窗）：新→旧 */
    public List<ArtifactHistoryVO> history(LoginUser user, long id) {
        mustOwned(user, id);
        return historyMapper.selectList(new LambdaQueryWrapper<TaskArtifactHistory>()
                        .eq(TaskArtifactHistory::getTaskId, id)
                        .orderByDesc(TaskArtifactHistory::getId))
                .stream()
                .map(h -> new ArtifactHistoryVO(h.getId(), h.getType(), h.getCreatedAt(), h.getSize()))
                .toList();
    }

    /** 历史版本内容：summary→text、cues→cues、map→mapTree、vocab→vocab（其余按文本读） */
    public HistoryContentVO historyContent(LoginUser user, long id, long hid) {
        mustOwned(user, id);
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
                case TaskArtifact.SUMMARY -> text = Files.readString(p);
                case TaskArtifact.CUES -> cues = om.readValue(p.toFile(), new TypeReference<List<Cue>>() {
                });
                case TaskArtifact.MAP -> mapTree = om.readValue(p.toFile(), Object.class);
                case TaskArtifact.VOCAB -> vocab = om.readValue(p.toFile(), Object.class);
                default -> text = Files.readString(p);
            }
        } catch (IOException e) {
            log.warn("历史版本内容读取失败: taskId={}, hid={}, type={}", id, hid, h.getType(), e);
            throw new BizException("历史版本内容读取失败");
        }
        return new HistoryContentVO(h.getId(), h.getType(), h.getCreatedAt(), text, cues, mapTree, vocab);
    }

    /** 删除产物记录与文件（文件仅限任务目录内，防误删外部路径） */
    private void removeArtifact(long taskId, String type, Path dir) {
        TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type));
        if (a == null) {
            return;
        }
        artifactMapper.delete(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type));
        try {
            Path p = Path.of(a.getPath());
            if (p.startsWith(dir)) {
                Files.deleteIfExists(p);
            }
        } catch (Exception e) {
            log.warn("产物文件删除失败（忽略）: taskId={}, type={}", taskId, type, e);
        }
    }

    /** 删除（F9.4）：标记 DELETED → 取消执行 → 异步清理文件与记录 */
    public void delete(LoginUser user, long id) {
        VideoTask task = mustOwned(user, id);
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

    // ================= 进度与状态（供执行器/回调使用） =================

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
        updateProgress(taskId, TaskStatus.DONE, 100, "完成");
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

    // ================= 内部 =================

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
        } catch (Exception e) {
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

    private Map<String, String> artifactMap(long taskId) {
        Map<String, String> map = new HashMap<>();
        for (TaskArtifact a : artifactMapper.selectList(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId))) {
            map.put(a.getType(), a.getPath());
        }
        return map;
    }

    /** 指定产物文件路径（无该产物返回 null）；供学习模块读词汇表等产物文件 */
    public String artifactPathOf(long taskId, String type) {
        TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type));
        return a == null ? null : a.getPath();
    }

    /** 批量下载用：任务全部产物登记（type → 磁盘路径；无登记返回空表） */
    public Map<String, String> artifactsOf(long taskId) {
        return artifactMap(taskId);
    }

    /** 任务归属 + 产物路径（不存在/无产物抛业务异常）；供学习模块读产物 */
    public String ownedArtifactPath(LoginUser user, long taskId, String type) {
        mustOwned(user, taskId);
        String p = artifactPathOf(taskId, type);
        if (p == null) {
            throw new BizException("该内容尚未生成");
        }
        return p;
    }

    /**
     * 字幕编辑回写：整表覆盖 cues.json 并同步重写 subtitle.srt。
     * 总结/导图/词汇基于旧文稿不自动重生成，可在播放器页手动重新生成。
     */
    public void saveCues(LoginUser user, long id, List<Cue> cues) {
        mustOwned(user, id);
        // 与流水线互斥：转写/重新生成进行中直写 cues.json 会与流水线并发写同一文件造成损坏
        PipelineExecutor executor = executorProvider.getIfAvailable();
        VideoTask cur = taskMapper.selectById(id);
        if (cur != null && TaskStatus.isProcessing(cur.getStatus())) {
            throw new BizException("任务正在处理中，请等完成后再编辑字幕");
        }
        if (executor != null && executor.isRunning(id)) {
            throw new BizException("任务正在处理中，请等完成后再编辑字幕");
        }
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
        if (artifactPathOf(id, TaskArtifact.CUES) == null) {
            addArtifact(id, TaskArtifact.CUES, cuesPath.toString());
        }
        if (artifactPathOf(id, TaskArtifact.SRT) == null) {
            addArtifact(id, TaskArtifact.SRT, srtPath.toString());
        }
        // 行集变化（编辑删/增行）时把按 sentIdx 持久化的收藏/笔记重映射到新下标，防止错位
        sentIdxRemapper.remap(user.id(), id, oldCues, cues);
        log.info("字幕已编辑保存: taskId={}, cues={}", id, cues.size());
    }

    /**
     * 总结编辑保存（播放器页「内容总结」编辑）：整篇覆盖 summary.md，
     * 并用与 MindmapStep 同一解析器本地重出导图 map.json（秒级，不走 LLM）→ 思维导图自动同步。
     * 任务尚无总结产物时直接创建（支持用户从零手写总结/笔记）；编辑前的已有总结快照入历史
     * （与重新生成一致，可在「历史版本」回看找回）；导图由总结随时可重解，不单独入历史。
     */
    public SummarySavedVO saveSummary(LoginUser user, long id, String md) {
        VideoTask task = mustOwned(user, id);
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
        String oldSummary = artifactPathOf(id, TaskArtifact.SUMMARY);
        Path dir = storage.taskDir(user.id(), id);
        Path summaryPath;
        if (oldSummary != null) {
            summaryPath = Path.of(oldSummary);
            archiveHistory(id, TaskArtifact.SUMMARY, oldSummary, dir);
        } else {
            // 手写总结：任务尚无总结产物（未跑 LLM 总结），直接创建并登记
            summaryPath = dir.resolve("summary.md");
            addArtifact(id, TaskArtifact.SUMMARY, summaryPath.toString());
        }
        try {
            com.vid2note.common.util.AtomicFiles.writeString(summaryPath, md);
        } catch (IOException e) {
            log.error("总结编辑保存失败: taskId={}", id, e);
            throw new BizException("总结保存失败：" + e.getClass().getSimpleName());
        }
        MindmapParser.Node tree = MindmapParser.parse(md, task.getTitle());
        String existingMap = artifactPathOf(id, TaskArtifact.MAP);
        Path mapPath = existingMap != null ? Path.of(existingMap) : dir.resolve("map.json");
        try {
            com.vid2note.common.util.AtomicFiles.writeString(mapPath, om.writeValueAsString(tree));
        } catch (IOException e) {
            log.error("导图同步失败: taskId={}", id, e);
            throw new BizException("导图同步失败：" + e.getClass().getSimpleName());
        }
        if (existingMap == null) {
            addArtifact(id, TaskArtifact.MAP, mapPath.toString());
        }
        log.info("总结已编辑保存并同步导图: taskId={}, chars={}", id, md.length());
        return new SummarySavedVO(tree);
    }

    // ================= 随手笔记（2026-12-15） =================
    // 播放器总结区「随记」与字幕页「随手笔记」共用同一份 task_artifact(quick-note)；
    // 空内容 = 删除产物与登记（不参与笔记页聚合/下载）。

    public String quickNote(LoginUser user, long id) {
        mustOwned(user, id);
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

    public String saveQuickNote(LoginUser user, long id, String content) {
        mustOwned(user, id);
        String md = content == null ? "" : content;
        if (md.length() > 200_000) {
            throw new BizException("随手笔记内容超出长度上限");
        }
        String old = artifactPathOf(id, TaskArtifact.QUICK_NOTE);
        Path dir = storage.taskDir(user.id(), id);
        Path file = old != null ? Path.of(old) : dir.resolve("quick-note.md");
        try {
            if (md.isBlank()) {
                Files.deleteIfExists(file);
                if (old != null) {
                    artifactMapper.delete(new LambdaQueryWrapper<TaskArtifact>()
                            .eq(TaskArtifact::getTaskId, id)
                            .eq(TaskArtifact::getType, TaskArtifact.QUICK_NOTE));
                }
                return "";
            }
            com.vid2note.common.util.AtomicFiles.writeString(file, md);
            if (old == null) {
                addArtifact(id, TaskArtifact.QUICK_NOTE, file.toString());
            } else {
                // 更新时间=最近编辑时间（笔记页「最近动态」用）
                TaskArtifact a = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                        .eq(TaskArtifact::getTaskId, id)
                        .eq(TaskArtifact::getType, TaskArtifact.QUICK_NOTE));
                if (a != null) {
                    a.setCreatedAt(LocalDateTime.now());
                    artifactMapper.updateById(a);
                }
            }
            return md;
        } catch (IOException e) {
            log.error("随手笔记保存失败: taskId={}", id, e);
            throw new BizException("随手笔记保存失败：" + e.getClass().getSimpleName());
        }
    }

    /** 笔记页聚合用：本地用户所有非空随手笔记（taskId → 最近编辑时间） */
    public java.util.Map<Long, LocalDateTime> quickNoteTimes(long userId) {
        List<VideoTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED));
        if (tasks.isEmpty()) return java.util.Map.of();
        List<Long> ids = tasks.stream().map(VideoTask::getId).toList();
        List<TaskArtifact> arts = artifactMapper.selectList(new LambdaQueryWrapper<TaskArtifact>()
                .in(TaskArtifact::getTaskId, ids)
                .eq(TaskArtifact::getType, TaskArtifact.QUICK_NOTE));
        java.util.Map<Long, LocalDateTime> out = new java.util.HashMap<>();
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

    private List<Cue> readCuesFile(Path p) {
        try {
            if (!Files.exists(p)) {
                return null;
            }
            return om.readValue(p.toFile(), new com.fasterxml.jackson.core.type.TypeReference<List<Cue>>() {
            });
        } catch (Exception e) {
            return null;
        }
    }

    private void applyProbe(VideoTask task, YtDlpClient.ProbeResult probe) {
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
        // #60（2026-12-04）视频信息：作者/作者ID/发布时间/简介——只填 null 字段，避免覆盖已有值
        if (task.getAuthorName() == null && probe.authorName() != null) {
            task.setAuthorName(truncate(probe.authorName(), 200));
        }
        if (task.getAuthorId() == null && probe.authorId() != null) {
            task.setAuthorId(truncate(probe.authorId(), 200));
        }
        if (task.getPublishedAt() == null) {
            java.time.LocalDateTime pub = null;
            if (probe.publishEpoch() != null && probe.publishEpoch() > 0) {
                pub = java.time.LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochSecond(probe.publishEpoch()),
                        java.time.ZoneId.systemDefault());
            } else if (probe.uploadDate() != null && probe.uploadDate().matches("\\d{8}")) {
                try {
                    pub = java.time.LocalDate.parse(probe.uploadDate(),
                            java.time.format.DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay();
                } catch (Exception ignored) {
                }
            }
            if (pub != null) {
                task.setPublishedAt(pub);
            }
        }
        if (task.getDescription() == null && probe.description() != null && !probe.description().isBlank()) {
            task.setDescription(truncate(probe.description().trim(), 2000));
        }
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

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private TaskVO toVO(VideoTask t) {
        // #49/#51（2026-12-04）：工作台封面走稳定签名（1h 网格，不随内存 JWT 过期失效），并给出 hasCover
        String coverFileUrl = null;
        boolean hasCover = false;
        if (t.getFileDir() != null) {
            Path cover = Path.of(t.getFileDir()).resolve("cover.jpg");
            if (Files.isRegularFile(cover)) {
                // 2026-12-06 #69 内存专项：卡片显示宽仅 ~228px，原图常是 1280~5388px 宽，
                // 逐张按原尺寸解码使图文视图滚完净增 76MB。缩略图 cover-s.jpg 就绪时优先给缩略图；
                // 未就绪给原图 + thumb=1（首次访问顺手生成并落盘，失败自动回退原图）。
                Path thumb = cover.resolveSibling(CoverThumbService.THUMB_NAME);
                coverFileUrl = Files.isRegularFile(thumb)
                        ? signedUrlService.url(t.getUserId(), t.getId(), CoverThumbService.THUMB_NAME)
                        : signedUrlService.url(t.getUserId(), t.getId(), "cover.jpg");
                hasCover = true;
            }
        }
        // #51：无本地封面但登记了远程封面 → 后端签名 cover-proxy（1h 网格，浏览器缓存键不随内存 JWT 变化）
        // #69：带 thumb=1，让代理首次访问就把原图落盘并缩放出 cover-s.jpg，之后静态命中
        String coverProxyUrl = null;
        if (coverFileUrl == null && t.getCoverUrl() != null && !t.getCoverUrl().isBlank()) {
            coverProxyUrl = "/api/tasks/" + t.getId() + "/cover-proxy?thumb=1&token="
                    + signedUrlService.sign(t.getUserId(), t.getId(), "cover");
        }
        return new TaskVO(t.getId(), t.getTaskType(), t.getPlatform(), t.getSourceUrl(), t.getTitle(),
                t.getCoverUrl(), t.getDuration() == null ? null : t.getDuration().doubleValue(),
                t.getStatus(), t.getProgress(), t.getStepDetail(), t.getErrorCode(), t.getErrorMsg(),
                t.getRetryCount(), t.getArchived() != null && t.getArchived() == 1, t.getCategoryId(),
                t.getGroupId(), t.getBoardOrder(), t.getTemplateId(), t.getLangLevel(),
                t.getLang(), t.getCommercialOk(),
                t.getAiLevel(), coverFileUrl, coverProxyUrl,
                t.getNotesGroupId(), t.getNotesBoardOrder(), hasCover,
                // 2026-12-08：发布时间下发（前端卡片可选显示「任务创建时间 / 创作者发布时间」）
                t.getPublishedAt(),
                // #16 C 组展示层：难度指标原始 JSON（前端算 词汇/语速/听力 三维星级）
                t.getLevelMetrics(),
                t.getCreatedAt(), t.getUpdatedAt());
    }
}
