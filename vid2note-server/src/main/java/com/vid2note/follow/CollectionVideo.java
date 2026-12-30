package com.vid2note.follow;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 合集订阅条目（2026-12-26）：一条=某合集订阅内的一个视频；唯一键 (collection_subscription_id, video_id)。
 * state 语义与 subscription_video 一致：new/queued/skipped/backlog/baseline。
 */
@TableName("collection_video")
public class CollectionVideo {

    public static final String STATE_NEW = "new";
    public static final String STATE_QUEUED = "queued";
    public static final String STATE_SKIPPED = "skipped";
    public static final String STATE_BACKLOG = "backlog";
    public static final String STATE_BASELINE = "baseline";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long collectionSubscriptionId;
    private String videoId;
    private String videoUrl;
    private String title;
    private BigDecimal duration;
    private String cover;
    private LocalDateTime publishedAt;
    /** 合集/播放列表内顺序（0-based；详情默认按此顺序展示） */
    private Integer entryIndex;
    private String state;
    private Long taskId;
    /** 已查看时间（仅 state='new' 有效；NULL=未读，非 NULL=已查看但仍留在 new 列表） */
    private LocalDateTime viewedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getCollectionSubscriptionId() { return collectionSubscriptionId; }
    public void setCollectionSubscriptionId(Long collectionSubscriptionId) { this.collectionSubscriptionId = collectionSubscriptionId; }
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
    public Integer getEntryIndex() { return entryIndex; }
    public void setEntryIndex(Integer entryIndex) { this.entryIndex = entryIndex; }
    public String getState() { return state; }
    public void setState(String state) { this.state = state; }
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }
    public LocalDateTime getViewedAt() { return viewedAt; }
    public void setViewedAt(LocalDateTime viewedAt) { this.viewedAt = viewedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
