package com.vid2note.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.llm.LlmClient;
import com.vid2note.memory.AiMemoryService;
import com.vid2note.user.UserMapper;
import com.vid2note.user.UserSetting;
import com.vid2note.user.UserSettingMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.vid2note.ai.AiChatService.ChatContext;
import static com.vid2note.ai.AiChatService.ChatReq;
import static com.vid2note.ai.AiChatService.ChatTurn;
import static com.vid2note.ai.AiChatToolSupport.clamp;
import static com.vid2note.ai.AiChatToolSupport.safe;

/**
 * AI 对话提示词与消息构建（从 AiChatService 拆出）：
 * 系统基础提示、用户名/人设/长期记忆/称呼优先级/权限模式/上下文注入，以及历史消息清洗与合并。
 */
@Service
class AiChatPromptBuilder {

    private static final Logger log = LoggerFactory.getLogger(AiChatPromptBuilder.class);

    private static final int MAX_TURNS = 20;
    private static final int MAX_MSG_CHARS = 32000;
    private static final int MAX_CONTEXT_CHARS = 16000;
    private static final int MAX_TURNS_X = 80;
    private static final int MAX_MSG_CHARS_X = 32000;
    private static final int MAX_CONTEXT_CHARS_X = 96000;

    private static final String SYSTEM_BASE = """
            你是 vid2note 平台的 AI 助手，简洁、准确、友好。回答用中文（用户用其他语言时跟随用户）。            用 Markdown 适度排版（列表/加粗），不要输出过长的废话。            本项目的 GitHub 开源仓库地址是 https://github.com/AskSoul/vid2note ；            用户询问项目 GitHub 地址或想给项目点 star 时，直接给出这个链接。""";

    private static final String CONTEXT_RULES = """
            以下是当前页面注入的数据：页面相关问题请仅基于这些数据回答，数据不够就明说，不要编造数字；用户询问外部资讯、实时信息、网址或平台内查不到的内容时，可按需使用联网搜索/平台工具；            计数类问题只能基于注入的结构化数据计算，不要凭空估算；            提到视频内容位置时用【mm:ss】格式输出时间戳（依据文稿行首的时间标记）。""";

    private final UserMapper userMapper;
    private final UserSettingMapper userSettingMapper;
    private final AiMemoryService memoryService;
    private final ObjectMapper om;

    AiChatPromptBuilder(UserMapper userMapper, UserSettingMapper userSettingMapper,
                        AiMemoryService memoryService, ObjectMapper om) {
        this.userMapper = userMapper;
        this.userSettingMapper = userSettingMapper;
        this.memoryService = memoryService;
        this.om = om;
    }

    List<LlmClient.ChatMessage> buildMessages(long userId, ChatReq req, boolean exempt) {
        int maxTurns = exempt ? MAX_TURNS_X : MAX_TURNS;
        int maxMsgChars = exempt ? MAX_MSG_CHARS_X : MAX_MSG_CHARS;
        List<ChatTurn> turns = req.messages() == null ? List.of() : req.messages();
        if (turns.isEmpty() || turns.get(turns.size() - 1) == null
                || !"user".equalsIgnoreCase(safe(turns.get(turns.size() - 1).role()))) {
            return null;
        }
        List<LlmClient.ChatMessage> messages = new ArrayList<>();
        messages.add(LlmClient.ChatMessage.system(SYSTEM_BASE));
        // 2026-12-18 用户称呼：默认=设置→常规「用户名」（user.nickname，实时读库）；有最新称呼记忆时在后文覆盖
        String nickname = nicknameOf(userId);
        messages.add(LlmClient.ChatMessage.system(
                "【用户称呼】当前用户在设置里设置的用户名是「" + nickname + "」。默认用这个称呼称呼用户；"
                        + "若下文给出【称呼优先级】的最新记忆称谓，则以该最新记忆为准。"));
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
        // 2026-12-18 称呼优先级：长期记忆中最新的称呼/称谓类记忆覆盖设置里的用户名（最新记忆优先）
        try {
            com.vid2note.memory.AiMemory addr = memoryService.latestAddressMemory(userId);
            if (addr != null) {
                java.time.LocalDateTime at = addr.getUpdatedAt() != null ? addr.getUpdatedAt() : addr.getCreatedAt();
                messages.add(LlmClient.ChatMessage.system(
                        "【称呼优先级】长期记忆中用户指定的称呼（最新一条，记忆 #" + addr.getId()
                                + (at != null ? "，" + at : "") + "）：" + addr.getTitle() + "：" + addr.getContent()
                                + "。称呼用户时优先使用这条最新记忆中的称谓，而不是设置里的用户名「" + nickname + "」；"
                                + "若长期记忆里有多条不同称呼，以这条最新记忆为准；"
                                + "如果用户在本轮提出新的称呼，立即按新称呼称呼并记住它。"));
            }
        } catch (Exception e) {
            log.warn("称呼记忆读取失败（用设置用户名）: {}", e.getMessage());
        }
        // #93：操作确认粒度说明（让模型知道写操作可能被确认卡片拦截；实际闸门在服务端）
        String permMode = AiChatPolicy.normPermissionMode(req.permissionMode());
        messages.add(LlmClient.ChatMessage.system(
                switch (permMode) {
                    case AiChatPolicy.PERM_AUTO -> "【操作权限模式】自主模式：低风险单任务整理（单个任务的归档/分类/分组）会直接执行；修改设置、创建任务、批量任务操作会先由系统请求用户确认。";
                    case AiChatPolicy.PERM_FULL -> "【操作权限模式】完全访问：写操作（改设置/任务整理/建任务）会直接执行，无需用户每次确认；执行后简要告知结果。";
                    default -> "【操作权限模式】变更前确认：所有写操作（改设置/任务整理/建任务）都会先由系统弹出确认卡片，用户确认后才执行；用户取消时不要重复调用。";
                }));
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
        // 2026-12-22 修复 DeepSeek 400「an assistant message must follow a user message」：
        // ① 截断后开头必须从 user 开始（不能以 assistant 开头，否则严格供应商会拒绝）；
        // ② 失败回复被前端过滤后可能出现连续 user，合并为一条，保证 user/assistant 交替。
        int from = Math.max(0, turns.size() - maxTurns);
        while (from < turns.size()) {
            ChatTurn first = turns.get(from);
            if (first != null && "user".equalsIgnoreCase(safe(first.role()))) break;
            from++;
        }
        List<LlmClient.ChatMessage> history = new ArrayList<>();
        for (ChatTurn t : turns.subList(from, turns.size())) {
            if (t == null) continue;
            String role = "assistant".equalsIgnoreCase(safe(t.role())) ? "assistant" : "user";
            // content：String 纯文本截断护栏；List（多模态 parts，末条带图）原样透传（大小护栏见 imageGuard）
            Object raw = t.content();
            Object content = raw instanceof String str ? clamp(str, maxMsgChars) : raw;
            if (content == null || (content instanceof String str && str.isBlank())) continue;
            LlmClient.ChatMessage prev = history.isEmpty() ? null : history.get(history.size() - 1);
            if (prev != null && role.equals(prev.role())) {
                Object merged = mergeTurnContent(prev.content(), content);
                history.set(history.size() - 1, new LlmClient.ChatMessage(role, merged));
            } else {
                history.add(new LlmClient.ChatMessage(role, content));
            }
        }
        messages.addAll(history);
        return messages;
    }

