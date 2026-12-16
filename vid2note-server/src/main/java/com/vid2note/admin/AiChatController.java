package com.vid2note.admin;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * AI 助手对话端点（2026-12-04 #52 从 AdminController 迁出）：
 * 原挂 /api/admin/ai-chat/*（整段 hasRole(ADMIN)），按用户拍板 AI 助手对「全部员工账号」可见，
 * 故迁到独立 staff 控制器 /api/ai-chat/*（SecurityConfig: hasAnyRole(USER, ADMIN)），语义干净。
 * 语义不变：卡片按 userId 取（ProviderService.active），配额沿用按 userId 隔离的 checkAdmin。
 */
@RestController
@RequestMapping("/api/ai-chat")
public class AiChatController {

    private final AiChatService aiChatService;

    private final java.util.concurrent.ExecutorService pool =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "ai-chat-stream");
                t.setDaemon(true);
                return t;
            });

    public AiChatController(AiChatService aiChatService) {
        this.aiChatService = aiChatService;
    }

    /**
     * 开关能力预置数据：前端据此置灰思考/联网/上传开关（防哑开关，报错兜底）。
     * ★2026-12-08 #6④：可选 providerId —— 面板内切换模型卡后要按新卡重新取能力
     * （不同卡的 thinking/联网/视觉支持面不同，不重取会留下哑开关）。
     */
    @GetMapping("/config")
    public Result<AiChatService.ChatConfig> config(@AuthenticationPrincipal LoginUser user,
                                                   @org.springframework.web.bind.annotation.RequestParam(required = false) Long providerId) {
        return Result.ok(aiChatService.config(user.id(), providerId));
    }

    /**
     * 流式对话：POST + SseEmitter（EventSource 不支持 POST，前端用 fetch+ReadableStream 解析）。
     * 事件：delta {type:content|reasoning, text} / done / error {code, message}。5 分钟超时（工具循环多轮调用）。
     */
    @PostMapping(value = "/stream", produces = org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@AuthenticationPrincipal LoginUser user,
                             @RequestBody AiChatService.ChatReq req) {
        SseEmitter em = new SseEmitter(300_000L);
        final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean(false);
        pool.submit(() -> {
            try {
                aiChatService.stream(user.id(), req == null ? new AiChatService.ChatReq(null, false, false, null, null) : req,
                        new AiChatService.Sink() {
                            @Override
                            public void delta(String type, String text) {
                                if (closed.get()) {
                                    throw new IllegalStateException("client gone");
                                }
                                try {
                                    em.send(SseEmitter.event()
                                            .name("delta")
                                            .data(java.util.Map.of("type", type, "text", text),
                                                    org.springframework.http.MediaType.APPLICATION_JSON));
                                } catch (java.io.IOException e) {
                                    closed.set(true);
                                    throw new IllegalStateException("client gone", e);
                                }
                            }

                            @Override
                            public void done() {
                                try {
                                    em.send(SseEmitter.event().name("done").data(java.util.Map.of("ok", true)));
                                } catch (java.io.IOException ignored) {
                                }
                                em.complete();
                            }

                            /** #65：哨兵记忆落库成功 → memo 事件（前端渲染「已记住」胶囊） */
                            @Override
                            public void memo(java.util.List<java.util.Map<String, Object>> items) {
                                try {
                                    em.send(SseEmitter.event()
                                            .name("memo").data(java.util.Map.of("items", items),
                                                    org.springframework.http.MediaType.APPLICATION_JSON));
                                } catch (java.io.IOException ignored) {
                                }
                            }

                            @Override
                            public void error(String code, String message) {
                                try {
                                    em.send(SseEmitter.event()
                                            .name("error").data(java.util.Map.of("code", code, "message", message),
                                                    org.springframework.http.MediaType.APPLICATION_JSON));
                                } catch (java.io.IOException ignored) {
                                }
                                em.complete();
                            }
                        });
            } catch (Exception e) {
                if (closed.get()) {
                    em.complete();
                } else {
                    try {
                        em.send(SseEmitter.event()
                                .name("error").data(java.util.Map.of("code", "LLM_ERROR",
                                        "message", String.valueOf(e.getMessage())),
                                        org.springframework.http.MediaType.APPLICATION_JSON));
                    } catch (java.io.IOException ignored) {
                    }
                    em.complete();
                }
            }
        });
        return em;
    }
}