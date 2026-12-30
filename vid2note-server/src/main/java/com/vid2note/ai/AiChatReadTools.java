package com.vid2note.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.ai.AiChatToolSupport.TranscriptSource;
import com.vid2note.drive.DriveService;
import com.vid2note.follow.FollowService;
import com.vid2note.history.WatchHistory;
import com.vid2note.history.WatchHistoryMapper;
import com.vid2note.learn.LearnSentNote;
import com.vid2note.learn.LearnSentNoteMapper;
import com.vid2note.learn.LearnSentService;
import com.vid2note.learn.VocabService;
import com.vid2note.learn.WordbookService;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskArtifactMapper;
import com.vid2note.task.TaskCategoryMapper;
import com.vid2note.task.TaskGroupMapper;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.dto.SettingsVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.vid2note.ai.AiChatToolSupport.addDetail;
import static com.vid2note.ai.AiChatToolSupport.clamp;
import static com.vid2note.ai.AiChatToolSupport.fmtToolTs;
import static com.vid2note.ai.AiChatToolSupport.parseArgs;
import static com.vid2note.ai.AiChatToolSupport.safe;
import static com.vid2note.ai.AiChatToolSupport.settingDisplay;
import static com.vid2note.ai.AiChatToolSupport.text;
import static com.vid2note.ai.AiChatToolSupport.yn;
import static com.vid2note.ai.AiChatService.ChatContext;

/**
 * AI 助手只读工具执行器（2026-12-25 从 AiChatService 拆出）：
 * 任务检索/笔记读取/观看历史/订阅动态/笔记与生词本/网盘/设置白名单报告，以及工作过程时间线的参数摘要与结果摘要。
 * 只读且 user_id 限定，不执行任何写操作。
 */
@Service
class AiChatReadTools {

    private static final Logger log = LoggerFactory.getLogger(AiChatReadTools.class);

    private final TaskArtifactMapper artifactMapper;
    private final ObjectMapper om;
    private final VideoTaskMapper taskMapper;
    private final TaskCategoryMapper categoryMapper;
    private final TaskGroupMapper groupMapper;
    private final AiTaskQuerySupport taskQuerySupport;
    private final SettingsService settingsService;
    private final ProviderService providerService;
    private final FollowService followService;
    private final WatchHistoryMapper watchHistoryMapper;
    private final LearnSentService learnSentService;
    private final LearnSentNoteMapper learnSentNoteMapper;
    private final WordbookService wordbookService;
    private final DriveService driveService;
    private final VocabService vocabService;

    AiChatReadTools(TaskArtifactMapper artifactMapper, ObjectMapper om, VideoTaskMapper taskMapper,
                    TaskCategoryMapper categoryMapper, TaskGroupMapper groupMapper,
                    AiTaskQuerySupport taskQuerySupport, SettingsService settingsService,
                    ProviderService providerService, FollowService followService,
                    WatchHistoryMapper watchHistoryMapper, LearnSentService learnSentService,
                    LearnSentNoteMapper learnSentNoteMapper, WordbookService wordbookService,
                    DriveService driveService, VocabService vocabService) {
        this.artifactMapper = artifactMapper;
        this.om = om;
        this.taskMapper = taskMapper;
        this.categoryMapper = categoryMapper;
        this.groupMapper = groupMapper;
        this.taskQuerySupport = taskQuerySupport;
        this.settingsService = settingsService;
        this.providerService = providerService;
        this.followService = followService;
        this.watchHistoryMapper = watchHistoryMapper;
        this.learnSentService = learnSentService;
        this.learnSentNoteMapper = learnSentNoteMapper;
        this.wordbookService = wordbookService;
        this.driveService = driveService;
        this.vocabService = vocabService;
    }

    static boolean isReadTool(String name) {
        return "query_tasks".equals(name) || "get_task_note".equals(name) || "query_history".equals(name)
                || "query_subscriptions".equals(name) || "query_learning".equals(name)
                || "query_drive".equals(name) || "query_settings".equals(name);
    }

    static String readToolLabel(String name) {
        return switch (name) {
            case "query_tasks" -> "检索任务列表";
            case "get_task_note" -> "读取任务内容";
            case "query_history" -> "查询观看历史";
            case "query_subscriptions" -> "查询订阅动态";
            case "query_learning" -> "查询笔记与生词本";
            case "query_drive" -> "查询网盘文件";
            case "query_settings" -> "读取设置";
            case "get_transcript" -> "检索文稿";
            default -> name;
        };
    }

    String execReadTool(long userId, String toolName, String arguments, long toolChars, ChatContext ctx) {
        return switch (toolName) {
            case "query_tasks" -> taskQuerySupport.execQueryTasks(userId, arguments, ctx);
            case "get_task_note" -> execGetTaskNote(userId, arguments, toolChars);
            case "query_history" -> execQueryHistory(userId, arguments);
            case "query_subscriptions" -> execQuerySubscriptions(userId, arguments);
            case "query_learning" -> execQueryLearning(userId, arguments);
            case "query_drive" -> execQueryDrive(userId, arguments);
            case "query_settings" -> buildSettingsReport(userId);
            default -> "（不支持的只读工具：" + toolName + "）";
        };
    }

