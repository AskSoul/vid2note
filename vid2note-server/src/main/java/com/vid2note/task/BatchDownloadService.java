package com.vid2note.task;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.SrtUtil;
import com.vid2note.file.FileStorageService;
import com.vid2note.stream.VideoMuxService;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 批量下载（工作台多选）：把多个任务的产物打包成一个 zip 流式下发（浏览器落盘，服务端零临时文件）。
 * 两种文件夹组织（layout 参数），分组路径均相对工作台当前浏览层级（rootGroup 参数=当前打开的分组 id，缺省/0=顶层视角）：
 * video（默认）=分组内任务位于「分组/子分组/任务标题/」路径下（父链自任务分组向上拼到当前层级为止，
 * 不含当前层级分组本身及其祖先），当前层级内不在分组里的任务直接位于 zip 根级，产物在任务文件夹内；
 * kind=按文件类型分顶层文件夹（文稿/文章/字幕/总结/随记/音频/视频/导图/字幕PDF），
 * 组内任务按「分组/子分组」（同样相对当前层级）归位、文件名=任务标题。
 * 产物命名：文稿.txt / 字幕.srt / 总结.md / 随记.md / 音频.* / 视频.mp4 / 导图.png / 字幕PDF.pdf；
 * 格式可选（下载设置，缺省=上述原生格式）：视频容器 mp4/mkv/ts（仅链接任务合流）、音频 mp3（转写音轨转码）、
 * 文稿/文章/字幕/总结 docx（前端生成暂存，后端零渲染依赖）。
 * - 字幕/音频/视频产物直接从磁盘登记路径（或合流管道）写入；视频清晰度 videoQ、容器 videoFmt、音频 audioFmt、
 *   文档 docFmt 参数控制（视频容器仅链接任务生效，上传任务保持源文件原样）；
 * - 文稿/文章/总结 Markdown/导图/字幕 PDF/双语字幕 SRT 后端无句级重组或排版渲染引擎，由前端按「下载设置」
 *   离屏生成后经 stageArtifacts 暂存到 /data/tmp/batch-stage/{userId}/（1h 过期，与 tmp 24h 定时清理兜底），
 *   打包时按 taskId 取用（SRT 未暂存时回退磁盘主字幕原样；docx 未暂存时回退原生格式）；
 * - 缺失产物逐项跳过；byVideo 任务所选产物全缺写任务内 _说明.txt，byKind 失败/全缺任务写根级 _说明.txt 清单。
 */
@Service
public class BatchDownloadService {

    private static final Logger log = LoggerFactory.getLogger(BatchDownloadService.class);

    /** 单次打包任务数上限（2026-11-08 用户要求 200→500，ZIP 流式打包不占内存，仅时长随任务数增长） */
    private static final int MAX_TASKS = 500;
    /** 前端生成产物暂存有效期 */
    private static final long STAGE_TTL_MS = 60 * 60_000L;
    /** 单份暂存产物大小上限 */
    private static final int MAX_STAGE_BYTES = 30 * 1024 * 1024;

    private final VideoTaskMapper taskMapper;
    private final TaskGroupMapper taskGroupMapper;
    private final TaskService taskService;
    private final FileStorageService storage;
    private final VideoMuxService muxService;
    private final com.vid2note.pipeline.FfmpegClient ffmpegClient;

    public BatchDownloadService(VideoTaskMapper taskMapper, TaskGroupMapper taskGroupMapper, TaskService taskService,
                                FileStorageService storage, VideoMuxService muxService,
                                com.vid2note.pipeline.FfmpegClient ffmpegClient) {
        this.taskMapper = taskMapper;
        this.taskGroupMapper = taskGroupMapper;
        this.taskService = taskService;
        this.storage = storage;
        this.muxService = muxService;
        this.ffmpegClient = ffmpegClient;
    }

