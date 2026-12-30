package com.vid2note.llm;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 供应商风味（2026-11-16 AI 助手二期）：按 baseUrl host 单点收口三家差异。
 * 联网搜索与思考参数三家格式三样（当期文档已查证，2026-11-16）：
 * - ARK（火山方舟）：联网=顶层 web_search_options:{}（Chat Completions；**勿用 tools 注入——Responses API 格式，
 *   Chat 协议下报 missing tools.function 且与 web_search_options 同传时联网不生效**）；思考=thinking:{type:enabled|disabled}。
 * - DEEPSEEK：联网=tools:[{type:"deepseek_web_search"},{type:"deepseek_read_url"}]（仅 deepseek-flash，需平台开通服务）；
 *   思考=thinking:{type:"enabled"}（off 不发参数=默认关）。
 * - ZHIPU：联网=tools:[{type:"web_search",web_search:{enable:true,...}}]；思考=enable_thinking:true/false
 *   （GLM-5.2 可开关；GLM-5.3 恒开不能关——off 不发参数）；GLM 文本系无视觉。
 * - QWEN（通义千问 / 阿里云百炼 DashScope 兼容模式，含工作空间域名）：联网=顶层 enable_search:true。
 * - OPENROUTER：联网=顶层 plugins:[{id:"web"}]（等价模型名 :online）。
 * - KIMI（Moonshot）：Chat Completions 无内置联网，适配为本地 web_search function 工具（服务端调 /v1/tools/search）。
 * - OPENAI：Chat Completions 仅 search-preview 系列支持 web_search_options:{}。
 * - OPENAI_GENERIC：无标准联网/思考参数 → 置灰路径（禁止哑开关）。
 */
public enum LlmFlavor {
    ARK,
    DEEPSEEK,
    ZHIPU,
    QWEN,
    OPENROUTER,
    KIMI,
    OPENAI,
    OPENAI_GENERIC;

    public static LlmFlavor of(String baseUrl) {
        String u = (baseUrl == null ? "" : baseUrl).toLowerCase(Locale.ROOT);
        if (u.contains("volces.com")) {
            return ARK;
        }
        if (u.contains("deepseek.com")) {
            return DEEPSEEK;
        }
        if (u.contains("bigmodel.cn")) {
            return ZHIPU;
        }
        if (u.contains("aliyuncs.com") || u.contains("dashscope")) {
            return QWEN;
        }
        if (u.contains("openrouter.ai")) {
            return OPENROUTER;
        }
        if (u.contains("moonshot.cn") || u.contains("kimi.com")) {
            return KIMI;
        }
        if (u.contains("api.openai.com")) {
            return OPENAI;
        }
        return OPENAI_GENERIC;
    }

    /** 联网搜索额外请求体（按当期文档）；null=该 flavor/模型无可用联网（前端置灰 + error 兜底） */
    public Map<String, Object> webSearchExtraBody(String model) {
        String m = model == null ? "" : model.toLowerCase(Locale.ROOT);
        return switch (this) {
            case ARK -> Map.of("web_search_options", Map.of());
            case DEEPSEEK -> m.contains("deepseek-flash")
                    ? Map.of("tools", List.of(
                            Map.of("type", "deepseek_web_search"),
                            Map.of("type", "deepseek_read_url")))
                    : null;
            case ZHIPU -> Map.of("tools", List.of(Map.of(
                    "type", "web_search",
                    "web_search", Map.of(
                            "enable", true,
                            "search_engine", "search_pro",
                            "search_result", true))));
            case QWEN -> Map.of("enable_search", true);
            case OPENROUTER -> Map.of("plugins", List.of(Map.of("id", "web")));
            case KIMI -> null; // Chat Completions 无内置联网：AiChatService 以本地 web_search function 工具调 /v1/tools/search
            case OPENAI -> m.contains("search")
                    ? Map.of("web_search_options", Map.of())
                    : null;
            case OPENAI_GENERIC -> null;
        };
    }

    public boolean webSearchSupported(String model) {
        if (this == KIMI) return true; // Kimi 所有模型都可通过 /v1/tools/search 联网（本地工具适配）
        return webSearchExtraBody(model) != null;
    }

    /** 思考参数注入请求体（flavor 单点）；off 语义按 flavor 文档（ARK=disabled 显式、DEEPSEEK/ZHIPU=不发参数） */
    public void applyThinking(Map<String, Object> body, boolean thinkingOn, String model) {
        applyThinking(body, thinkingOn, model, null);
    }

