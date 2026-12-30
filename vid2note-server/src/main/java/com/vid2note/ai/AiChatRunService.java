package com.vid2note.ai;

import com.vid2note.memory.AiMemoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AI 助手可恢复流式运行（2026-12-22 用户需求：刷新页面不打断 AI 回复）。
 *
 * 设计：
 * - 真正的大模型调用在后台线程（ai-chat-run）里独立执行，所有 SSE 事件同时写入 run.events 缓存；
 * - HTTP SSE 连接只是订阅者（可随时断开/重连），断开（刷新页面/网络抖动）不会中止后台生成；
 * - 生成完成时服务端按 clientMsgId 幂等落库 user + assistant 消息（即使前端刷新后没有回来也会保存）；
 * - 前端刷新后 GET /api/ai-chat/stream/active 查到本页活跃 run，再订阅 GET /api/ai-chat/stream/run/{runId}?from=0
 *   重放已生成事件并继续接收后续增量；手动停止/引导中断通过 POST /stream/cancel 取消后台 run。
 */
@Service
public class AiChatRunService {

    private static final Logger log = LoggerFactory.getLogger(AiChatRunService.class);
    /** 已完成 run 在内存中保留时长：覆盖「刷新/重连恰好赶上 run 刚结束」的竞态 */
    private static final long FINISHED_KEEP_MS = 5 * 60 * 1000L;

    private final AiChatService aiChatService;
    private final AiMemoryService memoryService;
    private final com.vid2note.memory.AiChatSessionSseEmitter sessionEvents;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ai-chat-run");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Run> activeByKey = new ConcurrentHashMap<>();
    private final Map<String, Run> runsById = new ConcurrentHashMap<>();

    public AiChatRunService(AiChatService aiChatService, AiMemoryService memoryService,
                            com.vid2note.memory.AiChatSessionSseEmitter sessionEvents) {
        this.aiChatService = aiChatService;
        this.memoryService = memoryService;
        this.sessionEvents = sessionEvents;
    }

    public record RunEvent(String name, Map<String, Object> data) {
    }

    public static final class Run {
        public final String id = UUID.randomUUID().toString();
        public final long userId;
        public final String pageKey;
        public final String userContent;
        public final String userCmid;
        public final String assistantCmid;
        public final List<RunEvent> events = new ArrayList<>();
        public final List<SseEmitter> subscribers = new ArrayList<>();
        public volatile boolean cancelled = false;
        public volatile boolean finished = false;
        public volatile long finishedAt = 0;
        public String assistantContent = "";
        public String assistantReasoning = "";

        Run(long userId, String pageKey, String userContent, String userCmid, String assistantCmid) {
            this.userId = userId;
            this.pageKey = pageKey;
            this.userContent = userContent == null ? "" : userContent;
            this.userCmid = userCmid == null ? "" : userCmid;
            this.assistantCmid = assistantCmid == null ? "" : assistantCmid;
        }
    }

    public record ActiveRunVO(boolean active, String runId, String userContent, String userCmid, String assistantCmid) {
    }

    private static String normKey(String pageKey) {
        return com.vid2note.memory.AiMemoryService.canonicalPageKey(pageKey);
    }

    private static String mapKey(long userId, String pageKey) {
        return userId + "|" + normKey(pageKey);
    }

    /** 启动一次后台生成（同页已有活跃 run 时先取消旧 run，避免同一会话并发写） */
    public Run start(long userId, AiChatService.ChatReq req) {
        String pageKey = normKey(req == null ? null : req.pageKey());
        String key = mapKey(userId, pageKey);
        Run old = activeByKey.get(key);
        if (old != null && !old.finished) {
            cancelRun(old);
        }
        cleanupOldRuns();
        String userContent = extractUserContent(req);
        String userCmid = req == null || req.userMsgId() == null ? "" : req.userMsgId().trim();
        String assistantCmid = req == null || req.assistantMsgId() == null ? "" : req.assistantMsgId().trim();
        Run run = new Run(userId, pageKey, userContent, userCmid, assistantCmid);
        activeByKey.put(key, run);
        runsById.put(run.id, run);
        pool.submit(() -> execute(run, req));
        return run;
    }

