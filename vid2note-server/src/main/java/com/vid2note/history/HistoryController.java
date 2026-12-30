package com.vid2note.history;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.task.TaskService;
import com.vid2note.task.VideoTask;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 观看历史（2026-11-13，使用+用户两场景）：登录即可（个人数据）。
 * 写路径用 TaskService.readableTask 校验（own 或平台已上架=可学任务即可记录，买家学习平台素材也留历史）；
 * 列表/删除只看自己的行。已下架/删除任务的历史行保留（任务不存在时前端点击提示）。
 */
@RestController
@RequestMapping("/api/history")
public class HistoryController {

    private final WatchHistoryMapper historyMapper;
    private final com.vid2note.task.VideoTaskMapper taskMapper;
    private final TaskService taskService;

    public HistoryController(WatchHistoryMapper historyMapper,
                             com.vid2note.task.VideoTaskMapper taskMapper,
                             TaskService taskService) {
        this.historyMapper = historyMapper;
        this.taskMapper = taskMapper;
        this.taskService = taskService;
    }

    /** deltaSeconds=距上次上报的净播放秒数（仅真实播放态累计，前端锚点口径）；fresh=本次会话首次起播（play_count+1）。
     *  老客户端不带新字段=行为完全兼容（null 跳过计数逻辑）。 */
    public record ReportReq(Long taskId, Double position, Double duration, String device,
                            Double deltaSeconds, Boolean fresh) {
    }

    /** 历史行 VO（title=display_title 优先；coverUrl=远程平台封面原值，前端走 cover-proxy；
     *  authorName/platform=任务作者与来源平台（2026-12-17 历史页参考图二改版：作者行/来源展示）） */
    public record HistoryItemVO(long taskId, String title, String coverUrl, Double duration,
                                Double position, LocalDateTime watchedAt, String device,
                                String authorName, String platform) {
    }

    /** 上报观看进度：upsert（同用户同任务唯一，更新 position/duration/device/watched_at） */
    @PostMapping
    public Result<Void> report(@AuthenticationPrincipal LoginUser user, @RequestBody ReportReq req) {
        if (req.taskId() == null) {
            throw new com.vid2note.common.exception.BizException("taskId 不能为空");
        }
        // 平台可学任务即可记录（买家看平台素材也留历史；别人的私有任务拒绝）
        taskService.readableTask(user, req.taskId());
        WatchHistory h = historyMapper.selectOne(new LambdaQueryWrapper<WatchHistory>()
                .eq(WatchHistory::getUserId, user.id())
                .eq(WatchHistory::getTaskId, req.taskId()));
        if (h == null) {
            h = new WatchHistory();
            h.setUserId(user.id());
            h.setTaskId(req.taskId());
        }
        if (req.position() != null && req.position() >= 0) {
            h.setPositionSeconds(req.position());
        }
        if (req.duration() != null && req.duration() > 0) {
            h.setDurationSeconds(req.duration());
        }
        if (req.device() != null && !req.device().isBlank()) {
            h.setDevice(req.device().trim());
        }
        // 观看计数（2026-11-16 管理后台数据分析）：fresh 起播+1；净播放秒数累加，单次封顶 30s
        //（节流 15s 的双倍余量，防异常值/重复上报；老客户端不带字段=null 跳过）
        if (Boolean.TRUE.equals(req.fresh())) {
            h.setPlayCount((h.getPlayCount() == null ? 0 : h.getPlayCount()) + 1);
        }
        if (req.deltaSeconds() != null && req.deltaSeconds() > 0) {
            h.setWatchedSeconds((h.getWatchedSeconds() == null ? 0 : h.getWatchedSeconds())
                    + Math.min(30, req.deltaSeconds()));
        }
        h.setWatchedAt(LocalDateTime.now());
        if (h.getId() == null) {
            historyMapper.insert(h);
        } else {
            historyMapper.updateById(h);
        }
        return Result.ok();
    }

    /** 我的历史（50/页，最近观看倒序）：两步查询组装任务信息（title=display_title 优先） */
    @GetMapping
    public Result<PageVO> list(@AuthenticationPrincipal LoginUser user,
                               @RequestParam(defaultValue = "1") int page) {
        Page<WatchHistory> p = historyMapper.selectPage(new Page<>(Math.max(page, 1), 50),
                new LambdaQueryWrapper<WatchHistory>()
                        .eq(WatchHistory::getUserId, user.id())
                        .orderByDesc(WatchHistory::getWatchedAt)
                        .orderByDesc(WatchHistory::getId));
        List<Long> taskIds = p.getRecords().stream().map(WatchHistory::getTaskId).distinct().toList();
        Map<Long, VideoTask> tasks = taskIds.isEmpty() ? Map.of()
                : taskMapper.selectBatchIds(taskIds).stream()
                        .collect(Collectors.toMap(VideoTask::getId, Function.identity()));
        List<HistoryItemVO> items = new ArrayList<>(p.getRecords().size());
        for (WatchHistory h : p.getRecords()) {
            VideoTask t = tasks.get(h.getTaskId());
            String title = t == null ? null
                    : (t.getDisplayTitle() != null && !t.getDisplayTitle().isBlank() ? t.getDisplayTitle() : t.getTitle());
            items.add(new HistoryItemVO(h.getTaskId(), title,
                    t == null ? null : t.getCoverUrl(),
                    h.getDurationSeconds() != null ? h.getDurationSeconds()
                            : (t == null || t.getDuration() == null ? null : t.getDuration().doubleValue()),
                    h.getPositionSeconds(), h.getWatchedAt(), h.getDevice(),
                    t == null ? null : t.getAuthorName(),
                    t == null ? null : t.getPlatform()));
        }
        return Result.ok(new PageVO(items, p.getCurrent(), p.getPages(), p.getTotal()));
    }

    public record PageVO(List<HistoryItemVO> records, long current, long pages, long total) {
    }

    /** 删除单条（按 taskId；只删自己的行） */
    @DeleteMapping("/{taskId}")
    public Result<Void> removeOne(@AuthenticationPrincipal LoginUser user, @PathVariable long taskId) {
        historyMapper.delete(new LambdaQueryWrapper<WatchHistory>()
                .eq(WatchHistory::getUserId, user.id())
                .eq(WatchHistory::getTaskId, taskId));
        return Result.ok();
    }

    /** 清空我的全部历史 */
    @DeleteMapping
    public Result<Void> clearAll(@AuthenticationPrincipal LoginUser user) {
        historyMapper.delete(new LambdaQueryWrapper<WatchHistory>()
                .eq(WatchHistory::getUserId, user.id()));
        return Result.ok();
    }
}
