package com.vid2note.ai;

import com.vid2note.common.exception.BizException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * #93（2026-12-20）AI 助手写操作确认闸门（2026-12-25 从 AiChatService 拆出）：
 * 后端内存态待确认操作（id → 用户/future），按权限模式决定是否推送确认卡片并阻塞等待前端回传。
 */
@Service
class AiChatConfirmService {

    private static final long CONFIRM_TIMEOUT_SEC = 120;

    /** 后端内存态待确认操作：id → (用户, CompletableFuture<是否批准>)；单用户本地应用足够 */
    private final Map<String, PendingConfirm> pendingConfirms = new ConcurrentHashMap<>();

    private record PendingConfirm(long userId, CompletableFuture<Boolean> decision, long createdAt) {
    }

    /** 确认结果：proceed=false 时 denyText 为回给模型的未执行说明；actionId 非空表示已推过确认卡片 */
    record AskResult(boolean proceed, String denyText, String actionId) {
    }

    /** 前端确认卡片回传：/api/ai-chat/confirm {id, approved} */
    Map<String, Object> resolveConfirm(long userId, String id, boolean approved) {
        PendingConfirm p = id == null ? null : pendingConfirms.get(id);
        if (p == null || p.userId() != userId) {
            throw new BizException("确认请求不存在或已过期");
        }
        boolean done = p.decision().complete(approved);
        return Map.of("ok", done);
    }

    /**
     * 写操作确认闸门：按权限模式判断是否需要确认；需要则推 confirm 事件并阻塞等待用户点击
     * （POST /api/ai-chat/confirm 完成 future），超时/拒绝均不执行。返回 proceed=true 表示可继续执行。
     */
    AskResult askConfirm(long userId, String permMode, boolean highRisk, AiChatService.Sink sink,
                         String tool, String title, String summary,
                         List<Map<String, Object>> fields) {
        if (!AiChatPolicy.needsConfirm(permMode, highRisk)) {
            return new AskResult(true, null, null);
        }
        String id = UUID.randomUUID().toString();
        CompletableFuture<Boolean> fut = new CompletableFuture<>();
        pendingConfirms.put(id, new PendingConfirm(userId, fut, System.currentTimeMillis()));
        try {
            sink.confirm(id, tool, title, summary, highRisk ? "high" : "low", fields);
            boolean approved;
            try {
                approved = Boolean.TRUE.equals(fut.get(CONFIRM_TIMEOUT_SEC, TimeUnit.SECONDS));
            } catch (java.util.concurrent.TimeoutException te) {
                sink.action(id, "expired", "等待确认超时，未执行");
                return new AskResult(false, "（等待用户确认超时，操作未执行）", id);
            } catch (Exception ee) {
                sink.action(id, "failed", "确认失败，未执行");
                return new AskResult(false, "（确认失败，操作未执行）", id);
            }
            if (!approved) {
                sink.action(id, "rejected", "已取消，未执行");
                return new AskResult(false, "（用户取消了该操作，未执行）", id);
            }
            sink.action(id, "approved", "已确认，正在执行…");
            return new AskResult(true, null, id);
        } finally {
            pendingConfirms.remove(id);
        }
    }
}
