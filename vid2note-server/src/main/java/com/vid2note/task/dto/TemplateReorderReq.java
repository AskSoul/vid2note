package com.vid2note.task.dto;

import java.util.List;

/** 模板卡片拖拽排序（设置页）：ids 为全量显示顺序 */
public record TemplateReorderReq(List<Long> ids) {
}
