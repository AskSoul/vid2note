package com.vid2note.user;

import java.util.List;

/**
 * 语言设置公共规则（2026-12-28 #105）：第一语言（learnNativeLang，默认 zh）与第二语言（learnSecondLang，默认 en）
 * 选项 中文/English/日本語/한국어；两者不能相同；总结/导图翻译按钮默认在第一/第二语言间切换，
 * 当视频语言既非第一也非第二时第二语言临时由视频语言替代（2026-12-29）。
 * summaryVideoLanguageDefault（默认 false/0）= false 时总结/导图默认用第一语言生成，true 时默认用视频语言生成。
 * 纯逻辑，供 SettingsService 读写校验与流水线 SummaryLanguageSupport 共用。
 */
public final class LanguageOptions {

    public static final String DEFAULT_FIRST = "zh";
    public static final String DEFAULT_SECOND = "en";
    public static final List<String> SUPPORTED = List.of("zh", "en", "ja", "ko");

    private LanguageOptions() {
    }

    /** 归一合法语言码（zh/en/ja/ko，忽略大小写/空白）；非法/空返回 null */
    public static String normalizeOrNull(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim().toLowerCase();
        return SUPPORTED.contains(v) ? v : null;
    }

    /** 有效第一语言：非法/空回退 zh */
    public static String first(UserSetting setting) {
        String v = setting == null ? null : normalizeOrNull(setting.getLearnNativeLang());
        return v == null ? DEFAULT_FIRST : v;
    }

    /** 有效第二语言：非法/空回退 en；若与第一语言相同则回退到不同于第一语言的默认值 */
    public static String second(UserSetting setting) {
        String first = first(setting);
        String v = setting == null ? null : normalizeOrNull(setting.getLearnSecondLang());
        if (v == null) {
            v = DEFAULT_SECOND;
        }
        if (v.equals(first)) {
            v = first.equals(DEFAULT_SECOND) ? "zh" : DEFAULT_SECOND;
        }
        return v;
    }

    /** 总结/导图是否默认用视频语言生成（NULL/0=第一语言，1=视频语言） */
    public static boolean videoLanguageDefault(UserSetting setting) {
        return setting != null && setting.getSummaryVideoLanguageDefault() != null
                && setting.getSummaryVideoLanguageDefault() == 1;
    }

    /** 语言码显示名：zh=中文 / en=English / ja=日本語 / ko=한국어 */
    public static String displayName(String lang) {
        String v = normalizeOrNull(lang);
        if (v == null) {
            v = DEFAULT_FIRST;
        }
        return switch (v) {
            case "en" -> "English";
            case "ja" -> "日本語";
            case "ko" -> "한국어";
            default -> "中文";
        };
    }
}