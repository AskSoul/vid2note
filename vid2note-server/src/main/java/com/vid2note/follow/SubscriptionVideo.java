package com.vid2note.follow;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 关注收件箱条目（#47）：一条=某关注创作者的一个视频。
 * state 流转：new（新发现待处理）→ queued（已点生成，taskId 已建）/ skipped（用户忽略）。
 * 唯一键 (subscription_id, video_id) 保证重复检查不重复插。
 */
@TableName("subscription_video")
public class SubscriptionVideo {

    public static final String STATE_NEW = "new";
    public static final String STATE_QUEUED = "queued";
    public static final String STATE_SKIPPED = "skipped";
    /**
     * 回填的历史视频（2026-12-05-13 用户口径）：用户主动点「回填」拉取的老投稿。
     * **不进「动态」、也不算「已处理」**——它们放在对应创作者的任务页（频道页）里，
     * 由用户在那里挑选生成。「已处理」只保留被忽略的新视频。
     */
    public static final String STATE_BACKLOG = "backlog";
    /**
     * 订阅时自动建立的基线（2026-12-05-13）：仅用于「diff 去重」，**任何列表都不展示**——
     * 用户从未见过这些记录，把它们算作「已处理」是误导。
     */
    public static final String STATE_BASELINE = "baseline";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long subscriptionId;
    /** 平台视频 ID：B站=BV号，YouTube=videoId */
    private String videoId;
    private String videoUrl;
    private String title;
    private BigDecimal duration;
    private String cover;
    private LocalDateTime publishedAt;
    private String state;
    /** 用户点「生成」后创建的任务 id */
    private Long taskId;
    /** 已查看时间（仅 state='new' 有效；NULL=未读，非 NULL=已查看但仍留在 new 列表） */
    private LocalDateTime viewedAt;
    /** 标题已按视频页原始标题校正（#86，仅 YouTube 用）：0=还是频道列表给的（可能是 UP 主另配的英文版、或被截断） */
    private Integer titleVerified;
    /** 最近一次校正标题的尝试时间（#86）：NULL=从未尝试 */
    private LocalDateTime titleTriedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getSubscriptionId() { return subscriptionId; }
    public void setSubscriptionId(Long subscriptionId) { this.subscriptionId = subscriptionId; }
    public String getVideoId() { return videoId; }
    public void setVideoId(String videoId) { this.videoId = videoId; }
    public String getVideoUrl() { return videoUrl; }
    public void setVideoUrl(String videoUrl) { this.videoUrl = videoUrl; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public BigDecimal getDuration() { return duration; }
    public void setDuration(BigDecimal duration) { this.duration = duration; }
    public String getCover() { return cover; }
    public void setCover(String cover) { this.cover = cover; }
    public LocalDateTime getPublishedAt() { return publishedAt; }
    public void setPublishedAt(LocalDateTime publishedAt) { this.publishedAt = publishedAt; }
    public String getState() { return state; }
    public void setState(String state) { this.state = state; }
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }
    public LocalDateTime getViewedAt() { return viewedAt; }
    public void setViewedAt(LocalDateTime viewedAt) { this.viewedAt = viewedAt; }
    public Integer getTitleVerified() { return titleVerified; }
    public void setTitleVerified(Integer titleVerified) { this.titleVerified = titleVerified; }
    public LocalDateTime getTitleTriedAt() { return titleTriedAt; }
    public void setTitleTriedAt(LocalDateTime titleTriedAt) { this.titleTriedAt = titleTriedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}