    /** 工具调用参数摘要（前端时间线标题旁的弱化说明与展开区「参数」） */
    String readToolDetail(String toolName, String arguments) {
        var args = parseArgs(om, arguments);
        List<String> parts = new ArrayList<>();
        switch (toolName) {
            case "query_tasks" -> {
                String scope = text(args, "scope");
                if (scope != null) {
                    parts.add("范围:" + switch (scope.toLowerCase()) {
                        case "all" -> "全库";
                        case "archived" -> "归档";
                        case "current" -> "当前页面";
                        default -> scope;
                    });
                }
                addDetail(parts, "关键词", text(args, "keyword"));
                addDetail(parts, "状态", text(args, "status"));
                addDetail(parts, "平台", text(args, "platform"));
                addDetail(parts, "分类", text(args, "category"));
                addDetail(parts, "难度", text(args, "level"));
                if (args.hasNonNull("min_duration_sec") || args.hasNonNull("max_duration_sec")) {
                    String min = args.hasNonNull("min_duration_sec") ? fmtToolTs(args.get("min_duration_sec").asDouble()) : "0:00";
                    String max = args.hasNonNull("max_duration_sec") ? fmtToolTs(args.get("max_duration_sec").asDouble()) : "不限";
                    parts.add("时长:" + min + "~" + max);
                }
                if (args.hasNonNull("count_only") && args.get("count_only").asBoolean()) {
                    parts.add("仅统计");
                }
                if (args.hasNonNull("limit")) {
                    parts.add("limit=" + args.get("limit").asInt());
                }
            }
            case "get_task_note" -> {
                long tid = args.path("task_id").asLong(0);
                parts.add("任务#" + tid);
                String k = text(args, "kind");
                String kl = k == null ? "总结" : switch (k.toLowerCase()) {
                    case "transcript" -> "文稿";
                    case "vocab" -> "词汇";
                    case "meta" -> "元数据";
                    default -> "总结";
                };
                if ("transcript".equalsIgnoreCase(k) && (args.hasNonNull("start_sec") || args.hasNonNull("end_sec"))) {
                    double start = args.hasNonNull("start_sec") ? args.get("start_sec").asDouble() : 0;
                    double end = args.hasNonNull("end_sec") ? args.get("end_sec").asDouble() : start + 600;
                    kl += " " + fmtToolTs(start) + "~" + fmtToolTs(end);
                }
                parts.add(kl);
            }
            case "query_history" -> {
                addDetail(parts, "关键词", text(args, "keyword"));
                if (args.hasNonNull("limit")) parts.add("limit=" + args.get("limit").asInt());
            }
            case "query_subscriptions" -> {
                addDetail(parts, "关键词", text(args, "keyword"));
                if (args.hasNonNull("limit")) parts.add("limit=" + args.get("limit").asInt());
            }
            case "query_learning" -> {
                String type = text(args, "type");
                if (type != null) {
                    parts.add(switch (type.toLowerCase()) {
                        case "notes" -> "笔记聚合";
                        case "wordbooks" -> "生词本";
                        case "words" -> "生词";
                        case "sent_notes" -> "句子笔记";
                        default -> type;
                    });
                }
                addDetail(parts, "关键词", text(args, "keyword"));
                if (args.hasNonNull("task_id")) parts.add("任务#" + args.get("task_id").asLong());
            }
            case "query_drive" -> {
                String dir = text(args, "dir");
                parts.add("目录:" + (dir == null ? "/" : dir));
                addDetail(parts, "关键词", text(args, "keyword"));
            }
            case "query_settings" -> parts.add("非敏感设置与凭据状态");
            default -> {
            }
        }
        return String.join(" · ", parts);
    }

    /** 工具结果摘要（前端时间线标题显示，如「命中 15 条」「【任务 988913 总结】」） */
    static String readToolSummary(String toolName, String result) {
        if (result == null || result.isBlank()) {
            return "无结果";
        }
        if ("query_tasks".equals(toolName)) {
            Matcher m = Pattern.compile("命中\\s*(\\d+)\\s*条").matcher(result);
            if (m.find()) {
                return "命中 " + m.group(1) + " 条";
            }
        }
        if (result.startsWith("（")) {
            return clamp(result, 36);
        }
        int nl = result.indexOf('\n');
        if ("get_task_note".equals(toolName) || result.startsWith("【")) {
            String head = nl > 0 ? result.substring(0, nl) : result;
            return clamp(head.replace("【", "").replace("】", ""), 48);
        }
        long listed = result.lines().filter(l -> l.startsWith("- ")).count();
        if (listed > 0) {
            return "返回 " + listed + " 条";
        }
        return result.length() + " 字符";
    }

