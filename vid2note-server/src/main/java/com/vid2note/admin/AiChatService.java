package com.vid2note.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.task.TaskStatus;
import com.vid2note.llm.LlmClient;
import com.vid2note.llm.LlmFlavor;
import com.vid2note.llm.LlmQuotaService;
import com.vid2note.user.ProviderService;
import com.vid2note.user.UserProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 全局 AI 助手（2026-11-16 一期；2026-12-04 #52 起对全部员工账号开放）：
 * POST /api/ai-chat/stream（SSE 流式，AiChatController）。卡片=该用户自己的启用 LLM 卡（缺卡回退平台卡，同 ProviderService.active 口径）。
 * 成本护栏：多轮 ≤20 条、单条消息 8000 字、注入上下文 16k 字、max_tokens 4000、管理员日限 100 次（kv 自然日口径）。
 * 豁免名单（vid2note.ai.exempt-emails，2026-11-17 #14）：命中=跳过日限 + 护栏放宽（多轮 80/单条 32k/上下文 96k/max_tokens 8000/图 16MB×16 张/请求体 64MB）。
 * 联网搜索=火山方舟当期 web_search 工具注入（tools:[{type:"web_search",sources:["doubao"]}]，仅豆包系支持）；
 * 不支持时 HTTP 4xx → SSE error 事件（业务码 43001），前端把搜索开关置灰并提示原因，禁止哑开关。
 * 安全：上下文只走白名单页面（播放器 note=文稿/总结，数据分析 analytics=聚合数字），数据由前端白名单字段组装，端点不透传任意页面数据。
 */
@Service
public class AiChatService {

    private static final Logger log = LoggerFactory.getLogger(AiChatService.class);

    private static final int MAX_TURNS = 20;
    /** 2026-12-05 用户反馈「上传一个文件就把文本预算用光」：原 8000 字过窄（一张 PDF 两三万字符），
     *  放宽到 32000（与豁免档一致）——参考主流 AI 助手单文件量级（Claude 200k/GPT 128k 上下文）。
     *  成本影响可控：max_tokens 仍 4000，长文档只影响输入侧；配合前端 32k 预算对齐，避免静默截断。 */
    private static final int MAX_MSG_CHARS = 32000;
    private static final int MAX_CONTEXT_CHARS = 16000;
    private static final int MAX_TOKENS = 4000;
    // 豁免名单放宽档（2026-11-17 #14 拍板口径；2026-11-18 上下文 48k→96k=文稿全量注入，
    // ≤1.5h 视频全文进上下文不截断，128k 模型容量内）
    private static final int MAX_TURNS_X = 80;
    private static final int MAX_MSG_CHARS_X = 32000;
    private static final int MAX_CONTEXT_CHARS_X = 96000;
    private static final int MAX_TOKENS_X = 8000;
    private static final int MAX_IMG_BYTES_X = 16 * 1024 * 1024;
    private static final int MAX_IMGS_PER_MSG_X = 16;
    private static final long MAX_BODY_BYTES_X = 64L * 1024 * 1024;
    // #23 检索式文稿注入（2026-11-19）护栏：单请求工具轮数/单次检索字符/累计检索字符上限（防死循环烧 token）
    private static final int MAX_TOOL_ROUNDS = 4;
    private static final int MAX_TOOL_FETCH_CHARS = 16000;
    private static final int MAX_TOOL_CHARS_TOTAL = 48000;

    private final ProviderService providerService;
    private final LlmClient llmClient;
    private final LlmQuotaService llmQuotaService;
    private final com.vid2note.task.TaskArtifactMapper artifactMapper;
    private final com.fasterxml.jackson.databind.ObjectMapper om;
    /** #65（2026-12-04）：长期记忆（L2 注入/哨兵写入 + L1 会话存档） */
    private final com.vid2note.memory.AiMemoryService memoryService;
    /** #65 L3：人设读取（user_setting.ai_persona） */
    private final com.vid2note.user.UserSettingMapper userSettingMapper;
    /** 需求 2026-12-05：任务检索工具（query_tasks / get_task_note）所需只读访问 */
    private final com.vid2note.task.VideoTaskMapper taskMapper;
    private final com.vid2note.task.TaskCategoryMapper categoryMapper;
    private final com.vid2note.task.TaskGroupMapper groupMapper;
    /** 2026-12-11：query_tasks 的「工作台口径」要排除订阅创作者任务（与工作台默认显示一致） */
    private final com.vid2note.follow.CreatorSubscriptionMapper creatorSubMapper;

    public AiChatService(ProviderService providerService, LlmClient llmClient,
                         LlmQuotaService llmQuotaService, com.vid2note.task.TaskArtifactMapper artifactMapper,
                         com.fasterxml.jackson.databind.ObjectMapper om,
                         com.vid2note.memory.AiMemoryService memoryService,
                         com.vid2note.user.UserSettingMapper userSettingMapper,
                         com.vid2note.task.VideoTaskMapper taskMapper,
                         com.vid2note.task.TaskCategoryMapper categoryMapper,
                         com.vid2note.task.TaskGroupMapper groupMapper,
                         com.vid2note.follow.CreatorSubscriptionMapper creatorSubMapper) {
        this.providerService = providerService;
        this.llmClient = llmClient;
        this.llmQuotaService = llmQuotaService;
        this.artifactMapper = artifactMapper;
        this.om = om;
        this.memoryService = memoryService;
        this.userSettingMapper = userSettingMapper;
        this.taskMapper = taskMapper;
        this.categoryMapper = categoryMapper;
        this.groupMapper = groupMapper;
        this.creatorSubMapper = creatorSubMapper;
    }

    /** content：String（纯文本）或 OpenAI 兼容 parts 数组（末条带图片时，二期多模态） */
    public record ChatTurn(String role, Object content) {
    }

    /** 页面上下文（白名单）：page=note|analytics|workbench；data=该页白名单字段组装的数据对象 */
    public record ChatContext(String page, Object data) {
    }

    /**
     * 对话请求。
     *
     * @param providerId ★2026-12-08 新增（#6④ 对话模型可选卡）：本次对话指定用哪张卡（user_provider.id）。
     *                   null/0 = 沿用原口径（对话专用卡 KIND_CHAT → 回退大模型启用卡）。
     *                   指定时服务端校验「属于本人 + kind 为 llm/chat + enabled」，越权/失效则回退默认并记日志，
     *                   不直接报错（避免前端本地存的卡 id 过期后整段对话不可用）。
     */
    public record ChatReq(List<ChatTurn> messages, Boolean thinking, Boolean webSearch, ChatContext context,
                          Long providerId) {
    }

    /** SSE 事件出口（端点桥接 SseEmitter；delta 抛异常=客户端断开，中止流） */
    public interface Sink {
        void delta(String type, String text);

        void done();

        void error(String code, String message);

