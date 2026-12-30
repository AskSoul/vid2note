package com.vid2note.follow;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 关注/追更（#47，员工侧内容生产工具）。
 * 买家用 guardRole 导回 /library（前端），后端此处只认 staff（Controller 层不额外拦，
 * 因为所有查询都以 user_id 限定，买家即使直调也只会看到自己的空数据）。
 */
@RestController
@RequestMapping("/api/follow")
public class FollowController {

    private final FollowService service;
    private final CollectionFollowService collectionService;

    public FollowController(FollowService service, CollectionFollowService collectionService) {
        this.service = service;
        this.collectionService = collectionService;
    }

    /** 关注列表（含各自 new 计数；includeCollectionVideos=false 时未读数排除已在订阅合集里的视频） */
    @GetMapping("/subs")
    public Result<List<FollowDtos.SubVO>> listSubs(@AuthenticationPrincipal LoginUser user,
                                                   @RequestParam(defaultValue = "false") boolean includeCollectionVideos) {
        return Result.ok(service.listSubsWithVisibility(user.id(), includeCollectionVideos));
    }

    /** 新增关注（backfill>0 时同时回填最近 N 条） */
    @PostMapping("/subs")
    public Result<FollowDtos.SubVO> addSub(@AuthenticationPrincipal LoginUser user,
                                           @RequestBody FollowDtos.AddReq req) {
        return Result.ok(service.addSub(user.id(), req));
    }

    /** 取消订阅；generatedTaskAction=none(默认，兼容旧客户端)/move(移入工作台分组)/delete(同时删除任务) */
    @DeleteMapping("/subs/{id}")
    public Result<Void> removeSub(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                  @RequestParam(required = false) String generatedTaskAction,
                                  @RequestParam(required = false) String groupMode) {
        service.removeSub(user, id, generatedTaskAction, groupMode);
        return Result.ok(null);
    }

    /** 启用/停用（停用后进页不检查） */
    @PostMapping("/subs/{id}/enabled")
    public Result<FollowDtos.SubVO> setEnabled(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                               @RequestParam boolean enabled) {
        return Result.ok(service.setEnabled(user.id(), id, enabled));
    }

    /** 检查单个订阅（前端串行调用，间隔 1.5s；冷却是 10 分钟） */
    @PostMapping("/subs/{id}/check")
    public Result<FollowDtos.CheckResult> check(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                                @RequestParam(defaultValue = "false") boolean force) {
        return Result.ok(service.checkOne(user.id(), id, force));
    }

    /**
     * 批量检查所有「冷却已过」的启用订阅（2026-12-11 提速）：
     * 订阅页进页自动检查、进入工作台时的后台检查（设置开关控制）共用。
     * B站串行限频、YouTube 并行；单个失败不影响其它（见 results[].error）。
     */
    @PostMapping("/subs/check-due")
    public Result<FollowDtos.CheckDueResult> checkDue(@AuthenticationPrincipal LoginUser user,
                                                      @RequestParam(defaultValue = "false") boolean force) {
        return Result.ok(service.checkDue(user.id(), force));
    }

    /** 存量补全：补齐该订阅下缺时长/发布时间的条目（2026-12-06，修复旧 YouTube 数据） */
    @PostMapping("/subs/{id}/enrich-missing")
    public Result<Integer> enrichMissing(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                         @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(service.enrichMissing(user.id(), id, limit));
    }

    /** 回填最近 N 条（用户在关注项上主动点） */
    @PostMapping("/subs/{id}/backfill")
    public Result<FollowDtos.CheckResult> backfill(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                                    @RequestParam(defaultValue = "10") int n) {
        return Result.ok(service.backfillForUser(user.id(), id, n));
    }

    /** 收件箱（全部条目，含已处理；前端分区） */
    /** 动态收件箱（2026-12-06 改版：queued 不再返回；skipped 只返回最近 30 天；附带已收起条数） */
    @GetMapping("/inbox")
    public Result<FollowDtos.InboxVO> inbox(@AuthenticationPrincipal LoginUser user,
                                            @RequestParam(defaultValue = "200") int limit,
                                            @RequestParam(defaultValue = "false") boolean includeCollectionVideos) {
        return Result.ok(service.listInbox(user.id(), limit, includeCollectionVideos));
    }

