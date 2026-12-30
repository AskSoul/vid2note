package com.vid2note.user;

import java.util.Locale;

/**
 * ASR 引擎类型解析（2026-12-26 从 ProviderService 抽出，避免超 800 行文件继续增长）：
 * volcano / bailian / cloud。
 * 阿里云百炼兼容域名（*.aliyuncs.com / dashscope）下挂 qwen-audio / qwen*asr 模型时，
 * 即使供应商 preset 是 custom（如百炼 token-plan 卡）也必须走百炼原生 multimodal-generation；
 * 走 OpenAI 兼容 /audio/transcriptions 会被网关把 multipart 当 JSON 解析报 400，
 * 大文件上传还会被重置连接（Error writing request body to server）。
 */
final class AsrEngineResolver {

    private AsrEngineResolver() {
    }

    static String engineOf(UserProvider p) {
        return engineOf(p, p == null ? null : p.getModel());
    }

    /** model 显式传入：模型测试传入 model 行的模型名（供应商默认 model 字段可能是别的大模型） */
    static String engineOf(UserProvider p, String modelName) {
        if (p == null) return "cloud";
        String preset = p.getPreset() == null ? "" : p.getPreset().trim().toLowerCase(Locale.ROOT);
        // 火山方舟与火山豆包语音已合并：两份 preset（新卡 volcano / 存量卡 ark）的语音模型均走豆包 SAUC 协议
        if (ProviderService.PRESET_VOLCANO.equals(preset) || ProviderService.PRESET_ARK.equals(preset)) return "volcano";
        if (ProviderService.PRESET_BAILIAN.equals(preset) || ProviderService.PRESET_QWEN.equals(preset)) return "bailian";
        String model = modelName == null ? "" : modelName.trim().toLowerCase(Locale.ROOT);
        String base = p.getBaseUrl() == null ? "" : p.getBaseUrl().trim().toLowerCase(Locale.ROOT);
        boolean aliyunHost = base.contains("aliyuncs.com") || base.contains("dashscope");
        boolean qwenAsrModel = model.startsWith("qwen") && (model.contains("audio") || model.contains("asr"));
        if (aliyunHost && qwenAsrModel) return "bailian";
        return "cloud";
    }
}
