package com.vid2note.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.task.TaskCategory;
import com.vid2note.task.TaskCategoryMapper;
import com.vid2note.task.TaskCategoryService;
import com.vid2note.task.TaskGroup;
import com.vid2note.task.TaskGroupMapper;
import com.vid2note.task.TaskGroupService;
import com.vid2note.task.TaskService;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import com.vid2note.task.dto.GroupVO;
import com.vid2note.task.dto.TaskVO;
import com.vid2note.user.SettingsService;
import com.vid2note.user.dto.SettingsVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.vid2note.ai.AiChatToolSupport.cardFields;
import static com.vid2note.ai.AiChatToolSupport.cardFieldsPair;
import static com.vid2note.ai.AiChatToolSupport.clamp;
import static com.vid2note.ai.AiChatToolSupport.matchByName;
import static com.vid2note.ai.AiChatToolSupport.parseArgs;
import static com.vid2note.ai.AiChatToolSupport.settingDisplay;
import static com.vid2note.ai.AiChatToolSupport.settingLabel;
import static com.vid2note.ai.AiChatToolSupport.text;
import static com.vid2note.ai.AiChatService.Sink;

/**
 * AI 助手写工具执行器（2026-12-25 从 AiChatService 拆出）：
 * 设置修改、任务整理（归档/分类/分组）、创建分组、按链接创建任务。
 * 所有写操作统一经过 {@link AiChatConfirmService} 确认闸门，成功后通过 Sink 通知前端刷新数据。
 */
@Service
class AiChatWriteTools {

    private static final Logger log = LoggerFactory.getLogger(AiChatWriteTools.class);

    private final ObjectMapper om;
    private final SettingsService settingsService;
    private final TaskService taskService;
    private final TaskCategoryService taskCategoryService;
    private final TaskGroupService taskGroupService;
    private final VideoTaskMapper taskMapper;
    private final TaskCategoryMapper categoryMapper;
    private final TaskGroupMapper groupMapper;
    private final AiChatConfirmService confirmService;

    AiChatWriteTools(ObjectMapper om, SettingsService settingsService, TaskService taskService,
                     TaskCategoryService taskCategoryService, TaskGroupService taskGroupService,
                     VideoTaskMapper taskMapper, TaskCategoryMapper categoryMapper,
                     TaskGroupMapper groupMapper, AiChatConfirmService confirmService) {
        this.om = om;
        this.settingsService = settingsService;
        this.taskService = taskService;
        this.taskCategoryService = taskCategoryService;
        this.taskGroupService = taskGroupService;
        this.taskMapper = taskMapper;
        this.categoryMapper = categoryMapper;
        this.groupMapper = groupMapper;
        this.confirmService = confirmService;
    }

    String execWriteTool(long userId, String toolName, String arguments, String permMode, Sink sink) {
        try {
            JsonNode args = parseArgs(om, arguments);
            return switch (toolName) {
                case "update_setting" -> handleUpdateSetting(userId, args, permMode, sink);
                case "task_action" -> handleTaskAction(userId, args, permMode, sink);
                case "create_group" -> handleCreateGroup(userId, args, permMode, sink);
                case "create_task" -> handleCreateTask(userId, args, permMode, sink);
                default -> "（不支持的写操作：" + toolName + "）";
            };
        } catch (BizException e) {
            return "（操作未执行：" + e.getMessage() + "）";
        } catch (Exception e) {
            log.warn("AI 助手写工具异常: tool={}, err={}", toolName, e.getMessage());
            return "（操作失败：" + e.getClass().getSimpleName() + " " + e.getMessage() + "）";
        }
    }

    // ---------- 设置白名单读取/修改 ----------

