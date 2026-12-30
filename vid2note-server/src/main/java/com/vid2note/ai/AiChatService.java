package com.vid2note.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.vid2note.common.exception.BizException;
import com.vid2note.llm.LlmClient;
import com.vid2note.llm.LlmFlavor;
import com.vid2note.llm.LlmQuotaService;
import com.vid2note.memory.AiChatUsageService;
import com.vid2note.memory.AiMemoryService;
import com.vid2note.memory.MemoStreamFilter;
import com.vid2note.user.ModelHealthPolicy;
import com.vid2note.user.ProviderService;
import com.vid2note.user.UserProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.vid2note.ai.AiChatToolDefs.*;
import static com.vid2note.ai.AiChatToolSupport.TranscriptSource;
import static com.vid2note.ai.AiChatToolSupport.asLong;
import static com.vid2note.ai.AiChatToolSupport.clamp;
import static com.vid2note.ai.AiChatToolSupport.fmtToolTs;
import static com.vid2note.ai.AiChatToolSupport.parseRange;

/**
 * 全局 AI 助手编排（2026-11-16 一期；2026-12-04 #52 起对全部员工账号开放）：
 * POST /api/ai-chat/stream（SSE 流式，AiChatController）。卡片=该用户自己的启用 LLM 卡（缺卡回退平台卡，同 ProviderService.active 口径）。
 * 成本护栏：多轮 ≤20 条、单条消息 8000 字、注入上下文 16k 字、max_tokens 4000、管理员日限 100 次（kv 自然日口径）。
 * 豁免名单（vid2note.ai.exempt-emails，2026-11-17 #14）：命中=跳过日限 + 护栏放宽（多轮 80/单条 32k/上下文 96k/max_tokens 8000/图 16MB×16 张/请求体 64MB）。
 * 联网搜索=火山方舟当期 web_search 工具注入（tools:[{type:"web_search",sources:["doubao"]}]，仅豆包系支持）；
 * 不支持时 HTTP 4xx → SSE error 事件（业务码 43001），前端把搜索开关置灰并提示原因，禁止哑开关。
 * 安全：上下文只走白名单页面（播放器 note=文稿/总结，数据分析 analytics=聚合数字），数据由前端白名单字段组装，端点不透传任意页面数据。
 *
 * 2026-12-25 拆分：工具执行器移至 {@link AiChatReadTools} / {@link AiChatWriteTools}，
 * 确认闸门移至 {@link AiChatConfirmService}，公共无状态函数在 {@link AiChatToolSupport}；
 * 本类只保留流式主循环、SSE 事件协议、工具分发与对话配置。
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
    private static final int MAX_TOOL_ROUNDS = 6;
    private static final int MAX_TOOL_CHARS_TOTAL = 64000;

    private final ProviderService providerService;
    private final LlmClient llmClient;
    private final LlmQuotaService llmQuotaService;
    private final com.fasterxml.jackson.databind.ObjectMapper om;
    /** #65（2026-12-04）：长期记忆（L2 注入/哨兵写入 + L1 会话存档） */
    private final AiMemoryService memoryService;
    /** 2026-12-18：AI 助手对话真实 Token 用量（按 pageKey 记录本页会话汇总与最近一次请求） */
    private final AiChatUsageService chatUsageService;
    private final AiChatPromptBuilder promptBuilder;
    private final AiChatReadTools readTools;
    private final AiChatWriteTools writeTools;
    private final AiChatConfirmService confirmService;

    public AiChatService(ProviderService providerService, LlmClient llmClient,
                         LlmQuotaService llmQuotaService,
                         com.fasterxml.jackson.databind.ObjectMapper om,
                         AiMemoryService memoryService,
                         AiChatUsageService chatUsageService,
                         AiChatPromptBuilder promptBuilder,
                         AiChatReadTools readTools,
                         AiChatWriteTools writeTools,
                         AiChatConfirmService confirmService) {
        this.providerService = providerService;
        this.llmClient = llmClient;
        this.llmQuotaService = llmQuotaService;
        this.om = om;
        this.memoryService = memoryService;
        this.chatUsageService = chatUsageService;
        this.promptBuilder = promptBuilder;
        this.readTools = readTools;
        this.writeTools = writeTools;
        this.confirmService = confirmService;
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
     * @param pageKey 2026-12-18 新增：前端当前页面会话键（与 /api/ai-chat/sessions 同口径），
     *                用于把本轮真实 Token 用量记到当前会话并供「对话用量与上下文」弹层展示；可为空（旧客户端）
     */
    public record ChatReq(List<ChatTurn> messages, Boolean thinking, Boolean webSearch, ChatContext context,
                          Long providerId, String pageKey,
                          /** #93：操作确认粒度 confirm=变更前确认（默认）/ auto=自主模式（仅高风险确认）/ full=完全访问 */
                          String permissionMode,
                          /** 2026-12-21 模型面板「思考深度」：off=不思考 / low / high / max；null=未显式选择，跟随全局设置 */
                          String thinkingDepth,
                          /** 2026-12-22 可恢复流式：本轮用户消息/助手回复的 clientMsgId（服务端后台生成完成时用于幂等落库） */
                          String userMsgId, String assistantMsgId) {
        /** 旧客户端兼容（不带 permissionMode / thinkingDepth / cmid） */
        public ChatReq(List<ChatTurn> messages, Boolean thinking, Boolean webSearch, ChatContext context,
                       Long providerId, String pageKey) {
            this(messages, thinking, webSearch, context, providerId, pageKey, null, null, null, null);
        }
    }

    /** SSE 事件出口（端点桥接 SseEmitter；delta 抛异常=客户端断开，中止流） */
    public interface Sink {
        void delta(String type, String text);

        void done();

        void error(String code, String message);

        /** #65：哨兵协议写入成功 → 前端渲染「已记住」胶囊（可撤销）；默认空实现兼容既有调用方 */
        default void memo(List<Map<String, Object>> items) {
        }

        /** #93：写操作需要用户确认 → 前端渲染确认卡片（id 用于 /api/ai-chat/confirm 回传） */
        default void confirm(String id, String tool, String title, String summary, String risk,
                             List<Map<String, Object>> fields) {
        }

        /** #93：确认卡片/写操作状态更新（approved/rejected/expired/done/failed） */
        default void action(String id, String status, String text) {
        }

        /** 2026-12-20 工作过程时间线：结构化工具调用事件（running/done，含参数摘要与结果，供前端穿插展示与展开查看） */
        default void tool(String id, String tool, String label, String detail, String status,
                          String result, String summary) {
        }

        /** 2026-12-22：AI 写操作完成 → 通知前端刷新页面数据（tasks=任务/分组/分类，settings=设置） */
        default void dataChanged(String domain) {
        }
    }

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
            sink.error("NO_LLM", "未配置启用中的大模型供应商（设置 → 供应商），AI 助手不可用");
            return;
        }
        String apiKey = providerService.decryptKey(p);
        LlmFlavor flavor = LlmFlavor.of(p.getBaseUrl());

        // 组装消息：上下文 system + 历史（截断护栏）+ 末条必须 user
        List<LlmClient.ChatMessage> messages = promptBuilder.buildMessages(adminUserId, req, exempt);
        if (messages == null) {
            sink.error("BAD_REQUEST", "消息为空或格式不正确");
            return;
        }

        // 思考模式：2026-12-21 模型面板「思考深度」显式选择优先（off/low/high/max）；
        // 未选择时跟随 设置→供应商「关闭深度思考」（2026-12-18 口径）；恒开模型强制开启
        String thinkingDepth = normThinkingDepth(req.thinkingDepth());
        boolean thinking = thinkingDepth == null ? !promptBuilder.noThinkingOf(adminUserId) : !"off".equals(thinkingDepth);
        if (flavor.thinkingFixedOn(p.getModel())) {
            thinking = true;
        }
        // #23 检索式文稿注入（2026-11-19）：note 页带 taskId 时注册 get_transcript 工具，
        // 模型按需检索任意时间段文稿原文（3.4h 级超长视频中段可问；上下文常驻只留总结+分段）
        TranscriptSource source = readTools.noteTranscriptSource(req.context());
        // #93（2026-12-20）：全局工具集与页面无关——任意页面都可查任务/历史/订阅/笔记/生词/网盘/设置，
        // 并可执行设置修改/任务整理/链接建任务（写操作按 permissionMode 决定是否弹确认卡片）。
        String permissionMode = normPermissionMode(req.permissionMode());
        // 联网搜索自动模式（2026-12-18 用户需求：让模型自己判断能不能用/什么时候用）：
        // 当前卡 flavor 支持时始终附带联网工具（由模型自行决定调用），不支持时静默跳过；
        // 2026-12-22 实测 DeepSeek 原生联网工具（deepseek_web_search/deepseek_read_url）可与 function 工具同列混用（HTTP 200），
        // 不再排除 DeepSeek；此前排除导致带「联网」徽标的 deepseek-flash 实际 webSearch=false、助手自称不能上网。
        Map<String, Object> webExtra = flavor.webSearchExtraBody(p.getModel());
        boolean localWebTool = flavor == LlmFlavor.KIMI;
        boolean webSearch = webExtra != null || localWebTool;
        // 视觉护栏（2026-11-16 二期）：单图 ≤4MB、每条 ≤4 图、请求体 ≤16MB（内存 base64 直传不落盘）；豁免放宽档
        String imgGuard = imageGuard(messages, exempt);
        if (imgGuard != null) {
            sink.error("IMAGE_TOO_LARGE", imgGuard);
            return;
        }
        // flavor 单点分流：联网 extraBody + 思考参数（修一期 tools 误用 Responses 格式）
        Map<String, Object> extraBody = new HashMap<>();
        if (webSearch && webExtra != null) {
            extraBody.putAll(webExtra);
        }
        flavor.applyThinking(extraBody, thinking, p.getModel(), thinkingDepth);

        {
            Object wsTools = extraBody.get("tools");
            List<Object> tools = new ArrayList<>();
            if (wsTools instanceof List<?> l) {
                // 联网搜索（DeepSeek/智谱用 tools 通道）与 function 工具同列表合并
                tools.addAll(l);
            }
            if (source != null) {
                tools.add(TRANSCRIPT_TOOL);
            }
            tools.add(QUERY_TASKS_TOOL);
            tools.add(GET_TASK_NOTE_TOOL);
            tools.add(QUERY_HISTORY_TOOL);
            tools.add(QUERY_SUBSCRIPTIONS_TOOL);
            tools.add(QUERY_LEARNING_TOOL);
            tools.add(QUERY_DRIVE_TOOL);
            tools.add(QUERY_SETTINGS_TOOL);
            tools.add(UPDATE_SETTING_TOOL);
            tools.add(TASK_ACTION_TOOL);
            tools.add(CREATE_GROUP_TOOL);
            tools.add(CREATE_TASK_TOOL);
            if (localWebTool) {
                tools.add(WEB_SEARCH_TOOL);
            }
            extraBody.put("tools", tools);
            if (source != null) {
                messages.add(LlmClient.ChatMessage.system(TOOL_HINT));
            }
            messages.add(LlmClient.ChatMessage.system(TASK_TOOL_HINT));
            messages.add(LlmClient.ChatMessage.system(GLOBAL_TOOL_HINT));
            if (webSearch) {
                messages.add(LlmClient.ChatMessage.system(WEB_SEARCH_HINT));
            }
        }
        log.info("AI 助手流式请求: admin={}, page={}, pageKey={}, turns={}, thinking={}, thinkingDepth={}, webSearch={}, flavor={}, card={}/{}, transcriptTool={}, permMode={}",
                adminUserId, req.context() == null ? "null" : req.context().page(), resolveChatUsagePageKey(req),
                req.messages() == null ? 0 : req.messages().size(), thinking, thinkingDepth, webSearch, flavor, p.getBaseUrl(), p.getModel(),
                source != null, permissionMode);

        // 2026-12-18：本轮真实 Token 用量累计（多轮回调之和 + 最后一次请求），finally 落 ai_chat_usage
        String chatPageKey = resolveChatUsagePageKey(req);
        long chatPrompt = 0, chatCompletion = 0, chatCache = 0, chatTotal = 0;
        int chatCalls = 0, chatUnreported = 0;
        long lastPrompt = 0, lastCompletion = 0, lastCache = 0, lastTotal = 0;
        boolean lastReported = false;

        try {
            int rounds = 0;
            long toolChars = 0;
            // #65：哨兵剥离器（只对 content 生效；reasoning/tool 中间态原样透传）
            // 2026-12-05 修复：过滤器**每轮 tool loop 重建**（原来在循环外共用，某轮哨兵被 tool_call 截断
            // 未闭合时 inside=true 会带到下一轮，把后续所有正文当哨兵内容吞掉）。逐轮解析到的记忆累积到这里。
            final List<AiMemoryService.MemoItem> collectedMemos = new ArrayList<>();
            while (true) {
                final MemoStreamFilter memoFilter = new MemoStreamFilter();
                final boolean[] deltaSeen = {false};
                LlmClient.StreamDeltaConsumer forward = (type, text) -> {
                    deltaSeen[0] = true;
                    if ("content".equals(type)) {
                        String safeText = memoFilter.feed(text);
                        if (!safeText.isEmpty()) {
                            sink.delta(type, safeText);
                        }
                    } else {
                        sink.delta(type, text);
                    }
                };
                LlmClient.StreamTurn turn;
                try {
                    turn = llmClient.streamChat(p.getBaseUrl(), apiKey, p.getModel(), messages,
                            exempt ? MAX_TOKENS_X : MAX_TOKENS, extraBody, forward);
                } catch (BizException llmErr) {
                    // 2026-12-21：少数网关不认思考深度参数（reasoning_effort / 通用网关 enable_thinking，
                    // 400/422 参数错误）→ 去掉它们降级重试一次，不打断对话
                    boolean hasDepthExtra = extraBody.containsKey("reasoning_effort")
                            || ((flavor == LlmFlavor.OPENAI_GENERIC || flavor == LlmFlavor.QWEN)
                            && extraBody.containsKey("enable_thinking"));
                    boolean depthRejected = hasDepthExtra && !deltaSeen[0] && isThinkingParamError(llmErr.getMessage());
                    boolean searchRejected = webExtra != null && !deltaSeen[0] && isWebSearchUnsupported(llmErr.getMessage());
                    if (depthRejected) {
                        log.warn("思考深度参数被服务商拒绝，去掉深度参数降级重试: model={}, err={}",
                                p.getModel(), llmErr.getMessage());
                        extraBody.remove("reasoning_effort");
                        if (flavor == LlmFlavor.OPENAI_GENERIC || flavor == LlmFlavor.QWEN) {
                            extraBody.remove("enable_thinking");
                        }
                    }
                    if (searchRejected) {
                        log.warn("联网搜索参数被服务商拒绝，去掉联网参数降级重试: model={}, flavor={}, err={}",
                                p.getModel(), flavor, llmErr.getMessage());
                        stripWebSearchExtra(extraBody);
                    }
                    if (depthRejected || searchRejected) {
                        deltaSeen[0] = false;
                        turn = llmClient.streamChat(p.getBaseUrl(), apiKey, p.getModel(), messages,
                                exempt ? MAX_TOKENS_X : MAX_TOKENS, extraBody, forward);
                    } else {
                        throw llmErr;
                    }
                }
                // 2026-12-18：累计本轮主模型请求的真实 usage（服务商未返回则该次记未上报，不计 Token）
                chatCalls++;
                com.vid2note.llm.LlmUsageRecorder.TokenUsage turnUsage = turn.usage();
                if (turnUsage != null) {
                    long pTok = Math.max(0, turnUsage.promptTokens());
                    long cTok = Math.max(0, turnUsage.completionTokens());
                    long hTok = Math.max(0, turnUsage.cacheHitTokens());
                    long tTok = Math.max(0, turnUsage.totalTokens());
                    chatPrompt += pTok;
                    chatCompletion += cTok;
                    chatCache += hTok;
                    chatTotal += tTok;
                    lastPrompt = pTok;
                    lastCompletion = cTok;
                    lastCache = hTok;
                    lastTotal = tTok;
                    lastReported = true;
                } else {
                    chatUnreported++;
                    lastPrompt = 0;
                    lastCompletion = 0;
                    lastCache = 0;
                    lastTotal = 0;
                    lastReported = false;
                }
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
                            List<Map<String, Object>> brief = new ArrayList<>();
                            for (var m : saved) {
                                brief.add(Map.of("id", m.getId(), "scope", m.getScope(),
                                        "title", m.getTitle() == null ? "" : m.getTitle()));
                            }
                            sink.memo(brief);
                        }
                    } catch (Exception e) {
                        log.warn("哨兵记忆落库失败（不影响回复）: {}", e.getMessage());
                    }
                    // 2026-12-22 A+C：真实对话成功 → 写入模型可用状态（跨设备共享）
                    providerService.recordHealth(p.getId(), true, null);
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
                    String eventId = "r" + rounds + "_" + i;
                    if ("web_search".equals(toolName) && localWebTool) {
                        String query = "";
                        try {
                            JsonNode a = om.readTree(tc.arguments() == null || tc.arguments().isBlank() ? "{}" : tc.arguments());
                            query = a.path("query").asText("");
                        } catch (Exception ignored) {
                            /* 参数解析失败按空查询处理 */
                        }
                        sink.tool(eventId, toolName, "联网搜索", query, "running", null, null);
                        result = execKimiWebSearch(p.getBaseUrl(), apiKey, query);
                        sink.tool(eventId, toolName, "联网搜索", query, "done",
                                clamp(result, 8000), "联网搜索返回 " + result.length() + " 字符");
                        log.info("AI 助手联网搜索(Kimi): admin={}, round={}/{} query={} → {} 字符",
                                adminUserId, rounds, MAX_TOOL_ROUNDS, clamp(query, 80), result.length());
                    } else if (AiChatReadTools.isReadTool(toolName)) {
                        String label = AiChatReadTools.readToolLabel(toolName);
                        String detail = readTools.readToolDetail(toolName, tc.arguments());
                        sink.tool(eventId, toolName, label, detail, "running", null, null);
                        result = readTools.execReadTool(adminUserId, toolName, tc.arguments(), toolChars, req.context());
                        sink.tool(eventId, toolName, label, detail, "done",
                                clamp(result, 20000), AiChatReadTools.readToolSummary(toolName, result));
                    } else if (AiChatPolicy.isWriteTool(toolName)) {
                        result = writeTools.execWriteTool(adminUserId, toolName, tc.arguments(), permissionMode, sink);
                    } else {
                        // 默认=文稿检索：解析起止秒 → 取文稿段（结构化工具事件供前端时间线/展开查看原文）
                        if (source == null) {
                            messages.add(LlmClient.ChatMessage.tool(id, "（当前页面无文稿可检索）"));
                            continue;
                        }
                        double[] range = parseRange(tc.arguments());
                        String detail = fmtToolTs(range[0]) + " ~ " + fmtToolTs(range[1]);
                        sink.tool(eventId, "get_transcript", "检索文稿", detail, "running", null, null);
                        if (toolChars >= MAX_TOOL_CHARS_TOTAL) {
                            result = "（检索总量已达上限，请基于已获取的内容回答）";
                        } else {
                            String seg = source.fetch(range[0], range[1]);
                            toolChars += seg.length();
                            result = seg;
                        }
                        log.info("AI 助手文稿检索: admin={}, taskId={}, round={}/{} → [{} ~ {}] {} 字符",
                                adminUserId, source.taskId(), rounds, MAX_TOOL_ROUNDS,
                                fmtToolTs(range[0]), fmtToolTs(range[1]), result.length());
                        sink.tool(eventId, "get_transcript", "检索文稿", detail, "done",
                                clamp(result, 20000), AiChatReadTools.readToolSummary("get_transcript", result));
                    }
                    if (result != null) {
                        toolChars += result.length();
                        if (toolChars > MAX_TOOL_CHARS_TOTAL && !"query_tasks".equals(toolName)
                                && !"get_task_note".equals(toolName) && source == null) {
                            result = "（本轮工具检索总量已达上限，请基于已获取的内容回答，不要再调用读取类工具）";
                        }
                    }
                    messages.add(LlmClient.ChatMessage.tool(id, result == null ? "（无结果）" : result));
                }
            }
        } catch (BizException e) {
            String err = String.valueOf(e.getMessage());
            if (ModelHealthPolicy.isModelHealthError(err)) {
                providerService.recordHealth(p.getId(), false, err);
            }
            sink.error("LLM_ERROR", err);
        } catch (Exception e) { log.warn("LLM 流式调用异常: {}", e.getClass().getSimpleName());
            String err = e.getClass().getSimpleName() + " " + e.getMessage();
            if (ModelHealthPolicy.isModelHealthError(err)) {
                providerService.recordHealth(p.getId(), false, err);
            }
            sink.error("LLM_ERROR", err);
        } finally {
            if (chatCalls > 0) {
                chatUsageService.recordTurn(adminUserId, chatPageKey, p.getName(), p.getModel(),
                        new AiChatUsageService.TurnUsage(
                                chatPrompt, chatCompletion, chatCache, chatTotal, chatCalls, chatUnreported,
                                lastPrompt, lastCompletion, lastCache, lastTotal, lastReported));
            }
        }
    }

    /** 解析本次对话归属的 pageKey：优先前端传入；旧客户端按 context 推导（note:<taskId>/workbench/analytics） */
    private String resolveChatUsagePageKey(ChatReq req) {
        if (req != null && req.pageKey() != null && !req.pageKey().isBlank()) {
            return AiChatUsageService.canonicalPageKey(req.pageKey());
        }
        ChatContext ctx = req == null ? null : req.context();
        if (ctx != null) {
            if ("note".equals(ctx.page()) && ctx.data() instanceof Map<?, ?> data) {
                Long tid = asLong(data.get("taskId"));
                if (tid != null && tid > 0) {
                    return AiChatUsageService.canonicalPageKey("note:" + tid);
                }
            }
            if ("workbench".equals(ctx.page())) {
                return "/workbench";
            }
            if ("analytics".equals(ctx.page())) {
                return "analytics";
            }
        }
        return "default";
    }

    /** 供应商拒绝 web_search 工具的错误特征（各网关措辞不一，宽松匹配参数类报错） */
    private static boolean isWebSearchUnsupported(String msg) {
        String m = msg.toLowerCase();
        return m.contains("web_search") || m.contains("web search") || m.contains("tool")
                || m.contains("search") || m.contains("not support") || m.contains("unsupported")
                || m.contains("invalid parameter") || m.contains("参数");
    }

    /** 从 extraBody 去掉各家联网搜索参数（保留 function 工具） */
    private static void stripWebSearchExtra(Map<String, Object> extraBody) {
        extraBody.remove("web_search_options");
        extraBody.remove("enable_search");
        extraBody.remove("search_options");
        extraBody.remove("plugins");
        Object tools = extraBody.get("tools");
        if (tools instanceof List<?> l) {
            List<Object> kept = new ArrayList<>();
            for (Object t : l) {
                if (t instanceof Map<?, ?> m && "function".equals(String.valueOf(m.get("type")))) {
                    kept.add(t);
                }
            }
            extraBody.put("tools", kept);
        }
    }

    private static final java.net.http.HttpClient KIMI_HTTP = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(8)).build();

    /** Kimi/Moonshot 独立联网搜索 API：POST {baseUrl}/tools/search（baseUrl 通常已含 /v1） */
    private String execKimiWebSearch(String baseUrl, String apiKey, String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return "（缺少搜索关键词 query）";
        try {
            String base = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
            String endpoint = base.endsWith("/v1") ? base + "/tools/search" : base + "/v1/tools/search";
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("text_query", q);
            payload.put("limit", 5);
            payload.put("timeout_seconds", 15);
            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(endpoint))
                    .timeout(java.time.Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(om.writeValueAsString(payload)))
                    .build();
            java.net.http.HttpResponse<String> resp = KIMI_HTTP.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 != 2) {
                log.warn("Kimi 联网搜索失败: status={}, body={}", resp.statusCode(), clamp(resp.body(), 300));
                return "（联网搜索失败：HTTP " + resp.statusCode() + "）";
            }
            JsonNode root = om.readTree(resp.body());
            JsonNode arr = root.path("search_results");
            if (!arr.isArray() || arr.isEmpty()) return "（联网搜索无结果）";
            StringBuilder sb = new StringBuilder("联网搜索结果（请引用其中真实网址）：\n");
            int n = 0;
            for (JsonNode item : arr) {
                if (n >= 6) break;
                String title = item.path("title").asText("");
                String url = item.path("url").asText("");
                String desc = item.path("snippet").asText("");
                if (desc.isBlank()) desc = item.path("text").asText("");
                sb.append("- ").append(title.isBlank() ? "（无标题）" : title)
                        .append("\n  ").append(url)
                        .append("\n  ").append(clamp(desc, 260)).append("\n");
                n++;
            }
            return sb.toString();
        } catch (Exception e) {
            log.warn("Kimi 联网搜索异常: {}", e.getMessage());
            return "（联网搜索失败：" + e.getClass().getSimpleName() + "）";
        }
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
        // 2026-12-18 用户需求：AI 助手名称（默认 Vino）与空会话推荐问题（最多展示 3 条，按配置顺序）
        AiChatPromptBuilder.ChatUiProfile profile = promptBuilder.uiProfileOf(adminUserId);
        UserProvider p = resolveChatProvider(adminUserId, providerId);
        if (p == null) {
            return new ChatConfig("none", null, false, false, false, false, false, ctxBudget, null, null,
                    profile.aiName(), profile.aiSuggestions());
        }
        LlmFlavor flavor = LlmFlavor.of(p.getBaseUrl());
        boolean fixedOn = flavor.thinkingFixedOn(p.getModel());
        // 2026-12-21：模型面板思考深度未显式选择时的默认回显（跟随全局「关闭深度思考」+ 恒开模型）
        boolean thinkingOn = fixedOn || !profile.noThinking();
        return new ChatConfig(flavor.name(), p.getModel(),
                flavor.thinkingSupported(p.getModel()), fixedOn, thinkingOn,
                flavor.webSearchSupported(p.getModel()), flavor.visionSupported(p.getModel()), ctxBudget,
                p.getId(), p.getName(), profile.aiName(), profile.aiSuggestions());
    }

    /** 前端开关能力（thinkingSupported=false=无思考开关参数；thinkingFixedOn=true=恒开禁用不思考；thinkingOn=默认思考档）；ctxBudget=上下文注入字符预算 */
    /**
     * @param providerId ★2026-12-08 #6④：当前实际使用的卡 id（前端据此显示卡名、回填下拉选中项）
     * @param providerName 卡名（用户在设置里起的名字，如「火山方舟-DeepSeek」）
     * @param aiName 2026-12-18：AI 助手名称（默认 Vino；设置→供应商可改）
     * @param aiSuggestions 2026-12-18：空会话推荐问题（按设置顺序，前端最多显示 3 条）
     */
    public record ChatConfig(String flavor, String model, boolean thinkingSupported,
                             boolean thinkingFixedOn, boolean thinkingOn, boolean webSearchSupported,
                             boolean visionSupported, int ctxBudget, Long providerId, String providerName,
                             String aiName, List<String> aiSuggestions) {
    }

    // ================= #93（2026-12-20）AI 助手全能化：确认粒度 / 全局只读工具 / 写操作 =================

    /** 归一确认粒度：缺省/空白/未知值统一回退 confirm（委托 AiChatPolicy，保留原入口兼容单测） */
    static String normPermissionMode(String m) {
        return AiChatPolicy.normPermissionMode(m);
    }

    /** 模型面板思考深度参数白名单（委托 AiChatPolicy） */
    static String normThinkingDepth(String raw) {
        return AiChatPolicy.normThinkingDepth(raw);
    }

    /** 思考深度参数被网关拒绝判定（委托 AiChatPolicy） */
    static boolean isThinkingParamError(String msg) {
        return AiChatPolicy.isThinkingParamError(msg);
    }

    static boolean needsConfirm(String mode, boolean highRisk) {
        return AiChatPolicy.needsConfirm(mode, highRisk);
    }

    /** 前端确认卡片回传：/api/ai-chat/confirm {id, approved}（委托 AiChatConfirmService） */
    public Map<String, Object> resolveConfirm(long userId, String id, boolean approved) {
        return confirmService.resolveConfirm(userId, id, approved);
    }
}
