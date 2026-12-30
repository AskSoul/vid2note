package com.vid2note.user;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 用户自配供应商（大模型 / 语音识别）：同一用户同一 kind 恰有一条 enabled=1（流水线读它）。
 * preset=前端预设 key（custom=自定义）；extra=扩展配置（火山 ASR 的 AppID）。
 */
@TableName("user_provider")
public class UserProvider {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** 作用域：user=用户自配，platform=平台卡（user_id=0，买家无自配卡时回退） */
    private String scope;
    private String kind;
    private String name;
    private String preset;
    // 可清空配置字段：保存时空串会置 null，默认策略会跳过 null 导致清不掉，需 IGNORED
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String baseUrl;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String model;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private byte[] apiKeyEnc;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String extra;
    private Integer enabled;
    /** 卡片显示顺序（拖拽调整，越小越靠前；并列时按 id） */
    private Integer sortOrder;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /** 合成对象用（active/角色解析时来自 user_provider_model.provider_id），不落库 */
    @TableField(exist = false)
    private Long providerId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getPreset() { return preset; }
    public void setPreset(String preset) { this.preset = preset; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public byte[] getApiKeyEnc() { return apiKeyEnc; }
    public void setApiKeyEnc(byte[] apiKeyEnc) { this.apiKeyEnc = apiKeyEnc; }
    public String getExtra() { return extra; }
    public void setExtra(String extra) { this.extra = extra; }
    public Integer getEnabled() { return enabled; }
    public void setEnabled(Integer enabled) { this.enabled = enabled; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public Long getProviderId() { return providerId; }
    public void setProviderId(Long providerId) { this.providerId = providerId; }
}
