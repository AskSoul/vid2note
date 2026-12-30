package com.vid2note.follow;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.task.dto.TaskVO;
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

/** 合集订阅（2026-12-26）：独立于创作者关注接口；全部按 user_id 校验归属。 */
@RestController
@RequestMapping("/api/follow")
public class CollectionFollowController {

    private final CollectionFollowService service;

    public CollectionFollowController(CollectionFollowService service) {
        this.service = service;
    }

    /** 粘贴合集/播放列表链接 → 解析元信息（不写库） */
    @PostMapping("/collections/resolve")
    public Result<CollectionDtos.ResolveVO> resolve(@AuthenticationPrincipal LoginUser user,
                                                    @RequestParam String url) {
        return Result.ok(service.resolve(user.id(), url));
    }

    @GetMapping("/collections")
    public Result<List<CollectionDtos.SubVO>> list(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(service.listSubs(user.id()));
    }

    @PostMapping("/collections")
    public Result<CollectionDtos.SubVO> add(@AuthenticationPrincipal LoginUser user,
                                            @RequestBody CollectionDtos.AddReq req) {
        return Result.ok(service.addCollection(user.id(), req));
    }

    @GetMapping("/collections/{id}")
    public Result<CollectionDtos.SubVO> get(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(service.getSub(user.id(), id));
    }

    /** 取消合集订阅；generatedTaskAction=none(默认)/move/delete，groupMode=merge(默认)/new */
    @DeleteMapping("/collections/{id}")
    public Result<Void> remove(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                               @RequestParam(required = false) String generatedTaskAction,
                               @RequestParam(required = false) String groupMode) {
        service.removeSub(user, id, generatedTaskAction, groupMode);
        return Result.ok(null);
    }

    @PostMapping("/collections/{id}/enabled")
    public Result<CollectionDtos.SubVO> setEnabled(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                                   @RequestParam boolean enabled) {
        return Result.ok(service.setEnabled(user.id(), id, enabled));
    }

    @PostMapping("/collections/{id}/check")
    public Result<CollectionDtos.CheckResult> check(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                                    @RequestParam(defaultValue = "false") boolean force) {
        return Result.ok(service.checkOne(user.id(), id, force));
    }

    @PostMapping("/collections/check-due")
    public Result<CollectionDtos.CheckDueResult> checkDue(@AuthenticationPrincipal LoginUser user,
                                                          @RequestParam(defaultValue = "false") boolean force) {
        return Result.ok(service.checkDue(user.id(), force));
    }

    @PostMapping("/collections/{id}/backfill")
    public Result<CollectionDtos.CheckResult> backfill(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                                       @RequestParam(defaultValue = "10") int n) {
        return Result.ok(service.backfillForUser(user.id(), id, n));
    }

    @GetMapping("/collections/{id}/entries")
    public Result<List<CollectionDtos.EntryVO>> entries(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                                         @RequestParam(defaultValue = "300") int limit) {
        return Result.ok(service.listEntries(user.id(), id, limit));
    }

    /** 合集详情页顶部「已生成的任务」网格 */
    @GetMapping("/collections/{id}/tasks")
    public Result<List<TaskVO>> tasks(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(service.listTasks(user.id(), id));
    }

    /** 标记合集条目状态：new=恢复新视频（清已查看）/ skipped=忽略 / viewed=设为已查看。 */
    @PostMapping("/collection-videos/{id}/state")
    public Result<Void> setVideoState(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                      @RequestParam String state) {
        service.setVideoState(user.id(), id, state);
        return Result.ok(null);
    }

    /** 批量标记某合集未读 new 为已查看：all=true 全部；否则只标该合集内 ids。 */
    @PostMapping("/collections/{id}/entries/mark-viewed")
    public Result<Integer> markEntriesViewed(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                             @RequestBody(required = false) FollowDtos.MarkViewedReq req) {
        List<Long> ids = req == null ? null : req.ids();
        boolean all = req != null && Boolean.TRUE.equals(req.all());
        return Result.ok(service.markCollectionViewed(user.id(), id, ids, all));
    }

    /** 批量标记当前用户所有合集未读 new 为已查看（all=true；可选 ids）。 */
    @PostMapping("/collections/mark-viewed")
    public Result<Integer> markAllCollectionsViewed(@AuthenticationPrincipal LoginUser user,
                                                    @RequestBody(required = false) FollowDtos.MarkViewedReq req) {
        List<Long> ids = req == null ? null : req.ids();
        boolean all = req != null && Boolean.TRUE.equals(req.all());
        return Result.ok(service.markAllCollectionsViewed(user.id(), ids, all));
    }

    @PostMapping("/collection-videos/{id}/create-task")
    public Result<Long> createTask(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                   @RequestParam(required = false) Long templateId) {
        return Result.ok(service.createTaskFromEntry(user.id(), user, id, templateId));
    }

    @PostMapping("/collections/{id}/skip-all")
    public Result<Integer> skipAll(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(service.skipAllNew(user.id(), id));
    }
}
