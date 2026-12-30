package com.vid2note.memory;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 助手对话真实 Token 用量端点（2026-12-18）：供 AI 助手「对话用量与上下文」弹层展示
 * 当前页面会话（pageKey）的服务商真实 usage 汇总与最近一次主模型请求；数据来自 ai_chat_usage。
 */
@RestController
@RequestMapping("/api/ai-chat")
public class AiChatUsageController {

    private final AiChatUsageService usageService;

    public AiChatUsageController(AiChatUsageService usageService) {
        this.usageService = usageService;
    }

    @GetMapping("/usage")
    public Result<AiChatUsageService.UsageVO> usage(@AuthenticationPrincipal LoginUser user,
                                                    @RequestParam(required = false) String pageKey) {
        return Result.ok(usageService.summary(user.id(), pageKey));
    }
}