    /** 下载格式三参数（归一后）：视频容器 mp4/mkv/ts、音频 source/m4a/mp3/wav（#63 四选项）、文档 txt/docx */
    public record FmtSpec(String videoFmt, String audioFmt, String docFmt) {
        public static FmtSpec of(String videoFmt, String audioFmt, String docFmt) {
            String audio = audioFmt == null ? "" : audioFmt.trim().toLowerCase();
            // #63 四选项：source/m4a/mp3/wav；缺省与非法值都回落 source（源流直出保真）。
            // 注意：这里的 m4a 是**新语义**（真转 AAC），旧语义迁移在前端 dlPrefs 完成，后端不识别旧值。
            if (!audio.equals("mp3") && !audio.equals("wav") && !audio.equals("m4a") && !audio.equals("source")) {
                audio = "source";
            }
            return new FmtSpec(VideoMuxService.normalizeVideoFmt(videoFmt), audio,
                    "docx".equalsIgnoreCase(docFmt) ? "docx" : "txt");
        }
    }

    // ================= 前端生成内容暂存（文稿/文章/笔记 Markdown/导图/字幕 PDF：后端无渲染引擎，前端生成后暂存打包取用） =================

    public record StageReq(List<StageItem> items) {
    }

    /** kind：map=导图 PNG / mapSvg=导图 SVG / article=文章 TXT / txt=文稿 TXT / md=笔记 Markdown /
     *  pdf=字幕 PDF / srt=双语字幕 SRT；data=纯 base64；fmt=可空，docx=文档类转 Word 暂存（txt/article/md/srt 通用） */
    public record StageItem(long taskId, String kind, String data, String fmt) {
    }

    /** 暂存 kind → 文件名后缀 */
    private static final java.util.Map<String, String> STAGE_SUFFIX =
            java.util.Map.of("map", "png", "mapSvg", "svg", "article", "article.txt",
                    "txt", "txt", "md", "md", "pdf", "pdf", "srt", "srt");

    /** fmt=docx 时文档类的暂存后缀（按 kind 区分——同一任务可同时勾文稿/笔记/字幕，共用一个后缀会互相覆盖） */
    private static final java.util.Map<String, String> STAGE_DOCX_SUFFIX =
            java.util.Map.of("txt", "txt.docx", "article", "article.docx",
                    "md", "md.docx", "srt", "srt.docx");

    /** fmt=docx 暂存后缀：文档类四 kind 各自独立；非文档类/无 fmt 返回 null（该条拒绝） */
    private static String stageSuffixFor(StageItem it) {
        if (it.kind() == null) {
            return null;
        }
        if ("docx".equals(it.fmt())) {
            return STAGE_DOCX_SUFFIX.get(it.kind());
        }
        return STAGE_SUFFIX.get(it.kind());
    }

    /** 前端生成的内容（纯 base64）逐个校验归属后暂存；返回成功暂存数 */
    public int stageArtifacts(LoginUser user, StageReq req) {
        if (req.items() == null || req.items().isEmpty()) {
            return 0;
        }
        Path dir = storage.ensureTmpDir("batch-stage/" + user.id());
        purgeStale(dir);
        int n = 0;
        for (StageItem it : req.items()) {
            String suffix = stageSuffixFor(it);
            if (suffix == null || it.data() == null) {
                continue;
            }
            VideoTask t = taskMapper.selectById(it.taskId());
            if (t == null || t.getUserId() == null || t.getUserId() != user.id()) {
                continue;
            }
            byte[] bytes;
            try {
                bytes = Base64.getMimeDecoder().decode(it.data());
            } catch (IllegalArgumentException e) {
                continue;
            }
            if (bytes.length == 0 || bytes.length > MAX_STAGE_BYTES) {
                continue;
            }
            try {
                Files.write(dir.resolve(it.taskId() + "." + suffix), bytes);
                n++;
            } catch (IOException e) {
                log.warn("批量下载暂存写入失败: taskId={}, kind={}", it.taskId(), it.kind(), e);
            }
        }
        return n;
    }

    /** 打包时取暂存内容（无暂存或已过期返回 null） */
    private Path stagedArtifact(long userId, long taskId, String kind) {
        String suffix = STAGE_SUFFIX.get(kind);
        if (suffix == null) {
            return null;
        }
        return stagedBySuffix(userId, taskId, suffix);
    }

