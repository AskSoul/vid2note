package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.file.FileStorageService;
import com.vid2note.file.SignedUrlService;
import com.vid2note.history.WatchHistory;
import com.vid2note.history.WatchHistoryMapper;
import com.vid2note.user.User;
import com.vid2note.user.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 平台内容层（C 端策展素材库，2026-11-12）：
 * 访问控制（员工全量 / 买家未过期全量 / 过期仅试看前 N 句）、素材库列表、上架/下架、
 * zip 导入包上架（笔记本加工产物打包上传，不跑管线，支持按期号重传替换）。
 */
@Service
public class PlatformContentService {

    private static final Logger log = LoggerFactory.getLogger(PlatformContentService.class);

    /** 免费试看句数平台默认值（任务可覆写 preview_sentences） */
    public static final int DEFAULT_PREVIEW_SENTENCES = 3;

    private final VideoTaskMapper taskMapper;
    private final TaskArtifactMapper artifactMapper;
    private final FileStorageService storage;
    private final SignedUrlService signedUrlService;
    private final UserMapper userMapper;
    private final ObjectMapper om;
    private final PlatformVideoFetchService videoFetch;
    private final WatchHistoryMapper historyMapper;
    /** 上架事件发布器（双语预生成走事件避免与服务层循环依赖，见 PlatformContentPublishedEvent） */
    private final org.springframework.context.ApplicationEventPublisher events;

