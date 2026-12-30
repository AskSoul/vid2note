package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.config.AppProperties;
import com.vid2note.file.FileStorageService;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.DouyinClient;
import com.vid2note.pipeline.WechatFinderClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.dto.TaskVO;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/** 任务创建（链接/上传/网盘/本地引用，2026-12-25 T6 从 TaskService 拆出；行为不变）。 */
@Service
public class TaskCreationService {

    private static final Logger log = LoggerFactory.getLogger(TaskCreationService.class);

    private final VideoTaskMapper taskMapper;
    private final FileStorageService storage;
    private final SummaryTemplateService templateService;
    private final SettingsService settingsService;
    private final YtDlpClient ytDlpClient;
    private final DouyinClient douyinClient;
    private final BilibiliClient bilibiliClient;
    private final WechatFinderClient wechatFinderClient;
    private final AppProperties props;
    private final TaskBoardSupport boardSupport;
    private final TaskVoAssembler voMapper;
    private final TaskStatusService statusService;
    private final TaskMetadataService metadataService;

    public TaskCreationService(VideoTaskMapper taskMapper, FileStorageService storage,
                               SummaryTemplateService templateService, SettingsService settingsService,
                               YtDlpClient ytDlpClient, DouyinClient douyinClient, BilibiliClient bilibiliClient,
                               WechatFinderClient wechatFinderClient,
                               AppProperties props, TaskBoardSupport boardSupport, TaskVoAssembler voMapper,
                               TaskStatusService statusService, TaskMetadataService metadataService) {
        this.taskMapper = taskMapper;
        this.storage = storage;
        this.templateService = templateService;
        this.settingsService = settingsService;
        this.ytDlpClient = ytDlpClient;
        this.douyinClient = douyinClient;
        this.bilibiliClient = bilibiliClient;
        this.wechatFinderClient = wechatFinderClient;
        this.props = props;
        this.boardSupport = boardSupport;
        this.voMapper = voMapper;
        this.statusService = statusService;
        this.metadataService = metadataService;
    }

    private record LinkTarget(String url, String platform) {
    }

    private record LinkCreateSpec(Long templateId, Long groupId, String subLang, Boolean skipSummary,
                                  String taskOrigin) {
    }

    public TaskVO createLinkTask(LoginUser user, String rawUrl, Long templateId, Long groupId) {
        return createLinkTask(user, rawUrl, templateId, groupId, null);
    }

    public TaskVO createLinkTask(LoginUser user, String rawUrl, Long templateId, Long groupId, String subLang) {
        return createLinkTask(user, rawUrl, templateId, groupId, subLang, null);
    }

    /** #93（2026-12-20）：单任务级「不要总结」（skipSummary=true 跳过总结/导图，保留文稿/词汇） */
    public TaskVO createLinkTask(LoginUser user, String rawUrl, Long templateId, Long groupId, String subLang,
                                 Boolean skipSummary) {
        return createLinkTaskInternal(user, rawUrl,
                new LinkCreateSpec(templateId, groupId, subLang, skipSummary, VideoTask.ORIGIN_MANUAL));
    }

    /** 订阅来源任务创建（2026-12-26）：origin=channel/collection */
    public TaskVO createFollowLinkTask(LoginUser user, String rawUrl, Long templateId, String taskOrigin) {
        return createLinkTaskInternal(user, rawUrl,
                new LinkCreateSpec(templateId, null, null, null, taskOrigin));
    }

    private TaskVO createLinkTaskInternal(LoginUser user, String rawUrl, LinkCreateSpec spec) {
        LinkTarget target = resolveLinkTarget(user, rawUrl);
        VideoTask task = createLinkTaskRow(user, target, spec);
        prefetchLinkMetadata(user, task, target);
        // 不直接提交：PENDING 入队，由调度器按「每用户并发上限」领取（超出排队等待）
        return voMapper.toVO(task);
    }