    /** note 页上下文 → 文稿源（taskId 合法且 cues.json 存在才返回；null=不启用工具） */
    TranscriptSource noteTranscriptSource(ChatContext ctx) {
        if (ctx == null || !"note".equals(ctx.page()) || !(ctx.data() instanceof Map<?, ?> data)) {
            return null;
        }
        Object raw = data.get("taskId");
        long tid = raw instanceof Number n ? n.longValue() : -1;
        if (tid <= 0) {
            return null;
        }
        try {
            TaskArtifact a = artifactMapper.selectOne(
                    new LambdaQueryWrapper<TaskArtifact>()
                            .eq(TaskArtifact::getTaskId, tid)
                            .eq(TaskArtifact::getType, TaskArtifact.CUES));
            if (a == null || !java.nio.file.Files.exists(java.nio.file.Path.of(a.getPath()))) {
                return null;
            }
            List<com.vid2note.asr.Cue> cues = om.readValue(java.nio.file.Path.of(a.getPath()).toFile(),
                    om.getTypeFactory().constructCollectionType(List.class, com.vid2note.asr.Cue.class));
            if (cues.isEmpty()) {
                return null;
            }
            double total = 0;
            for (com.vid2note.asr.Cue c : cues) {
                total = Math.max(total, c.e());
            }
            return new TranscriptSource(tid, total, cues);
        } catch (Exception e) {
            log.warn("文稿工具数据源加载失败（不启用检索）: taskId={} -> {}", tid, e.getMessage());
            return null;
        }
    }

    /** 按 taskId 直接构建文稿源（get_task_note 用；与 noteTranscriptSource 同口径） */
    private TranscriptSource transcriptSourceOf(long taskId) {
        try {
            TaskArtifact a = artifactMapper.selectOne(
                    new LambdaQueryWrapper<TaskArtifact>()
                            .eq(TaskArtifact::getTaskId, taskId)
                            .eq(TaskArtifact::getType, TaskArtifact.CUES));
            if (a == null || !java.nio.file.Files.exists(java.nio.file.Path.of(a.getPath()))) {
                return null;
            }
            List<com.vid2note.asr.Cue> cues = om.readValue(java.nio.file.Path.of(a.getPath()).toFile(),
                    om.getTypeFactory().constructCollectionType(List.class, com.vid2note.asr.Cue.class));
            if (cues.isEmpty()) {
                return null;
            }
            double total = 0;
            for (com.vid2note.asr.Cue c : cues) {
                total = Math.max(total, c.e());
            }
            return new TranscriptSource(taskId, total, cues);
        } catch (Exception e) {
            log.warn("get_task_note 文稿加载失败: taskId={} -> {}", taskId, e.getMessage());
            return null;
        }
    }

