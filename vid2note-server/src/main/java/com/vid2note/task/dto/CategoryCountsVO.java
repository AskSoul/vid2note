package com.vid2note.task.dto;

import java.util.Map;

/** 分类下拉计数（2026-12-04 #48）：按当前视图条件（状态/归档，忽略 categoryId 自身与平台逐条过滤）聚合。
 *  counts = categoryId -> 任务数；none = 未分类任务数。前端选项直接用返回值，避免选中分类后其余分类归零。 */
public record CategoryCountsVO(Map<Long, Long> counts, long none, long total) {
}