    private static String normalizeOrigin(String origin) {
        if (VideoTask.ORIGIN_CHANNEL.equals(origin) || VideoTask.ORIGIN_COLLECTION.equals(origin)) {
            return origin;
        }
        return VideoTask.ORIGIN_MANUAL;
    }

    private LinkTarget resolveLinkTarget(LoginUser user, String rawUrl) {
        String url = Platforms.extractUrl(rawUrl);
        if (url == null) {
            throw new BizException("未在输入中找到有效链接，请粘贴视频链接或包含链接的分享文本");
        }
        String platform = resolvePlatform(url);
        if (Platforms.WECHAT_FINDER.equals(platform)) {
            throw new BizException(wechatFinderClient.describe(url)
                    + "微信视频号暂不支持纯链接生成：视频流只下发给微信客户端，无法在线解析。"
                    + "可先用开源工具下载原视频：推荐 res-downloader（本地代理抓流）或 wx_channels_download（微信 PC 端注入式下载，可选清晰度），"
                    + "下载完成通过「上传视频」或「本地媒体库」创建任务——转写/总结/词汇等后续功能全量可用");
        }
        if (Platforms.BILIBILI.equals(platform) && BilibiliClient.isCheeseSeason(url)) {
            throw new BizException(BilibiliClient.CHEESE_SEASON_MSG);
        }
        if (Platforms.GENERIC.equals(platform)) {
            ensureGenericProbe(url);
        }
        return new LinkTarget(url, platform);
    }

    private String resolvePlatform(String url) {
        String platform = Platforms.detect(url);
        if (platform != null) {
            return platform;
        }
        // 双层支持模型（2026-11-09）：未识别域名先拦 DRM，其余 generic 试探
        if (Platforms.isDrmBlocked(url)) {
            throw new BizException("该站点（爱奇艺/腾讯视频/优酷/芒果TV）视频流有 DRM 加密或仅向自家客户端下发，"
                    + "无法在线解析。可把视频保存到本地后用「上传视频」创建任务，"
                    + "或用 res-downloader 等抓流工具配合「本地媒体库」");
        }
        return Platforms.GENERIC;
    }

