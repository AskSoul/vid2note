package com.vid2note.pipeline;

import com.vid2note.user.LanguageOptions;
import com.vid2note.user.UserSetting;

/**
 * 总结/导图输出语言规则（2026-12-28 #105）：
 * 统一解析目标语言（第一语言 / 默认视频语言开关 / 模板优先由提示词规则表达），
 * 供 SummarizeStep（全文、分段 map/reduce、批压缩）与 MindmapStep 共用；第二语言用于翻译可选目标（#113 显式目标语言）。
 */
public final class SummaryLanguageSupport {

    private SummaryLanguageSupport() {
    }

    public static String firstLanguage(UserSetting setting) {
        return LanguageOptions.first(setting);
    }

    public static String secondLanguage(UserSetting setting) {
        return LanguageOptions.second(setting);
    }

    public static boolean videoLanguageDefault(UserSetting setting) {
        return LanguageOptions.videoLanguageDefault(setting);
    }

    /** 目标语言标签：默认视频语言开关开=「视频语言」，关=第一语言显示名 */
    public static String targetLanguageName(UserSetting setting) {
        return videoLanguageDefault(setting) ? "视频语言" : LanguageOptions.displayName(firstLanguage(setting));
    }

    /** 翻译目标语言显示名（第二语言，旧调用兼容；新接口显式传 lang） */
    public static String translationTargetName(UserSetting setting) {
        return LanguageOptions.displayName(secondLanguage(setting));
    }

    /** 总结提示词输出语言规则：模板明确指定语言时模板优先；内置结构标题不算指定语言 */
    public static String outputLanguageRule(UserSetting setting) {
        String target = videoLanguageDefault(setting)
                ? "默认使用视频文稿的主要语言（视频语言）输出；若无法确定视频的主要语言，则改用"
                + LanguageOptions.displayName(firstLanguage(setting)) + "输出"
                : "默认使用" + LanguageOptions.displayName(firstLanguage(setting)) + "输出";
        return "输出语言要求：\n"
                + "1. " + target + "；若提供的模板明确指定了输出语言，则以模板指定的语言为准；\n"
                + "2. 模板（含内置模板）中的结构标题/标签（如「摘要」「核心要点」「内容梳理」）只是功能占位，"
                + "不算指定输出语言：输出语言不是中文时，请按输出语言自然表达这些标题与内容，不要照搬中文占位标题；\n"
                + "3. 除非模板明确要求对照或保留原文，标题与正文统一使用同一输出语言，不要无故混杂其他语言。";
    }

    /** 导图提示词输出语言规则：沿用同一套语言设置；总结模板指定语言时尽量保持一致 */
    public static String mindmapLanguageRule(UserSetting setting) {
        String target = videoLanguageDefault(setting)
                ? "默认使用视频语言输出；若无法确定视频主要语言，则改用"
                + LanguageOptions.displayName(firstLanguage(setting)) + "输出"
                : "默认使用" + LanguageOptions.displayName(firstLanguage(setting)) + "输出";
        return "输出语言要求：\n"
                + "1. " + target + "；若总结模板明确指定了输出语言，则尽量与该模板指定的输出语言保持一致；\n"
                + "2. 除专有名词外，所有节点文字统一使用同一输出语言，不要无故混杂其他语言。";
    }
}