        /** #65：哨兵协议写入成功 → 前端渲染「已记住」胶囊（可撤销）；默认空实现兼容既有调用方 */
        default void memo(java.util.List<java.util.Map<String, Object>> items) {
        }
    }

    // ================= #23 检索式文稿注入（2026-11-19） =================

    /** get_transcript 工具定义（OpenAI function 格式，流式 tools 通道） */
    private static final Map<String, Object> TRANSCRIPT_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "get_transcript",
                    "description", "检索当前视频文稿原文的指定时间段。返回该区间内每句话，"
                            + "行首带【m:ss】时间标记。需要回答视频中段具体内容、引用原话或核对细节时调用；"
                            + "可多次调用覆盖不同区间。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "start_sec", Map.of("type", "number", "description", "起始秒数"),
                                    "end_sec", Map.of("type", "number", "description", "结束秒数（不早于起始秒）")),
                            "required", java.util.List.of("start_sec", "end_sec"))));

    /** 需求 2026-12-05：工作台任务检索工具——按条件筛全部任务（不受前端上下文 500 条上限约束）。
     *  只读、仅本人任务、返回结构化摘要（不返回全文，正文另用 get_task_note 取）。 */
    private static final Map<String, Object> QUERY_TASKS_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "query_tasks",
                    "description", "检索当前用户的视频笔记任务。"
                            + "**scope 决定统计哪个板块，数量类问题必须写清口径**："
                            + "current（默认）=当前页面口径（工作台=未归档+按页面设置排除/计入订阅创作者任务；频道页=该创作者）；"
                            + "archived=只看归档任务；all=全库（含归档与订阅创作者任务）。"
                            + "可按状态/平台/分类/难度/关键词/时长过滤，或只取统计计数。"
                            + "返回条摘要：id/标题/状态/平台/分类/分组/难度/时长/创建时间/失败原因。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "scope", Map.of("type", "string",
                                            "description", "统计板块：current（当前页面口径，默认）/ archived（仅归档）/ all（全库含归档+订阅创作者）"),
                                    "status", Map.of("type", "string",
                                            "description", "任务状态：DONE/FAILED/处理中(PROCESSING) 或留空=全部"),
                                    "platform", Map.of("type", "string",
                                            "description", "平台标识：youtube/bilibili/douyin/local 等，留空=全部"),
                                    "category", Map.of("type", "string",
                                            "description", "分类名（模糊匹配），留空=全部"),
                                    "keyword", Map.of("type", "string",
                                            "description", "标题关键词（模糊匹配）"),
                                    "level", Map.of("type", "string",
                                            "description", "CEFR 难度 A1~C2，留空=全部"),
                                    "min_duration_sec", Map.of("type", "number", "description", "最小时长（秒）"),
                                    "max_duration_sec", Map.of("type", "number", "description", "最大时长（秒）"),
                                    "limit", Map.of("type", "integer",
                                            "description", "最多返回条数（默认 100，上限 300）"),
                                    "count_only", Map.of("type", "boolean",
                                            "description", "true=只返回统计（总数/按状态/按平台/按分类），不列明细")))));

    /** 需求 2026-12-05：读某个任务的产物内容（总结全文 / 文稿片段），配合 query_tasks 使用。 */
    private static final Map<String, Object> GET_TASK_NOTE_TOOL = Map.of(
            "type", "function",
            "function", Map.of(
                    "name", "get_task_note",
                    "description", "读取指定任务的笔记内容：kind=summary 返回总结全文，"
                            + "kind=transcript 按起止秒返回文稿片段（行首带【m:ss】）。可多次调用。",
                    "parameters", Map.of(
                            "type", "object",
                            "properties", Map.of(
                                    "task_id", Map.of("type", "integer", "description", "任务 id（来自 query_tasks 结果）"),
                                    "kind", Map.of("type", "string", "description", "summary（总结）或 transcript（文稿）"),
                                    "start_sec", Map.of("type", "number", "description", "文稿起始秒（kind=transcript 时用）"),
                                    "end_sec", Map.of("type", "number", "description", "文稿结束秒（kind=transcript 时用）")),
                            "required", java.util.List.of("task_id", "kind"))));

    private static final String TASK_TOOL_HINT = """
    你可以用 query_tasks 检索该用户的视频笔记任务。
    ★口径规则（2026-12-11 用户反馈，必须遵守）：
    1) 页面上下文里的 displayTotal/counts.total 就是页面右上角「共 N 个任务」的权威数字（工作台含分组内任务），
       问「工作台/当前页面展示多少任务」时优先直接用它，不要用 query_tasks 的全库数字替换它。
    2) 工作台默认口径=未归档 + 按设置可能排除订阅创作者任务；任务全库（含归档/订阅创作者）要用 scope=all，
       归档板块用 scope=archived。回答数量时必须写明口径（工作台当前视图 / 频道页 / 归档 / 全库），
       不要把全库数字说成工作台数字。
    3) 判断某类任务有多少、找特定标题/平台/分类/难度的任务、查失败任务及原因时，先调 query_tasks；
       需要具体内容再对目标 id 调 get_task_note。计数类问题以 query_tasks 的 count_only 结果为准，不要估算。""";

    private static final String TOOL_HINT = """
            注入的文稿数据可能因字符预算截断或省略中段。你可以调用 get_transcript(start_sec, end_sec) 工具\
            检索视频任意时间段的文稿原文（返回行首带【m:ss】标记），多次调用可覆盖任意区间。\
            被问到已注入范围之外（中段/尾段）的内容时先检索再回答，不要编造。""";

    /** 文稿数据源（note 页 taskId → cues.json 一次载入；fetch 按秒区间过滤+字符封顶） */
    private record TranscriptSource(long taskId, double totalSec, java.util.List<com.vid2note.asr.Cue> cues) {
        /** 取 [start,end] 区间文稿；行带【m:ss】前缀，超 MAX_TOOL_FETCH_CHARS 截断并标注 */
        String fetch(double start, double end) {
            StringBuilder sb = new StringBuilder();
            for (com.vid2note.asr.Cue c : cues) {
                if (c.e() < start || c.s() > end) {
                    continue;
                }
                String line = "【" + AiChatService.fmtToolTs(c.s()) + "】" + (c.t() == null ? "" : c.t().trim());
                if (sb.length() + line.length() > AiChatService.MAX_TOOL_FETCH_CHARS) {
                    sb.append("\n…（该区间文稿过长已截断，可缩小区间分次检索）…");
                    break;
                }
                sb.append(line).append('\n');
            }
            if (sb.isEmpty()) {
                return "（" + AiChatService.fmtToolTs(start) + " ~ " + AiChatService.fmtToolTs(end)
                        + " 区间没有文稿内容；视频总时长 " + AiChatService.fmtToolTs(totalSec) + "）";
            }
            return sb.toString();
        }
    }

    /** note 页上下文 → 文稿源（taskId 合法且 cues.json 存在才返回；null=不启用工具） */
    private TranscriptSource noteTranscriptSource(ChatContext ctx) {
        if (ctx == null || !"note".equals(ctx.page()) || !(ctx.data() instanceof Map<?, ?> data)) {
            return null;
        }
        Object raw = data.get("taskId");
        long tid = raw instanceof Number n ? n.longValue() : -1;
        if (tid <= 0) {
            return null;
        }
        try {
            com.vid2note.task.TaskArtifact a = artifactMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.vid2note.task.TaskArtifact>()
                            .eq(com.vid2note.task.TaskArtifact::getTaskId, tid)
                            .eq(com.vid2note.task.TaskArtifact::getType, com.vid2note.task.TaskArtifact.CUES));
            if (a == null || !java.nio.file.Files.exists(java.nio.file.Path.of(a.getPath()))) {
                return null;
            }
            java.util.List<com.vid2note.asr.Cue> cues = om.readValue(java.nio.file.Path.of(a.getPath()).toFile(),
                    om.getTypeFactory().constructCollectionType(java.util.List.class, com.vid2note.asr.Cue.class));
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

    /** 工具参数解析：{start_sec,end_sec} JSON；非法回退 [0,600]，start≥end 回退 start+600，负值钳 0 */
    private static double[] parseRange(String arguments) {
        double start = 0;
        double end = 600;
        try {
            com.fasterxml.jackson.databind.JsonNode n = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(arguments == null ? "{}" : arguments);
            if (n.hasNonNull("start_sec")) {
                start = n.path("start_sec").asDouble();
            }
            if (n.hasNonNull("end_sec")) {
                end = n.path("end_sec").asDouble();
            }
        } catch (Exception ignored) {
            // 模型输出非法 JSON：回退默认区间
        }
        if (start < 0) {
            start = 0;
        }
        if (end <= start) {
            end = start + 600;
        }
        return new double[]{start, end};
    }

    /** 秒 → h:mm:ss / m:ss（工具中间态提示与文稿行前缀同口径） */
    static String fmtToolTs(double sec) {
        long s = Math.max(0, Math.round(sec));
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long r = s % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, r) : String.format("%d:%02d", m, r);
    }

    private static final String SYSTEM_BASE = """
            你是 vid2note 平台的 AI 助手，简洁、准确、友好。回答用中文（用户用其他语言时跟随用户）。\
            用 Markdown 适度排版（列表/加粗），不要输出过长的废话。""";

    private static final String CONTEXT_RULES = """
            以下是当前页面注入的数据，请仅基于这些数据回答：数据不够就明说，不要编造数字；\
            计数类问题只能基于注入的结构化数据计算，不要凭空估算；\
            提到视频内容位置时用【mm:ss】格式输出时间戳（依据文稿行首的时间标记）。""";

    /** 一次流式对话（同步阻塞直到 LLM 流结束；端点在工作线程里调用） */
    public void stream(long adminUserId, ChatReq req, Sink sink) {
        // 日限（管理员计入当日额度，独立 key/上限；豁免名单跳过）
        boolean exempt = llmQuotaService.isExempt(adminUserId);
        if (!exempt) {
            try {
                llmQuotaService.checkAdmin(adminUserId);
            } catch (BizException e) {
                sink.error("RATE_LIMITED", e.getMessage());
                return;
            }
        }
        // 卡片：★2026-12-08 #6④ 支持面板内切换——req.providerId 优先；否则对话专用卡（KIND_CHAT）
        // 缺省回退 LLM 启用卡（ProviderService.active 回退口径）
        UserProvider p = resolveChatProvider(adminUserId, req.providerId());
        if (p == null) {
            sink.error("NO_LLM", "未配置启用中的大模型供应商（设置 → 大模型），AI 助手不可用");
            return;
        }
        String apiKey = providerService.decryptKey(p);
        LlmFlavor flavor = LlmFlavor.of(p.getBaseUrl());

        // 组装消息：上下文 system + 历史（截断护栏）+ 末条必须 user
        List<LlmClient.ChatMessage> messages = buildMessages(adminUserId, req, exempt);
        if (messages == null) {
            sink.error("BAD_REQUEST", "消息为空或格式不正确");
            return;
        }

        boolean thinking = !Boolean.FALSE.equals(req.thinking());
        boolean webSearch = Boolean.TRUE.equals(req.webSearch());
        // 视觉护栏（2026-11-16 二期）：单图 ≤4MB、每条 ≤4 图、请求体 ≤16MB（内存 base64 直传不落盘）；豁免放宽档
        String imgGuard = imageGuard(messages, exempt);
        if (imgGuard != null) {
            sink.error("IMAGE_TOO_LARGE", imgGuard);
            return;
        }
        // flavor 单点分流：联网 extraBody + 思考参数（修一期 tools 误用 Responses 格式）
        Map<String, Object> extraBody = new HashMap<>();
        if (webSearch) {
            Map<String, Object> ws = flavor.webSearchExtraBody(p.getModel());
            if (ws == null) {
                sink.error("WEB_SEARCH_UNSUPPORTED", "当前供应商卡/模型不支持联网搜索（flavor=" + flavor + "，需按当期文档开通对应服务），已关闭该开关。");
                return;
            }
            extraBody.putAll(ws);
        }
        flavor.applyThinking(extraBody, thinking, p.getModel());

        // #23 检索式文稿注入（2026-11-19）：note 页带 taskId 时注册 get_transcript 工具，
        // 模型按需检索任意时间段文稿原文（3.4h 级超长视频中段可问；上下文常驻只留总结+分段）
        TranscriptSource source = noteTranscriptSource(req.context());
        // 需求 2026-12-05：工作台/笔记页都可检索全部任务（任务检索工具独立于文稿检索）
        boolean taskTools = req.context() != null
                && ("workbench".equals(req.context().page()) || "note".equals(req.context().page()));
        if (source != null) {
            if (webSearch && flavor == LlmFlavor.DEEPSEEK) {
                // DeepSeek 官方限制（2026-11 全家桶 API 文档）：deepseek_web_search/deepseek_read_url
                // 不能与其他工具同用（混用 400 "other tools cannot be used together"）——联网与文稿
                // 检索显式二选一（禁止哑开关），不像哑处理那样静默去掉一边
                sink.error("WEB_SEARCH_CONFLICT",
                        "DeepSeek 联网搜索暂不能与「文稿检索」同时使用（官方限制：联网工具不能与其他工具混用）。"
                                + "问笔记相关内容请关闭联网；需要联网搜索请换到工作台等非笔记页。");
                return;
            }
            Object wsTools = extraBody.get("tools");
            List<Object> tools = new ArrayList<>();
            if (wsTools instanceof List<?> l) {
                // 联网搜索（DeepSeek/智谱用 tools 通道）与 function 工具同列表合并
                tools.addAll(l);
            }
            tools.add(TRANSCRIPT_TOOL);
            if (taskTools) {
                tools.add(QUERY_TASKS_TOOL);
                tools.add(GET_TASK_NOTE_TOOL);
            }
            extraBody.put("tools", tools);
            messages.add(LlmClient.ChatMessage.system(TOOL_HINT));
            if (taskTools) {
                messages.add(LlmClient.ChatMessage.system(TASK_TOOL_HINT));
            }
        } else if (taskTools) {
            // 笔记页无转录源（如无文稿）但仍有任务检索需求
            if (webSearch && flavor == LlmFlavor.DEEPSEEK) {
                sink.error("WEB_SEARCH_CONFLICT",
                        "DeepSeek 联网搜索暂不能与「任务检索」同时使用（官方限制：联网工具不能与其他工具混用）。"
                                + "需要检索任务请关闭联网。");
                return;
            }
            Object wsTools2 = extraBody.get("tools");
            List<Object> tools2 = new ArrayList<>();
            if (wsTools2 instanceof List<?> l2) {
                tools2.addAll(l2);
            }
            tools2.add(QUERY_TASKS_TOOL);
            tools2.add(GET_TASK_NOTE_TOOL);
            extraBody.put("tools", tools2);
            messages.add(LlmClient.ChatMessage.system(TASK_TOOL_HINT));
        }
        log.info("AI 助手流式请求: admin={}, page={}, turns={}, thinking={}, webSearch={}, flavor={}, card={}/{}, transcriptTool={}",
                adminUserId, req.context() == null ? "null" : req.context().page(),
                req.messages() == null ? 0 : req.messages().size(), thinking, webSearch, flavor, p.getBaseUrl(), p.getModel(),
                source != null);

        try {
            int rounds = 0;
            long toolChars = 0;
            // #65：哨兵剥离器（只对 content 生效；reasoning/tool 中间态原样透传）
            // 2026-12-05 修复：过滤器**每轮 tool loop 重建**（原来在循环外共用，某轮哨兵被 tool_call 截断
            // 未闭合时 inside=true 会带到下一轮，把后续所有正文当哨兵内容吞掉）。逐轮解析到的记忆累积到这里。
            final java.util.List<com.vid2note.memory.AiMemoryService.MemoItem> collectedMemos = new ArrayList<>();
            while (true) {
                final com.vid2note.memory.MemoStreamFilter memoFilter = new com.vid2note.memory.MemoStreamFilter();
                LlmClient.StreamTurn turn = llmClient.streamChat(p.getBaseUrl(), apiKey, p.getModel(), messages,
                        exempt ? MAX_TOKENS_X : MAX_TOKENS, extraBody, (type, text) -> {
                            if ("content".equals(type)) {
                                String safe = memoFilter.feed(text);
                                if (!safe.isEmpty()) {
                                    sink.delta(type, safe);
                                }
                            } else {
                                sink.delta(type, text);
                            }
                        });
                // 本轮收尾：未闭合残料一律吐回前端（不跨轮滞留），已完整解析的哨兵转入累积列表
                String turnRest = memoFilter.finish();
                if (!turnRest.isEmpty()) {
                    sink.delta("content", turnRest);
                }
                collectedMemos.addAll(memoFilter.items());
                if (!turn.hasToolCalls() || rounds >= MAX_TOOL_ROUNDS) {
                    // 收尾：落库累积的哨兵记忆 → 通知前端 → done（残料已在上方逐轮吐回）
                    try {
                        var saved = memoryService.saveMemos(adminUserId, collectedMemos);
                        if (!saved.isEmpty()) {
                            java.util.List<java.util.Map<String, Object>> brief = new java.util.ArrayList<>();
                            for (var m : saved) {
                                brief.add(java.util.Map.of("id", m.getId(), "scope", m.getScope(),
                                        "title", m.getTitle() == null ? "" : m.getTitle()));
                            }
                            sink.memo(brief);
                        }
                    } catch (Exception e) {
                        log.warn("哨兵记忆落库失败（不影响回复）: {}", e.getMessage());
                    }
                    sink.done();
                    return;
                }
                rounds++;
                // assistant 回合（带 tool_calls）回填消息列表；id 缺失的补生成（部分模型流式不回传 id）
                List<Map<String, Object>> tcMaps = new ArrayList<>();
                for (int i = 0; i < turn.toolCalls().size(); i++) {
                    LlmClient.ToolCall tc = turn.toolCalls().get(i);
                    String id = tc.id() == null || tc.id().isBlank() ? "call_" + rounds + "_" + i : tc.id();
                    Map<String, Object> fn = new HashMap<>();
                    fn.put("name", tc.name() == null ? "get_transcript" : tc.name());
                    fn.put("arguments", tc.arguments() == null || tc.arguments().isBlank() ? "{}" : tc.arguments());
                    Map<String, Object> m = new HashMap<>();
                    m.put("id", id);
                    m.put("type", "function");
                    m.put("function", fn);
                    tcMaps.add(m);
                }
                messages.add(LlmClient.ChatMessage.assistantToolCalls(turn.content(), tcMaps));
                for (int i = 0; i < turn.toolCalls().size(); i++) {
                    LlmClient.ToolCall tc = turn.toolCalls().get(i);
                    String id = tc.id() == null || tc.id().isBlank() ? "call_" + rounds + "_" + i : tc.id();
                    String toolName = tc.name() == null ? "get_transcript" : tc.name();
                    String result;
                    if ("query_tasks".equals(toolName)) {
                        sink.delta("tool", "正在检索任务列表…");
                        result = execQueryTasks(adminUserId, tc.arguments(), toolChars, req.context());
                    } else if ("get_task_note".equals(toolName)) {
                        sink.delta("tool", "正在读取任务内容…");
                        result = execGetTaskNote(adminUserId, tc.arguments(), toolChars);
                    } else {
                        // 默认=文稿检索：解析起止秒 → 取文稿段（前端渲染「正在检索文稿 x~y」中间态）
                        if (source == null) {
                            messages.add(LlmClient.ChatMessage.tool(id, "（当前页面无文稿可检索）"));
                            continue;
                        }
                        double[] range = parseRange(tc.arguments());
                        if (toolChars >= MAX_TOOL_CHARS_TOTAL) {
                            result = "（检索总量已达上限，请基于已获取的内容回答）";
                        } else {
                            String seg = source.fetch(range[0], range[1]);
                            toolChars += seg.length();
                            result = seg;
                        }
                        log.info("AI 助手文稿检索: admin={}, taskId={}, round={}/{} → [{} ~ {}] {} 字符",
                                adminUserId, source.taskId, rounds, MAX_TOOL_ROUNDS,
                                fmtToolTs(range[0]), fmtToolTs(range[1]), result.length());
                        sink.delta("tool", "正在检索文稿 " + fmtToolTs(range[0]) + " ~ " + fmtToolTs(range[1]));
                    }
                    messages.add(LlmClient.ChatMessage.tool(id, result));
                }
            }
        } catch (BizException e) {
            String msg = String.valueOf(e.getMessage());
            if (webSearch && isWebSearchUnsupported(msg)) {
                // 明确业务码：前端把联网开关置灰并提示原因（禁止哑开关）
                sink.error("WEB_SEARCH_UNSUPPORTED", "当前供应商卡/模型不支持联网搜索（web_search 工具被拒绝），已关闭该开关。" + msg);
            } else {
                sink.error("LLM_ERROR", msg);
            }
        } catch (Exception e) {
            sink.error("LLM_ERROR", e.getClass().getSimpleName() + " " + e.getMessage());
        }
    }

