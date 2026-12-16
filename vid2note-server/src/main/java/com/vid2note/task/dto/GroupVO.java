package com.vid2note.task.dto;

/** 笔记分组（含组内笔记数与工作台混排顺序） */
public record GroupVO(Long id, String name, long noteCount, Integer boardOrder, Long parentId) {
}