    private void ensureGenericProbe(String url) {
        // 通用兜底试探：有超时上限（元数据探测 30s）避免任务卡死；成功即建任务，失败给友好报错
        try {
            YtDlpClient.ProbeResult genericProbe = ytDlpClient.probe(url, null, null, null);
            log.info("通用兜底试探成功: url={}, extractor={}, title={}",
                    url, genericProbe.extractor(), genericProbe.title());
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
    }

    private VideoTask createLinkTaskRow(LoginUser user, LinkTarget target, LinkCreateSpec spec) {
        VideoTask task = new VideoTask();
        task.setUserId(user.id());
        task.setTaskType(VideoTask.TYPE_LINK);
        task.setPlatform(target.platform());
        task.setSourceUrl(target.url());
        task.setTaskOrigin(normalizeOrigin(spec.taskOrigin()));
        task.setSubLang(spec.subLang() != null && !spec.subLang().isBlank()
                ? spec.subLang().trim().toLowerCase() : null);
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setRetryCount(0);
        task.setTemplateId(templateService.resolveTemplateId(user, spec.templateId()));
        if (Boolean.TRUE.equals(spec.skipSummary())) {
            task.setSkipSummary(1);
        }
        boardSupport.applyCreateGroup(user, task, spec.groupId());
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(task);
        task.setFileDir(storage.ensureTaskDir(user.id(), task.getId()).toString());
        taskMapper.updateById(task);
        return task;
    }

    /** 同步预解析（能取到则返回标题/封面；失败不阻断，下载阶段再取）。 */
    private void prefetchLinkMetadata(LoginUser user, VideoTask task, LinkTarget target) {
        try {
            YtDlpClient.CookieSpec probeCookie = creationCookieFor(
                    user, target.platform(), Path.of(task.getFileDir()));
            YtDlpClient.ProbeResult probe = probeLink(user, target, probeCookie);
            if (probe != null) {
                TaskProbeFields.apply(task, probe);
                taskMapper.updateById(task);
            }
        } catch (Exception e) {
            log.info("预解析未成功（不影响任务创建）: platform={}, reason={}", target.platform(), e.getMessage());
        }
    }

    private YtDlpClient.ProbeResult probeLink(LoginUser user, LinkTarget target,
                                              YtDlpClient.CookieSpec probeCookie) {
        String platform = target.platform();
        if (Platforms.DOUYIN.equals(platform)) {
            return douyinClient.probe(target.url());
        }
        if (Platforms.BILIBILI.equals(platform)) {
            return bilibiliProbe(user, target.url(), probeCookie);
        }
        return ytDlpClient.probe(target.url(), probeCookie, null,
                Platforms.needsProxy(platform) ? props.getYtdlpProxy() : null);
    }

    /** 创建预解析用的 Cookie：需登录态的精选平台带各自 Cookie，其余 null */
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

    /** B 站预解析：原生 view 接口优先（透传用户 Cookie），失败回退 yt-dlp */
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
        task.setTaskOrigin(VideoTask.ORIGIN_MANUAL);
        task.setTitle(title);
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setRetryCount(0);
        task.setStepDetail("排队等待生成");
        task.setTemplateId(templateService.resolveTemplateId(user, templateId));
        boardSupport.applyCreateGroup(user, task, groupId);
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
        } catch (Exception e) {
            throw new IllegalStateException("归档上传文件失败", e);
        }
        statusService.addArtifact(task.getId(), TaskArtifact.SOURCE, dest.toString());
        metadataService.scheduleLocalCover(task.getId());
        return voMapper.toVO(task);
    }

    /** #87 M2：从百度网盘文件创建「生成笔记」任务（PENDING 入队，DownloadStep 拉取 source） */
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

        List<VideoTask> existing = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .eq(VideoTask::getPlatform, Platforms.NETDISK)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .orderByDesc(VideoTask::getId));
        for (VideoTask e : existing) {
            if (!p.equals(com.vid2note.drive.BaiduPanClient.pathOfUrl(e.getSourceUrl()))) continue;
            if (TaskStatus.FAILED.equals(e.getStatus())) {
                resetFailedNetdiskTask(e, user, templateId);
            }
            return voMapper.toVO(e);
        }

        VideoTask task = new VideoTask();
        task.setUserId(user.id());
        task.setTaskType(VideoTask.TYPE_NETDISK);
        task.setPlatform(Platforms.NETDISK);
        task.setTaskOrigin(VideoTask.ORIGIN_MANUAL);
        task.setSourceUrl(web);
        task.setTitle(t);
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setRetryCount(0);
        task.setStepDetail("排队等待生成");
        task.setTemplateId(templateService.resolveTemplateId(user, templateId));
        boardSupport.applyCreateGroup(user, task, null);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(task);
        task.setFileDir(storage.ensureTaskDir(user.id(), task.getId()).toString());
        taskMapper.updateById(task);
        return voMapper.toVO(task);
    }

    private void resetFailedNetdiskTask(VideoTask e, LoginUser user, Long templateId) {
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

    /** 本地媒体库引用任务：不复制文件，source 产物直接登记挂载目录内的原文件 */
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
        task.setTaskOrigin(VideoTask.ORIGIN_MANUAL);
        task.setTitle(truncate(title, 500));
        task.setStatus(TaskStatus.PENDING);
        task.setProgress(0);
        task.setRetryCount(0);
        task.setStepDetail("排队等待生成");
        task.setTemplateId(templateService.resolveTemplateId(user, templateId));
        boardSupport.applyCreateGroup(user, task, groupId);
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(task);

        task.setFileDir(storage.ensureTaskDir(user.id(), task.getId()).toString());
        taskMapper.updateById(task);

        statusService.addArtifact(task.getId(), TaskArtifact.SOURCE, containerFile.toString());
        metadataService.scheduleLocalCover(task.getId());
        return voMapper.toVO(task);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
