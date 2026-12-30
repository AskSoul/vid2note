package com.vid2note.user;

import com.vid2note.common.exception.BizException;

import java.util.List;
import java.util.Locale;

/**
 * 火山方舟 / 火山豆包语音合并后的预设归一与配置校验（2026-12-27）：
 * 合并卡沿用历史 preset key=volcano（语言模型 + 语音模型）；存量 preset=ark 卡对外归一为 volcano，
 * 引擎解析同时兼容 ark（见 AsrEngineResolver）。语音模型需 API Key，且 Coding Plan 不含语音官方能力。
 */
final class VolcanoProviderSupport {

    private VolcanoProviderSupport() {
    }

    static String publicPreset(String preset) {
        return ProviderService.PRESET_ARK.equalsIgnoreCase(preset) ? ProviderService.PRESET_VOLCANO : preset;
    }

    static void validateAsr(UserProvider p, List<UserProviderModel> models) {
        if (p == null || models == null || models.stream().noneMatch(m -> ProviderService.KIND_ASR.equals(m.getKind()))) {
            return;
        }
        String preset = p.getPreset() == null ? "" : p.getPreset().trim().toLowerCase(Locale.ROOT);
        if (!ProviderService.PRESET_VOLCANO.equals(preset) && !ProviderService.PRESET_ARK.equals(preset)) return;
        if (p.getApiKeyEnc() == null) throw new BizException("请填写火山方舟的 API Key");
        String base = p.getBaseUrl() == null ? "" : p.getBaseUrl().toLowerCase(Locale.ROOT);
        if (base.contains("/api/coding")) {
            throw new BizException("Coding Plan 套餐不支持语音模型，请使用 Agent Plan 专属 API Key 或豆包语音控制台 API Key");
        }
    }
}