    private String handleUpdateSetting(long userId, JsonNode args, String permMode, Sink sink) {
        JsonNode updates = args.get("updates");
        if (updates == null || !updates.isObject() || updates.isEmpty()) {
            return "（缺少 updates：请传要修改的设置键值对对象）";
        }
        SettingsVO cur = settingsService.get(userId);
        Map<String, Object> curMap = om.convertValue(cur, Map.class);
        Map<String, Object> normalized = new LinkedHashMap<>();
        List<String> changes = new ArrayList<>();
        List<Map<String, Object>> fields = new ArrayList<>();
        var it = updates.fields();
        while (it.hasNext()) {
            var e = it.next();
            String key = e.getKey();
            Object rawVal = om.convertValue(e.getValue(), Object.class);
            Object norm;
            try {
                norm = settingsService.aiNormalizeSetting(key, rawVal);
            } catch (BizException be) {
                return "（设置校验失败：" + be.getMessage() + "）";
            }
            normalized.put(key, norm);
            Object oldVal = curMap.get(key);
            String oldDisp = key.equals("dictProvider") && oldVal == null ? "大模型" : settingDisplay(key, oldVal);
            String newDisp = settingDisplay(key, norm);
            String change = settingLabel(key) + "：" + oldDisp + " → " + newDisp;
            changes.add(change);
            fields.add(cardFieldsPair("设置项", change));
        }
        String summary = "将修改 " + normalized.size() + " 项设置：" + String.join("；", changes);
        AiChatConfirmService.AskResult ask = confirmService.askConfirm(userId, permMode, true, sink, "update_setting",
                "修改设置（" + normalized.size() + " 项）", summary, fields);
        if (!ask.proceed()) {
            return ask.denyText();
        }
        StringBuilder res = new StringBuilder("已修改设置：\n");
        boolean ok = true;
        for (var e : normalized.entrySet()) {
            try {
                settingsService.aiUpdateSetting(userId, e.getKey(), e.getValue());
                String oldDisp = settingDisplay(e.getKey(), curMap.get(e.getKey()));
                res.append("- ").append(settingLabel(e.getKey())).append("：").append(oldDisp)
                        .append(" → ").append(settingDisplay(e.getKey(), e.getValue())).append("\n");
            } catch (Exception ex) { /* 修改失败已聚合到返回文本 */
                ok = false;
                res.append("- ").append(settingLabel(e.getKey())).append(" 修改失败：").append(ex.getMessage()).append("\n");
            }
        }
        String text = res.toString();
        if (ok || !normalized.isEmpty()) {
            sink.dataChanged("settings");
        }
        if (ask.actionId() != null) {
            sink.action(ask.actionId(), ok ? "done" : "failed", ok ? "已修改 " + normalized.size() + " 项设置" : "部分设置修改失败");
        } else {
            sink.delta("tool", "已修改 " + normalized.size() + " 项设置");
        }
        return text;
    }

    // ---------- 任务整理动作 ----------

