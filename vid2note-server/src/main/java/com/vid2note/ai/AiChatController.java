package com.vid2note.ai;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.common.exception.BizException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * AI 助手对话端点。
 * 2026-12-22：流式改为「后台 run + 可重连订阅」——刷新页面/断线不打断 AI 回复；
 * POST /stream 启动后台生成并订阅；GET /stream/active 查询当前页活跃生成；
 * GET /stream/run/{runId} 重放并继续接收；POST /cancel 手动停止/引导中断时取消后台 run。
 */
@RestController
@RequestMapping("/api/ai-chat")
public class AiChatController {

    private final AiChatService aiChatService;
    private final AiChatRunService runService;

    public AiChatController(AiChatService aiChatService, AiChatRunService runService) {
        this.aiChatService = aiChatService;
        this.runService = runService;
    }

    @GetMapping("/config")
    public Result<AiChatService.ChatConfig> config(@AuthenticationPrincipal LoginUser user,
                                                   @RequestParam(required = false) Long providerId) {
        return Result.ok(aiChatService.config(user.id(), providerId));
    }

    public record ConfirmReq(String id, Boolean approved) {
    }

    @PostMapping("/confirm")
    public Result<java.util.Map<String, Object>> confirm(@AuthenticationPrincipal LoginUser user,
                                                         @RequestBody ConfirmReq req) {
        return Result.ok(aiChatService.resolveConfirm(user.id(),
                req == null ? null : req.id(), req != null && Boolean.TRUE.equals(req.approved())));
    }

    public record CancelReq(String pageKey) {
    }

    /** 手动停止 / 引导中断：取消当前页后台生成 run（不发错误事件、不中断其它页） */
    @PostMapping("/cancel")
    public Result<java.util.Map<String, Object>> cancel(@AuthenticationPrincipal LoginUser user,
                                                        @RequestBody CancelReq req) {
        runService.cancelByPageKey(user.id(), req == null ? null : req.pageKey());
        return Result.ok(java.util.Map.of("ok", true));
    }

    /** 当前页是否有进行中的 AI 回复（刷新页面后据此恢复） */
    @GetMapping("/stream/active")
    public Result<AiChatRunService.ActiveRunVO> active(@AuthenticationPrincipal LoginUser user,
                                                       @RequestParam String pageKey) {
        return Result.ok(runService.activeInfo(user.id(), pageKey));
    }

    /**
     * 启动对话：后台 run 独立运行，HTTP SSE 只是订阅者（断开不影响生成）。
     * 事件：delta {type:content|reasoning|tool, text} / tool / confirm / action / memo / data-changed / done / error。
     */
    @PostMapping(value = "/stream", produces = org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@AuthenticationPrincipal LoginUser user,
                             @RequestBody(required = false) AiChatService.ChatReq req) {
        AiChatService.ChatReq safeReq = req == null
                ? new AiChatService.ChatReq(null, false, false, null, null, null)
                : req;
        AiChatRunService.Run run = runService.start(user.id(), safeReq);
        SseEmitter em = new SseEmitter(300_000L);
        runService.attach(run, 0, em);
        return em;
    }

    /** 重连某次生成：先重放 from 之后的事件，再继续接收实时增量（刷新页面恢复用） */
    @GetMapping(value = "/stream/run/{runId}", produces = org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter attachRun(@AuthenticationPrincipal LoginUser user,
                                @PathVariable String runId,
                                @RequestParam(defaultValue = "0") int from) {
        AiChatRunService.Run run = runService.getRun(user.id(), runId);
        if (run == null) {
            throw new BizException("对话任务不存在或已过期");
        }
        SseEmitter em = new SseEmitter(300_000L);
        runService.attach(run, Math.max(0, from), em);
        return em;
    }
}
