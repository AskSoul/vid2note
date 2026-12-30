package com.vid2note.user;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 供应商下的模型（2026-12-21 参考 Mika 供应商设置：一个供应商可添加多个模型）。
 * 供应商账号/Key/Base URL 存 user_provider；模型列表存本表；用途（大模型/AI 助手/语音识别）指向某个模型。
 */
@TableName("user_provider_model")
public class UserProviderModel {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long providerId;
    /** llm=大模型 asr=语音识别 */
    private String kind;
    /** 模型名（本地 FunASR / 火山豆包可空，界面按预设兜底显示） */
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String model;
    private Integer sortOrder;
    /** 最近一次检测结果：1=可用 0=不可用 NULL=未检测（2026-12-22 A+C 方案） */
    private Integer healthOk;
    /** 最近一次检测结果描述（失败原因等） */
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String healthMsg;
    /** 最近一次检测时间 */
    private LocalDateTime healthCheckedAt;
    /** 配额耗尽冷却截止时间（此前保持不可用且不重复检测，到期后允许重检） */
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private LocalDateTime healthRetryAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getProviderId() { return providerId; }
    public void setProviderId(Long providerId) { this.providerId = providerId; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
    public Integer getHealthOk() { return healthOk; }
    public void setHealthOk(Integer healthOk) { this.healthOk = healthOk; }
    public String getHealthMsg() { return healthMsg; }
    public void setHealthMsg(String healthMsg) { this.healthMsg = healthMsg; }
    public LocalDateTime getHealthCheckedAt() { return healthCheckedAt; }
    public void setHealthCheckedAt(LocalDateTime healthCheckedAt) { this.healthCheckedAt = healthCheckedAt; }
    public LocalDateTime getHealthRetryAt() { return healthRetryAt; }
    public void setHealthRetryAt(LocalDateTime healthRetryAt) { this.healthRetryAt = healthRetryAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