    private String handleTaskAction(long userId, JsonNode args, String permMode, Sink sink) {
        String action = text(args, "action");
        if (action == null) {
            return "（缺少 action：archive / unarchive / set_category / set_group）";
        }
        action = action.trim().toLowerCase();
        List<Long> ids = parseTaskIds(args);
        if (ids.isEmpty()) {
            return "（缺少 task_ids：请先 query_tasks 找到任务 id）";
        }
        if (ids.size() > 50) {
            return "（一次最多操作 50 个任务，请分批）";
        }
        List<VideoTask> tasks = new ArrayList<>();
        List<Long> missing = new ArrayList<>();
        for (Long id : ids) {
            VideoTask t = taskMapper.selectById(id);
            if (t == null || !Long.valueOf(userId).equals(t.getUserId()) || TaskStatus.DELETED.equals(t.getStatus())) {
                missing.add(id);
            } else {
                tasks.add(t);
            }
        }
        if (tasks.isEmpty()) {
            return "（任务不存在或无权访问：id=" + missing + "）";
        }
        Long catId = null;
        Long groupId = null;
        String scope = "notes".equalsIgnoreCase(String.valueOf(text(args, "scope"))) ? "notes" : "workbench";
        String targetName = "";
        String actionLabel;
        switch (action) {
            case "archive" -> actionLabel = "归档任务";
            case "unarchive" -> actionLabel = "取消归档任务";
            case "set_category" -> {
                actionLabel = "设置任务分类";
                if (!args.has("category")) {
                    return "（set_category 需要 category 参数：已有分类名，空串=取消分类）";
                }
                String cname = args.get("category").isNull() ? "" : args.get("category").asText("").trim();
                List<TaskCategory> cats = categoryMapper.selectList(
                        new LambdaQueryWrapper<TaskCategory>()
                                .eq(TaskCategory::getUserId, userId));
                if (cname.isEmpty()) {
                    catId = null;
                    targetName = "未分类";
                } else {
                    TaskCategory found = matchByName(cats, TaskCategory::getName, cname);
                    if (found == null) {
                        return "（找不到分类「" + cname + "」。现有分类："
                                + cats.stream().map(TaskCategory::getName).toList()
                                + "；请先让用户确认或在工作台创建）";
                    }
                    catId = found.getId();
                    targetName = found.getName();
                }
            }
            case "set_group" -> {
                actionLabel = "移动任务分组";
                if (!args.has("group")) {
                    return "（set_group 需要 group 参数：已有分组名，空串=移出分组）";
                }
                String gname = args.get("group").isNull() ? "" : args.get("group").asText("").trim();
                List<TaskGroup> groups = groupMapper.selectList(
                        new LambdaQueryWrapper<TaskGroup>()
                                .eq(TaskGroup::getUserId, userId));
                List<TaskGroup> scoped = groups.stream()
                        .filter(g -> scope.equals(g.getScope() == null || g.getScope().isBlank() ? "workbench" : g.getScope()))
                        .toList();
                if (gname.isEmpty()) {
                    groupId = null;
                    targetName = "未分组";
                } else {
                    TaskGroup found = matchByName(scoped, TaskGroup::getName, gname);
                    if (found == null) {
                        return "（找不到" + ("notes".equals(scope) ? "笔记页" : "工作台") + "分组「" + gname + "」。现有分组："
                                + scoped.stream().map(TaskGroup::getName).toList() + "）";
                    }
                    groupId = found.getId();
                    targetName = found.getName();
                }
            }
            default -> {
                return "（不支持的 action：" + action + "，可用 archive / unarchive / set_category / set_group）";
            }
        }
        StringBuilder taskList = summarizeTaskList(tasks);
        boolean highRisk = tasks.size() > 1;
        String title = actionLabel + (tasks.size() > 1 ? "（" + tasks.size() + " 个）" : "");
        String summary = actionLabel + "：" + taskList
                + (("set_category".equals(action) || "set_group".equals(action)) ? " → " + targetName : "")
                + (missing.isEmpty() ? "" : "（忽略不存在 id：" + missing + "）");
        List<Map<String, Object>> fields = cardFields(
                "涉及任务", taskList.toString(),
                "操作", switch (action) {
                    case "archive" -> "归档";
                    case "unarchive" -> "取消归档";
                    case "set_category" -> "设置分类 → " + targetName;
                    default -> "移动到分组 → " + targetName + ("notes".equals(scope) ? "（笔记页）" : "（工作台）");
                });
        AiChatConfirmService.AskResult ask = confirmService.askConfirm(
                userId, permMode, highRisk, sink, "task_action", title, summary, fields);
        if (!ask.proceed()) {
            return ask.denyText();
        }
        sink.delta("tool", "正在" + actionLabel + "…");
        LoginUser lu = new LoginUser(userId, null, null);
        int success = 0;
        List<String> lines = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (var t : tasks) {
            try {
                switch (action) {
                    case "archive" -> taskService.setArchived(lu, t.getId(), true);
                    case "unarchive" -> taskService.setArchived(lu, t.getId(), false);
                    case "set_category" -> taskCategoryService.setCategory(lu, t.getId(), catId);
                    case "set_group" -> taskGroupService.setTaskGroup(lu, t.getId(), groupId, scope);
                    default -> {
                    }
                }
                success++;
                lines.add("- [" + clamp(String.valueOf(t.getTitle()), 50) + "](/player/" + t.getId() + ")"
                        + (("set_category".equals(action) || "set_group".equals(action)) ? " → " + targetName : ""));
            } catch (Exception ex) { /* 失败已聚合到 errors 返回给模型 */
                errors.add("#" + t.getId() + "：" + ex.getMessage());
            }
        }
        StringBuilder out = new StringBuilder();
        out.append("已执行「").append(actionLabel).append("」：成功 ").append(success).append(" 个")
                .append(errors.isEmpty() ? "" : "，失败 " + errors.size() + " 个").append("\\n");
        for (String l : lines) out.append(l).append("\\n");
        for (String er : errors) out.append("- 失败：").append(er).append("\\n");
        if ("set_group".equals(action) && groupId != null) {
            out.append("分组页入口：/workbench?group=").append(groupId).append("（").append(targetName).append("）\n");
        }
        if ("set_category".equals(action) && catId != null) {
            out.append("分类筛选入口：/workbench?cat=").append(catId).append("（").append(targetName).append("）\n");
        }
        if (success > 0) {
            sink.dataChanged("tasks");
        }
        if (ask.actionId() != null) {
            sink.action(ask.actionId(), success > 0 ? "done" : "failed",
                    "已完成：" + actionLabel + "（" + success + " 个）");
        }
        sink.delta("tool", "已完成" + actionLabel + "（成功 " + success + " 个）");
        return out.toString();
    }

