package com.vid2note.user.dto;

/** 用途 → 模型 id 分配：llm=大模型 chat=AI 助手对话(null=跟随大模型) asr=语音识别 */
public record ProviderRolesVO(Long llm, Long chat, Long asr) {
}
