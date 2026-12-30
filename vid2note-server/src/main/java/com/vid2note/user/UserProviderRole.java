package com.vid2note.user;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 用途 → 模型 分配（2026-12-21）：
 * llm=总结/导图/翻译/查词等大模型用途；chat=AI 助手对话（空=跟随大模型）；asr=语音识别（空=内置 FunASR）。
 */
@TableName("user_provider_role")
public class UserProviderRole {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** llm / chat / asr */
    private String role;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Long modelId;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public Long getModelId() { return modelId; }
    public void setModelId(Long modelId) { this.modelId = modelId; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