    // ---------- 创建任务分组（2026-12-22：AI 可新建分组并同时移入任务） ----------

    private String handleCreateGroup(long userId, JsonNode args, String permMode, Sink sink) {
        String rawName = text(args, "name");
        if (rawName == null || rawName.trim().isEmpty()) {
            return "（缺少 name：新分组名称）";
        }
        String name = rawName.trim();
        if (name.length() > 32) {
            return "（分组名过长（≤32 字）：" + clamp(name, 40) + "）";
        }
        String scope = "notes".equalsIgnoreCase(String.valueOf(text(args, "scope"))) ? "notes" : "workbench";
        List<Long> ids = parseTaskIds(args);
        if (ids.size() > 50) {
            return "（一次最多移入 50 个任务，请分批）";
        }
        List<VideoTask> tasks = new ArrayList<>();
        List<Long> missing = new ArrayList<>();
        for (Long id : ids) {
            VideoTask t = taskMapper.selectById(id);
            if (t == null || !Long.valueOf(userId).equals(t.getUserId()) || TaskStatus.DELETED.equals(t.getStatus())) {
                missing.add(id);
            } else {
                tasks.add(t);
            }
        }
        if (!ids.isEmpty() && tasks.isEmpty()) {
            return "（任务不存在或无权访问：id=" + missing + "）";
        }
        // 同名分组已存在：返回已存在信息，避免重复建组（模型可改用 task_action set_group 移入）
        List<TaskGroup> sameName = groupMapper.selectList(
                new LambdaQueryWrapper<TaskGroup>()
                        .eq(TaskGroup::getUserId, userId)
                        .eq(TaskGroup::getScope, scope)
                        .eq(TaskGroup::getName, name));
        if (!sameName.isEmpty()) {
            TaskGroup ex = sameName.get(0);
            String entry = "notes".equals(scope) ? "/notes" : "/workbench?group=" + ex.getId();
            return "（" + ("notes".equals(scope) ? "笔记页" : "工作台") + "分组「" + name + "」已存在（id="
                    + ex.getId() + "，入口 " + entry + "），未重复创建；如需移动任务请用 task_action action=set_group）";
        }
        Long parentId = null;
        String parentName = text(args, "parent_group");
        if (parentName != null && !parentName.isBlank()) {
            List<TaskGroup> scoped = groupMapper.selectList(
                    new LambdaQueryWrapper<TaskGroup>()
                            .eq(TaskGroup::getUserId, userId)
                            .eq(TaskGroup::getScope, scope));
            TaskGroup parent = matchByName(scoped, TaskGroup::getName, parentName);
            if (parent == null) {
                return "（找不到父分组「" + parentName + "」。现有" + ("notes".equals(scope) ? "笔记页" : "工作台")
                        + "分组：" + scoped.stream().map(TaskGroup::getName).toList() + "）";
            }
            parentId = parent.getId();
            parentName = parent.getName();
        }
        String scopeLabel = "notes".equals(scope) ? "笔记页" : "工作台";
        StringBuilder taskList = summarizeTaskList(tasks);
        boolean highRisk = tasks.size() > 1;
        String title = "创建" + scopeLabel + "分组「" + name + "」" + (parentId != null ? "（在「" + parentName + "」下）" : "");
        String summary = "创建" + scopeLabel + "分组「" + name + "」"
                + (parentId != null ? "，父分组：" + parentName : "")
                + (tasks.isEmpty() ? "" : "，并移入 " + tasks.size() + " 个任务：" + taskList)
                + (missing.isEmpty() ? "" : "（忽略不存在 id：" + missing + "）");
        List<Map<String, Object>> fields = cardFields(
                "分组名称", name,
                "作用域", scopeLabel,
                "父分组", parentId == null ? "无（顶级分组）" : parentName,
                "移入任务", tasks.isEmpty() ? "无" : taskList.toString());
        AiChatConfirmService.AskResult ask = confirmService.askConfirm(
                userId, permMode, highRisk, sink, "create_group", title, summary, fields);
        if (!ask.proceed()) {
            return ask.denyText();
        }
        sink.delta("tool", "正在创建分组…");
        LoginUser lu = new LoginUser(userId, null, null);
        GroupVO g;
        try {
            g = taskGroupService.createGroup(lu, name, ids.isEmpty() ? null : ids, parentId, scope);
        } catch (BizException e) {
            if (ask.actionId() != null) {
                sink.action(ask.actionId(), "failed", "创建分组失败：" + e.getMessage());
            }
            return "（创建分组失败：" + e.getMessage() + "）";
        }
        if (g == null) {
            return "（创建分组失败：未知错误）";
        }
        String actionText = "已创建" + scopeLabel + "分组「" + g.name() + "」" + (g.noteCount() > 0 ? "，并移入 " + g.noteCount() + " 个任务" : "");
        sink.dataChanged("tasks");
        if (ask.actionId() != null) {
            sink.action(ask.actionId(), "done", actionText);
        }
        sink.delta("tool", actionText);
        StringBuilder out = new StringBuilder(actionText).append("\n");
        if ("notes".equals(scope)) {
            out.append("笔记页入口：/notes\n");
        } else {
            out.append("分组页入口：/workbench?group=").append(g.id()).append("（").append(g.name()).append("）\n");
        }
        return out.toString();
    }