    public PlatformContentService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper,
                                  FileStorageService storage, SignedUrlService signedUrlService,
                                  UserMapper userMapper, ObjectMapper om, PlatformVideoFetchService videoFetch,
                                  WatchHistoryMapper historyMapper,
                                  org.springframework.context.ApplicationEventPublisher events) {
        this.taskMapper = taskMapper;
        this.artifactMapper = artifactMapper;
        this.storage = storage;
        this.signedUrlService = signedUrlService;
        this.userMapper = userMapper;
        this.om = om;
        this.videoFetch = videoFetch;
        this.historyMapper = historyMapper;
        this.events = events;
    }

    // ================= 访问控制 =================

    /** 平台已上架内容：任何登录用户可读（过期买家由 note 裁剪为试看范围） */
    public boolean isPlatformPublished(VideoTask t) {
        return t != null && VideoTask.SCOPE_PLATFORM.equals(t.getContentScope())
                && t.getPublished() != null && t.getPublished() == 1
                && !TaskStatus.DELETED.equals(t.getStatus());
    }

    /** 全库可看？员工=true（expires_at=null 即不限时）；买家未过期=true，过期=false（仅试看） */
    public boolean hasFullAccess(LoginUser user) {
        if (user.isStaff()) {
            return true;
        }
        User u = userMapper.selectById(user.id());
        LocalDateTime exp = u == null ? null : u.getExpiresAt();
        return exp == null || exp.isAfter(LocalDateTime.now());
    }

    public int previewLimit(VideoTask t) {
        Integer p = t.getPreviewSentences();
        return p == null || p <= 0 ? DEFAULT_PREVIEW_SENTENCES : p;
    }

    // ================= 素材库 =================

    public record CategoryCount(String name, long count) {
    }

    /** coverUrl=远程平台封面（走 cover-proxy）；coverFileUrl=落盘 cover.jpg（签名文件直链）；
     *  coverProxyUrl=cover-proxy 稳定 token 完整路径（2026-11-13：sign "cover" 1h 网格稳定，<img> 缓存键不失效，
     *  替代前端拼 access_token——JWT 内存态每次刷新都变导致缓存全失效）；
     *  watchPosition/watchedAt=当前登录用户的观看进度（2026-11-16 留存：null=没看过，per-user 无属主问题）；
     *  previewSentences=生效试看句数（任务未设置时取平台默认值，前端「免费试看 N 句」CTA 用） */
    public record LibraryItem(long id, String title, String displayTitle, String coverUrl, String coverFileUrl,
                              String coverProxyUrl, String issueNo, String category, Double duration,
                              /** CEFR 难度等级 A1~C2（docs/07 素材难度分级；null=非英文/未评估） */
                              String langLevel, Double watchPosition, LocalDateTime watchedAt,
                              Integer previewSentences) {
    }

    public record LibraryVO(List<CategoryCount> categories, List<LibraryItem> items, boolean fullAccess) {
    }

    /** 素材库列表（买家落地页）：已上架平台内容 + 分类聚合 + 当前用户全库可看标记 */
    public LibraryVO library(LoginUser user) {
        List<VideoTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getContentScope, VideoTask.SCOPE_PLATFORM)
                .eq(VideoTask::getPublished, 1)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .orderByAsc(VideoTask::getIssueNo)
                .orderByAsc(VideoTask::getId));
        Map<String, Long> counts = new LinkedHashMap<>();
        // 当前用户的观看进度（一条 in 批量查，勿循环；key=taskId）
        List<Long> taskIds = tasks.stream().map(VideoTask::getId).toList();
        Map<Long, WatchHistory> watched = taskIds.isEmpty() ? Map.of()
                : historyMapper.selectList(new LambdaQueryWrapper<WatchHistory>()
                        .eq(WatchHistory::getUserId, user.id())
                        .in(WatchHistory::getTaskId, taskIds)).stream()
                        .collect(java.util.stream.Collectors.toMap(WatchHistory::getTaskId, h -> h));
        List<LibraryItem> items = new ArrayList<>(tasks.size());
        for (VideoTask t : tasks) {
            counts.merge(t.getContentCategory() == null || t.getContentCategory().isBlank()
                    ? "未分类" : t.getContentCategory(), 1L, Long::sum);
            String coverFileUrl = null;
            Path cover = storage.taskDir(t.getUserId(), t.getId()).resolve("cover.jpg");
            if (Files.exists(cover)) {
                // 2026-12-06 #69：卡片一律用缩略图（素材库同样是 228px 级卡片，原图解码纯浪费）；
                // 缩略图未就绪时给原图 + thumb=1，首次访问顺手生成
                boolean hasThumb = Files.isRegularFile(cover.resolveSibling(CoverThumbService.THUMB_NAME));
                coverFileUrl = hasThumb
                        ? signedUrlService.url(user.id(), t.getId(), CoverThumbService.THUMB_NAME)
                        : signedUrlService.url(user.id(), t.getId(), "cover.jpg");
            }
            // 稳定 token 封面代理路径（远程封面兜底通道）：token 1h 网格稳定，浏览器跨页面命中缓存
            // #69：thumb=1 让代理首次访问即落盘原图并缩放出 cover-s.jpg
            String coverProxyUrl = t.getCoverUrl() == null || t.getCoverUrl().isBlank() ? null
                    : "/api/tasks/" + t.getId() + "/cover-proxy?thumb=1&token="
                        + signedUrlService.sign(user.id(), t.getId(), "cover");
            WatchHistory h = watched.get(t.getId());
            items.add(new LibraryItem(t.getId(), t.getTitle(), t.getDisplayTitle(), t.getCoverUrl(), coverFileUrl,
                    coverProxyUrl, t.getIssueNo(), t.getContentCategory(),
                    t.getDuration() == null ? null : t.getDuration().doubleValue(), t.getLangLevel(),
                    h == null ? null : h.getPositionSeconds(), h == null ? null : h.getWatchedAt(),
                    previewLimit(t)));
        }
        List<CategoryCount> categories = counts.entrySet().stream()
                .map(e -> new CategoryCount(e.getKey(), e.getValue())).toList();
        return new LibraryVO(categories, items, hasFullAccess(user));
    }

    // ================= 上架 / 下架 =================

    /** 上架员工自己的任务（期号/展示名/主题分类/试看句数/封面可选） */
    public VideoTask publish(LoginUser operator, long taskId, String issueNo, String category,
                             Integer previewSentences, String coverUrl, String displayName) {
        VideoTask t = mustOwnedTask(operator, taskId);
        if (!TaskStatus.DONE.equals(t.getStatus())) {
            throw new BizException("仅已完成任务可上架");
        }
        t.setContentScope(VideoTask.SCOPE_PLATFORM);
        t.setIssueNo(blankToNull(issueNo));
        t.setDisplayTitle(blankToNull(displayName));
        t.setContentCategory(blankToNull(category));
        if (previewSentences != null && previewSentences > 0) {
            t.setPreviewSentences(previewSentences);
        }
        if (coverUrl != null && !coverUrl.isBlank()) {
            t.setCoverUrl(coverUrl.trim());
        }
        t.setPublished(1);
        t.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(t);
        // 原画视频本地化改手动（2026-11-14）：上架不再自动入队下载，已上架清单按需「下载」（downloadLocal）
        log.info("素材上架: operator={}, taskId={}, issueNo={}, category={}",
                operator.id(), taskId, issueNo, category);
        // 双语译文预生成（2026-11-16 用户产品口径：上架内容双语在服务端做好，买家只读缓存不耗 AI）
        events.publishEvent(new PlatformContentPublishedEvent(t.getId()));
        return t;
    }

    /** 手动下载结果：local=原画已在本地（非链接任务恒 true）；queued=本次是否入队（false 且未 local=已在队列中） */
    public record LocalStatus(boolean local, boolean queued) {
    }

    /** 已上架清单「下载」（2026-11-14）：上架不再自动下载，管理员按需把原画视频/封面补到本地
     *  （复用 PlatformVideoFetchService 串行队列，缺什么补什么、幂等）；非链接任务无事可做直接返回 local */
    public LocalStatus downloadLocal(LoginUser operator, long taskId) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || !Integer.valueOf(1).equals(t.getPublished())) {
            throw new BizException("任务不在已上架清单");
        }
        boolean link = t.getTaskType() != null && t.getTaskType() == VideoTask.TYPE_LINK;
        boolean queued = link && videoFetch.enqueueIfMissing(t);
        if (queued) {
            log.info("已上架素材手动下载入队: operator={}, taskId={}, issueNo={}", operator.id(), taskId, t.getIssueNo());
        }
        return new LocalStatus(!link || videoFetch.hasVideoArtifact(taskId), queued);
    }

    /** 清单「本地」点击删除本地视频（2026-11-14）：仅链接任务有本地原画可删（上传/导入任务本就本地播放）；
     *  下载队列中禁止删（防删后 worker 回写产物）。cover.jpg 封面保留。删除后播放回退代理流，可再「下载」补回 */
    public void removeLocal(LoginUser operator, long taskId) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || !Integer.valueOf(1).equals(t.getPublished())) {
            throw new BizException("任务不在已上架清单");
        }
        if (t.getTaskType() == null || t.getTaskType() != VideoTask.TYPE_LINK) {
            throw new BizException("上传/导入任务本就本地播放，无本地原画可删");
        }
        if (videoFetch.isQueued(taskId)) {
            throw new BizException("该素材正在下载中，请稍后再试");
        }
        if (!videoFetch.hasVideoArtifact(taskId)) {
            throw new BizException("该素材没有本地视频");
        }
        videoFetch.removeVideoArtifact(taskId);
        log.info("已上架素材删除本地原画: operator={}, taskId={}, issueNo={}", operator.id(), taskId, t.getIssueNo());
    }

    /**
     * 批量上架（2026-11-13）：循环复用单条 publish 校验，顺序即期号顺序（items 已按编排顺序给出）。
     * 一条汇总审计日志；任一条失败即整体抛出（前面已写入的保持已上架——逐条独立提交语义）。
     */
    public List<VideoTask> publishBatch(LoginUser operator, List<PublishItem> items) {
        List<VideoTask> out = new ArrayList<>(items.size());
        for (PublishItem it : items) {
            if (it.taskId() == null) {
                throw new BizException("items 中 taskId 不能为空");
            }
            // 分类 null=保持原值（批量弹窗留空时不清空既有分类；publish 对 null 会置空，故先取现值回填）
            String category = it.category();
            if (category == null) {
                VideoTask cur = taskMapper.selectById(it.taskId());
                category = cur == null ? null : cur.getContentCategory();
            }
            out.add(publish(operator, it.taskId(), it.issueNo(), category, it.previewSentences(), null,
                    it.displayName()));
        }
        log.info("素材批量上架: operator={}, count={}, issueNos={}",
                operator.id(), out.size(), items.stream().map(i -> i.issueNo()).toList());
        return out;
    }

    /** 批量上架条目（taskId + 展示名 + 编号后期号 + 整批共用分类/试看句数，2026-11-13 补后两字段） */
    public record PublishItem(Long taskId, String displayName, String issueNo,
                              String category, Integer previewSentences) {
    }

    public void unpublish(LoginUser operator, long taskId) {
        VideoTask t = mustOwnedTask(operator, taskId);
        t.setPublished(0);
        t.setUpdatedAt(LocalDateTime.now());
        taskMapper.updateById(t);
        log.info("素材下架: operator={}, taskId={}", operator.id(), taskId);
    }

    // ================= 管理端批量整理（2026-11-13 已上架清单规模化） =================

    /**
     * 批量更新已上架内容元数据：字段非 null 才写（字符串传 "" = 清空）；previewSentences > 0 才写。
     * 守卫=平台已上架内容（ADMIN 端点内调用），不校验属主——管理后台可整理全部已上架内容。
     * 返回实际更新的任务数（不存在/非平台内容的 id 跳过）。
     */
    public int batchUpdate(List<Long> taskIds, String issueNo, String displayName, String category,
                           Integer previewSentences, String coverUrl) {
        if (taskIds == null || taskIds.isEmpty()) {
            throw new BizException("taskIds 不能为空");
        }
        int n = 0;
        for (Long id : taskIds) {
            if (id == null) {
                continue;
            }
            VideoTask t = taskMapper.selectById(id);
            if (t == null || !isPlatformPublished(t)) {
                continue; // 只整理已上架平台内容
            }
            if (issueNo != null) {
                t.setIssueNo(blankToNull(issueNo));
            }
            if (displayName != null) {
                t.setDisplayTitle(blankToNull(displayName));
            }
            if (category != null) {
                t.setContentCategory(blankToNull(category));
            }
            if (previewSentences != null && previewSentences > 0) {
                t.setPreviewSentences(previewSentences);
            }
            if (coverUrl != null) {
                t.setCoverUrl(blankToNull(coverUrl));
            }
            t.setUpdatedAt(LocalDateTime.now());
            taskMapper.updateById(t);
            n++;
        }
        log.info("素材批量整理: count={}, fields(issue={}, display={}, category={}, preview={}, cover={})",
                n, issueNo, displayName, category, previewSentences, coverUrl);
        return n;
    }

    /**
     * 补齐双语译文（2026-11-16）：对指定任务（null/空=全部已上架）重新发布上架事件，由
     * PlatformI18nListener 串行队列幂等预生成（已有译文/翻译中自动跳过）。返回入队任务数。
     * 用途=存量素材一次性补齐 + 上次预生成失败（LLM 额度/供应商未配）后重试。
     */
    public int prepareI18n(List<Long> taskIds) {
        List<VideoTask> targets;
        if (taskIds == null || taskIds.isEmpty()) {
            targets = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                    .eq(VideoTask::getContentScope, VideoTask.SCOPE_PLATFORM)
                    .eq(VideoTask::getPublished, 1)
                    .ne(VideoTask::getStatus, TaskStatus.DELETED));
        } else {
            targets = taskIds.stream().map(taskMapper::selectById)
                    .filter(t -> t != null && isPlatformPublished(t)).toList();
        }
        for (VideoTask t : targets) {
            events.publishEvent(new PlatformContentPublishedEvent(t.getId()));
        }
        log.info("平台素材双语补齐入队: count={}, ids={}", targets.size(),
                targets.stream().map(VideoTask::getId).toList());
        return targets.size();
    }

    /** 批量下架已上架内容（ADMIN 管理语义，不校验属主）；返回实际下架数 */
    public int batchUnpublish(List<Long> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            throw new BizException("taskIds 不能为空");
        }
        int n = 0;
        for (Long id : taskIds) {
            if (id == null) {
                continue;
            }
            VideoTask t = taskMapper.selectById(id);
            if (t == null || !isPlatformPublished(t)) {
                continue;
            }
            t.setPublished(0);
            t.setUpdatedAt(LocalDateTime.now());
            taskMapper.updateById(t);
            n++;
        }
        log.info("素材批量下架: count={}", n);
        return n;
    }

    private VideoTask mustOwnedTask(LoginUser operator, long taskId) {
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || TaskStatus.DELETED.equals(t.getStatus())) {
            throw BizException.notFound("任务不存在");
        }
        if (!t.getUserId().equals(operator.id())) {
            throw BizException.forbidden("仅可操作自己的任务");
        }
        return t;
    }

    // ================= zip 导入包上架 =================

    /** 导入包元数据（zip 内 meta.json）：cover 为可选外部封面 URL；封面也可直接放 cover.jpg */
    public record ImportMeta(String title, String issueNo, String category,
                             Integer previewSentences, Double durationSec, String cover) {
    }

    /**
     * 导入包结构：meta.json（必需）+ source.mp4（视频，扩展名可 mp4/mkv/webm）+
     * cues.json / summary.md / map.json / vocab.json / subtitle.srt / cues-i18n.json / cover.jpg（可选产物）。
     * 同期号重传 = 覆盖产物与元数据（替换重传）；不跑管线，任务直接 DONE。
     */
    public VideoTask importZip(LoginUser operator, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException("请选择素材导入包 zip");
        }
        // MultipartFile 输入流只能消费一次：先落临时文件，用 ZipFile（随机访问）两段式读 meta + 解包
        Path tmpDir = storage.ensureTmpDir("import-" + System.currentTimeMillis());
        Path tmpZip = tmpDir.resolve("bundle.zip");
        boolean isNew = false;
        VideoTask t = null;
        try {
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, tmpZip, StandardCopyOption.REPLACE_EXISTING);
            }
            ImportMeta meta = readMeta(tmpZip);
            if (meta == null || meta.title() == null || meta.title().isBlank()) {
                throw new BizException("导入包缺少 meta.json 或 title 字段");
            }
            // 同期号复用既有平台任务（重传替换），否则新建
            if (meta.issueNo() != null && !meta.issueNo().isBlank()) {
                t = taskMapper.selectOne(new LambdaQueryWrapper<VideoTask>()
                        .eq(VideoTask::getContentScope, VideoTask.SCOPE_PLATFORM)
                        .eq(VideoTask::getIssueNo, meta.issueNo().trim())
                        .last("LIMIT 1"));
            }
            isNew = t == null;
            if (isNew) {
                t = new VideoTask();
                t.setUserId(operator.id());
                t.setTaskType(VideoTask.TYPE_UPLOAD);
                t.setPlatform("local");
                t.setContentScope(VideoTask.SCOPE_PLATFORM);
                t.setCreatedAt(LocalDateTime.now());
            }
            t.setTitle(meta.title().trim());
            t.setIssueNo(blankToNull(meta.issueNo()));
            t.setContentCategory(blankToNull(meta.category()));
            if (meta.previewSentences() != null && meta.previewSentences() > 0) {
                t.setPreviewSentences(meta.previewSentences());
            }
            if (meta.durationSec() != null && meta.durationSec() > 0) {
                t.setDuration(java.math.BigDecimal.valueOf(meta.durationSec()));
            }
            if (meta.cover() != null && !meta.cover().isBlank()) {
                t.setCoverUrl(meta.cover().trim());
            }
            t.setStatus(TaskStatus.DONE);
            t.setProgress(100);
            t.setPublished(1);
            t.setUpdatedAt(LocalDateTime.now());
            if (isNew) {
                taskMapper.insert(t);
                t.setFileDir(storage.taskDir(operator.id(), t.getId()).toString());
                taskMapper.updateById(t);
            }
            Path dir = storage.ensureTaskDir(operator.id(), t.getId());
            try {
                extractAll(tmpZip, dir);
            } catch (IOException e) {
                throw new BizException("导入包解压失败：" + e.getMessage());
            }
            String sourceName = findSourceFile(dir);
            if (sourceName == null) {
                throw new BizException("导入包缺少视频文件（source.mp4）");
            }
            // 产物登记（存在才登记；重传覆盖路径不变）
            upsertArtifact(t.getId(), TaskArtifact.SOURCE, dir.resolve(sourceName).toString());
            upsertIfPresent(t.getId(), TaskArtifact.CUES, dir.resolve("cues.json"));
            upsertIfPresent(t.getId(), TaskArtifact.SRT, dir.resolve("subtitle.srt"));
            upsertIfPresent(t.getId(), TaskArtifact.SUMMARY, dir.resolve("summary.md"));
            upsertIfPresent(t.getId(), TaskArtifact.MAP, dir.resolve("map.json"));
        upsertIfPresent(t.getId(), TaskArtifact.VOCAB, dir.resolve("vocab.json"));
        upsertIfPresent(t.getId(), "cues-i18n", dir.resolve("cues-i18n.json"));
        upsertIfPresent(t.getId(), TaskArtifact.IPA, dir.resolve("ipa.json"));
        upsertIfPresent(t.getId(), TaskArtifact.CHUNKS, dir.resolve("chunks.json"));
            log.info("素材导入上架: operator={}, taskId={}, issueNo={}, files={}",
                    operator.id(), t.getId(), meta.issueNo(), sourceName);
            // 导入包可能自带 cues-i18n.json（有则幂等跳过），缺则异步补齐
            events.publishEvent(new PlatformContentPublishedEvent(t.getId()));
            return t;
        } catch (IOException e) {
            if (isNew && t != null) {
                storage.deleteRecursively(storage.taskDir(operator.id(), t.getId()));
                taskMapper.deleteById(t.getId());
            }
            throw new BizException("导入包读取失败：" + e.getMessage());
        } catch (RuntimeException e) {
            if (isNew && t != null) {
                storage.deleteRecursively(storage.taskDir(operator.id(), t.getId()));
                taskMapper.deleteById(t.getId());
            }
            throw e;
        } finally {
            storage.deleteRecursively(tmpDir);
        }
    }

    /** 解包全部条目到任务目录（meta.json 除外；zip-slip 防护=只接受纯文件名） */
    private void extractAll(Path zip, Path dir) throws IOException {
        try (ZipFile zf = openZip(zip)) {
            java.util.Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (e.isDirectory() || "meta.json".equals(name)) {
                    continue;
                }
                if (name.contains("/") || name.contains("\\") || name.contains("..")) {
                    continue;
                }
                try (InputStream in = zf.getInputStream(e)) {
                    Files.copy(in, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private ImportMeta readMeta(Path zip) {
        try (ZipFile zf = openZip(zip)) {
            ZipEntry e = zf.getEntry("meta.json");
            if (e == null) {
                return null;
            }
            try (InputStream in = zf.getInputStream(e)) {
                return om.readValue(in, ImportMeta.class);
            }
        } catch (IOException ex) {
            throw new BizException("导入包读取失败：" + ex.getMessage());
        }
    }

    private static ZipFile openZip(Path zip) throws IOException {
        return new ZipFile(zip.toFile(), StandardCharsets.UTF_8);
    }

    /** 任务目录里的视频文件（source.mp4 等，导入包约定 source.* 命名） */
    private static String findSourceFile(Path dir) throws IOException {
        try (var list = Files.list(dir)) {
            return list.map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith("source."))
                    .findFirst().orElse(null);
        }
    }

    private void upsertArtifact(long taskId, String type, String path) {
        TaskArtifact existing = artifactMapper.selectOne(new LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId).eq(TaskArtifact::getType, type));
        if (existing != null) {
            existing.setPath(path);
            artifactMapper.updateById(existing);
        } else {
            TaskArtifact a = new TaskArtifact();
            a.setTaskId(taskId);
            a.setType(type);
            a.setPath(path);
            artifactMapper.insert(a);
        }
    }

    private void upsertIfPresent(long taskId, String type, Path file) {
        if (Files.exists(file)) {
            upsertArtifact(taskId, type, file.toString());
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