    /**
     * get_task_note：读某任务的总结全文或文稿片段（复用笔记页的加载逻辑）。
     * 只允许读本人任务（userId 校验）。
     */
    private String execGetTaskNote(long userId, String arguments, long usedChars) {
        JsonNode args;
        try {
            args = om.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
        } catch (Exception e) { /* 参数解析失败已作为工具错误信息返回 */
            return "（参数解析失败）";
        }
        long taskId = args.path("task_id").asLong(0);
        String kind = text(args, "kind");
        if (taskId <= 0) {
            return "（缺少 task_id）";
        }
        VideoTask t = taskMapper.selectById(taskId);
        if (t == null || !Long.valueOf(userId).equals(t.getUserId())
                || TaskStatus.DELETED.equals(t.getStatus())) {
            return "（任务不存在或无权访问：id=" + taskId + "）";
        }
        Map<String, String> arts = artifactMap(taskId);
        if (kind == null || "summary".equalsIgnoreCase(kind)) {
            String md = readText(arts.get(TaskArtifact.SUMMARY));
            if (md == null || md.isBlank()) {
                return "（该任务还没有总结内容）";
            }
            return "【任务 " + taskId + " 总结】" + clamp(md, 16000);
        }
        if ("meta".equalsIgnoreCase(kind)) {
            StringBuilder sb = new StringBuilder();
            sb.append("【任务 ").append(taskId).append(" 元数据】\n");
            sb.append("- 标题: ").append(t.getTitle() == null ? "" : t.getTitle()).append("\n");
            sb.append("- 状态: ").append(t.getStatus()).append("｜进度 ").append(t.getProgress() == null ? 0 : t.getProgress()).append("%");
            if (t.getErrorMsg() != null) sb.append("｜失败原因: ").append(clamp(t.getErrorMsg(), 120));
            sb.append("\n- 平台: ").append(t.getPlatform()).append("｜作者: ").append(t.getAuthorName() == null ? "未知" : t.getAuthorName());
            if (t.getDuration() != null) sb.append("｜时长: ").append(fmtToolTs(t.getDuration().doubleValue()));
            sb.append("\n- 创建: ").append(t.getCreatedAt()).append("｜发布: ").append(t.getPublishedAt() == null ? "未知" : t.getPublishedAt());
            sb.append("\n- 归档: ").append(t.getArchived() != null && t.getArchived() == 1 ? "是" : "否");
            sb.append("｜单任务不要总结: ").append(t.getSkipSummary() != null && t.getSkipSummary() == 1 ? "是" : "否");
            String cat = null;
            if (t.getCategoryId() != null) {
                var c = categoryMapper.selectById(t.getCategoryId());
                cat = c == null ? ("#" + t.getCategoryId()) : c.getName();
            }
            sb.append("｜分类: ").append(cat == null ? "未分类" : cat + "(id=" + t.getCategoryId() + ")");
            String grp = null;
            if (t.getGroupId() != null) {
                var g = groupMapper.selectById(t.getGroupId());
                grp = g == null ? ("#" + t.getGroupId()) : g.getName();
            }
            sb.append("｜工作台分组: ").append(grp == null ? "未分组" : grp + "(id=" + t.getGroupId() + ")");
            sb.append("\n- 难度: ").append(t.getLangLevel() == null ? "未评级" : t.getLangLevel());
            sb.append("｜入口: /player/").append(taskId).append(" ｜笔记: /notes/").append(taskId).append("\n");
            return sb.toString();
        }
        if ("vocab".equalsIgnoreCase(kind)) {
            VocabService.VocabVO vv = vocabService.vocabOf(taskId);
            if (vv == null || vv.words() == null || vv.words().isEmpty()) {
                return "（该任务还没有生成词汇表）";
            }
            StringBuilder sb = new StringBuilder("【任务 " + taskId + " 词汇表（" + vv.words().size() + " 词，语言="
                    + (vv.lang() == null ? "en" : vv.lang()) + "）】\n");
            int shown = 0;
            for (VocabService.VocabEntry w : vv.words()) {
                if (shown >= 80 || sb.length() > 8000) {
                    sb.append("…（还有 ").append(vv.words().size() - shown).append(" 词未列出）\n");
                    break;
                }
                sb.append("- ").append(w.word());
                if (w.lemma() != null && !w.lemma().equalsIgnoreCase(w.word())) sb.append(" (").append(w.lemma()).append(")");
                if (w.uk() != null && !w.uk().isBlank()) sb.append(" /").append(w.uk()).append("/");
                if (w.senses() != null && !w.senses().isEmpty()) {
                    sb.append("：");
                    for (int si = 0; si < Math.min(2, w.senses().size()); si++) {
                        var se = w.senses().get(si);
                        if (si > 0) sb.append("；");
                        if (se.pos() != null && !se.pos().isBlank()) sb.append(se.pos()).append(" ");
                        sb.append(clamp(se.def(), 60));
                    }
                }
                sb.append(" ×").append(w.count()).append("\n");
                shown++;
            }
            return sb.toString();
        }
        TranscriptSource src = transcriptSourceOf(taskId);
        if (src == null) {
            return "（该任务没有文稿数据）";
        }
        double start = args.hasNonNull("start_sec") ? args.get("start_sec").asDouble() : 0;
        double end = args.hasNonNull("end_sec") ? args.get("end_sec").asDouble() : start + 600;
        String seg = src.fetch(Math.max(0, start), Math.max(start + 1, end));
        return "【任务 " + taskId + " 文稿 " + fmtToolTs(start) + "~" + fmtToolTs(end) + "】\n" + seg;
    }

    /** 任务产物路径映射（type → path），供工具读取总结/文稿 */
    private Map<String, String> artifactMap(long taskId) {
        Map<String, String> out = new HashMap<>();
        for (TaskArtifact a : artifactMapper.selectList(
                new LambdaQueryWrapper<TaskArtifact>()
                        .eq(TaskArtifact::getTaskId, taskId))) {
            if (a.getType() != null && a.getPath() != null) {
                out.put(a.getType(), a.getPath());
            }
        }
        return out;
    }

