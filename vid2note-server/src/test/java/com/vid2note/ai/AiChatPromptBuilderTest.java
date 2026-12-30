package com.vid2note.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.ai.AiChatService.ChatContext;
import com.vid2note.ai.AiChatService.ChatReq;
import com.vid2note.ai.AiChatService.ChatTurn;
import com.vid2note.llm.LlmClient;
import com.vid2note.memory.AiMemory;
import com.vid2note.memory.AiMemoryService;
import com.vid2note.user.AiProfile;
import com.vid2note.user.User;
import com.vid2note.user.UserMapper;
import com.vid2note.user.UserSetting;
import com.vid2note.user.UserSettingMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/** AiChatPromptBuilder 单测（2026-12-25 M3.3 补齐）：系统提示/人设/记忆/权限/上下文/历史清洗/截断合并/UI 资料 */
class AiChatPromptBuilderTest {

    private static final long UID = 1L;

    private UserMapper userMapper;
    private UserSettingMapper settingMapper;
    private AiMemoryService memoryService;
    private AiChatPromptBuilder builder;

    @BeforeEach
    void setUp() {
        userMapper = Mockito.mock(UserMapper.class);
        settingMapper = Mockito.mock(UserSettingMapper.class);
        memoryService = Mockito.mock(AiMemoryService.class);
        builder = new AiChatPromptBuilder(userMapper, settingMapper, memoryService, new ObjectMapper());

        User u = new User();
        u.setId(UID);
        u.setNickname("小艾");
        when(userMapper.selectById(UID)).thenReturn(u);
        UserSetting st = new UserSetting();
        st.setUserId(UID);
        when(settingMapper.selectById(UID)).thenReturn(st);
        when(memoryService.buildMemoryPrompt(anyLong(), any(), any(), anyString())).thenReturn(null);
        when(memoryService.latestAddressMemory(anyLong())).thenReturn(null);
    }

    private static ChatReq req(List<ChatTurn> turns, ChatContext ctx, String perm) {
        return new ChatReq(turns, null, null, ctx, null, null, perm, null, null, null);
    }

    private static ChatReq req(List<ChatTurn> turns) {
        return req(turns, null, null);
    }

    private static String allSystem(List<LlmClient.ChatMessage> msgs) {
        StringBuilder sb = new StringBuilder();
        for (LlmClient.ChatMessage m : msgs) {
            if ("system".equals(m.role()) && m.content() instanceof String s) sb.append('\n').append(s);
        }
        return sb.toString();
    }

    private static List<LlmClient.ChatMessage> dialog(List<LlmClient.ChatMessage> msgs) {
        List<LlmClient.ChatMessage> out = new ArrayList<>();
        for (LlmClient.ChatMessage m : msgs) {
            if (!"system".equals(m.role())) out.add(m);
        }
        return out;
    }

    @Test
    void rejectsMissingOrNonUserLastTurn() {
        assertNull(builder.buildMessages(UID, req(List.of()), false));
        assertNull(builder.buildMessages(UID, req(List.of(new ChatTurn("assistant", "hi"))), false));
        assertNull(builder.buildMessages(UID, req(java.util.Arrays.asList(new ChatTurn("user", "q"), null)), false));
    }

    @Test
    void injectsSystemBaseNicknameAndDefaultPermission() {
        List<LlmClient.ChatMessage> msgs = builder.buildMessages(UID,
                req(List.of(new ChatTurn("user", "你好"))), false);
        assertNotNull(msgs);
        assertEquals("system", msgs.get(0).role());
        String sys = allSystem(msgs);
        assertTrue(sys.contains("vid2note 平台的 AI 助手"));
        assertTrue(sys.contains("https://github.com/AskSoul/vid2note"));
        assertTrue(sys.contains("【用户称呼】") && sys.contains("「小艾」"));
        assertTrue(sys.contains("【操作权限模式】变更前确认"));
        assertTrue(sys.contains("【当前上下文】当前不在视频页"));
        List<LlmClient.ChatMessage> dialog = dialog(msgs);
        assertEquals(1, dialog.size());
        assertEquals("user", dialog.get(0).role());
        assertEquals("你好", dialog.get(0).content());
    }

    @Test
    void injectsPersonaMemoryAddressPriorityAndPermissionModes() {
        UserSetting st = new UserSetting();
        st.setUserId(UID);
        st.setAiPersona("  你是严谨的老师  ");
        when(settingMapper.selectById(UID)).thenReturn(st);
        when(memoryService.buildMemoryPrompt(UID, 88L, "note", "讲讲")).thenReturn("【长期记忆】用户偏好简洁");
        AiMemory addr = new AiMemory();
        addr.setId(3L);
        addr.setTitle("称呼");
        addr.setContent("王老师");
        addr.setUpdatedAt(LocalDateTime.of(2026, 12, 25, 9, 0));
        when(memoryService.latestAddressMemory(UID)).thenReturn(addr);

        ChatContext ctx = new ChatContext("note", Map.of("taskId", 88, "title", "测试视频"));
        List<LlmClient.ChatMessage> msgs = builder.buildMessages(UID,
                req(List.of(new ChatTurn("user", "讲讲")), ctx, "auto"), false);
        String sys = allSystem(msgs);
        assertTrue(sys.contains("【人设】按以下风格与角色回答：\n你是严谨的老师"));
        assertTrue(sys.contains("以上人设只影响语气与风格"));
        assertTrue(sys.contains("【长期记忆】用户偏好简洁"));
        assertTrue(sys.contains("【称呼优先级】") && sys.contains("王老师"));
        assertTrue(sys.contains("自主模式"));
        assertTrue(sys.contains("本视频任务 id=88"));
        assertTrue(sys.contains("当前页面=播放器笔记页"));
        assertTrue(sys.contains("测试视频"));

        List<LlmClient.ChatMessage> full = builder.buildMessages(UID,
                req(List.of(new ChatTurn("user", "讲讲")), ctx, "full"), true);
        assertTrue(allSystem(full).contains("完全访问"));
    }

