package com.vid2note.task.dto;

import java.util.List;

/** 时间排序下组卡重排意图：把该层组卡按 orderedGroupIds 的新顺序合并进混排序列的组卡槽位（槽位保留，笔记卡不动） */
public record BoardGroupOrderReq(Long layerGroupId, List<Long> groupIds) {
}
