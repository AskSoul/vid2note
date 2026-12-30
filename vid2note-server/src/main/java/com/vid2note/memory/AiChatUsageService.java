package com.vid2note.memory;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * AI 助手对话 Token 用量服务（2026-12-18）：按 pageKey（当前页面会话）记录与聚合真实服务商 usage。
 * 仅统计 /api/ai-chat/stream 的成功主模型调用（流式），数据来自服务商返回的 usage；未上报单列不计 Token。
 * 全局「Token 用量」板块仍读 llm_usage，不受本表清理影响。
 */
@Service
public class AiChatUsageService {

    private static final Logger log = LoggerFactory.getLogger(AiChatUsageService.class);
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AiChatUsageMapper mapper;

    public AiChatUsageService(AiChatUsageMapper mapper) {
        this.mapper = mapper;
    }

    /** 与 AiMemoryService 的 pageKey 归一化口径一致（/home 并入 /workbench，空→default，≤128 字符；
     *  2026-12-22：同一任务多条会话的线程键 `任务键#t-xxx` 同口径归一） */
    public static String canonicalPageKey(String pageKey) {
        return AiMemoryService.canonicalPageKey(pageKey);
    }

    /** 一轮用户消息内累计的真实用量（多轮工具调用为主模型多次请求之和；last_* 为最后一次请求） */
    public record TurnUsage(long promptTokens, long completionTokens, long cacheHitTokens, long totalTokens,
                            int calls, int unreportedCalls,
                            long lastPromptTokens, long lastCompletionTokens, long lastCacheHitTokens,
                            long lastTotalTokens, boolean lastReported) {
    }

    public record Summary(long totalTokens, long promptTokens, long completionTokens, long cacheHitTokens,
                          long calls, long unreportedCalls) {
    }

    public record Last(String model, String providerName, long promptTokens, long completionTokens,
                       long cacheHitTokens, long totalTokens, boolean reported, String createdAt) {
    }

    public record UsageVO(Summary summary, Last last) {
    }

    /** 记录一轮对话的真实用量；失败只 warn，不影响正常对话 */
    public void recordTurn(long userId, String pageKey, String providerName, String model, TurnUsage t) {
        try {
            if (t == null || t.calls() <= 0) {
                return;
            }
            AiChatUsage u = new AiChatUsage();
            u.setUserId(userId);
            u.setPageKey(canonicalPageKey(pageKey));
            u.setProviderName(clamp(providerName, 128));
            u.setModel(clamp(model, 128));
            u.setPromptTokens(Math.max(0, t.promptTokens()));
            u.setCompletionTokens(Math.max(0, t.completionTokens()));
            u.setCacheHitTokens(Math.max(0, t.cacheHitTokens()));
            u.setTotalTokens(Math.max(0, t.totalTokens()));
            u.setCalls(Math.max(0, t.calls()));
            u.setUnreportedCalls(Math.max(0, t.unreportedCalls()));
            u.setLastPromptTokens(Math.max(0, t.lastPromptTokens()));
            u.setLastCompletionTokens(Math.max(0, t.lastCompletionTokens()));
            u.setLastCacheHitTokens(Math.max(0, t.lastCacheHitTokens()));
            u.setLastTotalTokens(Math.max(0, t.lastTotalTokens()));
            u.setLastReported(t.lastReported() ? 1 : 0);
            u.setCreatedAt(LocalDateTime.now());
            mapper.insert(u);
        } catch (Exception e) {
            log.warn("记录 AI 对话 Token 用量失败（不影响对话）: {}", e.getMessage());
        }
    }

    /** 当前页面会话（pageKey）的真实用量汇总 + 最近一次主模型请求；清空会话后从 0 重新累计 */
    public UsageVO summary(long userId, String pageKey) {
        String key = canonicalPageKey(pageKey);
        List<AiChatUsage> rows;
        try {
            rows = mapper.selectList(new LambdaQueryWrapper<AiChatUsage>()
                    .eq(AiChatUsage::getUserId, userId)
                    .eq(AiChatUsage::getPageKey, key)
                    .orderByAsc(AiChatUsage::getId));
        } catch (Exception e) {
            log.warn("读取 AI 对话 Token 用量失败: {}", e.getMessage());
            rows = List.of();
        }
        long total = 0, prompt = 0, completion = 0, cache = 0, calls = 0, unreported = 0;
        for (AiChatUsage r : rows) {
            if (r == null) {
                continue;
            }
            total += nz(r.getTotalTokens());
            prompt += nz(r.getPromptTokens());
            completion += nz(r.getCompletionTokens());
            cache += nz(r.getCacheHitTokens());
            calls += nz(r.getCalls());
            unreported += nz(r.getUnreportedCalls());
        }
        Last last = null;
        if (!rows.isEmpty()) {
            AiChatUsage l = rows.get(rows.size() - 1);
            last = new Last(l.getModel(), l.getProviderName(),
                    nz(l.getLastPromptTokens()), nz(l.getLastCompletionTokens()),
                    nz(l.getLastCacheHitTokens()), nz(l.getLastTotalTokens()),
                    l.getLastReported() != null && l.getLastReported() == 1,
                    l.getCreatedAt() == null ? null : l.getCreatedAt().format(DT));
        }
        return new UsageVO(new Summary(total, prompt, completion, cache, calls, unreported), last);
    }

    /** 清空某页会话时一并重置该页对话用量（全局 llm_usage 不动） */
    public void clear(long userId, String pageKey) {
        try {
            mapper.delete(new LambdaQueryWrapper<AiChatUsage>()
                    .eq(AiChatUsage::getUserId, userId)
                    .eq(AiChatUsage::getPageKey, canonicalPageKey(pageKey)));
        } catch (Exception e) {
            log.warn("清空 AI 对话 Token 用量失败: {}", e.getMessage());
        }
    }

    private static long nz(Number v) {
        return v == null ? 0L : v.longValue();
    }

    private static String clamp(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
