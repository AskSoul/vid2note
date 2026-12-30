package com.vid2note.task;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("video_task")
public class VideoTask {

    public static final int TYPE_LINK = 1;
    public static final int TYPE_UPLOAD = 2;
    /** #87 M2（2026-12-15）：百度网盘来源——下载走网盘适配器（SOURCE 落盘后播放器按本地上传同路径播），
     *  不参与上传配额统计（配额只统计 TYPE_UPLOAD）。 */
    public static final int TYPE_NETDISK = 3;

    /** 内容归属（C 端素材库，2026-11-12）：user=个人任务，platform=平台素材库内容 */
    public static final String SCOPE_USER = "user";
    public static final String SCOPE_PLATFORM = "platform";

    /** 任务来源（2026-12-26）：manual=工作台普通任务，channel=频道订阅生成，collection=合集订阅生成 */
    public static final String ORIGIN_MANUAL = "manual";
    public static final String ORIGIN_CHANNEL = "channel";
    public static final String ORIGIN_COLLECTION = "collection";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Integer taskType;
    private String platform;
    private String sourceUrl;
    private String title;
    private String coverUrl;
    private BigDecimal duration;
    private String status;
    private Integer progress;
    private String stepDetail;
    private String errorCode;
    private String errorMsg;
    private Integer retryCount;
    private String fileDir;
    private Integer archived;
    private Long categoryId;
    private Long groupId;
    /** 笔记页分组 id（2026-12-06 分组隔离）：指向 task_group.id 且该组 scope=notes。
     *  与 groupId（工作台）**互相独立**——同一视频可以在工作台的 A 组、同时在笔记页的 B 组。
     *  detach（移出组）需要写 null，故 updateStrategy=IGNORED。 */
    @com.baomidou.mybatisplus.annotation.TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    private Long notesGroupId;
    /** 工作台卡片顺序（未分组时=主页混排序，分组时=组内序；null=按创建时间排最前） */
    private Integer boardOrder;
    /** 笔记页层内顺序（2026-12-06 分组隔离）：独立于 boardOrder——笔记页拖拽排序不影响工作台。 */
    @com.baomidou.mybatisplus.annotation.TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.IGNORED)
    private Integer notesBoardOrder;
    /** 总结模板：null=标准总结，-1=内置灵活总结，>0=自定义模板 summary_template.id */
    private Long templateId;
    /** 单任务级「不要总结」（#93 2026-12-20）：1=跳过 AI 总结与导图（保留文稿/词汇），不影响账号级「仅生成文稿」开关 */
    private Integer skipSummary;
    /** 任务来源：manual / channel / collection（默认 manual；移入工作台后彻底改为 manual） */
    private String taskOrigin;
    /** 重新生成选项 JSON（targets/forceSummary/forceAsr/forceChunks，TaskRegenSupport 编解码）。
     *  入队时与 status=PENDING 同一条 UPDATE 原子写入；DONE 时清空，失败/中断/取消/重启保留，
     *  以便重试/恢复仍按原重构目标执行；普通创建任务与旧任务保持 NULL（按非 regen 流程）。不暴露到 VO。 */
    private String regenFlags;
    /** 内容归属：user=个人任务，platform=平台素材库内容（买家可读） */
    private String contentScope;
    /** 素材库展示名覆盖（null=用 title；仅素材库/已上架清单显示，不影响工作台原标题） */
    private String displayTitle;
    /** 素材库期号 */
    private String issueNo;
    /** 素材库主题分类 */
    private String contentCategory;
    /** 免费试看句数（null/0=平台默认前 3 句） */
    private Integer previewSentences;
    /** 1=已上架素材库 */
    private Integer published;
    /** 素材语言（难度定级检测，zh/en；NULL=未检测） */
    private String lang;
    /** CEFR 难度等级 A1~C2（NULL=非英文/未评估/样本不足） */
    private String langLevel;
    // AI 精判难度（#16B 2026-11-17，上架前人工触发）：综合级 A1~C2；四维子分与理由在 aiLevelMetrics JSON
    private String aiLevel;
    private String aiLevelMetrics;
    /** 定级指标 JSON：{"wpm":..,"avgSent":..,"tokens":..,"bands":{"a1":..},"level":"B1"}（bands=各档 token 数，调阈值只需重映射） */
    private String levelMetrics;
    /** 字幕轨语言偏好（B 站选轨）：NULL/''=auto（zh>en），en=优先英文轨（无轨走语音转写），zh=中文轨；素材批量创建默认 en */
    private String subLang;
    /** 来源许可原文（yt-dlp license 字段，2026-11-16 采集；NULL=平台无此概念/未采集） */
    private String license;
    /** #60（2026-12-04）：作者/频道名、平台作者唯一 ID、发布时间、简介（播放器「视频信息」页签） */
    private String authorName;
    private String authorId;
    private java.time.LocalDateTime publishedAt;
    private String description;
    /** 可商用：true=CC 署名许可（license 含 Creative Commons），false=有 license 但非 CC，null=未知/未采集 */
    private Boolean commercialOk;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Integer getTaskType() { return taskType; }
    public void setTaskType(Integer taskType) { this.taskType = taskType; }
    public String getPlatform() { return platform; }
    public void setPlatform(String platform) { this.platform = platform; }
    public String getSourceUrl() { return sourceUrl; }
    public void setSourceUrl(String sourceUrl) { this.sourceUrl = sourceUrl; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getCoverUrl() { return coverUrl; }
    public void setCoverUrl(String coverUrl) { this.coverUrl = coverUrl; }
    public BigDecimal getDuration() { return duration; }
    public void setDuration(BigDecimal duration) { this.duration = duration; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getProgress() { return progress; }
    public void setProgress(Integer progress) { this.progress = progress; }
    public String getStepDetail() { return stepDetail; }
    public void setStepDetail(String stepDetail) { this.stepDetail = stepDetail; }
    public String getErrorCode() { return errorCode; }
    public void setErrorCode(String errorCode) { this.errorCode = errorCode; }
    public String getErrorMsg() { return errorMsg; }
    public void setErrorMsg(String errorMsg) { this.errorMsg = errorMsg; }
    public Integer getRetryCount() { return retryCount; }
    public void setRetryCount(Integer retryCount) { this.retryCount = retryCount; }
    public String getFileDir() { return fileDir; }
    public void setFileDir(String fileDir) { this.fileDir = fileDir; }
    public Integer getArchived() { return archived; }
    public void setArchived(Integer archived) { this.archived = archived; }
    public Long getCategoryId() { return categoryId; }
    public void setCategoryId(Long categoryId) { this.categoryId = categoryId; }
    public Long getGroupId() { return groupId; }
    public void setGroupId(Long groupId) { this.groupId = groupId; }
    public Long getNotesGroupId() { return notesGroupId; }
    public void setNotesGroupId(Long notesGroupId) { this.notesGroupId = notesGroupId; }
    public Integer getBoardOrder() { return boardOrder; }
    public void setBoardOrder(Integer boardOrder) { this.boardOrder = boardOrder; }
    public Integer getNotesBoardOrder() { return notesBoardOrder; }
    public void setNotesBoardOrder(Integer notesBoardOrder) { this.notesBoardOrder = notesBoardOrder; }
    public Long getTemplateId() { return templateId; }
    public void setTemplateId(Long templateId) { this.templateId = templateId; }
    public Integer getSkipSummary() { return skipSummary; }
    public void setSkipSummary(Integer skipSummary) { this.skipSummary = skipSummary; }
    public String getTaskOrigin() { return taskOrigin; }
    public void setTaskOrigin(String taskOrigin) { this.taskOrigin = taskOrigin; }
    public String getRegenFlags() { return regenFlags; }
    public void setRegenFlags(String regenFlags) { this.regenFlags = regenFlags; }
    public String getContentScope() { return contentScope; }
    public void setContentScope(String contentScope) { this.contentScope = contentScope; }
    public String getIssueNo() { return issueNo; }
    public void setIssueNo(String issueNo) { this.issueNo = issueNo; }
    public String getDisplayTitle() { return displayTitle; }
    public void setDisplayTitle(String displayTitle) { this.displayTitle = displayTitle; }
    public String getContentCategory() { return contentCategory; }
    public void setContentCategory(String contentCategory) { this.contentCategory = contentCategory; }
    public Integer getPreviewSentences() { return previewSentences; }
    public void setPreviewSentences(Integer previewSentences) { this.previewSentences = previewSentences; }
    public Integer getPublished() { return published; }
    public void setPublished(Integer published) { this.published = published; }
    public String getLang() { return lang; }
    public void setLang(String lang) { this.lang = lang; }
    public String getLangLevel() { return langLevel; }
    public void setLangLevel(String langLevel) { this.langLevel = langLevel; }
    public String getAiLevel() { return aiLevel; }
    public void setAiLevel(String v) { this.aiLevel = v; }
    public String getAiLevelMetrics() { return aiLevelMetrics; }
    public void setAiLevelMetrics(String v) { this.aiLevelMetrics = v; }
    public String getLevelMetrics() { return levelMetrics; }
    public void setLevelMetrics(String levelMetrics) { this.levelMetrics = levelMetrics; }
    public String getSubLang() { return subLang; }
    public void setSubLang(String subLang) { this.subLang = subLang; }
    public String getLicense() { return license; }
    public void setLicense(String license) { this.license = license; }

    public String getAuthorName() { return authorName; }
    public void setAuthorName(String v) { this.authorName = v; }
    public String getAuthorId() { return authorId; }
    public void setAuthorId(String v) { this.authorId = v; }
    public java.time.LocalDateTime getPublishedAt() { return publishedAt; }
    public void setPublishedAt(java.time.LocalDateTime v) { this.publishedAt = v; }
    public String getDescription() { return description; }
    public void setDescription(String v) { this.description = v; }
    public Boolean getCommercialOk() { return commercialOk; }
    public void setCommercialOk(Boolean commercialOk) { this.commercialOk = commercialOk; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