    /** 合并连续同角色消息（保留文本/多模态 parts；超出保持数组顺序） */
    private static Object mergeTurnContent(Object a, Object b) {
        if (a instanceof String sa && b instanceof String sb) {
            return sa + "\n\n" + sb;
        }
        List<Object> parts = new ArrayList<>();
        if (a instanceof List<?> la) {
            parts.addAll(la);
        } else if (a != null) {
            parts.add(Map.of("type", "text", "text", String.valueOf(a)));
        }
        if (b instanceof List<?> lb) {
            parts.addAll(lb);
        } else if (b != null) {
            parts.add(Map.of("type", "text", "text", String.valueOf(b)));
        }
        return parts;
    }

    /** 2026-12-18：读设置里设置的用户名（user.nickname）作为 AI 助手默认称呼；空/异常回退「本地用户」 */
    private String nicknameOf(long userId) {
        try {
            com.vid2note.user.User u = userMapper.selectById(userId);
            String n = u == null ? null : u.getNickname();
            if (n != null && !n.isBlank()) {
                return n.trim();
            }
        } catch (Exception e) {
            log.warn("读取用户名失败（用默认称呼）: {}", e.getMessage());
        }
        return "本地用户";
    }

    /** #65 L3：读账号人设（user_setting.ai_persona），空/超长处理在此收口；null=未设置（零行为变化基线） */
    /** 读取用户 设置→供应商「关闭深度思考」开关（llm_no_thinking=1 表示关闭思考） */
    boolean noThinkingOf(long userId) {
        return uiProfileOf(userId).noThinking();
    }

    /** 配置面板需要的 UI 资料：AI 助手名称/空会话推荐问题/默认思考开关（一次读取，空或异常回退默认） */
    record ChatUiProfile(String aiName, List<String> aiSuggestions, boolean noThinking) {
    }

    ChatUiProfile uiProfileOf(long userId) {
        com.vid2note.user.UserSetting st = null;
        try {
            st = userSettingMapper.selectById(userId);
        } catch (Exception e) {
            log.warn("读取 AI 助手名称/推荐问题失败（用默认）: {}", e.getMessage());
        }
        String aiName = com.vid2note.user.AiProfile.name(st == null ? null : st.getAiName());
        List<String> aiTips = com.vid2note.user.AiProfile.suggestions(st == null ? null : st.getAiSuggestions());
        boolean noThinking = st != null && st.getLlmNoThinking() != null && st.getLlmNoThinking() == 1;
        return new ChatUiProfile(aiName, aiTips, noThinking);
    }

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
        } catch (Exception e) { log.debug("上下文序列化失败，跳过注入: {}", e.getClass().getSimpleName());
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
                                + "（工作台=未归档/归档视图、仅普通任务；频道页=单个创作者）、filter 为当前筛选；"
                                + "items 只列主页卡片（未分组任务卡+分组卡，分组内任务需进组页），note 注明截断与口径）：";
        String prompt = CONTEXT_RULES + "\n\n" + header + "\n" + body
                + (truncated ? "\n（注：数据因字符预算截断，仅含开头部分）" : "");
        return clamp(prompt, maxCtx + 2000);
    }

}