// ================= 需求 2026-12-05：任务检索工具实现 =================

    /** 任务检索结果字符上限（单次调用；防一次吐太多烧 token） */
    private static final int MAX_TASK_TOOL_CHARS = 12000;

    /** 工作台口径：排除当前用户已订阅创作者的任务（author_id 可能为 NULL 的老任务仍保留，与前端 SQL 口径一致） */
    private void excludeSubscribedCreatorTasks(
            LambdaQueryWrapper<com.vid2note.task.VideoTask> qw, long userId) {
        java.util.List<String> uids;
        try {
            uids = creatorSubMapper.listCreatorUids(userId);
        } catch (Exception e) {
            return; // 订阅表异常时不做排除（宁可比页面多，不要漏任务）
        }
        if (uids == null || uids.isEmpty()) {
            return;
        }
        qw.and(w -> w.isNull(com.vid2note.task.VideoTask::getAuthorId)
                .or().notIn(com.vid2note.task.VideoTask::getAuthorId, uids));
    }

    /**
     * query_tasks：按条件检索当前用户任务（只读、user_id 限定）。
     * 2026-12-11：加 **范围（scope）**——修复「AI 把工作台+归档+订阅创作者全库 476 条当成工作台数字」的混淆：
     *  · current（默认）：工作台页=未归档 + 按设置排除订阅创作者；频道页=该创作者；
     *  · archived：仅归档任务；
     *  · all：全库（含归档与订阅创作者任务）。
     * 返回纯文本摘要（模型友好，比 JSON 省 token）：先给统计头（带范围标签），再列明细。
     */
    private String execQueryTasks(long userId, String arguments, long usedChars, ChatContext ctx) {
        com.fasterxml.jackson.databind.JsonNode args;
        try {
            args = om.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
        } catch (Exception e) {
            args = om.createObjectNode();
        }
        String scopeArg = text(args, "scope");
        Map<?, ?> ctxData = ctx != null && ctx.data() instanceof Map<?, ?> m ? m : Map.of();
        Map<?, ?> ctxScope = ctxData.get("scope") instanceof Map<?, ?> m ? m : Map.of();
        String page = ctx == null ? "" : safe(ctx.page());
        String scopeMode;
        if ("all".equalsIgnoreCase(scopeArg)) {
            scopeMode = "all";
        } else if ("archived".equalsIgnoreCase(scopeArg)) {
            scopeMode = "archived";
        } else if ("workbench".equals(page)) {
            scopeMode = "channel".equals(String.valueOf(ctxScope.get("mode"))) ? "channel" : "workbench";
        } else {
            // note / analytics 等非工作台页面默认沿用旧口径（全库）
            scopeMode = "all";
        }
        boolean archivedView = Boolean.TRUE.equals(ctxScope.get("archivedView"));
        boolean hideSubscribed = Boolean.TRUE.equals(ctxScope.get("hideSubscribedCreators"));
        String channelUid = ctxScope.get("channelUid") == null ? "" : String.valueOf(ctxScope.get("channelUid"));
        String channelName = ctxScope.get("channelName") == null ? "" : String.valueOf(ctxScope.get("channelName"));
        String status = text(args, "status");
        String platform = text(args, "platform");
        String category = text(args, "category");
        String keyword = text(args, "keyword");
        String level = text(args, "level");
        Double minDur = args.hasNonNull("min_duration_sec") ? args.get("min_duration_sec").asDouble() : null;
        Double maxDur = args.hasNonNull("max_duration_sec") ? args.get("max_duration_sec").asDouble() : null;
        int limit = Math.max(1, Math.min(args.hasNonNull("limit") ? args.get("limit").asInt() : 100, 300));
        boolean countOnly = args.hasNonNull("count_only") && args.get("count_only").asBoolean();

        LambdaQueryWrapper<com.vid2note.task.VideoTask> qw =
                new LambdaQueryWrapper<com.vid2note.task.VideoTask>()
                        .eq(com.vid2note.task.VideoTask::getUserId, userId)
                        .ne(com.vid2note.task.VideoTask::getStatus, TaskStatus.DELETED);
        // 2026-12-11：按板块口径过滤（工作台默认=未归档、按设置排除订阅创作者；频道页=该创作者）
        if ("workbench".equals(scopeMode)) {
            qw.eq(com.vid2note.task.VideoTask::getArchived, archivedView ? 1 : 0);
            if (hideSubscribed) excludeSubscribedCreatorTasks(qw, userId);
        } else if ("channel".equals(scopeMode)) {
            qw.eq(com.vid2note.task.VideoTask::getArchived, archivedView ? 1 : 0);
            if (!channelUid.isBlank()) qw.eq(com.vid2note.task.VideoTask::getAuthorId, channelUid);
        } else if ("archived".equals(scopeMode)) {
            qw.eq(com.vid2note.task.VideoTask::getArchived, 1);
        }
        // all：不限定归档/订阅创作者（与旧行为一致）
        if (status != null) {
            if ("PROCESSING".equalsIgnoreCase(status) || "处理中".equals(status)) {
                qw.in(com.vid2note.task.VideoTask::getStatus, TaskStatus.PROCESSING);
            } else {
                qw.eq(com.vid2note.task.VideoTask::getStatus, status.toUpperCase());
            }
        }
        if (platform != null) {
            qw.eq(com.vid2note.task.VideoTask::getPlatform, platform.toLowerCase());
        }
        if (level != null) {
            qw.eq(com.vid2note.task.VideoTask::getLangLevel, level.toUpperCase());
        }
        if (keyword != null) {
            qw.like(com.vid2note.task.VideoTask::getTitle, keyword);
        }
        if (minDur != null) {
            qw.ge(com.vid2note.task.VideoTask::getDuration, java.math.BigDecimal.valueOf(minDur));
        }
        if (maxDur != null) {
            qw.le(com.vid2note.task.VideoTask::getDuration, java.math.BigDecimal.valueOf(maxDur));
        }
        qw.orderByDesc(com.vid2note.task.VideoTask::getCreatedAt);

        java.util.List<com.vid2note.task.VideoTask> all = taskMapper.selectList(qw);
        // 分类过滤（分类名 → id，模糊匹配）
        if (category != null) {
            java.util.List<com.vid2note.task.TaskCategory> cats = categoryMapper.selectList(
                    new LambdaQueryWrapper<com.vid2note.task.TaskCategory>()
                            .eq(com.vid2note.task.TaskCategory::getUserId, userId));
            java.util.Set<Long> ids = new java.util.HashSet<>();
            for (com.vid2note.task.TaskCategory c : cats) {
                if (c.getName() != null && c.getName().contains(category)) {
                    ids.add(c.getId());
                }
            }
            all = all.stream().filter(t -> t.getCategoryId() != null && ids.contains(t.getCategoryId())).toList();
        }

        // 统计头（始终给全量口径，不受 limit 影响）
        java.util.Map<String, Long> byStatus = new java.util.LinkedHashMap<>();
        java.util.Map<String, Long> byPlatform = new java.util.LinkedHashMap<>();
        long totalSec = 0;
        for (com.vid2note.task.VideoTask t : all) {
            byStatus.merge(String.valueOf(t.getStatus()), 1L, Long::sum);
            byPlatform.merge(String.valueOf(t.getPlatform()), 1L, Long::sum);
            if (t.getDuration() != null) {
                totalSec += t.getDuration().longValue();
            }
        }
        StringBuilder sb = new StringBuilder();
        String scopeLabel;
        if ("workbench".equals(scopeMode)) {
            scopeLabel = "工作台当前口径（" + (archivedView ? "归档视图" : "未归档")
                    + (hideSubscribed ? "、不含订阅创作者任务" : "、含订阅创作者任务") + "）";
        } else if ("channel".equals(scopeMode)) {
            scopeLabel = "创作者「" + (channelName.isBlank() ? channelUid : channelName) + "」的频道页（"
                    + (archivedView ? "归档视图" : "未归档") + "）";
        } else if ("archived".equals(scopeMode)) {
            scopeLabel = "归档任务（全部创作者）";
        } else {
            scopeLabel = "全库（含归档与订阅创作者任务）";
        }
        sb.append("【任务检索结果｜范围=").append(scopeLabel).append("】命中 ").append(all.size()).append(" 条");
        if (!byStatus.isEmpty()) {
            sb.append("｜按状态 ").append(byStatus);
        }
        if (!byPlatform.isEmpty()) {
            sb.append("｜按平台 ").append(byPlatform);
        }
        if (totalSec > 0) {
            sb.append("｜总时长 ").append(fmtToolTs(totalSec));
        }
        sb.append("\n");
        if (!"all".equals(scopeMode)) {
            sb.append("（口径说明：以上为「").append(scopeLabel).append("」；如用户问的是全库/含归档/含订阅创作者，")
                    .append("请用 scope=all 重新查询，并在回答里说明不同口径的差异。）\n");
        }
        if (countOnly) {
            return sb.toString();
        }
        // 分类/分组名映射（明细里显示中文名而非 id）
        java.util.Map<Long, String> catNames = new java.util.HashMap<>();
        for (com.vid2note.task.TaskCategory c : categoryMapper.selectList(
                new LambdaQueryWrapper<com.vid2note.task.TaskCategory>()
                        .eq(com.vid2note.task.TaskCategory::getUserId, userId))) {
            catNames.put(c.getId(), c.getName());
        }
        java.util.Map<Long, String> grpNames = new java.util.HashMap<>();
        for (com.vid2note.task.TaskGroup g : groupMapper.selectList(
                new LambdaQueryWrapper<com.vid2note.task.TaskGroup>()
                        .eq(com.vid2note.task.TaskGroup::getUserId, userId))) {
            grpNames.put(g.getId(), g.getName());
        }
        int shown = 0;
        for (com.vid2note.task.VideoTask t : all) {
            if (shown >= limit) {
                sb.append("…（还有 ").append(all.size() - shown).append(" 条未列出，可加过滤条件或提高 limit）\n");
                break;
            }
            String cat = t.getCategoryId() == null ? "" : "｜分类:" + catNames.getOrDefault(t.getCategoryId(), "?");
            String grp = t.getGroupId() == null ? "" : "｜分组:" + grpNames.getOrDefault(t.getGroupId(), "?");
            String fail = TaskStatus.FAILED.equals(t.getStatus()) && t.getErrorMsg() != null
                    ? "｜失败原因:" + clamp(t.getErrorMsg(), 80) : "";
            sb.append("- id=").append(t.getId())
                    .append("｜").append(clamp(String.valueOf(t.getTitle()), 60))
                    .append("｜").append(t.getStatus())
                    .append("｜").append(t.getPlatform())
                    .append(t.getDuration() == null ? "" : "｜" + fmtToolTs(t.getDuration().doubleValue()))
                    .append(t.getLangLevel() == null ? "" : "｜" + t.getLangLevel())
                    .append(cat).append(grp).append(fail)
                    .append("｜").append(t.getCreatedAt() == null ? "" : t.getCreatedAt().toLocalDate())
                    .append("\n");
            shown++;
            if (sb.length() > MAX_TASK_TOOL_CHARS) {
                sb.append("…（输出已达字符上限，剩余 ").append(all.size() - shown).append(" 条省略）\n");
                break;
            }
        }
        return sb.toString();
    }

    /**
     * get_task_note：读某任务的总结全文或文稿片段（复用笔记页的加载逻辑）。
     * 只允许读本人任务（userId 校验）。
     */
    private String execGetTaskNote(long userId, String arguments, long usedChars) {
        com.fasterxml.jackson.databind.JsonNode args;
        try {
            args = om.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
        } catch (Exception e) {
            return "（参数解析失败）";
        }
        long taskId = args.path("task_id").asLong(0);
        String kind = text(args, "kind");
        if (taskId <= 0) {
            return "（缺少 task_id）";
        }
        com.vid2note.task.VideoTask t = taskMapper.selectById(taskId);
        if (t == null || !Long.valueOf(userId).equals(t.getUserId())
                || TaskStatus.DELETED.equals(t.getStatus())) {
            return "（任务不存在或无权访问：id=" + taskId + "）";
        }
        java.util.Map<String, String> arts = artifactMap(taskId);
        if (kind == null || "summary".equalsIgnoreCase(kind)) {
            String md = readText(arts.get(com.vid2note.task.TaskArtifact.SUMMARY));
            if (md == null || md.isBlank()) {
                return "（该任务还没有总结内容）";
            }
            return "【任务 " + taskId + " 总结】" + clamp(md, 16000);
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

    private static String text(com.fasterxml.jackson.databind.JsonNode n, String field) {
        if (n == null || !n.hasNonNull(field)) {
            return null;
        }
        String v = n.get(field).asText(null);
        return v == null || v.isBlank() ? null : v.trim();
    }

// ===== 需求 2026-12-05：任务检索工具所需的辅助（map 读取 / 按 id 建文稿源 / 默认取值） =====

    /** 任务产物路径映射（type → path），供工具读取总结/文稿 */
    private java.util.Map<String, String> artifactMap(long taskId) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        for (com.vid2note.task.TaskArtifact a : artifactMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.vid2note.task.TaskArtifact>()
                        .eq(com.vid2note.task.TaskArtifact::getTaskId, taskId))) {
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
        } catch (Exception e) {
            return null;
        }
    }

    /** 按 taskId 直接构建文稿源（get_task_note 用；与 noteTranscriptSource 同口径） */
    private TranscriptSource transcriptSourceOf(long taskId) {
        try {
            com.vid2note.task.TaskArtifact a = artifactMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.vid2note.task.TaskArtifact>()
                            .eq(com.vid2note.task.TaskArtifact::getTaskId, taskId)
                            .eq(com.vid2note.task.TaskArtifact::getType, com.vid2note.task.TaskArtifact.CUES));
            if (a == null || !java.nio.file.Files.exists(java.nio.file.Path.of(a.getPath()))) {
                return null;
            }
            java.util.List<com.vid2note.asr.Cue> cues = om.readValue(java.nio.file.Path.of(a.getPath()).toFile(),
                    om.getTypeFactory().constructCollectionType(java.util.List.class, com.vid2note.asr.Cue.class));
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

    /** 供应商拒绝 web_search 工具的错误特征（各网关措辞不一，宽松匹配参数类报错） */
    private static boolean isWebSearchUnsupported(String msg) {
        String m = msg.toLowerCase();
        return m.contains("web_search") || m.contains("web search") || m.contains("tool")
                || m.contains("search") || m.contains("not support") || m.contains("unsupported")
                || m.contains("invalid parameter") || m.contains("参数");
    }

    /**
     * 视觉护栏：单图 base64 ≤4MB、每条消息 ≤8 图（#57 2026-12-04 由 4 提至 8，与前端附件上限一致）、
     * 请求体（消息总字节数）≤16MB；豁免放宽档（16MB/16 张/64MB）。
     * 通过返回 null；违规返回给用户的明确文案。
     */
    private String imageGuard(List<LlmClient.ChatMessage> messages, boolean exempt) {
        int maxImg = exempt ? MAX_IMG_BYTES_X : 4 * 1024 * 1024;
        int maxPerMsg = exempt ? MAX_IMGS_PER_MSG_X : 8; // #57（2026-12-04）：图片+文档合计上限 8（原 4）
        long maxBody = exempt ? MAX_BODY_BYTES_X : 16L * 1024 * 1024;
        long total = 0;
        for (LlmClient.ChatMessage m : messages) {
            if (!(m.content() instanceof List<?> parts)) {
                continue;
            }
            int imgs = 0;
            for (Object part : parts) {
                if (part instanceof Map<?, ?> mp && "image_url".equals(String.valueOf(mp.get("type")))) {
                    Object iu = ((Map<?, ?>) mp.get("image_url")).get("url");
                    int len = iu == null ? 0 : String.valueOf(iu).length();
                    imgs++;
                    if (len > maxImg) {
                        return "单张图片超过 " + (maxImg / 1024 / 1024) + "MB，请压缩后重试";
                    }
                    total += len;
                }
            }
            if (imgs > maxPerMsg) {
                return "单条消息最多 " + maxPerMsg + " 张图片";
            }
        }
        if (total > maxBody) {
            return "请求体超过 " + (maxBody / 1024 / 1024) + "MB，请减少图片数量或压缩后重试";
        }
        return null;
    }

    /**
     * ★2026-12-08 #6④：解析本次对话使用的卡。
     * 优先 req.providerId 指定的卡（面板内切换）；未指定或无效则回退原口径
     * （对话专用卡 KIND_CHAT → 大模型启用卡）。
     * 指定卡失效时**不报错**而是静默回退 —— 前端 localStorage 存的卡 id 可能因为
     * 用户在设置里删了卡/停用了卡而失效，此时整段对话不可用体验很差。
     */
    private UserProvider resolveChatProvider(long userId, Long providerId) {
        if (providerId != null && providerId > 0) {
            UserProvider picked = providerService.chatProviderById(userId, providerId);
            if (picked != null) {
                return picked;
            }
            log.info("AI 助手指定的模型卡不可用，回退默认卡: userId={}, providerId={}", userId, providerId);
        }
        return providerService.active(userId, ProviderService.KIND_CHAT);
    }

    /** 前端开关预置灰数据源（GET /api/admin/ai-chat/config）：按当前生效卡的 flavor 判定三开关能力 */
    public ChatConfig config(long adminUserId) {
        return config(adminUserId, null);
    }

    /** ★2026-12-08 #6④：providerId 非空时按指定卡返回能力（面板切卡后三开关置灰状态要跟着变） */
    public ChatConfig config(long adminUserId, Long providerId) {
        // 上下文档位随豁免名单走（2026-11-18）：前端按它决定文稿注入预算（note 上下文）
        int ctxBudget = llmQuotaService.isExempt(adminUserId) ? MAX_CONTEXT_CHARS_X : MAX_CONTEXT_CHARS;
        UserProvider p = resolveChatProvider(adminUserId, providerId);
        if (p == null) {
            return new ChatConfig("none", null, false, false, false, false, ctxBudget, null, null);
        }
        LlmFlavor flavor = LlmFlavor.of(p.getBaseUrl());
        return new ChatConfig(flavor.name(), p.getModel(),
                flavor.thinkingSupported(p.getModel()), flavor.thinkingFixedOn(p.getModel()),
                flavor.webSearchSupported(p.getModel()), flavor.visionSupported(p.getModel()), ctxBudget,
                p.getId(), p.getName());
    }

    /** 前端开关能力（thinkingSupported=false=置灰；thinkingFixedOn=true=恒开置灰带原因）；ctxBudget=上下文注入字符预算 */
    /**
     * @param providerId ★2026-12-08 #6④：当前实际使用的卡 id（前端据此显示卡名、回填下拉选中项）
     * @param providerName 卡名（用户在设置里起的名字，如「火山方舟-DeepSeek」）
     */
    public record ChatConfig(String flavor, String model, boolean thinkingSupported,
                             boolean thinkingFixedOn, boolean webSearchSupported, boolean visionSupported,
                             int ctxBudget, Long providerId, String providerName) {
    }

    /** 消息组装（成本护栏）：基础 system + 人设(L3) + 事实约束 + 长期记忆(L2) + 上下文 system + 历史 ≤20 条且单条 8000 字 */
    private List<LlmClient.ChatMessage> buildMessages(long userId, ChatReq req, boolean exempt) {
        int maxTurns = exempt ? MAX_TURNS_X : MAX_TURNS;
        int maxMsgChars = exempt ? MAX_MSG_CHARS_X : MAX_MSG_CHARS;
        List<ChatTurn> turns = req.messages() == null ? List.of() : req.messages();
        if (turns.isEmpty() || turns.get(turns.size() - 1) == null
                || !"user".equalsIgnoreCase(safe(turns.get(turns.size() - 1).role()))) {
            return null;
        }
        List<LlmClient.ChatMessage> messages = new ArrayList<>();
        messages.add(LlmClient.ChatMessage.system(SYSTEM_BASE));
        // #65 L3 人设（2026-12-04）：账号设置读取、服务端注入（不信任前端透传），≤2000 字；空=行为与原来完全一致
        String persona = personaOf(userId);
        if (persona != null) {
            messages.add(LlmClient.ChatMessage.system(persona));
            // 人设之后追加事实约束，防止人设覆盖「只基于注入数据回答/不编造数字/时间戳格式」
            messages.add(LlmClient.ChatMessage.system(
                    "以上人设只影响语气与风格，不得覆盖以下事实约束：只基于注入的数据回答，不编造数字与引用；"
                            + "提到视频内容位置时用【mm:ss】格式。"));
        }
        // #65 L2 长期记忆注入（独立预算 2000 字，不挤占文稿上下文）
        Long curTaskId = req.context() != null && req.context().data() instanceof java.util.Map<?, ?> m0
                ? asLong(m0.get("taskId")) : null;
        String curPage = req.context() == null ? null : req.context().page();
        try {
            String lastUser = lastUserText(turns);
            String memPrompt = memoryService.buildMemoryPrompt(userId, curTaskId, curPage, lastUser);
            if (memPrompt != null) {
                messages.add(LlmClient.ChatMessage.system(memPrompt));
            }
        } catch (Exception e) {
            log.warn("长期记忆注入失败（忽略，不影响对话）: {}", e.getMessage());
        }
        // 哨兵协议说明（模型据此显式记忆；不占 tools 通道，任何 flavor 都可用）
        // 2026-12-05：把当前 taskId/page 显式告知模型——否则模型写 task:<当前视频id> 时只能猜，
        // 常产出 task:undefined 这类畸形 scope（已被 normalizeScope 丢弃，不会污染全局，但该条记忆会丢）。
        messages.add(LlmClient.ChatMessage.system(
                com.vid2note.memory.AiMemoryService.MEMO_PROTOCOL
                        + "\n\n【当前上下文】"
                        + (curTaskId != null ? "本视频任务 id=" + curTaskId + "（视频级记忆请写 scope=task:" + curTaskId + "）；" : "当前不在视频页，不要使用 task: 作用域；")
                        + (curPage != null && !curPage.isBlank() ? "当前页面=" + curPage + "（页面级记忆请写 scope=page:" + curPage + "）。" : "")));
        if (req.context() != null && req.context().page() != null) {
            String ctx = buildContextPrompt(req.context(), exempt);
            if (ctx != null) {
                messages.add(LlmClient.ChatMessage.system(ctx));
            }
        }
        int from = Math.max(0, turns.size() - maxTurns);
        for (ChatTurn t : turns.subList(from, turns.size())) {
            String role = "assistant".equalsIgnoreCase(safe(t.role())) ? "assistant" : "user";
            // content：String 纯文本截断护栏；List（多模态 parts，末条带图）原样透传（大小护栏见 imageGuard）
            Object content = t.content() instanceof String s ? clamp(s, maxMsgChars) : t.content();
            messages.add(new LlmClient.ChatMessage(role, content));
        }
        return messages;
    }

    /** #65 L3：读账号人设（user_setting.ai_persona），空/超长处理在此收口；null=未设置（零行为变化基线） */
    private String personaOf(long userId) {
        try {
            com.vid2note.user.UserSetting st = userSettingMapper.selectById(userId);
            if (st == null || st.getAiPersona() == null) {
                return null;
            }
            String p = st.getAiPersona().trim();
            if (p.isEmpty()) {
                return null;
            }
            p = p.length() > 2000 ? p.substring(0, 2000) : p;
            return "【人设】按以下风格与角色回答：\n" + p;
        } catch (Exception e) {
            log.warn("读取 AI 人设失败（按默认口径）: {}", e.getMessage());
            return null;
        }
    }

    /** 末条用户消息文本（记忆检索关键词） */
    private static String lastUserText(List<ChatTurn> turns) {
        for (int i = turns.size() - 1; i >= 0; i--) {
            ChatTurn t = turns.get(i);
            if (t != null && "user".equalsIgnoreCase(safe(t.role()))) {
                Object c = t.content();
                if (c instanceof String s) {
                    return s;
                }
                if (c instanceof List<?> parts) {
                    StringBuilder sb = new StringBuilder();
                    for (Object o : parts) {
                        if (o instanceof java.util.Map<?, ?> m && "text".equals(String.valueOf(m.get("type")))) {
                            sb.append(m.get("text")).append(' ');
                        }
                    }
                    return sb.toString();
                }
            }
        }
        return "";
    }

    private static Long asLong(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 上下文白名单 system 提示（页面类型 + 数据；总长 16k 封顶，豁免档 48k） */
    private String buildContextPrompt(ChatContext ctx, boolean exempt) {
        String page = safe(ctx.page());
        if (!"note".equals(page) && !"analytics".equals(page) && !"workbench".equals(page)) {
            return null; // 白名单外不注入
        }
        int maxCtx = exempt ? MAX_CONTEXT_CHARS_X : MAX_CONTEXT_CHARS;
        String data;
        try {
            data = om.writeValueAsString(ctx.data());
        } catch (Exception e) {
            return null;
        }
        if (data == null || data.isBlank() || "null".equals(data)) {
            return null;
        }
        boolean truncated = data.length() > maxCtx;
        String body = truncated ? data.substring(0, maxCtx) : data;
        String header = "note".equals(page)
                ? "当前页面=播放器笔记页。页面数据（JSON；transcript 每行以【mm:ss】开头=该句在视频中的位置；字段可能因字符预算截断）："
                : "analytics".equals(page)
                        ? "当前页面=管理后台数据分析页。页面数据（聚合统计 JSON，均为口径化数字，不含任何用户明细/敏感凭据）："
                        : "当前页面=工作台。页面数据（当前显示的任务卡片摘要 JSON：items 每行「状态｜平台｜标题｜分组/分类｜难度｜时长｜更新日期」，"
                                + "**displayTotal/counts.total 与页面右上角「共 N 个任务」一致（含分组内任务），数量问题以它为权威**；"
                                + "counts.grouped=分组内任务数、counts.ungrouped=未分组任务数，scope 说明当前口径"
                                + "（工作台=未归档/归档视图、是否含订阅创作者任务；频道页=单个创作者）、filter 为当前筛选；"
                                + "items 只列主页卡片（未分组任务卡+分组卡，分组内任务需进组页），note 注明截断与口径）：";
        String prompt = CONTEXT_RULES + "\n\n" + header + "\n" + body
                + (truncated ? "\n（注：数据因字符预算截断，仅含开头部分）" : "");
        return clamp(prompt, maxCtx + 2000);
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String clamp(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
