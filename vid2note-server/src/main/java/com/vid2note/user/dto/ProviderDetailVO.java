package com.vid2note.user.dto;

import java.util.List;

/** 供应商账号 + 其下模型列表（统一供应商设置页） */
public record ProviderDetailVO(
        long id,
        String kind,
        String name,
        String preset,
        String baseUrl,
        String apiKeyMasked,
        String extra,
        List<ProviderModelVO> models) {
}