    private static String extractUserContent(AiChatService.ChatReq req) {
        if (req == null || req.messages() == null) return "";
        for (int i = req.messages().size() - 1; i >= 0; i--) {
            AiChatService.ChatTurn t = req.messages().get(i);
            if (t == null || !"user".equalsIgnoreCase(String.valueOf(t.role()))) continue;
            Object c = t.content();
            if (c instanceof String s) return s;
            if (c instanceof List<?> parts) {
                StringBuilder sb = new StringBuilder();
                for (Object o : parts) {
                    if (o instanceof Map<?, ?> m && "text".equals(String.valueOf(m.get("type")))) {
                        Object txt = m.get("text");
                        if (txt != null) sb.append(txt);
                    }
                }
                String out = sb.toString();
                return out.isEmpty() && !parts.isEmpty() ? "[图片]" : out;
            }
            return c == null ? "" : String.valueOf(c);
        }
        return "";
    }

    private void execute(Run run, AiChatService.ChatReq req) {
        try {
            AiChatService.ChatReq safeReq = req == null
                    ? new AiChatService.ChatReq(null, false, false, null, null, null)
                    : req;
            aiChatService.stream(run.userId, safeReq, new AiChatService.Sink() {
                @Override
                public void delta(String type, String text) {
                    if (run.cancelled) {
                        throw new IllegalStateException("cancelled");
                    }
                    if ("content".equals(type)) {
                        run.assistantContent += text == null ? "" : text;
                    } else if ("reasoning".equals(type)) {
                        run.assistantReasoning += text == null ? "" : text;
                    }
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("type", type);
                    data.put("text", text);
                    append(run, "delta", data);
                }

                @Override
                public void done() {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("ok", true);
                    append(run, "done", data);
                    finishRun(run, true);
                }

                @Override
                public void error(String code, String message) {
                    if (!run.cancelled) {
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("code", code);
                        data.put("message", message);
                        append(run, "error", data);
                    }
                    finishRun(run, true);
                }

                @Override
                public void memo(List<Map<String, Object>> items) {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("items", items);
                    append(run, "memo", data);
                }

                @Override
                public void confirm(String id, String tool, String title, String summary, String risk,
                                    List<Map<String, Object>> fields) {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("id", id);
                    data.put("tool", tool);
                    data.put("title", title);
                    data.put("summary", summary);
                    data.put("risk", risk);
                    data.put("fields", fields);
                    append(run, "confirm", data);
                }

                @Override
                public void action(String id, String status, String text) {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("id", id);
                    data.put("status", status);
                    data.put("text", text == null ? "" : text);
                    append(run, "action", data);
                }

                @Override
                public void tool(String id, String tool, String label, String detail, String status,
                                 String result, String summary) {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("id", id);
                    payload.put("tool", tool == null ? "" : tool);
                    payload.put("label", label == null ? "" : label);
                    if (detail != null) payload.put("detail", detail);
                    payload.put("status", status == null ? "" : status);
                    if (result != null) payload.put("result", result);
                    if (summary != null) payload.put("summary", summary);
                    append(run, "tool", payload);
                }

                @Override
                public void dataChanged(String domain) {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("domain", domain == null ? "all" : domain);
                    append(run, "data-changed", data);
                }
            });
            if (!run.finished) {
                finishRun(run, true);
            }
        } catch (Exception e) { log.debug("AI 后台 run 执行异常: {}", e.getClass().getSimpleName());
            if (!run.finished) {
                if (!run.cancelled) {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("code", "LLM_ERROR");
                    data.put("message", e.getClass().getSimpleName() + " " + e.getMessage());
                    append(run, "error", data);
                }
                finishRun(run, true);
            }
        }
    }

    private void append(Run run, String name, Map<String, Object> data) {
        synchronized (run) {
            if (run.finished) return;
            RunEvent ev = new RunEvent(name, data);
            run.events.add(ev);
            List<SseEmitter> dead = null;
            for (SseEmitter em : run.subscribers) {
                if (!sendEvent(em, ev)) {
                    if (dead == null) dead = new ArrayList<>();
                    dead.add(em);
                }
            }
            if (dead != null) run.subscribers.removeAll(dead);
        }
    }

