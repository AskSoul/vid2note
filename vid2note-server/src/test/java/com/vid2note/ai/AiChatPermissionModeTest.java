package com.vid2note.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #93 补充（2026-12-20）：AI 操作确认方式默认值（变更前确认）与三档确认语义 */
class AiChatPermissionModeTest {

    @Test
    void defaultAndUnknownFallBackToConfirm() {
        assertEquals("confirm", AiChatService.normPermissionMode(null));
        assertEquals("confirm", AiChatService.normPermissionMode(""));
        assertEquals("confirm", AiChatService.normPermissionMode("  "));
        assertEquals("confirm", AiChatService.normPermissionMode("unknown"));
        assertEquals("confirm", AiChatService.normPermissionMode("CONFIRM"));
    }

    @Test
    void explicitModesNormalized() {
        assertEquals("auto", AiChatService.normPermissionMode("auto"));
        assertEquals("auto", AiChatService.normPermissionMode(" auto "));
        assertEquals("full", AiChatService.normPermissionMode("full"));
        assertEquals("confirm", AiChatService.normPermissionMode(" confirm "));
    }

    @Test
    void confirmPolicyByModeAndRisk() {
        // 变更前确认：无论风险高低都要确认
        assertTrue(AiChatService.needsConfirm("confirm", false));
        assertTrue(AiChatService.needsConfirm("confirm", true));
        // 自主模式（默认）：低风险直接执行，高风险先确认
        assertFalse(AiChatService.needsConfirm("auto", false));
        assertTrue(AiChatService.needsConfirm("auto", true));
        // 完全访问：写操作直接执行
        assertFalse(AiChatService.needsConfirm("full", false));
        assertFalse(AiChatService.needsConfirm("full", true));
    }
}
