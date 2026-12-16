package com.vid2note.llm;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 供应商风味（2026-11-16 AI 助手二期）：按 baseUrl host 单点收口三家差异。
 * 联网搜索与思考参数三家格式三样（当期文档已查证，2026-11-16）：
 * - ARK（火山方舟）：联网=顶层 web_search_options:{}（Chat Completions；**勿用 tools 注入——Responses API 格式，
 *   Chat 协议下报 missing tools.function 且与 web_search_options 同传时联网不生效**）；思考=thinking:{type:enabled|disabled}。
 * - DEEPSEEK：联网=tools:[{type:"deepseek_web_search"},{type:"deepseek_read_url"}]（仅 deepseek-flash，需平台开通服务）；
 *   思考=thinking:{type:"enabled"}（off 不发参数=默认关）。
 * - ZHIPU：联网=tools:[{type:"web_search",web_search:{enable:true,...}}]；思考=enable_thinking:true/false
 *   （GLM-5.2 可开关；GLM-5.3 恒开不能关——off 不发参数）；GLM 文本系无视觉。
 * - OPENAI_GENERIC：无标准联网/思考参数 → 置灰路径（禁止哑开关）。
 */
public enum LlmFlavor {
    ARK,
    DEEPSEEK,
    ZHIPU,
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
        return OPENAI_GENERIC;
    }

    /** 联网搜索额外请求体（按当期文档）；null=该 flavor/模型无可用联网（前端置灰 + error 兜底） */
    public Map<String, Object> webSearchExtraBody(String model) {
        return switch (this) {
            case ARK -> Map.of("web_search_options", Map.of());
            case DEEPSEEK -> model != null && model.toLowerCase(Locale.ROOT).contains("deepseek-flash")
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
            case OPENAI_GENERIC -> null;
        };
    }

    public boolean webSearchSupported(String model) {
        return webSearchExtraBody(model) != null;
    }

    /** 思考参数注入请求体（flavor 单点）；off 语义按 flavor 文档（ARK=disabled 显式、DEEPSEEK/ZHIPU=不发参数） */
    public void applyThinking(Map<String, Object> body, boolean thinkingOn, String model) {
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
            case OPENAI_GENERIC -> {
                // 无标准思考参数：不注入
            }
        }
    }

    /** 思考开关是否可关（GLM-5.3 恒开=false → 前端思考开关置灰带原因） */
    public boolean thinkingSupported(String model) {
        return switch (this) {
            case ARK, DEEPSEEK -> true;
            case ZHIPU -> model == null || !model.toLowerCase(Locale.ROOT).contains("5.3");
            case OPENAI_GENERIC -> false;
        };
    }

    /** 思考恒开（GLM-5.3）：思考开关置灰原因 */
    public boolean thinkingFixedOn(String model) {
        return this == ZHIPU && model != null && model.toLowerCase(Locale.ROOT).contains("5.3");
    }

    /** 视觉图片输入支持（发图能力；GLM 文本系/generic 保守关闭走置灰路径） */
    public boolean visionSupported(String model) {
        String m = model == null ? "" : model.toLowerCase(Locale.ROOT);
        return switch (this) {
            case ARK -> m.contains("seed"); // 豆包 seed 系原生多模态
            case DEEPSEEK -> m.contains("deepseek-flash");
            default -> false;
        };
    }
}
