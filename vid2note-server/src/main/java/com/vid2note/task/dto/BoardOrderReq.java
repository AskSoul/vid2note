package com.vid2note.task.dto;

import java.util.List;

/** 工作台卡片全量顺序（主页混排序列：分组卡 + 未分组笔记卡；组内排序则仅含该组笔记） */
public record BoardOrderReq(List<BoardOrderItem> items) {

    public record BoardOrderItem(String type, Long id) {
    }
}
