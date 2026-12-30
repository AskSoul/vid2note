package com.vid2note.llm;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * LLM Token 用量记录（2026-12-18）：每次向大模型发起一次成功调用记一行。
 * reported=1 表示服务商返回了 usage（金额/Token 以服务商为准）；reported=0 表示该次调用服务商未报用量
 * （仅在「Token 用量」面板统计未上报次数，不估算、不计入总量）。
 */
@TableName("llm_usage")
public class LlmUsage {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long providerId;
    private String providerName;
    private String baseUrl;
    private String model;
    private Long promptTokens;
    private Long completionTokens;
    private Long cacheHitTokens;
    private Long totalTokens;
    private Integer reported;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getProviderId() { return providerId; }
    public void setProviderId(Long providerId) { this.providerId = providerId; }
    public String getProviderName() { return providerName; }
    public void setProviderName(String providerName) { this.providerName = providerName; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public Long getPromptTokens() { return promptTokens; }
    public void setPromptTokens(Long promptTokens) { this.promptTokens = promptTokens; }
    public Long getCompletionTokens() { return completionTokens; }
    public void setCompletionTokens(Long completionTokens) { this.completionTokens = completionTokens; }
    public Long getCacheHitTokens() { return cacheHitTokens; }
    public void setCacheHitTokens(Long cacheHitTokens) { this.cacheHitTokens = cacheHitTokens; }
    public Long getTotalTokens() { return totalTokens; }
    public void setTotalTokens(Long totalTokens) { this.totalTokens = totalTokens; }
    public Integer getReported() { return reported; }
    public void setReported(Integer reported) { this.reported = reported; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