    // ---------- 按链接创建任务（含单任务级不总结 / 多链接 / 重复复用） ----------

    private String handleCreateTask(long userId, JsonNode args, String permMode, Sink sink) {
        List<String> raws = new ArrayList<>();
        if (args.has("urls") && args.get("urls").isArray()) {
            for (var n : args.get("urls")) {
                String v = n.asText("").trim();
                if (!v.isEmpty()) raws.add(v);
            }
        } else if (args.hasNonNull("url")) {
            String v = args.get("url").asText("").trim();
            if (!v.isEmpty()) raws.add(v);
        }
        if (raws.isEmpty()) {
            return "（缺少 urls：请提供视频链接或含链接的分享文本）";
        }
        if (raws.size() > 5) {
            return "（一次最多创建 5 个任务，请把链接分成每批不超过 5 条再调用）";
        }
        boolean skipSummary = args.hasNonNull("skip_summary") && args.get("skip_summary").asBoolean(false);
        Long templateId = args.hasNonNull("template_id") ? args.get("template_id").asLong() : null;
        String subLang = text(args, "sub_lang");
        String groupName = text(args, "group");
        // 链接校验 + 规范化（提取 URL，避免分享文本整段入库）
        List<String> urls = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        for (String raw : raws) {
            String u = Platforms.extractUrl(raw);
            if (u == null) {
                invalid.add(clamp(raw, 60));
            } else if (!urls.contains(u)) {
                urls.add(u);
            }
        }
        if (!invalid.isEmpty()) {
            return "（以下内容中未找到有效视频链接：" + invalid + "；请让用户重新发送链接）";
        }
        Long groupId = null;
        String groupLabel = "未分组";
        if (groupName != null) {
            List<TaskGroup> groups = groupMapper.selectList(
                    new LambdaQueryWrapper<TaskGroup>()
                            .eq(TaskGroup::getUserId, userId));
            List<TaskGroup> wb = groups.stream()
                    .filter(g -> "workbench".equals(g.getScope() == null || g.getScope().isBlank() ? "workbench" : g.getScope()))
                    .toList();
            TaskGroup found = matchByName(wb, TaskGroup::getName, groupName);
            if (found == null) {
                return "（找不到工作台分组「" + groupName + "」。现有分组："
                        + wb.stream().map(TaskGroup::getName).toList() + "）";
            }
            groupId = found.getId();
            groupLabel = found.getName();
        }
        // 已存在任务（同用户同链接未删除）不重复创建
        List<VideoTask> existingRows = taskMapper.selectList(
                new LambdaQueryWrapper<VideoTask>()
                        .eq(VideoTask::getUserId, userId)
                        .ne(VideoTask::getStatus, TaskStatus.DELETED)
                        .in(VideoTask::getSourceUrl, urls)
                        .orderByDesc(VideoTask::getId));
        Map<String, VideoTask> existing = new LinkedHashMap<>();
        for (var t : existingRows) {
            if (t.getSourceUrl() != null) {
                existing.putIfAbsent(t.getSourceUrl(), t);
            }
        }
        List<String> newUrls = urls.stream().filter(u -> !existing.containsKey(u)).toList();
        if (newUrls.isEmpty()) {
            StringBuilder sb = new StringBuilder("以下链接已有未删除的任务，未重复创建：\\n");
            for (String u : urls) {
                var t = existing.get(u);
                sb.append("- 已有任务 #").append(t.getId()).append("｜").append(clamp(String.valueOf(t.getTitle()), 50))
                        .append("｜状态 ").append(t.getStatus())
                        .append("｜入口 /player/").append(t.getId()).append("\\n");
            }
            return sb.toString();
        }
        List<Map<String, Object>> fields = new ArrayList<>();
        int idx = 0;
        for (String u : urls) {
            idx++;
            boolean dup = existing.containsKey(u);
            fields.add(cardFieldsPair(dup ? "链接 " + idx + "（已有任务，不重复创建）" : "链接 " + idx, u));
        }
        fields.add(cardFieldsPair("生成总结", skipSummary ? "否（跳过总结与导图，保留文稿/词汇）" : "是（按默认生成）"));
        fields.add(cardFieldsPair("分组", groupLabel));
        fields.add(cardFieldsPair("模板", templateId == null ? "标准总结"
                : templateId == -1 ? "内置灵活总结" : "模板 #" + templateId));
        if (subLang != null) fields.add(cardFieldsPair("字幕轨语言偏好", subLang));
        String title = "创建视频任务" + (skipSummary ? "（不要总结）" : "")
                + (newUrls.size() > 1 ? "（" + newUrls.size() + " 个）" : "");
        String summary = "将为 " + newUrls.size() + " 条链接创建任务"
                + (existing.isEmpty() ? "" : "（另有 " + existing.size() + " 条已有任务复用）")
                + (skipSummary ? "，跳过 AI 总结与思维导图" : "，生成总结")
                + "，分组：" + groupLabel + "。";
        AiChatConfirmService.AskResult ask = confirmService.askConfirm(
                userId, permMode, true, sink, "create_task", title, summary, fields);
        if (!ask.proceed()) {
            return ask.denyText();
        }
        sink.delta("tool", "正在创建任务" + (newUrls.size() > 1 ? "（" + newUrls.size() + " 个）" : "") + "…");
        LoginUser lu = new LoginUser(userId, null, null);
        StringBuilder out = new StringBuilder("任务创建结果：\\n");
        int created = 0;
        int failed = 0;
        for (String u : urls) {
            var dup = existing.get(u);
            if (dup != null) {
                out.append("- 已存在（未重复创建）#").append(dup.getId()).append("｜")
                        .append(clamp(String.valueOf(dup.getTitle()), 50)).append("｜状态 ").append(dup.getStatus())
                        .append("｜入口 /player/").append(dup.getId()).append("\\n");
                continue;
            }
            try {
                TaskVO vo = taskService.createLinkTask(lu, u, templateId, groupId, subLang, skipSummary);
                created++;
                out.append("- 已创建 #").append(vo.id()).append("｜")
                        .append(clamp(String.valueOf(vo.title() == null ? u : vo.title()), 50))
                        .append("｜状态 ").append(vo.status())
                        .append(skipSummary ? "｜不总结（跳过总结+导图）" : "")
                        .append("｜入口 /player/").append(vo.id()).append("\\n");
            } catch (Exception ex) { /* 失败已聚合到创建结果文本 */
                failed++;
                out.append("- 创建失败：").append(u).append(" → ").append(ex.getMessage()).append("\\n");
            }
        }
        String actionText = "已创建 " + created + " 个任务" + (failed > 0 ? "，失败 " + failed + " 个" : "");
        if (created > 0) {
            sink.dataChanged("tasks");
        }
        if (ask.actionId() != null) {
            sink.action(ask.actionId(), created > 0 ? "done" : "failed", actionText);
        }
        sink.delta("tool", actionText);
        return out.toString();
    }

