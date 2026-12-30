package com.vid2note.user;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * AI 助手名称与空会话推荐问题（2026-12-18 用户需求）：
 * 默认名称 Vino；默认推荐问题只有一条「我要在GitHub上给这个项目点个star，告诉我地址」。
 * 存 user_setting.ai_name（VARCHAR）与 ai_suggestions（JSON 字符串数组；NULL=未设置用默认，'[]'=用户清空）。
 */
public final class AiProfile {

    private static final ObjectMapper OM = new ObjectMapper();

    public static final String DEFAULT_NAME = "Vino";
    public static final String DEFAULT_SUGGESTION = "我要在GitHub上给这个项目点个star，告诉我地址";
    public static final int MAX_NAME = 20;
    public static final int MAX_SUGGESTIONS = 20;
    public static final int MAX_SUGGESTION_LEN = 120;
    /** 项目开源仓库地址（默认推荐问题问项目 GitHub 地址时由系统提示词告知模型） */
    public static final String REPO_URL = "https://github.com/AskSoul/vid2note";

    private AiProfile() {
    }

    /** 生效名称：空/NULL → 默认 Vino；超长截断 */
    public static String name(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return DEFAULT_NAME;
        }
        return s.length() > MAX_NAME ? s.substring(0, MAX_NAME) : s;
    }

    /** 存储名称（保存时始终落非空有效名称） */
    public static String storeName(String raw) {
        return name(raw);
    }

    /** 生效推荐问题列表：DB NULL/空 → 默认单条；JSON 非法 → 默认单条；'[]' → 空列表 */
    public static List<String> suggestions(String json) {
        if (json == null || json.isBlank()) {
            return List.of(DEFAULT_SUGGESTION);
        }
        try {
            JsonNode n = OM.readTree(json);
            if (!n.isArray()) {
                return List.of(DEFAULT_SUGGESTION);
            }
            List<String> out = new ArrayList<>();
            for (JsonNode e : n) {
                if (e != null && e.isTextual()) {
                    String t = e.asText().trim();
                    if (!t.isEmpty()) {
                        out.add(t.length() > MAX_SUGGESTION_LEN ? t.substring(0, MAX_SUGGESTION_LEN) : t);
                    }
                    if (out.size() >= MAX_SUGGESTIONS) {
                        break;
                    }
                }
            }
            return out;
        } catch (Exception e) {
            return List.of(DEFAULT_SUGGESTION);
        }
    }

    /** 清洗待保存的推荐问题：去掉空白项、单条截断、最多 20 条；清空返回空列表 */
    public static List<String> cleanSuggestions(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String s : raw) {
            if (s == null) {
                continue;
            }
            String t = s.trim();
            if (t.isEmpty()) {
                continue;
            }
            out.add(t.length() > MAX_SUGGESTION_LEN ? t.substring(0, MAX_SUGGESTION_LEN) : t);
            if (out.size() >= MAX_SUGGESTIONS) {
                break;
            }
        }
        return out;
    }

    public static String storeSuggestions(List<String> raw) {
        try {
            return OM.writeValueAsString(cleanSuggestions(raw));
        } catch (Exception e) {
            return "[]";
        }
    }
}
