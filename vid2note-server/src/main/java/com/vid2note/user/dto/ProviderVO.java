package com.vid2note.user.dto;

/**
 * 供应商列表项：apiKey 只回尾 4 位掩码，extra（火山 AppID 等非密字段）原样返回。
 */
public record ProviderVO(
        long id,
        String kind,
        String name,
        String preset,
        String baseUrl,
        String model,
        String apiKeyMasked,
        String extra,
        boolean enabled) {
}
