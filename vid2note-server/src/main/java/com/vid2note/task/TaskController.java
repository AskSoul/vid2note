package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.vid2note.auth.LoginUser;
import com.vid2note.task.VideoTask;
import com.vid2note.common.api.Result;
import com.vid2note.task.dto.ArchiveReq;
import com.vid2note.task.dto.ArtifactHistoryVO;
import com.vid2note.task.dto.CategoryReq;
import com.vid2note.task.dto.HistoryContentVO;
import com.vid2note.task.dto.CategoryVO;
import com.vid2note.task.dto.BoardGroupOrderReq;
import com.vid2note.task.dto.BoardMoveReq;
import com.vid2note.task.dto.BoardOrderReq;
import com.vid2note.task.dto.CreateGroupReq;
import com.vid2note.task.dto.CueSaveReq;
import com.vid2note.task.dto.CreateTaskReq;
import com.vid2note.task.dto.GroupReq;
import com.vid2note.task.dto.GroupVO;
import com.vid2note.task.dto.MoveGroupReq;
import com.vid2note.task.dto.NoteVO;
import com.vid2note.task.dto.QuickNoteStateReq;
import com.vid2note.task.dto.QuickNoteStateVO;
import com.vid2note.task.dto.RegenReq;
import com.vid2note.task.dto.SetCategoryReq;
import com.vid2note.task.dto.SetGroupReq;
import com.vid2note.task.dto.SummarySaveReq;
import com.vid2note.task.dto.SummarySavedVO;
import com.vid2note.task.dto.TaskVO;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import jakarta.servlet.http.HttpServletResponse;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final TaskService taskService;
    private final TaskQueryService taskQueryService;
    private final TaskNoteService taskNoteService;
    private final TaskCategoryService taskCategoryService;
    private final TaskGroupService taskGroupService;
    private final TaskSseEmitter sse;
    private final BatchDownloadService batchDownloadService;
    private final com.vid2note.pipeline.SummaryPdfService summaryPdfService;
    private final com.vid2note.file.SignedUrlService signedUrlService;
    private final com.vid2note.config.AppProperties props;
    private final CoverThumbService coverThumbService;
    private final TaskTranslationService translationService;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TaskController.class);

    public TaskController(TaskService taskService, TaskQueryService taskQueryService, TaskNoteService taskNoteService, TaskCategoryService taskCategoryService, TaskGroupService taskGroupService, TaskSseEmitter sse, BatchDownloadService batchDownloadService,
                          com.vid2note.pipeline.SummaryPdfService summaryPdfService,
                          com.vid2note.file.SignedUrlService signedUrlService,
                          com.vid2note.config.AppProperties props,
                          CoverThumbService coverThumbService,
                          TaskTranslationService translationService) {
        this.taskService = taskService;
        this.taskQueryService = taskQueryService;
        this.taskNoteService = taskNoteService;
        this.taskCategoryService = taskCategoryService;
        this.taskGroupService = taskGroupService;
        this.sse = sse;
        this.batchDownloadService = batchDownloadService;
        this.summaryPdfService = summaryPdfService;
        this.signedUrlService = signedUrlService;
        this.props = props;
        this.coverThumbService = coverThumbService;
        this.translationService = translationService;
    }

    @PostMapping
    public Result<TaskVO> create(@AuthenticationPrincipal LoginUser user,
                                 @Valid @RequestBody CreateTaskReq req) {
        return Result.ok(taskService.createLinkTask(user, req.url(), req.templateId(), req.groupId(), req.subLang(), req.skipSummary()));
    }

    @GetMapping
    public Result<Page<TaskVO>> list(@AuthenticationPrincipal LoginUser user,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(required = false) Long categoryId,
                                     @RequestParam(required = false) Boolean archived, // null=全部；false=仅未归档；true=仅归档
                                     // 2026-12-05-7 订阅频道专属任务页：按创作者过滤（平台作者 ID）
                                     @RequestParam(required = false) String authorId,
                                     // 2026-12-06 设置「工作台显示订阅创作者的任务」（默认关=隐藏）：
                                     // true 时排除 author_id 命中该用户任一订阅创作者的任务。纯显示过滤，不动数据。
                                     @RequestParam(defaultValue = "false") boolean excludeSubscribedCreators,
                                     // 2026-12-26 设置「工作台显示合集视频的任务」（默认关=隐藏）：
                                     // true 时排除由订阅合集条目生成的任务（collection_video.task_id 关联）。纯显示过滤，不动数据。
                                     @RequestParam(defaultValue = "false") boolean excludeCollectionTasks,
                                     // 2026-12-26 任务来源过滤：工作台普通列表传 manual（只显示普通任务）；
                                     // 频道模式/笔记页不传 = 不过滤来源
                                     @RequestParam(required = false) String taskOrigin,
                                     @RequestParam(defaultValue = "1") int page,
                                     @RequestParam(defaultValue = "20") int size) {
        // 读取自愈：客户端拿到的永远是修好的棋盘（序号服务端权威）；由 TaskGroupService 负责
        if (page == 1) taskGroupService.normalizeBoardIfNeeded(user.id());
        return Result.ok(taskQueryService.page(user, new TaskPageQuery(status, page, size,
                archived, categoryId, authorId, excludeSubscribedCreators, excludeCollectionTasks, taskOrigin)));
    }

    /** 分类下拉计数（2026-12-04 #48）：忽略 categoryId 自身聚合，「未分类」单独计数。
     *  ★2026-12-08：新增 authorId——频道页（订阅创作者任务页）的分类计数必须只统计该创作者的任务，
     *  否则下拉里的数字是全账号口径、和本频道列表对不上。
     *  ★2026-12-14：新增 excludeSubscribedCreators——工作台「显示订阅创作者的任务」关时列表会隐藏这些任务，
     *  计数必须同口径（否则下拉数字比列表多）。 */
    @GetMapping("/category-counts")
    public Result<com.vid2note.task.dto.CategoryCountsVO> categoryCounts(@AuthenticationPrincipal LoginUser user,
                                                                        @RequestParam(required = false) String status,
                                                                        @RequestParam(required = false) Boolean archived,
                                                                        @RequestParam(required = false) String platforms,
                                                                        @RequestParam(required = false) String authorId,
                                                                        @RequestParam(defaultValue = "false") boolean excludeSubscribedCreators,
                                                                        @RequestParam(defaultValue = "false") boolean excludeCollectionTasks,
                                                                        @RequestParam(required = false) String taskOrigin) {
        return Result.ok(taskQueryService.categoryCounts(user, new TaskCategoryQuery(status, archived, platforms,
                authorId, excludeSubscribedCreators, excludeCollectionTasks, taskOrigin)));
    }

    /** 存量本地任务封面回填（#49 2026-12-04）：对缺 cover.jpg 的本地任务抽首帧；同步执行、返回回填条数 */
    @PostMapping("/local-covers/backfill")
    public Result<Integer> backfillLocalCovers(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(taskService.backfillLocalCovers(user.id()));
    }

    /** 存量任务回填「视频发布时间」（2026-12-08）：设置「卡片时间」默认显示发布时间，
     *  **异步**：实测每条 probe ≈5s，20 条要 1m47s，同步会让用户干等——立即返回计划条数，
     *  前端轮询 GET /tasks/published-at/backfill 的 running/done/failed。 */
    @PostMapping("/published-at/backfill")
    public Result<TaskService.PubBackfillState> startBackfillPublishedAt(
            @AuthenticationPrincipal LoginUser user,
            @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(taskService.startBackfillPublishedAt(user, limit));
    }

    /** 回填进度（前端 1.5s 轮询，running=false 即结束） */
    @GetMapping("/published-at/backfill")
    public Result<TaskService.PubBackfillState> backfillPublishedAtStatus() {
        return Result.ok(taskService.pubBackfillStatus());
    }

    /** 归档/取消归档 */
    @PutMapping("/{id}/archive")
    public Result<TaskVO> archive(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                  @RequestBody ArchiveReq req) {
        return Result.ok(taskService.setArchived(user, id, Boolean.TRUE.equals(req.archived())));
    }

    /** 设置/移出分类（categoryId=null → 未分类） */
    @PutMapping("/{id}/category")
    public Result<TaskVO> setCategory(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                      @RequestBody SetCategoryReq req) {
        return Result.ok(taskCategoryService.setCategory(user, id, req.categoryId()));
    }

    /** 移入/移出分组（groupId=null → 未分组） */
    @PutMapping("/{id}/group")
    public Result<TaskVO> setGroup(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                   @RequestBody SetGroupReq req,
                                   @RequestParam(required = false) String scope) {
        // scope（2026-12-06 分组隔离）：缺省=workbench（工作台，老前端行为不变）；notes=笔记页
        return Result.ok(taskGroupService.setTaskGroup(user, id, req.groupId(), scope));
    }

    /** @deprecated 旧版前端整层顺序保存：序号权威已收归服务端，保留端点只为旧页签不报错（写入被忽略） */
    @PutMapping("/board-order")
    public Result<Void> boardOrder(@AuthenticationPrincipal LoginUser user,
                                   @RequestBody BoardOrderReq req) {
        taskGroupService.saveBoardOrder(user, req.items());
        return Result.ok(null);
    }

    /** 拖拽落位（意图）：优先按相对锚点（anchorType/anchorId/anchorSide）插入，锚点缺失时回退 index 口径。
     *  ★2026-12-08：前端可见集合受筛选影响、与服务端全量规范序列下标空间不同，绝对 index 会错位，
     *  故新增锚点口径；服务端事务内重读整层、稠密落库 */
    @PostMapping("/board/move")
    public Result<Void> boardMove(@AuthenticationPrincipal LoginUser user,
                                  @RequestBody BoardMoveReq req,
                                  @RequestParam(required = false) String scope) {
        taskGroupService.moveBoardCard(user, req, scope);
        return Result.ok(null);
    }

    /** 时间排序组卡重排（意图）：组卡新序合并进混排序列的组卡槽位 */
    @PostMapping("/board/group-order")
    public Result<Void> boardGroupOrder(@AuthenticationPrincipal LoginUser user,
                                        @RequestBody BoardGroupOrderReq req,
                                        @RequestParam(required = false) String scope) {
        taskGroupService.saveBoardGroupOrder(user, req.layerGroupId(), req.groupIds(), scope);
        return Result.ok(null);
    }

    // ================= 笔记分组 =================

    @GetMapping("/groups")
    public Result<java.util.List<GroupVO>> groups(@AuthenticationPrincipal LoginUser user,
                                                  @RequestParam(required = false) String scope) {
        return Result.ok(taskGroupService.groups(user, scope));
    }

    /** 创建分组（可同时移入笔记：拖拽卡片合并建组） */
    @PostMapping("/groups")
    public Result<GroupVO> createGroup(@AuthenticationPrincipal LoginUser user,
                                       @Valid @RequestBody CreateGroupReq req,
                                       @RequestParam(required = false) String scope) {
        return Result.ok(taskGroupService.createGroup(user, req.name(), req.taskIds(), req.parentGroupId(), scope));
    }

    @PutMapping("/groups/{id}")
    public Result<GroupVO> renameGroup(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                       @Valid @RequestBody GroupReq req) {
        return Result.ok(taskGroupService.renameGroup(user, id, req.name()));
    }

    /** deleteTasks=false 解散（笔记移出到上一层）；=true 真删（组内子分组与笔记一并永久删除） */
    @DeleteMapping("/groups/{id}")
    public Result<Void> deleteGroup(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                    @RequestParam(value = "deleteTasks", required = false, defaultValue = "false") boolean deleteTasks) {
        taskGroupService.deleteGroup(user, id, deleteTasks);
        return Result.ok(null);
    }

    /** 移动分组到指定父层（文件系统式）：parentGroupId=null 升为顶级，否则挂为该分组的子分组 */
    @PostMapping("/groups/{id}/move")
    public Result<GroupVO> moveGroup(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                     @RequestBody MoveGroupReq req) {
        return Result.ok(taskGroupService.moveGroup(user, id, req == null ? null : req.parentGroupId()));
    }

    /** 文件夹批量建组+归位（上传副本整文件夹上传完成后）：每个文件夹路径映射分组、子文件夹映射子分组，返回归位任务数 */
    @PostMapping("/groups/folder-tree")
    public Result<Integer> assignFolderGroups(@AuthenticationPrincipal LoginUser user,
                                              @Valid @RequestBody com.vid2note.task.dto.GroupFolderTreeReq req) {
        return Result.ok(taskGroupService.assignFolderGroups(user, req));
    }

    // ================= 自定义分类 =================

    @GetMapping("/categories")
    public Result<java.util.List<CategoryVO>> categories(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(taskCategoryService.categories(user));
    }

    @PostMapping("/categories")
    public Result<CategoryVO> createCategory(@AuthenticationPrincipal LoginUser user,
                                             @Valid @RequestBody CategoryReq req) {
        return Result.ok(taskCategoryService.createCategory(user, req.name()));
    }

    @PutMapping("/categories/{id}")
    public Result<CategoryVO> renameCategory(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                             @Valid @RequestBody CategoryReq req) {
        return Result.ok(taskCategoryService.renameCategory(user, id, req.name()));
    }

    @DeleteMapping("/categories/{id}")
    public Result<Void> deleteCategory(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        taskCategoryService.deleteCategory(user, id);
        return Result.ok(null);
    }

    @GetMapping("/{id}")
    public Result<TaskVO> detail(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(taskService.getOwned(user, id));
    }

    /**
     * 用户级聚合进度流（批量创建场景）：单条 SSE 连接接收该用户全部处理中任务的进度，
     * 避免每任务一条 EventSource 超出浏览器同域并发连接限制（HTTP/1.1 同域 6 个）。
     * 事件 data 含 taskId；鉴权 ?access_token=（EventSource 无法携带 Header）。
     */
    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter allEvents(@AuthenticationPrincipal LoginUser user, HttpServletResponse response) {
        response.setHeader("X-Accel-Buffering", "no");
        return sse.registerForUser(user.id());
    }

    /** SSE 实时进度（F9.2）；EventSource 无法携带 Header，用 ?access_token= 认证 */
    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                             HttpServletResponse response) {
        taskService.readableTask(user, id); // 归属或平台内容可读校验
        response.setHeader("X-Accel-Buffering", "no"); // nginx 不缓冲 SSE
        return sse.register(id);
    }

    @PostMapping("/{id}/retry")
    public Result<TaskVO> retry(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(taskService.retry(user, id));
    }

    /** 重新生成产物（文稿/总结/导图，播放器页触发）：删除目标产物后重新入队流水线；templateId 可选换模板 */
    @PostMapping("/{id}/regen")
    public Result<TaskVO> regen(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                @RequestBody RegenReq req) {
        return Result.ok(taskService.regen(user, id, req == null ? null : req.targets(),
                req == null ? null : req.templateId(), req == null ? null : req.clearLearn()));
    }

    /** 产物历史版本列表（重新生成前自动快照的旧产物，新→旧；type=cues/summary/map/vocab） */
    @GetMapping("/{id}/history")
    public Result<java.util.List<ArtifactHistoryVO>> history(@AuthenticationPrincipal LoginUser user,
                                                             @PathVariable long id) {
        return Result.ok(taskService.history(user, id));
    }

    /** 历史版本内容：summary→text、cues→cues、map→mapTree、vocab→vocab */
    @GetMapping("/{id}/history/{hid}/content")
    public Result<HistoryContentVO> historyContent(@AuthenticationPrincipal LoginUser user,
                                                   @PathVariable long id, @PathVariable long hid) {
        return Result.ok(taskService.historyContent(user, id, hid));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        taskService.delete(user, id);
        return Result.ok();
    }

    @GetMapping("/{id}/note")
    public Result<NoteVO> note(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(taskService.note(user, id));
    }

    /** 字幕编辑保存：整表回写 cues.json 与 subtitle.srt（播放器页/学习模式编辑字幕） */
    @PutMapping("/{id}/cues")
    public Result<Void> saveCues(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                 @RequestBody CueSaveReq req) {
        taskService.saveCues(user, id, req == null ? null : req.cues());
        return Result.ok();
    }

    /** 随手笔记读取（播放器总结区「随记」/ 字幕页「随手笔记」共用；无内容返回空串） */
    @GetMapping("/{id}/quick-note")
    public Result<String> quickNote(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(taskNoteService.quickNote(user, id));
    }

    /** 随手笔记保存（Markdown 整篇覆盖；兼容旧调用，空内容=删除） */
    @PutMapping("/{id}/quick-note")
    public Result<String> saveQuickNote(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                        @RequestBody QuickNoteReq req) {
        return Result.ok(taskNoteService.saveQuickNote(user, id, req == null ? null : req.content()));
    }

    /** 随手笔记自动保存状态（正文 + 内容版本号） */
    @GetMapping("/{id}/quick-note/state")
    public Result<QuickNoteStateVO> quickNoteState(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(taskNoteService.quickNoteState(user, id));
    }

    /** 随手笔记自动保存（带版本冲突检测；空内容写空草稿不删产物，clear=true 才清空删除） */
    @PutMapping("/{id}/quick-note/state")
    public Result<QuickNoteStateVO> saveQuickNoteState(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                                       @RequestBody QuickNoteStateReq req) {
        String content = req == null ? null : req.content();
        String baseRevision = req == null ? null : req.baseRevision();
        boolean clear = req != null && Boolean.TRUE.equals(req.clear());
        return Result.ok(taskNoteService.saveQuickNoteAuto(user, id, content, baseRevision, clear));
    }

    /** 总结编辑保存：整篇覆盖 summary.md 并本地重解析导图（响应携带新导图树 + 版本号） */
    @PutMapping("/{id}/summary")
    public Result<SummarySavedVO> saveSummary(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                              @RequestBody SummarySaveReq req) {
        String md = req == null ? null : req.md();
        boolean snapshot = req == null || req.snapshot() == null || req.snapshot();
        String baseRevision = req == null ? null : req.baseRevision();
        return Result.ok(taskService.saveSummary(user, id, md, snapshot, baseRevision));
    }

    /** 翻译总结为指定第一/第二语言（lang 缺省兼容旧调用=第二语言；同语言已缓存/目标==源语言不重复请求） */
    @PostMapping("/{id}/summary/translate")
    public Result<com.vid2note.task.dto.TranslationStateVO> translateSummary(
            @AuthenticationPrincipal LoginUser user, @PathVariable long id,
            @RequestBody(required = false) com.vid2note.task.dto.TranslationTranslateReq req) {
        return Result.ok(translationService.translateSummary(user, id, req == null ? null : req.lang()));
    }

    /** 保存总结译文编辑（lang 定位语言版本；自动保存 + 版本冲突保护） */
    @PutMapping("/{id}/summary/translation")
    public Result<com.vid2note.task.dto.TranslationStateVO> saveSummaryTranslation(
            @AuthenticationPrincipal LoginUser user, @PathVariable long id,
            @RequestBody(required = false) com.vid2note.task.dto.TranslationSaveReq req) {
        return Result.ok(translationService.saveSummaryTranslation(user, id,
                req == null ? null : req.md(), req == null ? null : req.baseRevision(),
                req == null ? null : req.lang()));
    }

    /** 同步总结原文/译文（side/lang 定位方向与语言版本；单侧改动增量翻译改动块；两侧都改冲突返回 conflict=true 由前端弹窗选边） */
    @PostMapping("/{id}/summary/translation/sync")
    public Result<com.vid2note.task.dto.TranslationSyncVO> syncSummaryTranslation(
            @AuthenticationPrincipal LoginUser user, @PathVariable long id,
            @RequestBody(required = false) com.vid2note.task.dto.TranslationSyncReq req) {
        return Result.ok(translationService.syncSummary(user, id,
                req == null ? null : req.side(), req == null ? null : req.lang()));
    }

    /** 翻译导图为指定第一/第二语言（lang 缺省兼容旧调用=第二语言；节点文字全翻、结构/层级/t 不变） */
    @PostMapping("/{id}/map/translate")
    public Result<com.vid2note.task.dto.TranslationStateVO> translateMap(
            @AuthenticationPrincipal LoginUser user, @PathVariable long id,
            @RequestBody(required = false) com.vid2note.task.dto.TranslationTranslateReq req) {
        return Result.ok(translationService.translateMap(user, id, req == null ? null : req.lang()));
    }

    /**
     * 字幕 PDF 矢量生成（批量打包用）：payload=前端按导出预览同口径组装的总结数据
     * （句子/时间戳/说话人/译文/笔记 Markdown + 样式选项），后端 openhtmltopdf 渲染为
     * 矢量 PDF（内嵌中文字体，文字可选中、缩放不糊、体积小），替代前端 html2canvas 栅格化。
     */
    @PostMapping("/{id}/pdf")
    public void generatePdf(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                            @RequestBody JsonNode payload, HttpServletResponse response) throws Exception {
        byte[] pdf = summaryPdfService.generate(user, id, payload);
        response.setContentType("application/pdf");
        response.setContentLength(pdf.length);
        response.getOutputStream().write(pdf);
    }

    /**
     * 封面代理：把任务登记的平台封面（跨域 CDN，无 CORS 头）经本端转发为同源图片。
     * 导出 PDF 的批量打包走 html2canvas 栅格化，跨域图会被静默丢弃（封面缺失的根因）；
     * 浏览器打印导出不跨域不受影响，统一走代理后两条链路一致。
     * 防滥用：URL 只取自任务登记的 cover_url（不接受任意地址，杜绝 SSRF）。
     * 鉴权三通道（2026-11-13 加 token=）：JWT/Authorization 或 access_token 查询参数（原口径，token 每次刷新
     * 变化导致 <img> 缓存键失效）；token= 签名通道（SignedUrlService "cover"，1h 网格稳定可缓存，素材库用）。
     */
    @GetMapping("/{id}/cover-proxy")
    public void coverProxy(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                           @RequestParam(required = false) String token,
                           @RequestParam(required = false) String thumb,
                           HttpServletResponse response) throws Exception {
        VideoTask task;
        if (user != null) {
            task = taskService.readableTask(user, id); // 素材库卡片封面：platform 内容对买家放行
        } else {
            Long uid = signedUrlService.verify(token, id, "cover").orElse(null);
            task = uid == null ? null : taskService.readableTaskByUid(uid, id);
            if (task == null) {
                response.setStatus(403);
                return;
            }
        }
        // 缩略图（2026-12-06 #69）：thumb=1 时尽力产出 480px 宽的 cover-s.jpg 并直接下发；
        // 生成失败/原图也拿不到则继续走下面的原图通道（缩略图纯优化，绝不降低可用性）。
        // 一旦 cover-s.jpg 落盘，后续请求由 /api/files 静态命中，不再经过本端点回源。
        if (thumb != null && !thumb.isBlank() && !"0".equals(thumb)) {
            try {
                java.nio.file.Path t = coverThumbService.thumbFor(task);
                if (t != null && java.nio.file.Files.isRegularFile(t)) {
                    response.setContentType(MediaType.IMAGE_JPEG_VALUE);
                    // 长缓存：缩略图内容不可变（源封面变化会重新落盘并覆盖）
                    response.setHeader("Cache-Control", "private, max-age=604800");
                    response.setContentLengthLong(java.nio.file.Files.size(t));
                    try (InputStream in = java.nio.file.Files.newInputStream(t)) {
                        in.transferTo(response.getOutputStream());
                    }
                    return;
                }
            } catch (Exception e) {
                log.warn("封面缩略图通道失败，回退原图: taskId={}, {}", id, e.getMessage());
            }
        }
        String url = task.getCoverUrl();
        if (url == null || url.isBlank()) {
            response.setStatus(404);
            return;
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            response.setStatus(404);
            return;
        }
        String scheme = uri.getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme) || uri.getHost() == null) {
            response.setStatus(404);
            return;
        }
        // SSRF 防护：拒绝回环/内网/链路本地地址
        for (InetAddress addr : InetAddress.getAllByName(uri.getHost())) {
            if (addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isAnyLocalAddress()
                    || addr.isLinkLocalAddress()) {
                response.setStatus(404);
                return;
            }
        }
        // 被墙平台（YouTube 等）封面回源走 yt-dlp 同款代理（2026-11-13：cover-proxy 原裸直连，
        // i.ytimg.com 国内不可达 → 存量已上架 YouTube 任务封面恒挂；本地落盘失败/存量任务由此兜底）
        java.net.Proxy proxy = java.net.Proxy.NO_PROXY;
        String px = props.getYtdlpProxy();
        if (com.vid2note.common.util.Platforms.needsProxy(task.getPlatform()) && px != null && !px.isBlank()) {
            try {
                java.net.URI p = java.net.URI.create(px.trim());
                proxy = new java.net.Proxy(java.net.Proxy.Type.HTTP,
                        new java.net.InetSocketAddress(p.getHost(), p.getPort()));
            } catch (Exception e) {
                log.warn("封面代理地址解析失败，直连尝试: {}", e.getMessage());
            }
        }
        HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection(proxy);
        // 平台 CDN 多有防盗链：按任务平台带 Referer
        String referer = switch (task.getPlatform() == null ? "" : task.getPlatform()) {
            case "bilibili" -> "https://www.bilibili.com/";
            case "douyin" -> "https://www.douyin.com/";
            case "xhs" -> "https://www.xiaohongshu.com/";
            case "youtube" -> "https://www.youtube.com/";
            case "wechat_finder" -> "https://channels.weixin.qq.com/";
            default -> "";
        };
        if (!referer.isEmpty()) {
            conn.setRequestProperty("Referer", referer);
        }
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36");
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(15_000);
        conn.setInstanceFollowRedirects(true);
        int status = conn.getResponseCode();
        if (status != 200) {
            response.setStatus(502);
            return;
        }
        String contentType = conn.getContentType();
        if (contentType == null || !contentType.startsWith("image/")) {
            response.setStatus(502);
            return;
        }
        response.setContentType(contentType);
        response.setHeader("Cache-Control", "private, max-age=86400");
        long cap = 10L * 1024 * 1024;
        try (InputStream in = conn.getInputStream(); OutputStream out = response.getOutputStream()) {
            byte[] buf = new byte[32 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1 && total < cap) {
                out.write(buf, 0, n);
                total += n;
            }
        } finally {
            conn.disconnect();
        }
    }

    // ================= 批量下载（工作台多选打包 zip） =================

    /** 前端生成内容暂存（纯 base64）：kind=map（导图 PNG）/mapSvg（导图 SVG）/article（文章 TXT）/txt（文稿 TXT）/
     *  md（笔记 Markdown）/pdf（字幕 PDF）/srt（双语字幕 SRT），批量下载打包时取用；1h 过期自动清理 */
    @PostMapping("/batch-download/stage")
    public Result<Integer> stageArtifacts(@AuthenticationPrincipal LoginUser user,
                                          @RequestBody BatchDownloadService.StageReq req) {
        return Result.ok(batchDownloadService.stageArtifacts(user, req));
    }

    /** 批量打包下载：ids=任务 id 逗号分隔，kinds=txt,article,srt,md,audio,video,map,mapSvg,pdf 子集；
     *  layout=video（默认，按视频分文件夹）或 kind（按文件类型分文件夹，分组层级保留）；
     *  rootGroup=工作台当前打开的分组 id（zip 内分组路径相对该层级，缺省/0=顶层视角，父链拼到顶）；
     *  videoQ=视频清晰度档位上限（1080/720/480/360 缺省 720，仅链接任务生效）；
     *  videoFmt=视频容器 mp4/mkv/ts（缺省 mp4，仅链接任务）；audioFmt=音频 source/m4a/mp3/wav（缺省 source=源流直出保真，#63）；
     *  docFmt=文档类 txt/docx（缺省 txt，docx 由前端暂存）；
     *  zip 流式输出（浏览器直接落盘）。
     *  EventSource 式认证：a.href 下载无法带 Authorization 头，JWT 过滤器支持 access_token 查询参数 */
    @GetMapping("/batch-download")
    public void downloadZip(@AuthenticationPrincipal LoginUser user,
                            @RequestParam String ids,
                            @RequestParam String kinds,
                            @RequestParam(required = false) String layout,
                            @RequestParam(required = false) Long rootGroup,
                            @RequestParam(required = false) Integer videoQ,
                            @RequestParam(required = false, defaultValue = "mp4") String videoFmt,
                            @RequestParam(required = false, defaultValue = "m4a") String audioFmt,
                            @RequestParam(required = false, defaultValue = "txt") String docFmt,
                            HttpServletResponse response) throws Exception {
        batchDownloadService.streamZip(user, ids, kinds, layout, rootGroup, videoQ, videoFmt, audioFmt, docFmt, response);
    }

    /** 随手笔记保存请求（Markdown 正文） */
    public record QuickNoteReq(String content) {
    }
}
