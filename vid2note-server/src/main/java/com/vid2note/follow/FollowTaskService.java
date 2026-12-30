package com.vid2note.follow;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.task.TaskGroup;
import com.vid2note.task.TaskGroupMapper;
import com.vid2note.task.TaskGroupService;
import com.vid2note.task.TaskService;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 订阅来源任务生命周期（2026-12-26）：
 * - 频道/合集点「生成」：按规范化视频 URL 去重复用已有任务，新建时写入 task_origin（已有 manual 任务保持不变）；
 * - 取消订阅：统计/处理可操作任务（移入工作台分组或删除），保护手动复用任务与仍被其它订阅/合集共用的任务。
 */
@Service
public class FollowTaskService {

    private static final Pattern BILI_BV = Pattern.compile("/video/(BV[0-9A-Za-z]{10})");
    private static final Pattern BILI_AV = Pattern.compile("/video/av(\\d+)");
    private static final Pattern BILI_PAGE = Pattern.compile("[?&]p=(\\d+)");
    private static final Pattern YT_V = Pattern.compile("[?&]v=([A-Za-z0-9_-]{6,})");
    private static final Pattern YT_SHORT = Pattern.compile("youtu\\.be/([A-Za-z0-9_-]{6,})");

    static final String KIND_CHANNEL = "channel";
    static final String KIND_COLLECTION = "collection";
    private static final String ACTION_NONE = "none";
    private static final String GROUP_MODE_MERGE = "merge";
    private static final int GROUP_NAME_MAX = 32;

    private final TaskService taskService;
    private final VideoTaskMapper taskMapper;
    private final SubscriptionVideoMapper subscriptionVideoMapper;
    private final CollectionVideoMapper collectionVideoMapper;
    private final TaskGroupMapper groupMapper;
    private final TaskGroupService taskGroupService;

    public FollowTaskService(TaskService taskService, VideoTaskMapper taskMapper,
                             SubscriptionVideoMapper subscriptionVideoMapper,
                             CollectionVideoMapper collectionVideoMapper,
                             TaskGroupMapper groupMapper, TaskGroupService taskGroupService) {
        this.taskService = taskService;
        this.taskMapper = taskMapper;
        this.subscriptionVideoMapper = subscriptionVideoMapper;
        this.collectionVideoMapper = collectionVideoMapper;
        this.groupMapper = groupMapper;
        this.taskGroupService = taskGroupService;
    }

    /* ==================== 生成任务：URL 去重 + 来源标记 ==================== */

    /** 频道/合集条目生成任务：同一规范化 URL 已有未删除任务则复用（保持原来源，manual 仍是 manual） */
    public long createTaskFromFollow(LoginUser user, String platform, String videoUrl, Long templateId,
                                     String origin) {
        Long existing = findExistingTask(user.id(), platform, videoUrl);
        if (existing != null) return existing;
        return taskService.createFollowLinkTask(user, videoUrl, templateId, origin).id();
    }

