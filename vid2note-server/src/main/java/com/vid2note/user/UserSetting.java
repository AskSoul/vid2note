package com.vid2note.user;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("user_setting")
public class UserSetting {

    @TableId(value = "user_id", type = IdType.INPUT)
    private Long userId;
    // 可清空配置字段：保存时空串会置 null，默认策略会跳过 null 导致清不掉，需 IGNORED
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String llmProvider;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String llmBaseUrl;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String llmModel;
    private byte[] llmApiKeyEnc;
    private Integer llmNoThinking;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String asrEngine;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String asrBaseUrl;
    private byte[] asrApiKeyEnc;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String asrModel;
    private byte[] bilibiliCookieEnc;
    private byte[] douyinCookieEnc;
    private byte[] youtubeCookieEnc;
    // 精选平台 Cookie（2026-11-09 双层支持模型）：Twitter/X、Instagram、Facebook 需登录态取流
    private byte[] twitterCookieEnc;
    private byte[] instagramCookieEnc;
    private byte[] facebookCookieEnc;
    /** #87 网盘（2026-12-15）：百度网盘登录态（BDUSS/STOKEN 等），扫码或粘贴导入 */
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private byte[] baiduPanCookieEnc;
    private Integer noSummary;
    // 重新生成旧内容提示开关（2026-10-13）：1=播放器不显示「重新生成期间旧内容」提示条（旧内容仍回显）
    private Integer regenOldHintOff;
    // 视频加载双语字幕（2026-10-13）：1=任务完成后自动预生成另一语言的字幕译文（双语字幕秒开）
    private Integer bilingualSubAuto;
    // 双语字幕关联（2026-10-26）：1/NULL=视频画面字幕与文稿/全屏板块的双语开关联动（默认），0=分开
    private Integer subBilingualLink;
    // 转写说话人分离（2026-11-03）：1=豆包转写时启用说话人聚类（enable_speaker_info），区分不同声音
    private Integer speakerDiarization;
    // 词块标注生成开关（2026-11-17）：1=流水线自动标注词块表达（默认开），0=不标注（播放器按需补标/显式重新生成仍强制）
    private Integer chunkAnnotation;
    // 文稿标点优先（2026-12-09）：1=平台字幕若无标点则改走语音识别（B站 ai-zh 字幕轨本身 0 标点）；
    // 0/NULL=沿用字幕原文（秒级完成但文稿无句读）。只影响之后创建/重新生成文稿的任务。
    private Integer punctPreferAsr;
    // 内置总结模板结构文案覆盖（2026-11-01）：NULL=用内置文案；设置→总结模板可查看修改/恢复默认
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String summaryDefaultTpl;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String summaryFlexibleTpl;
    /** AI 助手人设（#65 L3 2026-12-04）：≤2000 字，NULL=默认口径，只作用于 AI 助手对话 */
    private String aiPersona;
    /** AI 助手名称（2026-12-18）：NULL=默认 Vino；≤20 字 */
    private String aiName;
    /** 空会话推荐问题（2026-12-18）：JSON 字符串数组；NULL=默认单条，'[]'=用户清空 */
    private String aiSuggestions;
    /** 关注回填条数（#47 2026-12-05 用户口径：默认 10，可在设置→常规调整） */
    private Integer followBackfill;
    // 总结定位时间戳格式（2026-10-16）：NULL/point=单点 [12:34]，range=时间段 [12:34-13:20]（生成总结时按此格式写入）
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String summaryTsMode;
    // 总结方式（2026-12-28）：NULL/full=全文单次（默认），chunked=分段摘要（只影响之后生成/重构的总结）
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String summaryMode;
    // 学习模式设置（2026-10-12）：第一语言 / 单句复读遍数 / 后台暂停 / 查词自动发音
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String learnNativeLang;
    // 第二语言（2026-12-28 #105；#113 总结/导图翻译可选目标之一），NULL=en
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String learnSecondLang;
    // 总结/导图默认语言（2026-12-28 #105）：NULL/0=第一语言（默认），1=视频语言
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Integer summaryVideoLanguageDefault;
    // 翻译同步（2026-12-29 #105）：NULL/0=关（默认，原文译文都改时弹窗让用户选），1=开（自动按最后修改侧同步）
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Integer translationAutoSync;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Integer learnRepeatCount;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Double learnRepeatPauseSec;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Integer learnPauseHidden;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String learnPronVoice;
    // 字幕列表同步双语（2026-10-13）：1=双语字幕开启时文稿字幕/全屏字幕板块句行同步显示副字幕行
    private Integer learnListDualSub;
    // 词块级高亮（P1 2026-11-12）：NULL/1=显示短语 chunk 分色（默认开），0=隐藏
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Integer learnChunkHints;
    // 整句 IPA（P1 2026-11-12）：1=句卡下方显示音标行，NULL/0=不显示（默认关）
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Integer learnSentIpa;
    // 词汇表展开自动发音（2026-11-17 #12）：1=展开词条时读一次（口音跟随 learn_pron_voice，off 按美音兜底），NULL/0=不自动读（默认关）
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Integer learnVocabAutoPron;
    // 语言学习模式：查词/翻译平台配置（dict_provider=NULL 或 llm 时用大模型查词）
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String dictProvider;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String dictYoudaoKey;
    private byte[] dictYoudaoSecretEnc;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String dictBaiduAppid;
    private byte[] dictBaiduSecretEnc;
    private LocalDateTime updatedAt;

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getLlmProvider() { return llmProvider; }
    public void setLlmProvider(String llmProvider) { this.llmProvider = llmProvider; }
    public String getLlmBaseUrl() { return llmBaseUrl; }
    public void setLlmBaseUrl(String llmBaseUrl) { this.llmBaseUrl = llmBaseUrl; }
    public String getLlmModel() { return llmModel; }
    public void setLlmModel(String llmModel) { this.llmModel = llmModel; }
    public byte[] getLlmApiKeyEnc() { return llmApiKeyEnc; }
    public void setLlmApiKeyEnc(byte[] llmApiKeyEnc) { this.llmApiKeyEnc = llmApiKeyEnc; }
    public Integer getLlmNoThinking() { return llmNoThinking; }
    public void setLlmNoThinking(Integer llmNoThinking) { this.llmNoThinking = llmNoThinking; }
    public String getAsrEngine() { return asrEngine; }
    public void setAsrEngine(String asrEngine) { this.asrEngine = asrEngine; }
    public String getAsrBaseUrl() { return asrBaseUrl; }
    public void setAsrBaseUrl(String asrBaseUrl) { this.asrBaseUrl = asrBaseUrl; }
    public byte[] getAsrApiKeyEnc() { return asrApiKeyEnc; }
    public void setAsrApiKeyEnc(byte[] asrApiKeyEnc) { this.asrApiKeyEnc = asrApiKeyEnc; }
    public String getAsrModel() { return asrModel; }
    public void setAsrModel(String asrModel) { this.asrModel = asrModel; }
    public byte[] getBilibiliCookieEnc() { return bilibiliCookieEnc; }
    public void setBilibiliCookieEnc(byte[] bilibiliCookieEnc) { this.bilibiliCookieEnc = bilibiliCookieEnc; }
    public byte[] getDouyinCookieEnc() { return douyinCookieEnc; }
    public void setDouyinCookieEnc(byte[] douyinCookieEnc) { this.douyinCookieEnc = douyinCookieEnc; }
    public byte[] getYoutubeCookieEnc() { return youtubeCookieEnc; }
    public void setYoutubeCookieEnc(byte[] youtubeCookieEnc) { this.youtubeCookieEnc = youtubeCookieEnc; }
    public byte[] getTwitterCookieEnc() { return twitterCookieEnc; }
    public void setTwitterCookieEnc(byte[] v) { this.twitterCookieEnc = v; }
    public byte[] getInstagramCookieEnc() { return instagramCookieEnc; }
    public void setInstagramCookieEnc(byte[] v) { this.instagramCookieEnc = v; }
    public byte[] getFacebookCookieEnc() { return facebookCookieEnc; }
    public void setFacebookCookieEnc(byte[] v) { this.facebookCookieEnc = v; }
    public byte[] getBaiduPanCookieEnc() { return baiduPanCookieEnc; }
    public void setBaiduPanCookieEnc(byte[] v) { this.baiduPanCookieEnc = v; }
    public Integer getNoSummary() { return noSummary; }
    public void setNoSummary(Integer noSummary) { this.noSummary = noSummary; }
    public Integer getRegenOldHintOff() { return regenOldHintOff; }
    public void setRegenOldHintOff(Integer regenOldHintOff) { this.regenOldHintOff = regenOldHintOff; }
    public Integer getBilingualSubAuto() { return bilingualSubAuto; }
    public void setBilingualSubAuto(Integer v) { this.bilingualSubAuto = v; }
    public Integer getSubBilingualLink() { return subBilingualLink; }
    public void setSubBilingualLink(Integer v) { this.subBilingualLink = v; }
    public Integer getSpeakerDiarization() { return speakerDiarization; }
    public void setSpeakerDiarization(Integer v) { this.speakerDiarization = v; }
    public Integer getChunkAnnotation() { return chunkAnnotation; }
    public void setChunkAnnotation(Integer v) { this.chunkAnnotation = v; }
    public Integer getPunctPreferAsr() { return punctPreferAsr; }
    public void setPunctPreferAsr(Integer v) { this.punctPreferAsr = v; }
    public String getSummaryDefaultTpl() { return summaryDefaultTpl; }
    public void setSummaryDefaultTpl(String v) { this.summaryDefaultTpl = v; }
    public String getSummaryFlexibleTpl() { return summaryFlexibleTpl; }
    public void setSummaryFlexibleTpl(String v) { this.summaryFlexibleTpl = v; }
    public String getAiPersona() { return aiPersona; }
    public void setAiPersona(String v) { this.aiPersona = v; }
    public String getAiName() { return aiName; }
    public void setAiName(String v) { this.aiName = v; }
    public String getAiSuggestions() { return aiSuggestions; }
    public void setAiSuggestions(String v) { this.aiSuggestions = v; }
    public Integer getFollowBackfill() { return followBackfill; }
    public void setFollowBackfill(Integer v) { this.followBackfill = v; }
    public String getSummaryTsMode() { return summaryTsMode; }
    public void setSummaryTsMode(String v) { this.summaryTsMode = v; }
    public String getSummaryMode() { return summaryMode; }
    public void setSummaryMode(String v) { this.summaryMode = v; }
    // 重新生成文稿时清空该视频的句子收藏与笔记（2026-10-25）：NULL/1=清空（默认），0=保留
    private Integer regenClearLearn;
    // 清空确认提示（2026-10-25）：NULL/1=有收藏/笔记时提示（默认），0=不提示直接清空
    private Integer regenClearPrompt;
    // 本地媒体库根目录（2026-10-25）：换行分隔的 Windows 路径（NULL=D:\Videos），须位于容器只读挂载的盘内
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String localMediaRoots;
    public Integer getRegenClearLearn() { return regenClearLearn; }
    public void setRegenClearLearn(Integer v) { this.regenClearLearn = v; }
    public Integer getRegenClearPrompt() { return regenClearPrompt; }
    public void setRegenClearPrompt(Integer v) { this.regenClearPrompt = v; }
    public String getLocalMediaRoots() { return localMediaRoots; }
    public void setLocalMediaRoots(String v) { this.localMediaRoots = v; }
    public String getLearnNativeLang() { return learnNativeLang; }
    public void setLearnNativeLang(String v) { this.learnNativeLang = v; }
    public String getLearnSecondLang() { return learnSecondLang; }
    public void setLearnSecondLang(String v) { this.learnSecondLang = v; }
    public Integer getSummaryVideoLanguageDefault() { return summaryVideoLanguageDefault; }
    public void setSummaryVideoLanguageDefault(Integer v) { this.summaryVideoLanguageDefault = v; }
    public Integer getTranslationAutoSync() { return translationAutoSync; }
    public void setTranslationAutoSync(Integer v) { this.translationAutoSync = v; }
    public Integer getLearnRepeatCount() { return learnRepeatCount; }
    public void setLearnRepeatCount(Integer v) { this.learnRepeatCount = v; }
    public Double getLearnRepeatPauseSec() { return learnRepeatPauseSec; }
    public void setLearnRepeatPauseSec(Double v) { this.learnRepeatPauseSec = v; }
    public Integer getLearnPauseHidden() { return learnPauseHidden; }
    public void setLearnPauseHidden(Integer v) { this.learnPauseHidden = v; }
    public String getLearnPronVoice() { return learnPronVoice; }
    public void setLearnPronVoice(String v) { this.learnPronVoice = v; }
    public Integer getLearnListDualSub() { return learnListDualSub; }
    public void setLearnListDualSub(Integer v) { this.learnListDualSub = v; }
    public Integer getLearnChunkHints() { return learnChunkHints; }
    public void setLearnChunkHints(Integer v) { this.learnChunkHints = v; }
    public Integer getLearnSentIpa() { return learnSentIpa; }
    public void setLearnSentIpa(Integer v) { this.learnSentIpa = v; }
    public Integer getLearnVocabAutoPron() { return learnVocabAutoPron; }
    public void setLearnVocabAutoPron(Integer v) { this.learnVocabAutoPron = v; }
    public String getDictProvider() { return dictProvider; }
    public void setDictProvider(String dictProvider) { this.dictProvider = dictProvider; }
    public String getDictYoudaoKey() { return dictYoudaoKey; }
    public void setDictYoudaoKey(String dictYoudaoKey) { this.dictYoudaoKey = dictYoudaoKey; }
    public byte[] getDictYoudaoSecretEnc() { return dictYoudaoSecretEnc; }
    public void setDictYoudaoSecretEnc(byte[] dictYoudaoSecretEnc) { this.dictYoudaoSecretEnc = dictYoudaoSecretEnc; }
    public String getDictBaiduAppid() { return dictBaiduAppid; }
    public void setDictBaiduAppid(String dictBaiduAppid) { this.dictBaiduAppid = dictBaiduAppid; }
    public byte[] getDictBaiduSecretEnc() { return dictBaiduSecretEnc; }
    public void setDictBaiduSecretEnc(byte[] dictBaiduSecretEnc) { this.dictBaiduSecretEnc = dictBaiduSecretEnc; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