    /** 按后缀直取暂存（docx 后缀不属任何 kind，走这里） */
    private Path stagedBySuffix(long userId, long taskId, String suffix) {
        Path p = storage.tmpDir().resolve("batch-stage").resolve(String.valueOf(userId))
                .resolve(taskId + "." + suffix);
        try {
            if (Files.isRegularFile(p)
                    && Files.getLastModifiedTime(p).toMillis() > System.currentTimeMillis() - STAGE_TTL_MS) {
                return p;
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    /** 清理过期暂存（写入时顺带执行；tmp 24h 定时清理兜底防漏） */
    private void purgeStale(Path dir) {
        try (var list = Files.list(dir)) {
            list.filter(Files::isRegularFile).forEach(p -> {
                try {
                    if (Files.getLastModifiedTime(p).toMillis() < System.currentTimeMillis() - STAGE_TTL_MS) {
                        Files.deleteIfExists(p);
                    }
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    // ================= zip 打包 =================

    /** GET /api/tasks/batch-download?ids=&kinds=&layout=&rootGroup=&videoQ=&videoFmt=&audioFmt=&docFmt=
     *  （kinds: txt,article,srt,md,audio,video,map,mapSvg,pdf；layout: video|kind 缺省 video；
     *  rootGroup=工作台当前打开分组 id（分组路径相对该层级），缺省/0=顶层视角；
     *  videoQ=清晰度档位上限 1080/720/480/360 缺省 720（仅链接任务生效）；videoFmt=视频容器 mp4/mkv/ts 缺省 mp4
     *  （仅链接任务，上传任务保持源文件）；audioFmt=音频 m4a/mp3 缺省 m4a；docFmt=文档类 txt/docx 缺省 txt） */
    public void streamZip(LoginUser user, String idsParam, String kindsParam, String layoutParam,
                          Long rootGroup, Integer videoQ, String videoFmt, String audioFmt, String docFmt,
                          HttpServletResponse response)
            throws IOException {
        List<Long> ids = parseIds(idsParam);
        List<String> kinds = parseKinds(kindsParam);
        String layout = parseLayout(layoutParam);
        FmtSpec fmts = FmtSpec.of(videoFmt, audioFmt, docFmt);
        // 当前浏览层级分组 id：null=顶层视角（父链拼到顶），非空=拼到该分组为止（不含本身）
        Long rootGroupId = (rootGroup == null || rootGroup <= 0) ? null : rootGroup;

        String filename = "批量下载-"
                + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                + ".zip";
        response.setContentType("application/zip");
        response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + SrtUtil.urlEncode(filename));

        ZipOutputStream zip = new ZipOutputStream(response.getOutputStream(), StandardCharsets.UTF_8);
        zip.setLevel(Deflater.BEST_SPEED);
        // 先收集有效任务，再按任务的分组归属批量构建 zip 内路径前缀（不同分组 → 不同文件夹）
        List<VideoTask> tasks = new ArrayList<>();
        for (long id : ids) {
            VideoTask t = taskMapper.selectById(id);
            if (t == null || t.getUserId() == null || t.getUserId() != user.id()
                    || TaskStatus.DELETED.equals(t.getStatus())) {
                continue;
            }
            tasks.add(t);
        }
        Map<Long, TaskGroup> gmap = groupMapOf(tasks);
        // 产物登记一次性取出（byKind 按类型循环会重复访问同一任务）
        Map<Long, Map<String, String>> artsCache = new java.util.HashMap<>();
        for (VideoTask t : tasks) {
            artsCache.put(t.getId(), taskService.artifactsOf(t.getId()));
        }
        if ("kind".equals(layout)) {
            streamZipByKind(zip, user, tasks, gmap, kinds, artsCache, videoQ, fmts, rootGroupId);
        } else {
            streamZipByVideo(zip, user, tasks, gmap, kinds, artsCache, videoQ, fmts, rootGroupId);
        }
        zip.finish();
    }

    /** 按视频分文件夹（默认）：相对当前层级的分组前缀/任务标题/产物；当前层级内不在分组里的任务在 zip 根级 */
    private void streamZipByVideo(ZipOutputStream zip, LoginUser user, List<VideoTask> tasks,
                                  Map<Long, TaskGroup> gmap, List<String> kinds,
                                  Map<Long, Map<String, String>> artsCache, Integer videoQ, FmtSpec fmts,
                                  Long rootGroupId) throws IOException {
        Set<String> usedFolders = new HashSet<>(); // 去重 key = 分组前缀 + 任务文件夹名（完整路径）
        for (VideoTask t : tasks) {
            String prefix = groupPrefixOf(t, gmap, rootGroupId);
            String folder = folderOf(t, prefix, usedFolders);
            // base=「分组前缀/任务文件夹」（不带尾斜杠；条目名= base + "/" + 产物名）
            String base = prefix.isEmpty() ? folder : prefix + folder;
            List<String> errors = new ArrayList<>();
            boolean wroteAny = false;
            for (String kind : kinds) {
                KindResult r = writeOneKind(zip, user, t, artsCache.get(t.getId()), kind, base + "/" + KIND_LABELS.get(kind), videoQ, fmts);
                wroteAny |= r.wrote();
                if (r.error() != null) {
                    errors.add(r.error());
                }
            }
            if (!errors.isEmpty()) {
                safeNote(zip, base, String.join("\n", errors));
            } else if (!wroteAny) {
                safeNote(zip, base, "本次所选的内容类型在该任务中均不存在（任务可能尚未完成生成，或未勾选导图时前端未渲染）");
            }
        }
    }

    /** 按文件类型分文件夹：各类型一个顶层文件夹，组内任务按「分组/子分组」（相对当前层级）归位、文件名=任务标题 */
    private void streamZipByKind(ZipOutputStream zip, LoginUser user, List<VideoTask> tasks,
                                 Map<Long, TaskGroup> gmap, List<String> kinds,
                                 Map<Long, Map<String, String>> artsCache, Integer videoQ, FmtSpec fmts,
                                 Long rootGroupId) throws IOException {
        Set<String> usedNames = new HashSet<>();       // 去重 key = 类型文件夹/分组前缀/任务名（完整路径）
        Set<Long> wroteAny = new HashSet<>();          // 任一 kind 成功写入的任务
        List<String> notes = new ArrayList<>();        // 根级 _说明.txt：失败原因 + 产物全缺任务清单
        for (String kind : KIND_ORDER) {
            if (!kinds.contains(kind)) {
                continue;
            }
            String top = KIND_LABELS.get(kind);
            for (VideoTask t : tasks) {
                String prefix = top + "/" + groupPrefixOf(t, gmap, rootGroupId);
                String name = folderOf(t, prefix, usedNames);
                KindResult r = writeOneKind(zip, user, t, artsCache.get(t.getId()), kind, prefix + name, videoQ, fmts);
                if (r.wrote()) {
                    wroteAny.add(t.getId());
                }
                if (r.error() != null) {
                    notes.add(t.getTitle() + "（id=" + t.getId() + "）：" + r.error());
                }
            }
        }
        // 全部所选产物均缺失的任务（按类型组织时 zip 内完全不可见）补清单说明
        for (VideoTask t : tasks) {
            if (!wroteAny.contains(t.getId())) {
                notes.add(t.getTitle() + "（id=" + t.getId() + "）：所选内容类型均不存在（任务可能尚未完成生成）");
            }
        }
        if (!notes.isEmpty()) {
            safeRootNote(zip, "_说明.txt", String.join("\n", notes));
        }
    }

    /** 任务涉及的分组（含父链向上补齐）一次性查出；未涉及返回空表 */
    private Map<Long, TaskGroup> groupMapOf(List<VideoTask> tasks) {
        Set<Long> pending = new HashSet<>();
        for (VideoTask t : tasks) {
            if (t.getGroupId() != null) {
                pending.add(t.getGroupId());
            }
        }
        if (pending.isEmpty()) {
            return Map.of();
        }
        Map<Long, TaskGroup> gmap = new java.util.HashMap<>();
        while (!pending.isEmpty()) {
            List<TaskGroup> found = taskGroupMapper.selectBatchIds(pending);
            pending.clear();
            for (TaskGroup g : found) {
                gmap.put(g.getId(), g);
                if (g.getParentId() != null && !gmap.containsKey(g.getParentId())) {
                    pending.add(g.getParentId());
                }
            }
        }
        return gmap;
    }

    /** 任务所在分组的 zip 内路径前缀，相对当前浏览层级：父链自任务分组向上拼到 rootGroupId 为止
     *  （不含当前层级分组本身，其子分组为一级文件夹、孙分组逐级下钻）；rootGroupId 为空=顶层视角拼到顶
     *  （「父分组/子分组/」）。分组悬空/未分组返回已有层级或空串，防环；rootGroup 传了但父链不含它
     *  （异常数据）时按原全链拼接兜底 */
    private String groupPrefixOf(VideoTask t, Map<Long, TaskGroup> gmap, Long rootGroupId) {
        Long cur = t.getGroupId();
        if (cur == null) {
            return "";
        }
        List<String> segs = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        while (cur != null && seen.add(cur)) {
            if (rootGroupId != null && cur.equals(rootGroupId)) {
                break; // 当前浏览层级为 zip 根：该层分组本身与其祖先不再出现在路径里
            }
            TaskGroup g = gmap.get(cur);
            if (g == null) {
                break; // 分组记录缺失（悬空 group_id）：已有层级原样使用
            }
            segs.add(sanitizeFolder(g.getName()));
            cur = g.getParentId();
        }
        java.util.Collections.reverse(segs);
        return segs.isEmpty() ? "" : String.join("/", segs) + "/";
    }

    /** zip 内文件夹/路径段清洗：Windows 非法字符→空格，超长截断 */
    private static String sanitizeFolder(String name) {
        String clean = (name == null ? "" : name).replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", " ").trim();
        return clean.length() > 80 ? clean.substring(0, 80).trim() : clean;
    }

    private List<Long> parseIds(String idsParam) {
        if (idsParam == null || idsParam.isBlank()) {
            throw new BizException("请选择要下载的任务");
        }
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (String s : idsParam.split(",")) {
            String t = s.trim();
            if (t.isEmpty()) {
                continue;
            }
            try {
                ids.add(Long.parseLong(t));
            } catch (NumberFormatException ignored) {
            }
        }
        if (ids.isEmpty()) {
            throw new BizException("请选择要下载的任务");
        }
        if (ids.size() > MAX_TASKS) {
            throw new BizException("单次最多下载 " + MAX_TASKS + " 个任务");
        }
        return new ArrayList<>(ids);
    }

    private List<String> parseKinds(String kindsParam) {
        LinkedHashSet<String> kinds = new LinkedHashSet<>();
        if (kindsParam != null) {
            for (String s : kindsParam.split(",")) {
                String k = s.trim();
                // 大小写敏感（txtTs/mapSvg 驼峰）——前端按固定 key 拼参，不做归一
                if (KIND_LABELS.containsKey(k)) {
                    kinds.add(k);
                }
            }
        }
        if (kinds.isEmpty()) {
            throw new BizException("请选择要下载的内容类型");
        }
        return new ArrayList<>(kinds);
    }

    /** layout=video（默认，按视频分文件夹）/ kind（按文件类型分文件夹）；分组层级两种方式都保留 */
    private String parseLayout(String layoutParam) {
        if (layoutParam == null || layoutParam.isBlank() || "video".equalsIgnoreCase(layoutParam)) {
            return "video";
        }
        if ("kind".equalsIgnoreCase(layoutParam)) {
            return "kind";
        }
        throw new BizException("layout 仅支持 video（按视频）或 kind（按文件类型）");
    }

    /** 产物类型 → zip 内固定名称（byVideo=任务文件夹内文件名主干；byKind=顶层类型文件夹名）。
     *  与视频笔记页下载菜单的类型一一对应：文稿 TXT、文章 TXT、字幕 SRT、总结、随记、
     *  音频、视频 MP4、导图（PNG/SVG 按设置）、字幕 PDF。文稿/总结/文章/导图/字幕 PDF
     *  均为前端按「下载设置」生成后暂存（后端无排版渲染引擎），打包时按 taskId 取用 */
    private static final java.util.Map<String, String> KIND_LABELS = java.util.Map.of(
            "txt", "文稿",
            "article", "文章",
            "srt", "字幕",
            "md", "总结",
            "quick", "随记",
            "audio", "音频",
            "video", "视频",
            "map", "导图",
            "mapSvg", "导图-SVG",
            "pdf", "字幕PDF");
    /** byKind 模式顶层文件夹固定顺序 */
    private static final List<String> KIND_ORDER = List.of(
            "txt", "article", "srt", "md", "quick", "audio", "video", "map", "mapSvg", "pdf");

    /** 任务标题 → zip 内子文件夹名（Windows 非法字符清洗 + 同分组路径下重名加序号） */
    private String folderOf(VideoTask t, String prefix, Set<String> used) {
        String base = sanitizeFolder(t.getTitle());
        if (base.isEmpty()) {
            base = "任务-" + t.getId();
        }
        String name = base;
        for (int i = 2; used.contains(prefix + name); i++) {
            name = base + " (" + i + ")";
        }
        used.add(prefix + name);
        return name;
    }

    /** 单产物写入结果：wrote=是否写入文件；error=失败原因（写入了不完整文件也算失败，由调用方决定说明的落点） */
    private record KindResult(boolean wrote, String error) {
    }

    /**
     * 写入某一种产物（两种组织方式共用）。
     * entryBase=条目主干（不带扩展名）：byVideo=「分组/任务/文稿」，byKind=「文稿/分组/任务」。
     * videoQ=视频清晰度档位上限（仅 video kind 生效）；fmts=格式三参数（视频容器/音频/文档类）。
     */
    private KindResult writeOneKind(ZipOutputStream zip, LoginUser user, VideoTask t,
                                    Map<String, String> arts, String kind, String entryBase,
                                    Integer videoQ, FmtSpec fmts) throws IOException {
        return switch (kind) {
            case "txt" -> writeStagedDoc(zip, user, t.getId(), entryBase, "txt", "txt", fmts);
            case "article" -> writeStagedDoc(zip, user, t.getId(), entryBase, "article", "txt", fmts);
            case "srt" -> {
                // 字幕：docx 优先取前端暂存（双语或单语由前端生成），未暂存回退双语 srt 暂存，
                // 再回退磁盘主字幕原样（单语）
                if ("docx".equals(fmts.docFmt())) {
                    Path docx = stagedBySuffix(user.id(), t.getId(), STAGE_DOCX_SUFFIX.get("srt"));
                    if (docx != null) {
                        yield copyInto(zip, entryBase + ".docx", docx)
                                ? new KindResult(true, null) : new KindResult(false, null);
                    }
                    log.warn("字幕 docx 暂存缺失，回退原生 srt: taskId={}", t.getId());
                }
                Path srt = stagedArtifact(user.id(), t.getId(), "srt");
                if (srt == null) {
                    srt = arts.containsKey(TaskArtifact.SRT) ? Path.of(arts.get(TaskArtifact.SRT)) : null;
                }
                yield copyInto(zip, entryBase + ".srt", srt)
                        ? new KindResult(true, null) : new KindResult(false, null);
            }
            case "md" -> writeStagedDoc(zip, user, t.getId(), entryBase, "md", "md", fmts);
            case "quick" -> {
                // 随手笔记：后端直接取 quick-note.md 原样打包（前端无需暂存）
                String qp = arts.get(TaskArtifact.QUICK_NOTE);
                Path q = qp == null ? null : Path.of(qp);
                yield copyInto(zip, entryBase + ".md", q)
                        ? new KindResult(true, null) : new KindResult(false, null);
            }
            case "audio" -> writeAudioKind(zip, t, arts, entryBase, fmts);
            case "video" -> writeVideoKind(zip, user, t, arts, entryBase, videoQ, fmts);
            case "map" -> {
                // 思维导图 PNG（前端渲染暂存）
                Path png = stagedArtifact(user.id(), t.getId(), "map");
                yield copyInto(zip, entryBase + ".png", png)
                        ? new KindResult(true, null) : new KindResult(false, null);
            }
            case "mapSvg" -> {
                // 思维导图 SVG（前端渲染暂存）
                Path svg = stagedArtifact(user.id(), t.getId(), "mapSvg");
                yield copyInto(zip, entryBase + ".svg", svg)
                        ? new KindResult(true, null) : new KindResult(false, null);
            }
            case "pdf" -> {
                // 字幕 PDF（前端 A4 分页栅格化后暂存）
                Path pdf = stagedArtifact(user.id(), t.getId(), "pdf");
                yield copyInto(zip, entryBase + ".pdf", pdf)
                        ? new KindResult(true, null) : new KindResult(false, null);
            }
            default -> new KindResult(false, null);
        };
    }

    /**
     * 文档类产物（txt/article/md 共用）：docFmt=docx 优先取前端暂存 docx（后缀按 kind 区分，见
     * STAGE_DOCX_SUFFIX），未暂存（旧流程/前端生成失败）回退原生格式暂存，幂等降级
     */
    private KindResult writeStagedDoc(ZipOutputStream zip, LoginUser user, long taskId,
                                      String entryBase, String kind, String nativeExt, FmtSpec fmts) throws IOException {
        if ("docx".equals(fmts.docFmt())) {
            Path docx = stagedBySuffix(user.id(), taskId, STAGE_DOCX_SUFFIX.get(kind));
            if (docx != null) {
                return copyInto(zip, entryBase + ".docx", docx)
                        ? new KindResult(true, null) : new KindResult(false, null);
            }
            log.warn("文档 docx 暂存缺失，回退原生格式: taskId={}, kind={}", taskId, kind);
        }
        Path p = stagedArtifact(user.id(), taskId, kind);
        return copyInto(zip, entryBase + "." + nativeExt, p)
                ? new KindResult(true, null) : new KindResult(false, null);
    }

    /** 音频（#63+#64 2026-12-04 重写）：**SOURCE 源流优先**（保真），audio.m4a（16k 转写音轨）仅作兜底。
     *  - source：直拷源文件，扩展名跟随源（零损失）
     *  - m4a：源是 AAC 直接 copy 封装（零损失）；非 AAC 转 192k/48k/立体声 AAC
     *  - mp3 / wav：从源转码
     *  转码失败一律回退源文件直拷（不产生坏条目）。 */
    private KindResult writeAudioKind(ZipOutputStream zip, VideoTask t, Map<String, String> arts,
                                      String entryBase, FmtSpec fmts) throws IOException {
        Path source = arts.containsKey(TaskArtifact.SOURCE) ? Path.of(arts.get(TaskArtifact.SOURCE)) : null;
        boolean hasSource = source != null && Files.isRegularFile(source);
        // 兜底：源缺失时用转写音轨（旧行为仅作 fallback）
        Path audio = hasSource ? source
                : (arts.containsKey(TaskArtifact.AUDIO) ? Path.of(arts.get(TaskArtifact.AUDIO)) : null);
        if (audio == null || !Files.isRegularFile(audio)) {
            return new KindResult(false, null);
        }
        String want = fmts.audioFmt() == null ? "source" : fmts.audioFmt().toLowerCase();
        String srcExt = extOf(audio); // 含点，如 ".webm"
        // 原样：直拷源文件（扩展名跟随源）
        if ("source".equals(want)) {
            return copyInto(zip, entryBase + srcExt, audio)
                    ? new KindResult(true, null) : new KindResult(false, null);
        }
        // 目标格式与源一致 → 直拷零转码
        if (("." + want).equalsIgnoreCase(srcExt)) {
            return copyInto(zip, entryBase + srcExt, audio)
                    ? new KindResult(true, null) : new KindResult(false, null);
        }
        // 需要转码：mp3 复用原方法；m4a / wav 走新通道
        if ("mp3".equals(want) || "m4a".equals(want) || "wav".equals(want)) {
            Path tmp = storage.ensureTmpDir("audio-transcode")
                    .resolve(t.getId() + "-" + java.util.UUID.randomUUID() + "." + want);
            try {
                boolean ok = "mp3".equals(want)
                        ? ffmpegClient.transcodeMp3ToFile(audio, tmp)
                        : "m4a".equals(want)
                                ? ffmpegClient.transcodeM4aToFile(audio, tmp)
                                : ffmpegClient.transcodeAudioToFile(audio, tmp);
                if (ok && copyInto(zip, entryBase + "." + want, tmp)) {
                    return new KindResult(true, null);
                }
                log.warn("音频 {} 转码失败，回退源格式直拷: taskId={}", want, t.getId());
            } finally {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
        return copyInto(zip, entryBase + srcExt, audio)
                ? new KindResult(true, null) : new KindResult(false, null);
    }

    /** 视频：上传任务直拷源文件（原画质，videoQ/videoFmt 不适用）；链接任务 ffmpeg 在线合流（容器随 videoFmt，
     *  失败返回 error，由调用方决定说明落点） */
    private KindResult writeVideoKind(ZipOutputStream zip, LoginUser user, VideoTask t,
                                      Map<String, String> arts, String entryBase, Integer videoQ, FmtSpec fmts) throws IOException {
        boolean upload = t.getTaskType() != null && t.getTaskType() == VideoTask.TYPE_UPLOAD
                && arts.containsKey(TaskArtifact.SOURCE);
        if (upload) {
            Path src = Path.of(arts.get(TaskArtifact.SOURCE));
            if (!Files.isRegularFile(src)) {
                return new KindResult(false, null);
            }
            return copyInto(zip, entryBase + extOf(src), src)
                    ? new KindResult(true, null) : new KindResult(false, null);
        }
        // 链接任务：解析直链（未写 zip 条目前完成易失败步骤）→ 合流泵入 zip 条目
        String videoUrl;
        try {
            videoUrl = muxService.resolveVideoUrl(user.id(), t, videoQ);
        } catch (Exception e) { /* 失败已通过 KindResult 返回错误提示 */
            return new KindResult(false, "视频下载失败：" + e.getMessage());
        }
        String ext = fmts.videoFmt();
        zip.putNextEntry(new ZipEntry(entryBase + "." + ext));
        try {
            VideoMuxService.MuxResult r = muxService.muxTo(user.id(), t, videoUrl, zip, fmts.videoFmt());
            zip.closeEntry();
            if (r.exitCode() != 0) {
                return new KindResult(true, "视频合流异常，" + KIND_LABELS.get("video") + "." + ext + " 可能不完整");
            }
            return new KindResult(true, null);
        } catch (Exception e) { /* 失败已通过 KindResult 返回错误提示 */
            try {
                zip.closeEntry();
            } catch (IOException ignored) {
            }
            return new KindResult(false, "视频下载失败："
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    /** 文件 → zip 条目（存在且可读才写入；返回是否写入） */
    private boolean copyInto(ZipOutputStream zip, String entryName, Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            return false;
        }
        zip.putNextEntry(new ZipEntry(entryName));
        Files.copy(file, zip);
        zip.closeEntry();
        return true;
    }

    /** 兜底说明条目（单任务某产物缺失/失败时收尾用） */
    private void safeNote(ZipOutputStream zip, String folder, String text) {
        try {
            zip.putNextEntry(new ZipEntry(folder + "/_说明.txt"));
            zip.write(text.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (IOException e) {
            log.warn("批量下载说明条目写入失败: folder={}, {}", folder, e.getMessage());
        }
    }

    /** zip 根级说明条目（byKind 模式：失败原因与产物全缺任务清单） */
    private void safeRootNote(ZipOutputStream zip, String filename, String text) {
        try {
            zip.putNextEntry(new ZipEntry(filename));
            zip.write(text.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (IOException e) {
            log.warn("批量下载根级说明写入失败: {}", e.getMessage());
        }
    }

    private static String extOf(Path p) {
        String name = p.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot) : "";
    }
}