    @Test
    void contextWhitelistAndNullDataIgnored() {
        List<LlmClient.ChatMessage> other = builder.buildMessages(UID,
                req(List.of(new ChatTurn("user", "q")), new ChatContext("settings", Map.of("x", 1)), null), false);
        assertFalse(allSystem(other).contains("请仅基于这些数据回答"));

        List<LlmClient.ChatMessage> emptyData = builder.buildMessages(UID,
                req(List.of(new ChatTurn("user", "q")), new ChatContext("note", null), null), false);
        assertFalse(allSystem(emptyData).contains("请仅基于这些数据回答"));

        List<LlmClient.ChatMessage> analytics = builder.buildMessages(UID,
                req(List.of(new ChatTurn("user", "q")), new ChatContext("analytics", Map.of("total", 3)), null), false);
        assertTrue(allSystem(analytics).contains("管理后台数据分析页"));
        List<LlmClient.ChatMessage> wb = builder.buildMessages(UID,
                req(List.of(new ChatTurn("user", "q")), new ChatContext("workbench", Map.of("items", List.of())), null), false);
        assertTrue(allSystem(wb).contains("当前页面=工作台"));
    }

    @Test
    void historyDropsLeadingAssistantAndMergesConsecutiveSameRole() {
        List<ChatTurn> turns = List.of(
                new ChatTurn("assistant", "should-drop"),
                new ChatTurn("user", "u1"),
                new ChatTurn("user", "u2"),
                new ChatTurn("assistant", "a2"),
                new ChatTurn("user", "last"));
        List<LlmClient.ChatMessage> msgs = builder.buildMessages(UID, req(turns), false);
        List<LlmClient.ChatMessage> dialog = dialog(msgs);
        assertEquals(3, dialog.size());
        assertEquals("user", dialog.get(0).role());
        assertEquals("u1\n\nu2", dialog.get(0).content());
        assertEquals("assistant", dialog.get(1).role());
        assertEquals("a2", dialog.get(1).content());
        assertEquals("last", dialog.get(2).content());
    }

    @Test
    void multimodalPartsPreservedAndMergedWithTextTurns() {
        List<Object> parts = List.of(
                Map.of("type", "text", "text", "看这张图"),
                Map.of("type", "image_url", "image_url", Map.of("url", "data:image/jpeg;base64,abc")));
        List<ChatTurn> turns = List.of(
                new ChatTurn("user", parts),
                new ChatTurn("user", "补充"),
                new ChatTurn("assistant", "好的"),
                new ChatTurn("user", "最后"));
        List<LlmClient.ChatMessage> dialog = dialog(builder.buildMessages(UID, req(turns), false));
        assertEquals(3, dialog.size());
        assertEquals("user", dialog.get(0).role());
        assertTrue(dialog.get(0).content() instanceof List<?>);
        List<?> merged = (List<?>) dialog.get(0).content();
        assertEquals(3, merged.size());
        assertEquals("补充", ((Map<?, ?>) merged.get(2)).get("text"));
        assertEquals("assistant", dialog.get(1).role());
        assertEquals("最后", dialog.get(2).content());
    }

    @Test
    void historyTruncatesTurnsAndLongMessages() {
        List<ChatTurn> turns = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            turns.add(new ChatTurn(i % 2 == 0 ? "user" : "assistant", "m" + i));
        }
        List<LlmClient.ChatMessage> dialog = dialog(builder.buildMessages(UID, req(turns), false));
        assertTrue(dialog.size() <= 20);
        assertEquals("user", dialog.get(0).role());
        assertEquals("m24", dialog.get(dialog.size() - 1).content());

        List<LlmClient.ChatMessage> longMsg = dialog(builder.buildMessages(UID,
                req(List.of(new ChatTurn("user", "x".repeat(40_000)))), false));
        assertEquals(1, longMsg.size());
        assertEquals(32_000, ((String) longMsg.get(0).content()).length());
    }

    @Test
    void uiProfileReadsSettingsAndFallsBackSafely() {
        UserSetting st = new UserSetting();
        st.setUserId(UID);
        st.setAiName("  我的助手  ");
        st.setAiSuggestions("[\"问题一\",\" 问题二 \"]");
        st.setLlmNoThinking(1);
        when(settingMapper.selectById(UID)).thenReturn(st);
        AiChatPromptBuilder.ChatUiProfile profile = builder.uiProfileOf(UID);
        assertEquals("我的助手", profile.aiName());
        assertEquals(List.of("问题一", "问题二"), profile.aiSuggestions());
        assertTrue(profile.noThinking());
        assertTrue(builder.noThinkingOf(UID));

        when(settingMapper.selectById(UID)).thenReturn(null);
        AiChatPromptBuilder.ChatUiProfile dflt = builder.uiProfileOf(UID);
        assertEquals(AiProfile.DEFAULT_NAME, dflt.aiName());
        assertEquals(List.of(AiProfile.DEFAULT_SUGGESTION), dflt.aiSuggestions());
        assertFalse(dflt.noThinking());

        when(settingMapper.selectById(UID)).thenThrow(new RuntimeException("db down"));
        AiChatPromptBuilder.ChatUiProfile failed = builder.uiProfileOf(UID);
        assertEquals(AiProfile.DEFAULT_NAME, failed.aiName());
        assertFalse(failed.noThinking());
    }
}
