package com.vid2note.user.dto;

import java.util.List;

/**
 * 从服务商 /models 接口读取到的模型列表（2026-12-21 按类型区分）：
 * llmModels=大模型 / asrModels=语音识别 / otherModels=其他（向量、重排、TTS、绘图等，不参与对话/转写）。
 * models 保留完整原始列表；获取失败时 ok=false + message。
 */
public record RemoteModelsVO(
        boolean ok,
        List<String> models,
        List<String> llmModels,
        List<String> asrModels,
        List<String> otherModels,
        String message) {
}
