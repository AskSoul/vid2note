package com.vid2note.user.dto;

import java.util.List;

/** 供应商卡片拖拽排序（设置页）：ids 为该 kind 的全量显示顺序 */
public record ProviderReorderReq(String kind, List<Long> ids) {
}