    /** task_ids（数组）优先，兼容单个 task_id；去重并过滤非正数 */
    private static List<Long> parseTaskIds(JsonNode args) {
        List<Long> ids = new ArrayList<>();
        if (args.has("task_ids") && args.get("task_ids").isArray()) {
            for (var n : args.get("task_ids")) {
                if (n.isNumber()) ids.add(n.asLong());
                else {
                    try {
                        ids.add(Long.parseLong(n.asText().trim()));
                    } catch (Exception ignored) { /* 非数字任务 ID 忽略 */
                    }
                }
            }
        } else if (args.hasNonNull("task_id")) {
            ids.add(args.get("task_id").asLong());
        }
        return ids.stream().filter(x -> x != null && x > 0).distinct().toList();
    }

    /** 确认卡片/摘要里的任务清单（最多列 10 个，超出折叠） */
    private static StringBuilder summarizeTaskList(List<VideoTask> tasks) {
        StringBuilder taskList = new StringBuilder();
        int shown = 0;
        for (var t : tasks) {
            if (shown >= 10) {
                taskList.append("…等 ").append(tasks.size()).append(" 个");
                break;
            }
            if (shown > 0) taskList.append("、");
            taskList.append("#").append(t.getId()).append(" ").append(clamp(String.valueOf(t.getTitle()), 40));
            shown++;
        }
        return taskList;
    }
}
