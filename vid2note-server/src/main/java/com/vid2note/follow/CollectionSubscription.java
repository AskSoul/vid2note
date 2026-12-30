package com.vid2note.follow;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 合集/播放列表订阅（2026-12-26）：按用户保存合集快照与检查状态，独立于 creator_subscription。
 * 语义与创作者订阅一致：只探测更新，不自动创建任务；首次订阅建立基线（存量不灌新视频列表）。
 */
@TableName("collection_subscription")
public class CollectionSubscription {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** bilibili / youtube */
    private String platform;
    /** bilibili: season / series; youtube: playlist */
    private String collectionType;
    private String collectionId;
    private String collectionName;
    private String ownerUid;
    private String ownerName;
    private String cover;
    private String sourceUrl;
    private Integer enabled;
    private LocalDateTime lastCheckedAt;
    private String lastResult;
    private LocalDateTime backoffUntil;
    private Integer baselineDone;
    private LocalDateTime lastPrunedAt;
    private Long lastPrunedId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getPlatform() { return platform; }
    public void setPlatform(String platform) { this.platform = platform; }
    public String getCollectionType() { return collectionType; }
    public void setCollectionType(String collectionType) { this.collectionType = collectionType; }
    public String getCollectionId() { return collectionId; }
    public void setCollectionId(String collectionId) { this.collectionId = collectionId; }
    public String getCollectionName() { return collectionName; }
    public void setCollectionName(String collectionName) { this.collectionName = collectionName; }
    public String getOwnerUid() { return ownerUid; }
    public void setOwnerUid(String ownerUid) { this.ownerUid = ownerUid; }
    public String getOwnerName() { return ownerName; }
    public void setOwnerName(String ownerName) { this.ownerName = ownerName; }
    public String getCover() { return cover; }
    public void setCover(String cover) { this.cover = cover; }
    public String getSourceUrl() { return sourceUrl; }
    public void setSourceUrl(String sourceUrl) { this.sourceUrl = sourceUrl; }
    public Integer getEnabled() { return enabled; }
    public void setEnabled(Integer enabled) { this.enabled = enabled; }
    public LocalDateTime getLastCheckedAt() { return lastCheckedAt; }
    public void setLastCheckedAt(LocalDateTime lastCheckedAt) { this.lastCheckedAt = lastCheckedAt; }
    public String getLastResult() { return lastResult; }
    public void setLastResult(String lastResult) { this.lastResult = lastResult; }
    public LocalDateTime getBackoffUntil() { return backoffUntil; }
    public void setBackoffUntil(LocalDateTime backoffUntil) { this.backoffUntil = backoffUntil; }
    public Integer getBaselineDone() { return baselineDone; }
    public void setBaselineDone(Integer baselineDone) { this.baselineDone = baselineDone; }
    public LocalDateTime getLastPrunedAt() { return lastPrunedAt; }
    public void setLastPrunedAt(LocalDateTime lastPrunedAt) { this.lastPrunedAt = lastPrunedAt; }
    public Long getLastPrunedId() { return lastPrunedId; }
    public void setLastPrunedId(Long lastPrunedId) { this.lastPrunedId = lastPrunedId; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
