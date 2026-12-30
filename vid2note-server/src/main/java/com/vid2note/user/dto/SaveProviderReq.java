package com.vid2note.user.dto;

import java.util.List;

/**
 * 新建/更新供应商：kind 仅新建时有效（更新路径以记录为准）；
 * apiKey 传空 = 保持已存 Key 不变；extra（火山 AppID）传空串 = 清除；
 * platform=true（员工专属）= 平台卡（user_id=0，买家无自配卡时回退使用）；
 * models（2026-12-21 参考 Mika）：一个供应商可带多个模型；旧客户端只传 kind+model 时兼容为单模型。
 */
public record SaveProviderReq(
        String kind,
        String name,
        String preset,
        String baseUrl,
        String model,
        String apiKey,
        String extra,
        Boolean platform,
        List<ProviderModelReq> models) {
}
