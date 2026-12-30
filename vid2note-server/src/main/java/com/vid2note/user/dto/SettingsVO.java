package com.vid2note.user.dto;

/**
 * 用户基础设置（LLM/ASR 供应商配置已迁往 /api/providers，这里只剩行为开关、平台 Cookie 状态与查词来源）。
 */
public record SettingsVO(
        boolean llmNoThinking,
        boolean hasBilibiliCookie,
        boolean hasDouyinCookie,
        boolean hasYoutubeCookie,
        // 精选平台 Cookie 状态（2026-11-09 双层支持模型）：Twitter/X、Instagram、Facebook 需登录态
        boolean hasTwitterCookie,
        boolean hasInstagramCookie,
        boolean hasFacebookCookie,
        boolean noSummary,
        // 语言学习模式查词来源：llm（默认）/youdao/baidu，以及对应平台密钥是否已配置
        String dictProvider,
        boolean hasYoudao,
        boolean hasBaidu,
        // 学习模式设置（2026-10-12）：第一语言 / 第二语言 / 单句复读遍数 / 后台暂停 / 查词自动发音
        String learnNativeLang,
        // 第二语言（2026-12-28 #105）：仅用于总结/导图翻译目标语言，默认 en
        String learnSecondLang,
        Integer learnRepeatCount,
        Double learnRepeatPauseSec,
        boolean learnPauseHidden,
        String learnPronVoice,
        // 字幕列表同步双语（2026-10-13）：true=双语字幕开启时文稿字幕/全屏字幕板块同步显示副字幕行
        boolean learnListDualSub,
        // 词块级高亮（P1）：true/NULL=显示短语 chunk 分色（默认开），false=隐藏
        boolean learnChunkHints,
        // 整句 IPA（P1）：true=句卡下方显示音标行（默认关），false=不显示
        boolean learnSentIpa,
        // 重新生成旧内容提示开关（2026-10-13）：true=播放器不显示「重新生成期间旧内容」提示条
        boolean regenOldHintOff,
        // 视频加载双语字幕（2026-10-13）：true=任务完成后自动预生成另一语言的字幕译文（双语字幕秒开）
        boolean bilingualSubAuto,
        // 总结定位时间戳格式（2026-10-16）：point=单点 [12:34]（默认），range=时间段 [12:34-13:20]
        String summaryTsMode,
        // 总结方式（2026-12-28）：full=全文单次（默认），chunked=分段摘要
        String summaryMode,
        // 总结/导图默认语言（2026-12-28 #105）：false(默认)=第一语言，true=视频语言
        boolean summaryVideoLanguageDefault,
        // 翻译同步（2026-12-29 #105）：原文与译文同时修改时自动按最后修改侧同步（默认 false=弹窗选择）
        boolean translationAutoSync,
        // 重新生成文稿时清空该视频的句子收藏/笔记（2026-10-25）：true=清空（默认），false=保留（按时间重映射）
        boolean regenClearLearn,
        // 清空前弹确认提示（2026-10-25）：true=有收藏/笔记时提示（默认），false=直接清空
        boolean regenClearPrompt,
        // 本地媒体库根目录（2026-10-25）：换行分隔的 Windows 路径（空=D:\Videos 默认）
        String localMediaRoots,
        // 双语字幕关联（2026-10-26）：true=视频画面字幕与文稿/全屏板块双语开关联动（默认），false=分开
        boolean subBilingualLink,
        // 转写说话人分离（2026-11-03）：true=豆包转写时启用说话人聚类，区分不同声音（重生成文稿生效）
        boolean speakerDiarization,
        // 词块标注生成开关（2026-11-17）：true=流水线自动标注词块表达（默认开），false=不标注（播放器打开显示开关时按需补标）
        boolean chunkAnnotation,
        // 文稿标点优先（2026-12-09）：true=平台字幕无标点时改走语音识别（默认关）；false/NULL=沿用字幕原文
        boolean punctPreferAsr,
        // 词汇表展开自动发音（2026-11-17 #12）：true=展开词条时读一次（口音跟随 learnPronVoice，off 按美音兜底），默认关
        boolean learnVocabAutoPron,
        // AI 助手人设（#65 L3 2026-12-04）：空/NULL=默认口径，只作用于 AI 助手对话
        String aiPersona,
        // 关注回填条数（#47）：NULL/0=默认 10
        Integer followBackfill,
        // AI 助手名称（2026-12-18）：默认 Vino
        String aiName,
        // 空会话推荐问题（2026-12-18）：默认单条；清空为空数组
        java.util.List<String> aiSuggestions) {
}