    /**
     * 思考开关 + 思考深度（2026-12-21 模型面板「思考深度」）。
     * depth=off/low/high/max（null=未显式选择，保持旧行为不传深度参数）：
     * - 深度档位用各家通用的 reasoning_effort（Ark / DeepSeek / 百炼兼容网关 2026 文档均支持 low/high/max）；
     * - off 时已知 flavor 由上面的 thinking/enable_thinking 关闭；OPENAI_GENERIC 没有统一开关参数，
     *   发 enable_thinking=false（百炼等兼容网关支持；服务商拒绝时由 AiChatService 去掉它降级重试）；
     * - 恒开模型（ZHIPU 5.3）的 off 不生效（保持 enable_thinking=true）。
     */
    public void applyThinking(Map<String, Object> body, boolean thinkingOn, String model, String thinkingDepth) {
        switch (this) {
            case ARK -> body.put("thinking", Map.of("type", thinkingOn ? "enabled" : "disabled"));
            case DEEPSEEK -> {
                if (thinkingOn) {
                    body.put("thinking", Map.of("type", "enabled"));
                }
            }
            case ZHIPU -> {
                if (thinkingFixedOn(model) || thinkingOn) {
                    body.put("enable_thinking", true);
                } else {
                    body.put("enable_thinking", false);
                }
            }
            case OPENAI_GENERIC, OPENROUTER, KIMI, OPENAI -> {
                // 无标准思考开关参数：不注入 thinking；显式思考深度时下面只发 reasoning_effort
            }
            case QWEN -> {
                // DashScope 兼容模式支持 enable_thinking；off 时与通用网关一样在下面显式关闭
            }
        }
        if (thinkingDepth == null) {
            return;
        }
        switch (thinkingDepth.trim().toLowerCase(Locale.ROOT)) {
            case "low" -> body.put("reasoning_effort", "low");
            case "high" -> body.put("reasoning_effort", "high");
            case "max" -> body.put("reasoning_effort", "max");
            case "off" -> {
                // 通用兼容网关（百炼 token-plan / OpenAI 兼容）用 enable_thinking=false 关思考
                //（实测百炼 reasoning_effort 只接受 low/high/max，传 none 会被 400 拒绝 → 降级重试）
                if (this == OPENAI_GENERIC || this == QWEN) {
                    body.put("enable_thinking", false);
                }
            }
            default -> {
                // 非法值不注入（调用方已做白名单校验）
            }
        }
    }

    /** 思考开关是否可关（GLM-5.3 恒开=false → 前端思考开关置灰带原因） */
    public boolean thinkingSupported(String model) {
        return switch (this) {
            case ARK, DEEPSEEK -> true;
            case ZHIPU -> model == null || !model.toLowerCase(Locale.ROOT).contains("5.3");
            case QWEN, OPENROUTER, KIMI, OPENAI, OPENAI_GENERIC -> false;
        };
    }

    /** 思考恒开（GLM-5.3）：思考开关置灰原因 */
    public boolean thinkingFixedOn(String model) {
        return this == ZHIPU && model != null && model.toLowerCase(Locale.ROOT).contains("5.3");
    }

    /**
     * 视觉图片输入支持（发图能力）：按模型名判断多模态/看图能力（2026-12-22 扩展）。
     * 覆盖：豆包 seed、deepseek-*-flash / deepseek-vl、glm-*-flash / glm-*v、qwen-*vl / omni、
     * gpt-4o / gpt-4.1 / gpt-5、gemini、claude-3/4、kimi/moonshot vision、grok vision、llava/pixtral 等。
     * 未知模型保守判不支持，避免发图后服务商报错；前后端共用同一判断（模型列表「视觉」徽标 + 发图开关）。
     */
    private static final Pattern VISION_MODEL_NAME = Pattern.compile(
            "(?i)(vision|gpt-4o|gpt-4\\.1|gpt-5|gemini|claude-3|claude-4|claude-sonnet|claude-opus|"
                    + "seed|glm-[\\d.]+v|glm-.*flash|deepseek.*flash|deepseek.*vl|"
                    + "qwen.*vl|qwen.*omni|kimi.*vision|kimi-k3|kimi-k2\\.5|kimi-latest|moonshot.*vision|"
                    + "llama-4|llama4|grok-4|gemma-3|mistral-small-3|pixtral|llava|internvl|minicpm-v|omni|"
                    + "(^|[-_/])vl($|[-_/])|(^|[-_/])o[34]($|[-_./]))");

    public boolean visionSupported(String model) {
        String m = model == null ? "" : model.trim().toLowerCase(Locale.ROOT);
        if (m.isEmpty()) return false;
        return VISION_MODEL_NAME.matcher(m).find();
    }
}
