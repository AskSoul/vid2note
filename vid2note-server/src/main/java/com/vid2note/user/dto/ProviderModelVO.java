package com.vid2note.user.dto;

/**
 * 供应商下的一个模型。
 * visionSupported=语言模型是否支持看图；webSearchSupported=是否支持联网搜索；
 * healthOk=最近检测是否可用（null=未检测）；healthMsg=失败原因；healthCheckedAt/healthRetryAt=epoch millis。
 */
public record ProviderModelVO(long id, long providerId, String kind, String model,
                              boolean visionSupported, boolean webSearchSupported,
                              Boolean healthOk, String healthMsg, Long healthCheckedAt, Long healthRetryAt) {
}
