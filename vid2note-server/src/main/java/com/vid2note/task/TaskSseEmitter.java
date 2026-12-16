package com.vid2note.task;

import com.vid2note.task.dto.TaskProgressEvent;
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
 * SSE 实时进度推送（F9.2）：任务状态/进度/详情 → 所有订阅该任务的连接。
 * 心跳 15s 防止代理断连；断线由前端轮询 GET /tasks/{id} 兜底。
 */
@Component
public class TaskSseEmitter {

    private static final Logger log = LoggerFactory.getLogger(TaskSseEmitter.class);

    private final Map<Long, List<SseEmitter>> emitters = new ConcurrentHashMap<>();
    /** 用户级聚合订阅（userId → 连接）：单条 SSE 连接接收该用户全部处理中任务的进度，
     *  避免批量创建时每任务一条 EventSource 超出浏览器同域并发连接限制（HTTP/1.1 同域 6 个） */
    private final Map<Long, List<SseEmitter>> userEmitters = new ConcurrentHashMap<>();

    public SseEmitter register(long taskId) {
        SseEmitter em = new SseEmitter(0L); // 不超时，依赖心跳与显式 complete
        List<SseEmitter> list = emitters.computeIfAbsent(taskId, k -> new CopyOnWriteArrayList<>());
        list.add(em);
        Runnable remove = () -> {
            list.remove(em);
            if (list.isEmpty()) {
                emitters.remove(taskId, list);
            }
        };
        em.onCompletion(remove);
        em.onTimeout(remove);
        em.onError(t -> remove.run());
        return em;
    }

    public void send(long taskId, Long ownerId, TaskProgressEvent event) {
        if (log.isDebugEnabled()) {
            log.debug("sse send: taskId={}, ownerId={}, perTask={}, userAgg={}", taskId, ownerId,
                    emitters.get(taskId) == null ? 0 : emitters.get(taskId).size(),
                    ownerId == null ? 0 : (userEmitters.get(ownerId) == null ? 0 : userEmitters.get(ownerId).size()));
        }
        List<SseEmitter> list = emitters.get(taskId);
        if (list != null) {
            for (SseEmitter em : list) {
                try {
                    em.send(SseEmitter.event().name("progress").data(event, MediaType.APPLICATION_JSON));
                    if (TaskStatus.DONE.equals(event.status()) || TaskStatus.FAILED.equals(event.status())) {
                        em.complete();
                    }
                } catch (IOException | IllegalStateException e) {
                    list.remove(em);
                }
            }
        }
        // 用户级聚合连接（批量创建场景：一条 SSE 承载该用户全部任务进度）
        List<SseEmitter> users = ownerId == null ? null : userEmitters.get(ownerId);
        if (users != null) {
            for (SseEmitter em : users) {
                try {
                    em.send(SseEmitter.event().name("progress").data(event, MediaType.APPLICATION_JSON));
                    if (TaskStatus.DONE.equals(event.status()) || TaskStatus.FAILED.equals(event.status())) {
                        em.complete();
                    }
                } catch (IOException | IllegalStateException e) {
                    users.remove(em);
                }
            }
        }
    }

    /** 用户级聚合订阅：一条连接接收该用户全部任务的进度事件 */
    public SseEmitter registerForUser(long userId) {
        SseEmitter em = new SseEmitter(0L);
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

    /** 心跳：全部连接发送注释行 */
    @Scheduled(fixedRate = 15_000)
    public void heartbeat() {
        emitters.values().stream().flatMap(List::stream).forEach(em -> {
            try {
                em.send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException ignored) {
                // 断开的连接由 onError/onCompletion 清理
            }
        });
        userEmitters.values().stream().flatMap(List::stream).forEach(em -> {
            try {
                em.send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException ignored) {
                // 断开的连接由 onError/onCompletion 清理
            }
        });
    }
}