    private static boolean sendEvent(SseEmitter em, RunEvent ev) {
        try {
            em.send(SseEmitter.event().name(ev.name()).data(ev.data(), MediaType.APPLICATION_JSON));
            return true;
        } catch (Exception e) { log.debug("SSE 事件发送失败按订阅连接断开处理: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    /** 把 HTTP SSE 连接订阅到 run：先重放 from 之后的历史事件，再接收后续增量 */
    public void attach(Run run, int from, SseEmitter em) {
        boolean replayFailed = false;
        synchronized (run) {
            int start = Math.max(0, Math.min(from, run.events.size()));
            for (int i = start; i < run.events.size(); i++) {
                if (!sendEvent(em, run.events.get(i))) {
                    replayFailed = true;
                    break;
                }
            }
            if (!replayFailed) {
                if (run.finished) {
                    try {
                        em.complete();
                    } catch (Exception ignored) { /* SSE 结束收尾失败可忽略 */
                    }
                    return;
                }
                run.subscribers.add(em);
            }
        }
        if (replayFailed) {
            try {
                em.completeWithError(new java.io.IOException("client gone"));
            } catch (Exception ignored) { /* SSE 异常收尾失败可忽略 */
            }
            return;
        }
        em.onCompletion(() -> removeSubscriber(run, em));
        em.onTimeout(() -> {
            removeSubscriber(run, em);
            try {
                em.complete();
            } catch (Exception ignored) { /* SSE 完成回调失败可忽略 */
            }
        });
        em.onError(e -> removeSubscriber(run, em));
    }

    private void removeSubscriber(Run run, SseEmitter em) {
        synchronized (run) {
            run.subscribers.remove(em);
        }
    }

    private void finishRun(Run run, boolean persist) {
        synchronized (run) {
            if (run.finished) return;
            if (persist && !run.cancelled) {
                try {
                    persistMessages(run);
                } catch (Exception e) {
                    log.warn("AI 可恢复流式落库失败（忽略）: runId={}, err={}", run.id, e.getMessage());
                }
            }
            run.finished = true;
            run.finishedAt = System.currentTimeMillis();
            activeByKey.remove(mapKey(run.userId, run.pageKey), run);
            for (SseEmitter em : run.subscribers) {
                try {
                    em.complete();
                } catch (Exception ignored) { /* 广播结束时关闭订阅连接失败可忽略 */
                }
            }
            run.subscribers.clear();
        }
    }

    /** 服务端幂等落库：cmid 与前端正常结束时 archive 的 cmid 一致，重复写入由 clientMsgId 唯一键跳过 */
    private void persistMessages(Run run) {
        if (run.userCmid.isBlank() || run.assistantCmid.isBlank()) {
            return; // 旧客户端未带 cmid：交给前端 archive 保持兼容
        }
        if (run.assistantContent.isBlank() && run.assistantReasoning.isBlank()) {
            return; // 错误空壳/被取消：不落库（与前端 archiveMessages 口径一致）
        }
        com.vid2note.memory.AiConversation c = memoryService.ensureConversation(run.userId, run.pageKey, run.userContent);
        memoryService.appendMessage(run.userId, c.getId(), "user", run.userContent, null, null, null, run.userCmid);
        memoryService.appendMessage(run.userId, c.getId(), "assistant", run.assistantContent,
                run.assistantReasoning.isBlank() ? null : run.assistantReasoning, null, null, run.assistantCmid);
        // 2026-12-22：后台 run 落库后广播给其它设备自动同步
        sessionEvents.publish(run.userId, run.pageKey, "updated", null);
    }

    /** 当前页仍在进行的 run（刷新后用于恢复） */
    public ActiveRunVO activeInfo(long userId, String pageKey) {
        Run r = activeByKey.get(mapKey(userId, pageKey));
        if (r == null || r.finished) {
            return new ActiveRunVO(false, null, null, null, null);
        }
        return new ActiveRunVO(true, r.id, r.userContent, r.userCmid, r.assistantCmid);
    }

    public Run getRun(long userId, String runId) {
        if (runId == null || runId.isBlank()) return null;
        Run r = runsById.get(runId.trim());
        return r != null && r.userId == userId ? r : null;
    }

    public void cancelByPageKey(long userId, String pageKey) {
        Run r = activeByKey.get(mapKey(userId, pageKey));
        if (r != null) cancelRun(r);
    }

    private void cancelRun(Run run) {
        synchronized (run) {
            if (run.finished) return;
            run.cancelled = true;
        }
        activeByKey.remove(mapKey(run.userId, run.pageKey), run);
    }

    private void cleanupOldRuns() {
        long cutoff = System.currentTimeMillis() - FINISHED_KEEP_MS;
        runsById.entrySet().removeIf(e -> {
            Run r = e.getValue();
            return r.finished && r.finishedAt > 0 && r.finishedAt < cutoff;
        });
    }
}
