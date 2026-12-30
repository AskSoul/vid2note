package com.vid2note.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.ai.AiChatService.ChatContext;
import com.vid2note.task.TaskCategory;
import com.vid2note.task.TaskCategoryMapper;
import com.vid2note.task.TaskGroup;
import com.vid2note.task.TaskGroupMapper;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.vid2note.ai.AiChatToolSupport.clamp;
import static com.vid2note.ai.AiChatToolSupport.fmtToolTs;
import static com.vid2note.ai.AiChatToolSupport.parseArgs;
import static com.vid2note.ai.AiChatToolSupport.safe;
import static com.vid2note.ai.AiChatToolSupport.text;

/**
 * AI 只读工具 query_tasks 实现（2026-12-26 从 AiChatReadTools 拆出，原超限函数已拆至阈值内）：
 * 工作台范围只统计普通任务（task_origin=manual）；频道页按 author_id；all/archived 不过滤来源。
 */
@Component
class AiTaskQuerySupport {

    private final VideoTaskMapper taskMapper;
    private final TaskCategoryMapper categoryMapper;
    private final TaskGroupMapper groupMapper;
    private final ObjectMapper om;

    AiTaskQuerySupport(VideoTaskMapper taskMapper, TaskCategoryMapper categoryMapper,
                       TaskGroupMapper groupMapper, ObjectMapper om) {
        this.taskMapper = taskMapper;
        this.categoryMapper = categoryMapper;
        this.groupMapper = groupMapper;
        this.om = om;
    }

    private record QueryScope(String mode, boolean archivedView, String channelUid, String channelName) {
    }

    String execQueryTasks(long userId, String arguments, ChatContext ctx) {
        JsonNode args = parseArgs(om, arguments);
        QueryScope scope = resolveScope(args, ctx);
        List<VideoTask> all = loadTasks(userId, scope, args);
        StringBuilder sb = new StringBuilder(buildSummaryHeader(all, scope));
        if (flag(args, "count_only")) {
            appendTaskTaxonomy(sb, userId);
            return sb.toString();
        }
        appendTaskLines(sb, userId, all, limitOf(args));
        appendTaskTaxonomy(sb, userId);
        return sb.toString();
    }

    private static QueryScope resolveScope(JsonNode args, ChatContext ctx) {
        Map<?, ?> ctxData = ctx != null && ctx.data() instanceof Map<?, ?> m ? m : Map.of();
        Map<?, ?> ctxScope = ctxData.get("scope") instanceof Map<?, ?> m ? m : Map.of();
        String scopeArg = text(args, "scope");
        String page = ctx == null ? "" : safe(ctx.page());
        String mode;
        if ("all".equalsIgnoreCase(scopeArg)) {
            mode = "all";
        } else if ("archived".equalsIgnoreCase(scopeArg)) {
            mode = "archived";
        } else if ("workbench".equals(page)) {
            mode = "channel".equals(String.valueOf(ctxScope.get("mode"))) ? "channel" : "workbench";
        } else {
            mode = "all";
        }
        String uid = ctxScope.get("channelUid") == null ? "" : String.valueOf(ctxScope.get("channelUid"));
        String name = ctxScope.get("channelName") == null ? "" : String.valueOf(ctxScope.get("channelName"));
        return new QueryScope(mode, Boolean.TRUE.equals(ctxScope.get("archivedView")), uid, name);
    }