    /** 读文本文件（不存在/失败返回 null） */
    private static String readText(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        try {
            java.nio.file.Path p = java.nio.file.Path.of(path);
            return java.nio.file.Files.isRegularFile(p) ? java.nio.file.Files.readString(p) : null;
        } catch (Exception e) { log.debug("读取工具本地文件失败: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    /** 非敏感设置白名单 + 凭据「是否已配置」状态（#93：敏感内容绝不返回给模型） */
    private String buildSettingsReport(long userId) {
        SettingsVO st = settingsService.get(userId);
        StringBuilder sb = new StringBuilder("【当前设置（仅非敏感行为偏好白名单）】\n");
        sb.append("- 关闭深度思考 llmNoThinking: ").append(settingDisplay("llmNoThinking", st.llmNoThinking())).append("\n");
        sb.append("- 仅生成文稿 noSummary: ").append(settingDisplay("noSummary", st.noSummary())).append("\n");
        sb.append("- 查词来源 dictProvider: ").append(settingDisplay("dictProvider", st.dictProvider())).append("\n");
        sb.append("- 第一语言 learnNativeLang: ").append(settingDisplay("learnNativeLang", st.learnNativeLang())).append("\n");
        sb.append("- 第二语言 learnSecondLang（总结/导图翻译可选目标之一）: ").append(settingDisplay("learnSecondLang", st.learnSecondLang())).append("\n");
        sb.append("- 总结/导图默认使用视频语言 summaryVideoLanguageDefault: ").append(settingDisplay("summaryVideoLanguageDefault", st.summaryVideoLanguageDefault())).append("\n");
        sb.append("- 原文译文同时修改自动按最新侧同步 translationAutoSync: ").append(settingDisplay("translationAutoSync", st.translationAutoSync())).append("\n");
        sb.append("- 单句复读遍数 learnRepeatCount: ").append(st.learnRepeatCount() == null ? "默认" : st.learnRepeatCount()).append("\n");
        sb.append("- 复读间隔秒 learnRepeatPauseSec: ").append(st.learnRepeatPauseSec() == null ? "默认" : st.learnRepeatPauseSec()).append("\n");
        sb.append("- 后台暂停 learnPauseHidden: ").append(settingDisplay("learnPauseHidden", st.learnPauseHidden())).append("\n");
        sb.append("- 发音口音 learnPronVoice: ").append(settingDisplay("learnPronVoice", st.learnPronVoice())).append("\n");
        sb.append("- 字幕列表同步双语 learnListDualSub: ").append(settingDisplay("learnListDualSub", st.learnListDualSub())).append("\n");
        sb.append("- 词块级高亮 learnChunkHints: ").append(settingDisplay("learnChunkHints", st.learnChunkHints())).append("\n");
        sb.append("- 整句 IPA learnSentIpa: ").append(settingDisplay("learnSentIpa", st.learnSentIpa())).append("\n");
        sb.append("- 词汇表展开自动发音 learnVocabAutoPron: ").append(settingDisplay("learnVocabAutoPron", st.learnVocabAutoPron())).append("\n");
        sb.append("- 重新生成旧内容提示关闭 regenOldHintOff: ").append(settingDisplay("regenOldHintOff", st.regenOldHintOff())).append("\n");
        sb.append("- 自动预生成双语字幕 bilingualSubAuto: ").append(settingDisplay("bilingualSubAuto", st.bilingualSubAuto())).append("\n");
        sb.append("- 总结时间戳格式 summaryTsMode: ").append(settingDisplay("summaryTsMode", st.summaryTsMode())).append("\n");
        sb.append("- 总结方式 summaryMode: ").append(settingDisplay("summaryMode", st.summaryMode())).append("\n");
        sb.append("- 重新生成文稿清空收藏/笔记 regenClearLearn: ").append(settingDisplay("regenClearLearn", st.regenClearLearn())).append("\n");
        sb.append("- 清空前弹确认提示 regenClearPrompt: ").append(settingDisplay("regenClearPrompt", st.regenClearPrompt())).append("\n");
        sb.append("- 字幕双语开关联动 subBilingualLink: ").append(settingDisplay("subBilingualLink", st.subBilingualLink())).append("\n");
        sb.append("- 转写说话人分离 speakerDiarization: ").append(settingDisplay("speakerDiarization", st.speakerDiarization())).append("\n");
        sb.append("- 词块标注生成 chunkAnnotation: ").append(settingDisplay("chunkAnnotation", st.chunkAnnotation())).append("\n");
        sb.append("- 文稿标点优先 punctPreferAsr: ").append(settingDisplay("punctPreferAsr", st.punctPreferAsr())).append("\n");
        sb.append("- 订阅回填条数 followBackfill: ").append(st.followBackfill()).append("\n");
        sb.append("- AI 助手名称 aiName: ").append(st.aiName()).append("\n");
        sb.append("\n【凭据与外部服务状态（仅是否已配置，绝不返回内容）】\n");
        sb.append("- B站 Cookie: ").append(yn(st.hasBilibiliCookie())).append("\n");
        sb.append("- 抖音 Cookie: ").append(yn(st.hasDouyinCookie())).append("\n");
        sb.append("- YouTube Cookie: ").append(yn(st.hasYoutubeCookie())).append("\n");
        sb.append("- Twitter/X Cookie: ").append(yn(st.hasTwitterCookie())).append("\n");
        sb.append("- Instagram Cookie: ").append(yn(st.hasInstagramCookie())).append("\n");
        sb.append("- Facebook Cookie: ").append(yn(st.hasFacebookCookie())).append("\n");
        sb.append("- 有道查词密钥: ").append(yn(st.hasYoudao())).append("\n");
        sb.append("- 百度查词密钥: ").append(yn(st.hasBaidu())).append("\n");
        boolean llmReady = providerService.active(userId, ProviderService.KIND_LLM) != null;
        boolean asrReady = providerService.active(userId, ProviderService.KIND_ASR) != null;
        sb.append("- 大模型供应商（启用中）: ").append(llmReady ? "已配置" : "未配置").append("\n");
        sb.append("- 语音识别（启用中）: ").append(asrReady ? "已配置" : "未配置").append("\n");
        boolean driveOk = false;
        try {
            var ds = driveService.status(userId);
            driveOk = ds != null && ds.connected();
        } catch (Exception ignored) { /* 网盘状态探测失败按未连接处理 */
        }
        sb.append("- 百度网盘: ").append(driveOk ? "已连接" : "未连接").append("\n");
        sb.append("（可用 update_setting 修改上述行为偏好；Cookie/API Key/密码类不可由 AI 查看或修改）");
        return sb.toString();
    }

    private static int clampInt(JsonNode args, String field, int def, int max) {
        int v = args != null && args.hasNonNull(field) ? args.get(field).asInt(def) : def;
        return Math.max(1, Math.min(v, max));
    }

    private String execQueryHistory(long userId, String arguments) {
        var args = parseArgs(om, arguments);
        String keyword = text(args, "keyword");
        int limit = clampInt(args, "limit", 20, 50);
        List<WatchHistory> rows = watchHistoryMapper.selectList(
                new LambdaQueryWrapper<WatchHistory>()
                        .eq(WatchHistory::getUserId, userId)
                        .orderByDesc(WatchHistory::getWatchedAt)
                        .orderByDesc(WatchHistory::getId));
        if (rows.isEmpty()) {
            return "（暂无观看历史）";
        }
        List<Long> ids = rows.stream().map(WatchHistory::getTaskId).distinct().toList();
        Map<Long, VideoTask> tasks = new HashMap<>();
        for (int i = 0; i < ids.size(); i += 500) {
            var chunk = ids.subList(i, Math.min(ids.size(), i + 500));
            for (var t : taskMapper.selectBatchIds(chunk)) {
                tasks.put(t.getId(), t);
            }
        }
        List<WatchHistory> filtered = new ArrayList<>();
        for (WatchHistory h : rows) {
            var t = tasks.get(h.getTaskId());
            String title = titleOf(t);
            if (keyword == null || title.toLowerCase().contains(keyword.toLowerCase())) {
                filtered.add(h);
            }
            if (filtered.size() >= limit) break;
        }
        StringBuilder sb = new StringBuilder("【观看历史】最近 " + filtered.size() + " 条（共 " + rows.size() + " 条记录）\n");
        for (WatchHistory h : filtered) {
            var t = tasks.get(h.getTaskId());
            String title = titleOf(t);
            double pos = h.getPositionSeconds() == null ? 0 : h.getPositionSeconds();
            double dur = h.getDurationSeconds() != null ? h.getDurationSeconds()
                    : (t != null && t.getDuration() != null ? t.getDuration().doubleValue() : 0);
            String prog = dur > 0 ? fmtToolTs(pos) + " / " + fmtToolTs(dur) + "（" + Math.min(100, Math.round(pos * 100 / dur)) + "%）"
                    : fmtToolTs(pos);
            sb.append("- [").append(clamp(title, 60)).append("](/player/").append(h.getTaskId()).append(")")
                    .append("｜进度 ").append(prog)
                    .append("｜最近观看 ").append(h.getWatchedAt() == null ? "" : h.getWatchedAt())
                    .append(h.getDevice() == null ? "" : "｜设备 " + h.getDevice())
                    .append("\n");
        }
        return sb.toString();
    }

    private static String titleOf(VideoTask t) {
        if (t == null) {
            return "（任务已删除）";
        }
        if (t.getDisplayTitle() != null && !t.getDisplayTitle().isBlank()) {
            return t.getDisplayTitle();
        }
        return t.getTitle() == null ? ("任务 #" + t.getId()) : t.getTitle();
    }

    private String execQuerySubscriptions(long userId, String arguments) {
        var args = parseArgs(om, arguments);
        String keyword = text(args, "keyword");
        int limit = clampInt(args, "limit", 20, 50);
        boolean includeChannels = !args.hasNonNull("include_channels") || args.get("include_channels").asBoolean(true);
        boolean includeVideos = !args.hasNonNull("include_videos") || args.get("include_videos").asBoolean(true);
        StringBuilder sb = new StringBuilder();
        if (includeChannels) {
            List<com.vid2note.follow.FollowDtos.SubVO> subs = followService.listSubs(userId);
            if (subs.isEmpty()) {
                sb.append("【订阅频道】还没有订阅任何频道\n");
            } else {
                List<com.vid2note.follow.FollowDtos.SubVO> fs = subs.stream()
                        .filter(s -> keyword == null
                                || (s.creatorName() != null && s.creatorName().toLowerCase().contains(keyword.toLowerCase())))
                        .toList();
                sb.append("【订阅频道】共 ").append(subs.size()).append(" 个")
                        .append(keyword != null ? "（关键词命中 " + fs.size() + " 个）" : "").append("\n");
                int shown = 0;
                for (var s : fs) {
                    if (shown >= 30) {
                        sb.append("…（其余 ").append(fs.size() - shown).append(" 个未列出）\n");
                        break;
                    }
                    sb.append("- id=").append(s.id()).append("｜").append(s.creatorName() == null ? "未知创作者" : s.creatorName())
                            .append("｜").append(s.platform())
                            .append("｜新视频 ").append(s.newCount() == null ? 0 : s.newCount())
                            .append("｜").append(s.enabled() != null && s.enabled() == 1 ? "启用" : "已暂停")
                            .append("｜链接 /following?tab=channels\n");
                    shown++;
                }
            }
        }
        if (includeVideos) {
            try {
                var inbox = followService.listInbox(userId, limit);
                var items = inbox == null || inbox.items() == null ? List.<com.vid2note.follow.FollowDtos.VideoVO>of()
                        : inbox.items().stream()
                        .filter(v -> keyword == null
                                || (v.title() != null && v.title().toLowerCase().contains(keyword.toLowerCase()))
                                || (v.creatorName() != null && v.creatorName().toLowerCase().contains(keyword.toLowerCase())))
                        .limit(limit).toList();
                sb.append("【订阅动态】").append(keyword != null ? "关键词命中 " + items.size() + " 条" : "最近 " + items.size() + " 条").append("\n");
                if (items.isEmpty()) {
                    sb.append("（暂无未处理的新动态；更早的已忽略条目可能已收起）\n");
                }
                for (var v : items) {
                    sb.append("- [").append(clamp(v.title() == null ? "（无标题）" : v.title(), 60)).append("](/following?tab=dynamics)")
                            .append("｜创作者 ").append(v.creatorName() == null ? "未知" : v.creatorName())
                            .append("｜").append(v.platform())
                            .append(v.duration() == null ? "" : "｜时长 " + fmtToolTs(v.duration().doubleValue()))
                            .append("｜状态 ").append(v.state() == null ? "" : v.state())
                            .append(v.publishedAt() == null ? "" : "｜发布 " + v.publishedAt().toLocalDate())
                            .append(v.taskId() == null ? "" : "｜已建任务 /player/" + v.taskId())
                            .append("\n");
                }
            } catch (Exception e) { /* 读取失败已拼入工具返回文本 */
                sb.append("【订阅动态】读取失败：").append(e.getMessage()).append("\n");
            }
        }
        return sb.toString();
    }

    private String execQueryLearning(long userId, String arguments) {
        var args = parseArgs(om, arguments);
        String type = text(args, "type");
        if (type == null) {
            return "（缺少 type：notes / wordbooks / words / sent_notes）";
        }
        type = type.trim().toLowerCase();
        String keyword = text(args, "keyword");
        Long taskId = args.hasNonNull("task_id") ? args.get("task_id").asLong() : null;
        int limit = clampInt(args, "limit", 20, 50);
        StringBuilder sb = new StringBuilder();
        switch (type) {
            case "notes" -> {
                var list = learnSentService.noteSummaries(userId);
                var filtered = list.stream().filter(n -> keyword == null
                        || (n.title() != null && n.title().toLowerCase().contains(keyword.toLowerCase()))).toList();
                sb.append("【视频笔记聚合】共 ").append(list.size()).append(" 个有笔记/收藏的视频")
                        .append(keyword != null ? "（关键词命中 " + filtered.size() + " 个）" : "").append("\n");
                int shown = 0;
                for (var n : filtered) {
                    if (shown >= limit) {
                        sb.append("…（其余 ").append(filtered.size() - shown).append(" 个未列出）\n");
                        break;
                    }
                    sb.append("- [").append(clamp(String.valueOf(n.title()), 60)).append("](/notes/").append(n.taskId()).append(")")
                            .append("｜句笔记 ").append(n.noteCount()).append("｜句收藏 ").append(n.favCount())
                            .append(n.hasQuickNote() ? "｜有随记" : "")
                            .append(n.lastNoteAt() == null || n.lastNoteAt().isBlank() ? "" : "｜最近动态 " + n.lastNoteAt())
                            .append("\n");
                    shown++;
                }
                if (filtered.isEmpty()) sb.append("（没有匹配的视频笔记）\n");
            }
            case "wordbooks" -> {
                var books = wordbookService.list(userId);
                var filtered = books.stream().filter(b -> keyword == null
                        || (b.name() != null && b.name().toLowerCase().contains(keyword.toLowerCase()))).toList();
                sb.append("【生词本】共 ").append(books.size()).append(" 本\n");
                for (var b : filtered) {
                    if (keyword != null && b.name() != null && !b.name().toLowerCase().contains(keyword.toLowerCase())) continue;
                    sb.append("- [").append(clamp(b.name(), 40)).append("](/vocab?book=").append(b.id()).append(")")
                            .append("｜词数 ").append(b.wordCount())
                            .append(b.selected() ? "｜当前收词本" : "")
                            .append(b.preview() == null || b.preview().isEmpty() ? "" : "｜预览 " + String.join("、", b.preview()))
                            .append("\n");
                }
            }
            case "words" -> {
                var words = learnSentService.listWords(userId, keyword, null);
                sb.append("【生词】").append(keyword != null ? "匹配「" + keyword + "」" : "全部").append(" ").append(words.size()).append(" 个\n");
                int shown = 0;
                for (var w : words) {
                    if (shown >= limit) {
                        sb.append("…（其余 ").append(words.size() - shown).append(" 个未列出，可用 keyword 精确查找或提高 limit）\n");
                        break;
                    }
                    sb.append("- ").append(w.word());
                    if (w.lemma() != null && !w.lemma().equalsIgnoreCase(w.word())) sb.append(" (").append(w.lemma()).append(")");
                    if (w.definition() != null && !w.definition().isBlank()) sb.append("：").append(clamp(w.definition().replaceAll("\\s+", " "), 90));
                    if (w.taskTitle() != null && w.taskId() != null) {
                        sb.append("｜来源 [").append(clamp(w.taskTitle(), 40)).append("](/player/").append(w.taskId()).append(")");
                    }
                    sb.append("\n");
                    shown++;
                }
                if (words.isEmpty()) sb.append("（没有匹配的生词）\n");
            }
            case "sent_notes" -> {
                LambdaQueryWrapper<LearnSentNote> qw = new LambdaQueryWrapper<LearnSentNote>()
                        .eq(LearnSentNote::getUserId, userId);
                if (taskId != null) qw.eq(LearnSentNote::getTaskId, taskId);
                qw.orderByDesc(LearnSentNote::getUpdatedAt).orderByDesc(LearnSentNote::getId).last("LIMIT 500");
                List<LearnSentNote> notes = learnSentNoteMapper.selectList(qw);
                Map<Long, String> titles = new HashMap<>();
                for (Long tid : notes.stream().map(LearnSentNote::getTaskId).distinct().toList()) {
                    var t = taskMapper.selectById(tid);
                    titles.put(tid, t == null ? ("任务 #" + tid) : titleOf(t));
                }
                var filtered = notes.stream().filter(n -> keyword == null
                        || (n.getContent() != null && n.getContent().toLowerCase().contains(keyword.toLowerCase()))
                        || (titles.get(n.getTaskId()) != null && titles.get(n.getTaskId()).toLowerCase().contains(keyword.toLowerCase())))
                        .toList();
                sb.append("【句子笔记】共 ").append(notes.size()).append(" 条")
                        .append(keyword != null ? "（关键词命中 " + filtered.size() + " 条）" : "").append("\n");
                int shown = 0;
                for (var n : filtered) {
                    if (shown >= limit) {
                        sb.append("…（其余 ").append(filtered.size() - shown).append(" 条未列出）\n");
                        break;
                    }
                    sb.append("- [").append(clamp(titles.getOrDefault(n.getTaskId(), "任务 #" + n.getTaskId()), 50))
                            .append("](/notes/").append(n.getTaskId()).append(")")
                            .append("｜句 #").append(n.getSentIdx())
                            .append("｜").append(clamp(String.valueOf(n.getContent()).replaceAll("\\s+", " "), 120))
                            .append(n.getUpdatedAt() == null ? "" : "｜" + n.getUpdatedAt())
                            .append("\n");
                    shown++;
                }
                if (filtered.isEmpty()) sb.append("（没有匹配的句子笔记）\n");
            }
            default -> {
                return "（不支持的 type：" + type + "，可用 notes / wordbooks / words / sent_notes）";
            }
        }
        return sb.toString();
    }

    private String execQueryDrive(long userId, String arguments) {
        var args = parseArgs(om, arguments);
        String dir = text(args, "dir");
        if (dir == null) dir = "/";
        final String kw = text(args, "keyword");
        int limit = clampInt(args, "limit", 30, 60);
        try {
            var st = driveService.status(userId);
            if (st == null || !st.connected()) {
                return "（百度网盘未连接：请先到 /drive 页面扫码或导入 Cookie 登录）";
            }
            var list = driveService.list(userId, dir, true);
            List<com.vid2note.drive.DriveDtos.FileVO> entries = list.entries() == null ? List.of()
                    : list.entries().stream().filter(f -> kw == null
                    || (f.name() != null && f.name().toLowerCase().contains(kw.toLowerCase()))).toList();
            StringBuilder sb = new StringBuilder("【网盘目录 " + dir + "】" + (kw != null ? "关键词「" + kw + "」" : "")
                    + " 共 " + entries.size() + " 项（仅视频与文件夹）\n");
            int shown = 0;
            for (var f : entries) {
                if (shown >= limit) {
                    sb.append("…（其余 ").append(entries.size() - shown).append(" 项未列出）\n");
                    break;
                }
                if (f.isDir()) {
                    sb.append("- [文件夹] ").append(f.name()).append("｜路径 ").append(f.path()).append("\n");
                } else {
                    sb.append("- ").append(f.name()).append("｜视频｜").append(String.format("%.1f", f.size() / 1024.0 / 1024.0)).append("MB")
                            .append("｜路径 ").append(f.path());
                    if (f.taskId() != null) {
                        sb.append("｜已建任务 ").append(f.taskStatus()).append(" /player/").append(f.taskId());
                    }
                    sb.append("\n");
                }
                shown++;
            }
            if (entries.isEmpty()) sb.append("（该目录下没有匹配的视频/文件夹）\n");
            sb.append("入口：/drive?dir=").append(dir);
            return sb.toString();
        } catch (Exception e) { /* 读取失败已作为工具错误信息返回 */
            return "（读取网盘失败：" + e.getMessage() + "）";
        }
    }
}
