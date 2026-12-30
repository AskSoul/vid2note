package com.vid2note.memory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * AI 会话变更实时推送（2026-12-22：同一任务多条会话 + 跨设备自动同步）。
 * <p>
 * 用户级 SSE 连接：archive / 清空会话 / 后台 run 落库后广播 {@code session-changed} 事件，
 * 其它设备的 AI 面板收到后自动拉取最新会话（无需手动刷新按钮）。心跳 15s 防代理断连；
 * 断线由前端 EventSource 自动重连 + 打开面板/切回窗口/联网时兜底同步。
 */
@Component
public class AiChatSessionSseEmitter {

    private static final Logger log = LoggerFactory.getLogger(AiChatSessionSseEmitter.class);

    private final Map<Long, List<SseEmitter>> userEmitters = new ConcurrentHashMap<>();

    /** 事件载荷：pageKey=线程键（任务键 或 任务键#t-xxx）；action=updated|cleared；clientId=来源端（同端可忽略） */
    public record SessionEvent(String pageKey, String action, String updatedAt, String clientId) {
    }

    /** 订阅当前用户的会话变更事件（GET /api/ai-chat/events） */
    public SseEmitter register(long userId) {
        SseEmitter em = new SseEmitter(0L); // 不超时，依赖心跳与显式 complete
        List<SseEmitter> list = userEmitters.computeIfAbsent(userId, k -> new CopyOnWriteArrayList<>());
        list.add(em);
        Runnable remove = () -> {
            list.remove(em);
            if (list.isEmpty()) {
                userEmitters.remove(userId, list);
            }
        };
        em.onCompletion(remove);
        em.onTimeout(remove);
        em.onError(t -> remove.run());
        return em;
    }

    /** 广播某会话变更；失败连接直接移除，不影响业务请求 */
    public void publish(long userId, String pageKey, String action, String clientId) {
        List<SseEmitter> list = userEmitters.get(userId);
        if (list == null || list.isEmpty()) {
            return;
        }
        String key = AiMemoryService.canonicalPageKey(pageKey);
        SessionEvent ev = new SessionEvent(key, action == null ? "updated" : action,
                java.time.LocalDateTime.now().toString(),
                clientId == null || clientId.isBlank() ? null : clientId.trim());
        for (SseEmitter em : list) {
            try {
                em.send(SseEmitter.event().name("session-changed").data(ev, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                list.remove(em);
            }
        }
    }

    /** 心跳：全部连接发送注释行 */
    @Scheduled(fixedRate = 15_000)
    public void heartbeat() {
        userEmitters.values().stream().flatMap(List::stream).forEach(em -> {
            try {
                em.send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException ignored) {
                // 断开的连接由 onError/onCompletion 清理
            }
        });
    }
}