    public Long findExistingTask(long userId, String platform, String rawUrl) {
        String key = normalizeVideoKey(platform, rawUrl);
        List<VideoTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .eq(VideoTask::getPlatform, platform)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .isNotNull(VideoTask::getSourceUrl));
        if (tasks == null) return null;
        for (VideoTask t : tasks) {
            if (key.equals(normalizeVideoKey(platform, t.getSourceUrl()))) return t.getId();
        }
        return null;
    }

    static String normalizeVideoKey(String platform, String rawUrl) {
        String u = rawUrl == null ? "" : rawUrl.trim();
        String extracted = Platforms.extractUrl(u);
        if (extracted != null) u = extracted;
        if (Platforms.BILIBILI.equals(platform)) {
            Matcher bv = BILI_BV.matcher(u);
            if (bv.find()) return "bili:" + bv.group(1) + pageSuffix(u);
            Matcher av = BILI_AV.matcher(u);
            if (av.find()) return "bili:av" + av.group(1) + pageSuffix(u);
        } else if (Platforms.YOUTUBE.equals(platform)) {
            Matcher v = YT_V.matcher(u);
            if (v.find()) return "yt:" + v.group(1);
            Matcher sh = YT_SHORT.matcher(u);
            if (sh.find()) return "yt:" + sh.group(1);
        }
        return platform + ":" + u.toLowerCase(Locale.ROOT);
    }

    private static String pageSuffix(String url) {
        Matcher m = BILI_PAGE.matcher(url);
        if (!m.find()) return "";
        int p = Integer.parseInt(m.group(1));
        return p > 1 ? "#p" + p : "";
    }

    /* ==================== 取消订阅：可操作任务统计/处理 ==================== */

    /** 频道订阅可操作任务数（弹窗展示；不含已删除/manual 复用/仍被其它订阅合集共用） */
    public int countChannelGeneratedTasks(long userId, long subId) {
        return actionableTasks(userId, KIND_CHANNEL, subId).size();
    }

    public int countCollectionGeneratedTasks(long userId, long collectionSubId) {
        return actionableTasks(userId, KIND_COLLECTION, collectionSubId).size();
    }

    /** 取消频道订阅前处理已生成任务（须在删除订阅/条目前、事务内调用） */
    public void handleChannelCancel(LoginUser user, CreatorSubscription sub, String action, String groupMode) {
        handleCancel(user, KIND_CHANNEL, sub.getId(), displayName(sub.getCreatorName(), sub.getCreatorUid(), "频道"),
                action, groupMode);
    }

    /** 取消合集订阅前处理已生成任务（须在删除订阅/条目前、事务内调用） */
    public void handleCollectionCancel(LoginUser user, CollectionSubscription sub, String action, String groupMode) {
        handleCancel(user, KIND_COLLECTION, sub.getId(),
                displayName(sub.getCollectionName(), sub.getCollectionId(), "合集"), action, groupMode);
    }

    private void handleCancel(LoginUser user, String kind, long selfId, String displayName,
                              String action, String groupMode) {
        String act = normalizeAction(action);
        String mode = normalizeGroupMode(groupMode);
        if (ACTION_NONE.equals(act)) return;
        List<VideoTask> candidates = actionableTasks(user.id(), kind, selfId);
        if (candidates.isEmpty()) return;
        if ("delete".equals(act)) {
            for (VideoTask t : candidates) taskService.delete(user, t.getId());
            return;
        }
        moveToWorkbench(user, displayName, candidates, mode);
    }

    private static String normalizeAction(String action) {
        String a = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        if (a.isEmpty() || "keep".equals(a) || ACTION_NONE.equals(a)) return ACTION_NONE;
        if ("move".equals(a) || "delete".equals(a)) return a;
        throw new BizException("不支持的任务处理方式：" + action);
    }

    private static String normalizeGroupMode(String groupMode) {
        String m = groupMode == null ? "" : groupMode.trim().toLowerCase(Locale.ROOT);
        if (m.isEmpty() || GROUP_MODE_MERGE.equals(m)) return GROUP_MODE_MERGE;
        if ("new".equals(m)) return m;
        throw new BizException("不支持的分组方式：" + groupMode);
    }

    private List<Long> linkedTaskIds(String kind, long selfId) {
        Set<Long> ids = new LinkedHashSet<>();
        if (KIND_CHANNEL.equals(kind)) {
            List<SubscriptionVideo> rows = subscriptionVideoMapper.selectList(
                    new LambdaQueryWrapper<SubscriptionVideo>()
                            .eq(SubscriptionVideo::getSubscriptionId, selfId)
                            .isNotNull(SubscriptionVideo::getTaskId));
            if (rows != null) for (SubscriptionVideo v : rows) ids.add(v.getTaskId());
        } else {
            List<CollectionVideo> rows = collectionVideoMapper.selectList(
                    new LambdaQueryWrapper<CollectionVideo>()
                            .eq(CollectionVideo::getCollectionSubscriptionId, selfId)
                            .isNotNull(CollectionVideo::getTaskId));
            if (rows != null) for (CollectionVideo v : rows) ids.add(v.getTaskId());
        }
        return new ArrayList<>(ids);
    }

    private List<VideoTask> actionableTasks(long userId, String kind, long selfId) {
        List<Long> ids = linkedTaskIds(kind, selfId);
        if (ids.isEmpty()) return List.of();
        List<VideoTask> tasks = taskMapper.selectBatchIds(ids);
        if (tasks == null || tasks.isEmpty()) return List.of();
        List<VideoTask> out = new ArrayList<>();
        for (VideoTask t : tasks) {
            if (isActionable(userId, t, kind, selfId)) out.add(t);
        }
        out.sort(Comparator.comparing(VideoTask::getId, Comparator.nullsLast(Comparator.naturalOrder())));
        return out;
    }

    private boolean isActionable(long userId, VideoTask t, String kind, long selfId) {
        if (t == null || t.getUserId() == null || t.getUserId() != userId) return false;
        if (TaskStatus.DELETED.equals(t.getStatus())) return false;
        String origin = t.getTaskOrigin();
        if (!VideoTask.ORIGIN_CHANNEL.equals(origin) && !VideoTask.ORIGIN_COLLECTION.equals(origin)) {
            return false; // manual 复用任务/旧普通任务不受取消订阅影响
        }
        return !hasOtherReference(t.getId(), kind, selfId);
    }

    /** 是否仍被其它订阅/合集引用（共用的任务留在原订阅体系，等最后一个来源取消再处理） */
    private boolean hasOtherReference(Long taskId, String kind, long selfId) {
        LambdaQueryWrapper<SubscriptionVideo> sv = new LambdaQueryWrapper<SubscriptionVideo>()
                .eq(SubscriptionVideo::getTaskId, taskId);
        if (KIND_CHANNEL.equals(kind)) sv.ne(SubscriptionVideo::getSubscriptionId, selfId);
        if (positive(subscriptionVideoMapper.selectCount(sv))) return true;
        LambdaQueryWrapper<CollectionVideo> cv = new LambdaQueryWrapper<CollectionVideo>()
                .eq(CollectionVideo::getTaskId, taskId);
        if (KIND_COLLECTION.equals(kind)) cv.ne(CollectionVideo::getCollectionSubscriptionId, selfId);
        return positive(collectionVideoMapper.selectCount(cv));
    }

    private static boolean positive(Long n) {
        return n != null && n > 0;
    }

    /* ==================== 移入工作台分组 ==================== */

    private void moveToWorkbench(LoginUser user, String displayName, List<VideoTask> candidates, String mode) {
        List<VideoTask> ungrouped = candidates.stream().filter(t -> t.getGroupId() == null).toList();
        if (!ungrouped.isEmpty()) assignWorkbenchGroup(user, displayName, ungrouped, mode);
        clearOrigin(candidates);
    }

    private void assignWorkbenchGroup(LoginUser user, String displayName, List<VideoTask> ungrouped, String mode) {
        String base = groupBaseName(displayName);
        TaskGroup same = findWorkbenchGroup(user.id(), base);
        if (GROUP_MODE_MERGE.equals(mode) && same != null) {
            appendToGroup(user, same, ungrouped);
            return;
        }
        String name = same == null ? base : uniqueGroupName(user.id(), base);
        List<Long> ids = ungrouped.stream().map(VideoTask::getId).toList();
        taskGroupService.createGroup(user, name, ids, null, TaskGroup.SCOPE_WORKBENCH);
    }

    private void appendToGroup(LoginUser user, TaskGroup group, List<VideoTask> tasks) {
        int maxOrder = maxLayerOrder(user.id(), group.getId());
        int order = maxOrder + 1;
        LocalDateTime now = LocalDateTime.now();
        for (VideoTask t : tasks) {
            taskMapper.update(null, new LambdaUpdateWrapper<VideoTask>()
                    .eq(VideoTask::getId, t.getId())
                    .set(VideoTask::getGroupId, group.getId())
                    .set(VideoTask::getBoardOrder, order++)
                    .set(VideoTask::getUpdatedAt, now));
        }
    }

    private int maxLayerOrder(long userId, long groupId) {
        int max = 0;
        List<VideoTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .eq(VideoTask::getGroupId, groupId));
        if (tasks != null) {
            for (VideoTask t : tasks) if (t.getBoardOrder() != null) max = Math.max(max, t.getBoardOrder());
        }
        List<TaskGroup> children = groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId)
                .eq(TaskGroup::getScope, TaskGroup.SCOPE_WORKBENCH)
                .eq(TaskGroup::getParentId, groupId));
        if (children != null) {
            for (TaskGroup g : children) if (g.getBoardOrder() != null) max = Math.max(max, g.getBoardOrder());
        }
        return max;
    }

    private TaskGroup findWorkbenchGroup(long userId, String name) {
        List<TaskGroup> list = groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId)
                .eq(TaskGroup::getScope, TaskGroup.SCOPE_WORKBENCH)
                .eq(TaskGroup::getName, name)
                .orderByAsc(TaskGroup::getId));
        if (list == null || list.isEmpty()) return null;
        return list.stream().filter(g -> g.getParentId() == null).findFirst().orElse(list.get(0));
    }

    private String uniqueGroupName(long userId, String base) {
        for (int i = 2; ; i++) {
            String suffix = " (" + i + ")";
            String prefix = base.length() <= GROUP_NAME_MAX - suffix.length()
                    ? base : base.substring(0, GROUP_NAME_MAX - suffix.length());
            String candidate = prefix + suffix;
            if (findWorkbenchGroup(userId, candidate) == null) return candidate;
        }
    }

    private void clearOrigin(List<VideoTask> tasks) {
        List<Long> ids = tasks.stream().map(VideoTask::getId).toList();
        if (ids.isEmpty()) return;
        taskMapper.update(null, new LambdaUpdateWrapper<VideoTask>()
                .in(VideoTask::getId, ids)
                .set(VideoTask::getTaskOrigin, VideoTask.ORIGIN_MANUAL)
                .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
    }

    private static String groupBaseName(String displayName) {
        String n = displayName == null ? "" : displayName.trim();
        if (n.isEmpty()) n = "订阅任务";
        return n.length() <= GROUP_NAME_MAX ? n : n.substring(0, GROUP_NAME_MAX);
    }

    private static String displayName(String primary, String fallback, String kindLabel) {
        if (primary != null && !primary.isBlank()) return primary.trim();
        if (fallback != null && !fallback.isBlank()) return fallback.trim();
        return kindLabel;
    }
}
