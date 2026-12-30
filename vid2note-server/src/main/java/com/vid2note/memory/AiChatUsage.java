package com.vid2note.memory;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * AI 助手对话回合的真实 Token 用量（2026-12-18）：每次 /api/ai-chat/stream 一轮用户消息结束时记录一行。
 * 一轮可能因工具调用发多次主模型请求：prompt/completion/cache/total = 本轮所有已上报请求之和；
 * calls/unreportedCalls = 请求次数 / 其中服务商未返回 usage 的次数；
 * last_* = 本轮最后一次主模型请求的服务商返回 usage（供「最近一次主模型请求」展示）。
 * 与全局 llm_usage 独立（全局统计仍读 llm_usage）；清空/新建会话只清理本表的当前 pageKey 行，不影响全局统计。
 */
@TableName("ai_chat_usage")
public class AiChatUsage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String pageKey;
    private String providerName;
    private String model;
    private Long promptTokens;
    private Long completionTokens;
    private Long cacheHitTokens;
    private Long totalTokens;
    private Integer calls;
    private Integer unreportedCalls;
    private Long lastPromptTokens;
    private Long lastCompletionTokens;
    private Long lastCacheHitTokens;
    private Long lastTotalTokens;
    private Integer lastReported;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getPageKey() { return pageKey; }
    public void setPageKey(String pageKey) { this.pageKey = pageKey; }
    public String getProviderName() { return providerName; }
    public void setProviderName(String providerName) { this.providerName = providerName; }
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
    public Integer getCalls() { return calls; }
    public void setCalls(Integer calls) { this.calls = calls; }
    public Integer getUnreportedCalls() { return unreportedCalls; }
    public void setUnreportedCalls(Integer unreportedCalls) { this.unreportedCalls = unreportedCalls; }
    public Long getLastPromptTokens() { return lastPromptTokens; }
    public void setLastPromptTokens(Long lastPromptTokens) { this.lastPromptTokens = lastPromptTokens; }
    public Long getLastCompletionTokens() { return lastCompletionTokens; }
    public void setLastCompletionTokens(Long lastCompletionTokens) { this.lastCompletionTokens = lastCompletionTokens; }
    public Long getLastCacheHitTokens() { return lastCacheHitTokens; }
    public void setLastCacheHitTokens(Long lastCacheHitTokens) { this.lastCacheHitTokens = lastCacheHitTokens; }
    public Long getLastTotalTokens() { return lastTotalTokens; }
    public void setLastTotalTokens(Long lastTotalTokens) { this.lastTotalTokens = lastTotalTokens; }
    public Integer getLastReported() { return lastReported; }
    public void setLastReported(Integer lastReported) { this.lastReported = lastReported; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
