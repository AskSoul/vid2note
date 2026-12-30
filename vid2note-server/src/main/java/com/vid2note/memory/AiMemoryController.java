package com.vid2note.memory;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * AI 助手记忆与会话存档端点（#65，2026-12-04）：资源级 userId 隔离（只读写本人数据）。
 * /api/ai-chat/** 已在 SecurityConfig 放开到 USER/ADMIN。
 * 2026-12-22：同一任务多条会话——pageKey 现为线程键（任务键 或 任务键#t-xxx），并新增 /events SSE 推送会话变更。
 */
@RestController
@RequestMapping("/api/ai-chat")
public class AiMemoryController {

    private final AiMemoryService memoryService;
    private final AiChatUsageService usageService;
    private final AiChatSessionSseEmitter sessionEvents;

    public AiMemoryController(AiMemoryService memoryService, AiChatUsageService usageService,
                              AiChatSessionSseEmitter sessionEvents) {
        this.memoryService = memoryService;
        this.usageService = usageService;
        this.sessionEvents = sessionEvents;
    }

    // ===== 会话变更实时推送（2026-12-22：跨设备自动同步） =====

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@AuthenticationPrincipal LoginUser user) {
        return sessionEvents.register(user.id());
    }

    // ===== L2 记忆 =====

    @GetMapping("/memories")
    public Result<List<AiMemoryService.MemoryVO>> list(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(memoryService.list(user.id()).stream().map(AiMemoryService::toVO).toList());
    }

    @PostMapping("/memories")
    public Result<AiMemoryService.MemoryVO> create(@AuthenticationPrincipal LoginUser user,
                                                   @RequestBody AiMemoryService.MemoryReq req) {
        return Result.ok(AiMemoryService.toVO(memoryService.put(user.id(), req.scope(), req.title(),
                req.content(), req.tags(), req.source())));
    }

    @PutMapping("/memories/{id}")
    public Result<AiMemoryService.MemoryVO> update(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                                   @RequestBody AiMemoryService.MemoryReq req) {
        return Result.ok(AiMemoryService.toVO(memoryService.update(user.id(), id, req.scope(), req.title(),
                req.content(), req.tags())));
    }

    @DeleteMapping("/memories/{id}")
    public Result<String> delete(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        memoryService.delete(user.id(), id);
        return Result.ok("ok");
    }

    @DeleteMapping("/memories")
    public Result<Integer> deleteAll(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(memoryService.deleteAll(user.id()));
    }

    // ===== L1 会话存档 =====

    @GetMapping("/sessions")
    public Result<List<AiMemoryService.ConversationVO>> sessions(@AuthenticationPrincipal LoginUser user) {
        // 2026-12-18：note:<taskId> 会话附带 sourceTitle（视频标题），前端历史列表/只读提示条优先显示
        return Result.ok(memoryService.conversationVOs(user.id()));
    }

    /**
     * 读某页存档（#83 2026-12-11）：返回对象而非裸数组——带 clearedSeq 清空墓碑，
     * 前端跨设备合并时据此丢弃「清空前」的本地旧消息（防一端清空、另一端刷新复活）。
     */
    public record MessagesVO(List<AiMemoryService.MessageVO> messages, Long clearedSeq) {
    }

    @GetMapping("/sessions/messages")
    public Result<MessagesVO> messages(@AuthenticationPrincipal LoginUser user,
                                       @RequestParam String pageKey,
                                       @RequestParam(defaultValue = "200") int limit) {
        AiMemoryService.SessionMessages sm = memoryService.sessionMessages(user.id(), pageKey, limit);
        return Result.ok(new MessagesVO(
                sm.messages().stream().map(memoryService::toMessageVO).toList(), sm.clearedSeq()));
    }

    /** 追加一轮消息到服务端存档（#65 P1）：pageKey 不存在则建会话；失败不影响前端对话。
     *  #83（2026-12-11）：clientMsgId 幂等键（可选），重试/补传不会写重。 */
    public record ArchiveMsg(String role, String content, String reasoning,
                             java.util.List<String> imageUrls, java.util.List<String> attachNames,
                             String clientMsgId) {
    }

    public record ArchiveReq(String pageKey, java.util.List<ArchiveMsg> messages, String clientId) {
    }

    @PostMapping("/sessions/archive")
    public Result<String> archive(@AuthenticationPrincipal LoginUser user, @RequestBody ArchiveReq req) {
        if (req == null || req.pageKey() == null || req.pageKey().isBlank()
                || req.messages() == null || req.messages().isEmpty()) {
            return Result.ok("skip");
        }
        String firstUser = null;
        for (ArchiveMsg m : req.messages()) {
            if ("user".equalsIgnoreCase(String.valueOf(m.role()))) {
                firstUser = m.content();
                break;
            }
        }
        AiConversation c = memoryService.ensureConversation(user.id(), req.pageKey(), firstUser);
        for (ArchiveMsg m : req.messages()) {
            memoryService.appendMessage(user.id(), c.getId(),
                    "assistant".equalsIgnoreCase(String.valueOf(m.role())) ? "assistant" : "user",
                    m.content(), m.reasoning(), m.imageUrls(), m.attachNames(), m.clientMsgId());
        }
        // 2026-12-22：广播给其它设备（同端按 clientId 忽略自回环）
        sessionEvents.publish(user.id(), req.pageKey(), "updated", req.clientId());
        return Result.ok("ok");
    }

    @DeleteMapping("/sessions")
    public Result<String> deleteSession(@AuthenticationPrincipal LoginUser user, @RequestParam String pageKey,
                                        @RequestParam(defaultValue = "false") boolean resetUsage) {
        memoryService.deleteConversation(user.id(), pageKey);
        // 2026-12-18：清空/新建会话时重置该页对话用量（单条消息删除重建时 resetUsage=false 不动用量）
        if (resetUsage) {
            usageService.clear(user.id(), pageKey);
        }
        sessionEvents.publish(user.id(), pageKey, "cleared", null);
        return Result.ok("ok");
    }
}