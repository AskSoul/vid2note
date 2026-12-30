package com.vid2note.user.dto;

/** 设置某个用途使用的模型：modelId 可为 null（chat=跟随大模型，asr=内置 FunASR） */
public record ProviderRoleReq(String role, Long modelId) {
}
