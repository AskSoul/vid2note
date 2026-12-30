package com.vid2note.user.dto;

import java.util.List;

/** 统一供应商设置：全部供应商（含多模型）+ 三个用途当前选择的模型 */
public record ProviderSettingsVO(List<ProviderDetailVO> providers, ProviderRolesVO roles) {
}
