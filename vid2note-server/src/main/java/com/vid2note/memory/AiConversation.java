package com.vid2note.memory;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** AI 助手会话存档（#65 L1，2026-12-04）：每用户每 page_key 一条，存全量消息供跨设备续聊/审计。 */
@TableName("ai_conversation")
public class AiConversation {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String pageKey;
    private String title;
    /** 清空墓碑（#83）：最后一次清空前的最大消息 id；跨设备合并时据此丢弃清空前的本地消息 */
    private Long clearedSeq;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getPageKey() { return pageKey; }
    public void setPageKey(String pageKey) { this.pageKey = pageKey; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public Long getClearedSeq() { return clearedSeq; }
    public void setClearedSeq(Long clearedSeq) { this.clearedSeq = clearedSeq; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
