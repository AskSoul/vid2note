package com.vid2note.user.dto;

/** 新增/更新供应商模型：kind=llm/asr；model 为空仅本地 ASR 等预设允许 */
public record ProviderModelReq(String kind, String model) {
}