    /** 顶栏角标 */
    @GetMapping("/badge")
    public Result<FollowDtos.BadgeVO> badge(@AuthenticationPrincipal LoginUser user,
                                            @RequestParam(defaultValue = "false") boolean includeCollectionVideos) {
        return Result.ok(new FollowDtos.BadgeVO(service.newCount(user.id(), includeCollectionVideos),
                collectionService.newCount(user.id())));
    }

    /** 标记某条状态：new=恢复为新视频（清已查看）/ skipped=忽略 / viewed=设为已查看（仅 new 可设）。 */
    @PostMapping("/videos/{id}/state")
    public Result<Void> setVideoState(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                      @RequestParam String state) {
        service.setVideoState(user.id(), id, state);
        return Result.ok(null);
    }

    /** 批量标记动态收件箱未读 new 为已查看：all=true 全部；否则只标 ids（当前用户归属内）。 */
    @PostMapping("/inbox/mark-viewed")
    public Result<Integer> markInboxViewed(@AuthenticationPrincipal LoginUser user,
                                           @RequestBody(required = false) FollowDtos.MarkViewedReq req) {
        List<Long> ids = req == null ? null : req.ids();
        boolean all = req != null && Boolean.TRUE.equals(req.all());
        return Result.ok(service.markInboxViewed(user.id(), ids, all));
    }

    /** 用该条创建任务（用户点「生成」）。
     *  templateId（2026-12-08 用户需求）：总结模板。null/0=标准总结；-1=灵活总结；>0=自定义（-2/-3 已下线按标准总结处理）。
     *  来源=前端「生成时选模板」弹窗（设置→常规开关控制是否弹；关时前端不传→走标准总结）。 */
    @PostMapping("/videos/{id}/create-task")
    public Result<Long> createTask(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                   @RequestParam(required = false) Long templateId) {
        return Result.ok(service.createTaskFromVideo(user.id(), user, id, templateId));
    }

    /** 把该订阅的全部新条目标为忽略 */
    @PostMapping("/subs/{id}/skip-all")
    public Result<Integer> skipAll(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(service.skipAllNew(user.id(), id));
    }

    /**
     * 粘贴链接 → 创作者信息（2026-12-05-5/-6：支持创作者主页链接与单个视频链接，均回填平台/ID/名称）。
     * 返回 platform + creatorUid + creatorName + avatar，前端据此预填关注确认弹窗。
     */
    /** 某订阅的回填历史（2026-12-05-13：频道页展示，与动态收件箱分开） */
    @GetMapping("/subs/{id}/backlog")
    public Result<List<FollowDtos.VideoVO>> backlog(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                                    @RequestParam(defaultValue = "100") int limit) {
        return Result.ok(service.listBacklog(user.id(), id, limit));
    }

    /** 编辑订阅的展示信息（2026-12-05-8：可改名称与头像；不改 platform/creatorUid） */
    @org.springframework.web.bind.annotation.PutMapping("/subs/{id}")
    public Result<FollowDtos.SubVO> updateSub(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                              @RequestBody FollowDtos.UpdateSubReq req) {
        return Result.ok(service.updateSub(user.id(), id, req.creatorName(), req.avatar()));
    }

    /** 频道排序（2026-12-05-7：拖动改变顺序，传完整 id 序列） */
    @PostMapping("/subs/reorder")
    public Result<Void> reorder(@AuthenticationPrincipal LoginUser user, @RequestBody java.util.List<Long> ids) {
        service.reorder(user.id(), ids);
        return Result.ok(null);
    }

    /** 置顶 / 取消置顶 */
    @PostMapping("/subs/{id}/pin")
    public Result<Void> pin(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                            @RequestParam boolean pinned) {
        service.setPinned(user.id(), id, pinned);
        return Result.ok(null);
    }

    @PostMapping("/resolve-creator")
    public Result<FollowDtos.ResolveCreatorVO> resolveCreator(@AuthenticationPrincipal LoginUser user,
                                                              @RequestParam String url) {
        return Result.ok(service.resolveCreator(user.id(), url));
    }
}