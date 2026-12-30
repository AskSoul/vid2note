package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.vid2note.auth.LoginUser;
import com.vid2note.follow.CreatorSubscriptionMapper;
import com.vid2note.task.dto.CategoryCountsVO;
import com.vid2note.task.dto.TaskVO;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 任务列表/分类计数查询（2026-12-25 T6 从 TaskService 拆出；行为不变）。 */
@Service
public class TaskQueryService {

    private final VideoTaskMapper taskMapper;
    private final ObjectProvider<CreatorSubscriptionMapper> subscriptionMapperProvider;
    private final TaskVoAssembler voMapper;

    public TaskQueryService(VideoTaskMapper taskMapper,
                            ObjectProvider<CreatorSubscriptionMapper> subscriptionMapperProvider,
                            TaskVoAssembler voMapper) {
        this.taskMapper = taskMapper;
        this.subscriptionMapperProvider = subscriptionMapperProvider;
        this.voMapper = voMapper;
    }

    /** 分类下拉计数（2026-12-04 #48）：忽略 categoryId 自身聚合，未分类单独 none 桶。 */
    public CategoryCountsVO categoryCounts(LoginUser user, TaskCategoryQuery q) {
        String status = q.status();
        String platforms = q.platforms();
        String authorId = q.authorId();
        LambdaQueryWrapper<VideoTask> qw = new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .ne(VideoTask::getStatus, TaskStatus.DELETED);
        applyStatusFilter(qw, status);
        if (q.archived() != null) {
            qw.eq(VideoTask::getArchived, Boolean.TRUE.equals(q.archived()) ? 1 : 0);
        }
        if (platforms != null && !platforms.isBlank()) {
            List<String> list = Arrays.stream(platforms.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList();
            if (!list.isEmpty()) {
                qw.in(VideoTask::getPlatform, list);
            }
        }
        if (authorId != null && !authorId.isBlank()) {
            qw.eq(VideoTask::getAuthorId, authorId);
        }
        applyOriginFilter(qw, q.taskOrigin());
        if (q.excludeSubscribedCreators()) {
            applyExcludeSubscribed(qw, user.id());
        }
        if (q.excludeCollectionTasks()) {
            applyExcludeCollectionTasks(qw, user.id());
        }
        List<VideoTask> rows = taskMapper.selectList(qw);
        Map<Long, Long> counts = new HashMap<>();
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

    private static void applyStatusFilter(LambdaQueryWrapper<VideoTask> qw, String status) {
        if (status == null || status.isBlank() || "ALL".equals(status)) {
            return;
        }
        if ("PROCESSING".equals(status)) {
            qw.in(VideoTask::getStatus, "PENDING", "DOWNLOADING", "TRANSCRIBING", "SUMMARIZING", "MINDMAPPING");
        } else {
            qw.eq(VideoTask::getStatus, status);
        }
    }

    /** 任务分页列表（authorId 频道过滤 + excludeSubscribedCreators 工作台显示开关） */
    public Page<TaskVO> page(LoginUser user, TaskPageQuery q) {
        LambdaQueryWrapper<VideoTask> qw = new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .orderByDesc(VideoTask::getCreatedAt);
        if (q.status() != null && !q.status().isBlank() && !"ALL".equals(q.status())) {
            qw.eq(VideoTask::getStatus, q.status());
        }
        if (q.archived() != null) {
            qw.eq(VideoTask::getArchived, Boolean.TRUE.equals(q.archived()) ? 1 : 0);
        }
        if (q.categoryId() != null) {
            if (q.categoryId() == -1) {
                qw.isNull(VideoTask::getCategoryId);
            } else {
                qw.eq(VideoTask::getCategoryId, q.categoryId());
            }
        }
        if (q.authorId() != null && !q.authorId().isBlank()) {
            qw.eq(VideoTask::getAuthorId, q.authorId());
        }
        applyOriginFilter(qw, q.taskOrigin());
        if (q.excludeSubscribedCreators()) {
            applyExcludeSubscribed(qw, user.id());
        }
        if (q.excludeCollectionTasks()) {
            applyExcludeCollectionTasks(qw, user.id());
        }
        Page<VideoTask> p = taskMapper.selectPage(new Page<>(q.page(), Math.min(q.size(), 100)), qw);
        Page<TaskVO> out = new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        out.setRecords(p.getRecords().stream().map(voMapper::toVO).toList());
        return out;
    }

    /** 任务来源过滤（2026-12-26）：工作台普通列表传 manual，频道模式/笔记页不传保持兼容 */
    private static void applyOriginFilter(LambdaQueryWrapper<VideoTask> qw, String origin) {
        if (origin != null && !origin.isBlank()) {
            qw.eq(VideoTask::getTaskOrigin, origin.trim().toLowerCase());
        }
    }

    /**
     * 「工作台显示订阅创作者的任务」开关的查询级排除（NULL 安全）：
     * `IS NULL OR NOT IN (...)`，避免 SQL 三值逻辑把 author_id 为 NULL 的任务整批过滤。
     */
    private void applyExcludeSubscribed(LambdaQueryWrapper<VideoTask> qw, long userId) {
        CreatorSubscriptionMapper sm = subscriptionMapperProvider.getIfAvailable();
        List<String> subscribed = sm == null ? List.of() : sm.listCreatorUids(userId);
        if (subscribed.isEmpty()) return;
        final List<String> subs = subscribed;
        qw.and(w -> w.isNull(VideoTask::getAuthorId)
                .or(o -> o.notIn(VideoTask::getAuthorId, subs)));
    }

    /**
     * 「工作台显示合集视频的任务」开关的查询级排除（NULL 安全）：
     * 任务由订阅合集条目点「生成」创建时 collection_video.task_id 会回写该任务，
     * 这里按当前用户的合集订阅关联做 NOT EXISTS，未关联任何合集条目的普通任务全部保留。
     */
    private void applyExcludeCollectionTasks(LambdaQueryWrapper<VideoTask> qw, long userId) {
        qw.apply("NOT EXISTS (SELECT 1 FROM collection_video cv "
                + "JOIN collection_subscription cs ON cs.id = cv.collection_subscription_id "
                + "WHERE cs.user_id = {0} AND cv.task_id = video_task.id)", userId);
    }
}
