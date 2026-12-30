package com.vid2note.user.dto;

/**
 * 保存基础设置：cookie 传空或不传 = 保持原值；clearXxxCookie=true 时清除对应 Cookie。
 * LLM/ASR 供应商配置走 /api/providers；查词/翻译配置（dictProvider + 有道/百度密钥）同规则。
 */
public record SaveSettingsReq(
        String bilibiliCookie,
        Boolean clearBilibiliCookie,
        String douyinCookie,
        Boolean clearDouyinCookie,
        String youtubeCookie,
        Boolean clearYoutubeCookie,
        // 精选平台 Cookie（2026-11-09 双层支持模型）：Twitter/X、Instagram、Facebook 取流需登录态
        String twitterCookie,
        Boolean clearTwitterCookie,
        String instagramCookie,
        Boolean clearInstagramCookie,
        String facebookCookie,
        Boolean clearFacebookCookie,
        Boolean noThinking,
        Boolean noSummary,
        // 语言学习模式查词来源：llm（默认）/youdao/baidu
        String dictProvider,
        String youdaoKey,
        String youdaoSecret,
        Boolean clearYoudao,
        String baiduAppId,
        String baiduSecret,
        Boolean clearBaidu,
        // 学习模式设置（2026-10-12）：不传=保持原值
        String learnNativeLang,
        // 第二语言（2026-12-28 #105）：zh/en/ja/ko；不传=保持原值；与第一语言不能相同
        String learnSecondLang,
        Integer learnRepeatCount,
        Double learnRepeatPauseSec,
        Boolean learnPauseHidden,
        String learnPronVoice,
        // 字幕列表同步双语（2026-10-13）：不传=保持原值
        Boolean learnListDualSub,
        // 词块级高亮（P1 2026-11-12）：true/不传=显示短语 chunk 分色（默认开），false=隐藏
        Boolean learnChunkHints,
        // 整句 IPA 显示（P1 2026-11-12）：true=句卡下方显示音标行，false/不传=不显示（默认关）
        Boolean learnSentIpa,
        // 重新生成旧内容提示开关（2026-10-13）：不传=保持原值
        Boolean regenOldHintOff,
        // 视频加载双语字幕（2026-10-13）：开启后任务完成后自动预生成另一语言的字幕译文；不传=保持原值
        Boolean bilingualSubAuto,
        // 总结定位时间戳格式（2026-10-16）：point=单点（默认）/ range=时间段；不传=保持原值
        String summaryTsMode,
        // 总结方式（2026-12-28）：full=全文单次（默认）/ chunked=分段摘要；不传=保持原值
        String summaryMode,
        // 总结/导图默认视频语言（2026-12-28 #105）：true=视频语言，false=第一语言（默认）；不传=保持原值
        Boolean summaryVideoLanguageDefault,
        // 翻译同步（2026-12-29 #105）：原文与译文同时修改自动按最后修改侧同步；不传=保持原值
        Boolean translationAutoSync,
        Boolean regenClearLearn,
        Boolean regenClearPrompt,
        // 本地媒体库根目录（2026-10-25）：换行分隔的 Windows 路径；null=保持原值，空串=恢复默认
        String localMediaRoots,
        // 双语字幕关联（2026-10-26）：true/不传=视频画面字幕与文稿/全屏板块双语开关联动（默认），false=分开
        Boolean subBilingualLink,
        // 转写说话人分离（2026-11-03）：不传=保持原值
        Boolean speakerDiarization,
        // 词块标注生成开关（2026-11-17）：不传=保持原值
        Boolean chunkAnnotation,
        // 文稿标点优先（2026-12-09）：true=平台字幕无标点则改走语音识别；不传=保持原值
        Boolean punctPreferAsr,
        // 词汇表展开自动发音（2026-11-17 #12）：true=展开词条时读一次（口音跟随 learn_pron_voice，off 按美音兜底），不传=保持原值
        Boolean learnVocabAutoPron,
        // AI 助手人设（#65 L3 2026-12-04）：null=保持原值；空串=清空恢复默认；≤2000 字
        String aiPersona,
        // 关注回填条数（#47 2026-12-05）：null=保持原值；null/0=默认 10；范围 1~50
        Integer followBackfill,
        // AI 助手名称（2026-12-18）：null=保持原值；空串/空白=默认 Vino；≤20 字
        String aiName,
        // 空会话推荐问题（2026-12-18）：null=保持原值；空数组=清空；最多 20 条、单条 ≤120 字
        java.util.List<String> aiSuggestions) {
}