    private List<VideoTask> loadTasks(long userId, QueryScope scope, JsonNode args) {
        LambdaQueryWrapper<VideoTask> qw = new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED);
        applyScope(qw, scope);
        applyArgFilters(qw, args);
        qw.orderByDesc(VideoTask::getCreatedAt);
        List<VideoTask> all = taskMapper.selectList(qw);
        String category = text(args, "category");
        return category == null ? all : filterByCategory(userId, all, category);
    }

    private static void applyScope(LambdaQueryWrapper<VideoTask> qw, QueryScope scope) {
        if ("workbench".equals(scope.mode())) {
            qw.eq(VideoTask::getArchived, scope.archivedView() ? 1 : 0)
                    .eq(VideoTask::getTaskOrigin, VideoTask.ORIGIN_MANUAL);
        } else if ("channel".equals(scope.mode())) {
            qw.eq(VideoTask::getArchived, scope.archivedView() ? 1 : 0);
            if (!scope.channelUid().isBlank()) qw.eq(VideoTask::getAuthorId, scope.channelUid());
        } else if ("archived".equals(scope.mode())) {
            qw.eq(VideoTask::getArchived, 1);
        }
    }

    private static void applyArgFilters(LambdaQueryWrapper<VideoTask> qw, JsonNode args) {
        String status = text(args, "status");
        if (status != null) {
            if ("PROCESSING".equalsIgnoreCase(status) || "处理中".equals(status)) {
                qw.in(VideoTask::getStatus, TaskStatus.PROCESSING);
            } else {
                qw.eq(VideoTask::getStatus, status.toUpperCase());
            }
        }
        String platform = text(args, "platform");
        if (platform != null) qw.eq(VideoTask::getPlatform, platform.toLowerCase());
        String level = text(args, "level");
        if (level != null) qw.eq(VideoTask::getLangLevel, level.toUpperCase());
        String keyword = text(args, "keyword");
        if (keyword != null) qw.like(VideoTask::getTitle, keyword);
        Double minDur = doubleArg(args, "min_duration_sec");
        if (minDur != null) qw.ge(VideoTask::getDuration, BigDecimal.valueOf(minDur));
        Double maxDur = doubleArg(args, "max_duration_sec");
        if (maxDur != null) qw.le(VideoTask::getDuration, BigDecimal.valueOf(maxDur));
    }

    private List<VideoTask> filterByCategory(long userId, List<VideoTask> all, String category) {
        List<TaskCategory> cats = categoryMapper.selectList(
                new LambdaQueryWrapper<TaskCategory>().eq(TaskCategory::getUserId, userId));
        Set<Long> ids = new HashSet<>();
        for (TaskCategory c : cats) {
            if (c.getName() != null && c.getName().contains(category)) ids.add(c.getId());
        }
        return all.stream().filter(t -> t.getCategoryId() != null && ids.contains(t.getCategoryId())).toList();
    }

    private static String buildSummaryHeader(List<VideoTask> all, QueryScope scope) {
        Map<String, Long> byStatus = new LinkedHashMap<>();
        Map<String, Long> byPlatform = new LinkedHashMap<>();
        long totalSec = 0;
        for (VideoTask t : all) {
            byStatus.merge(String.valueOf(t.getStatus()), 1L, Long::sum);
            byPlatform.merge(String.valueOf(t.getPlatform()), 1L, Long::sum);
            if (t.getDuration() != null) totalSec += t.getDuration().longValue();
        }
        String label = scopeLabel(scope);
        StringBuilder sb = new StringBuilder();
        sb.append("【任务检索结果｜范围=").append(label).append("】命中 ").append(all.size()).append(" 条");
        if (!byStatus.isEmpty()) sb.append("｜按状态 ").append(byStatus);
        if (!byPlatform.isEmpty()) sb.append("｜按平台 ").append(byPlatform);
        if (totalSec > 0) sb.append("｜总时长 ").append(fmtToolTs(totalSec));
        sb.append("\n");
        if (!"all".equals(scope.mode())) {
            sb.append("（口径说明：以上为「").append(label)
                    .append("」；如用户问的是全库/含归档/含订阅来源任务，请用 scope=all 重新查询，")
                    .append("并在回答里说明不同口径的差异。）\n");
        }
        return sb.toString();
    }

    private static String scopeLabel(QueryScope scope) {
        if ("workbench".equals(scope.mode())) {
            return "工作台当前口径（" + (scope.archivedView() ? "归档视图" : "未归档") + "、仅普通任务）";
        }
        if ("channel".equals(scope.mode())) {
            return "创作者「" + (scope.channelName().isBlank() ? scope.channelUid() : scope.channelName())
                    + "」的频道页（" + (scope.archivedView() ? "归档视图" : "未归档") + "）";
        }
        if ("archived".equals(scope.mode())) return "归档任务（全部创作者）";
        return "全库（含归档与全部来源任务）";
    }

    private void appendTaskLines(StringBuilder sb, long userId, List<VideoTask> all, int limit) {
        Map<Long, String> catNames = new HashMap<>();
        for (TaskCategory c : categoryMapper.selectList(
                new LambdaQueryWrapper<TaskCategory>().eq(TaskCategory::getUserId, userId))) {
            catNames.put(c.getId(), c.getName());
        }
        Map<Long, String> grpNames = new HashMap<>();
        for (TaskGroup g : groupMapper.selectList(
                new LambdaQueryWrapper<TaskGroup>().eq(TaskGroup::getUserId, userId))) {
            grpNames.put(g.getId(), g.getName());
        }
        int shown = 0;
        for (VideoTask t : all) {
            if (shown >= limit) {
                sb.append("…（还有 ").append(all.size() - shown).append(" 条未列出，可加过滤条件或提高 limit）\n");
                break;
            }
            sb.append(taskLine(t, catNames, grpNames));
            shown++;
            if (sb.length() > AiChatToolSupport.MAX_TASK_TOOL_CHARS) {
                sb.append("…（输出已达字符上限，剩余 ").append(all.size() - shown).append(" 条省略）\n");
                break;
            }
        }
    }

    private static String taskLine(VideoTask t, Map<Long, String> catNames, Map<Long, String> grpNames) {
        String cat = t.getCategoryId() == null ? "" : "｜分类:" + catNames.getOrDefault(t.getCategoryId(), "?")
                + "(id=" + t.getCategoryId() + ")";
        String grp = t.getGroupId() == null ? "" : "｜分组:" + grpNames.getOrDefault(t.getGroupId(), "?")
                + "(id=" + t.getGroupId() + ")";
        String fail = TaskStatus.FAILED.equals(t.getStatus()) && t.getErrorMsg() != null
                ? "｜失败原因:" + clamp(t.getErrorMsg(), 80) : "";
        return "- id=" + t.getId()
                + "｜" + clamp(String.valueOf(t.getTitle()), 60)
                + "｜" + t.getStatus()
                + "｜" + t.getPlatform()
                + (t.getDuration() == null ? "" : "｜" + fmtToolTs(t.getDuration().doubleValue()))
                + (t.getLangLevel() == null ? "" : "｜" + t.getLangLevel())
                + cat + grp + fail
                + "｜" + (t.getCreatedAt() == null ? "" : t.getCreatedAt().toLocalDate())
                + "\n";
    }

    private void appendTaskTaxonomy(StringBuilder sb, long userId) {
        try {
            List<String> cats = categoryMapper.selectList(
                    new LambdaQueryWrapper<TaskCategory>()
                            .eq(TaskCategory::getUserId, userId)).stream()
                    .map(c -> c.getName() + "(id=" + c.getId() + ")").filter(Objects::nonNull).toList();
            List<String> grps = groupMapper.selectList(
                    new LambdaQueryWrapper<TaskGroup>()
                            .eq(TaskGroup::getUserId, userId)).stream()
                    .map(g -> g.getName() + "(id=" + g.getId() + ("notes".equals(g.getScope()) ? "，笔记页" : "") + ")")
                    .filter(Objects::nonNull).toList();
            if (!cats.isEmpty()) sb.append("【现有分类】").append(String.join("、", cats)).append("\n");
            if (!grps.isEmpty()) sb.append("【现有分组】").append(String.join("、", grps))
                    .append("（分组页入口链接用 /workbench?group={id}）\n");
        } catch (Exception ignored) { /* 分类/分组读取失败时省略该段 */
        }
    }

    private static boolean flag(JsonNode args, String name) {
        return args.hasNonNull(name) && args.get(name).asBoolean();
    }

    private static int limitOf(JsonNode args) {
        return Math.max(1, Math.min(args.hasNonNull("limit") ? args.get("limit").asInt() : 100, 300));
    }

    private static Double doubleArg(JsonNode args, String name) {
        return args.hasNonNull(name) ? args.get(name).asDouble() : null;
    }
}
