package com.vid2note.task.dto;

/** 自定义分类（含任务数） */
public record CategoryVO(Long id, String name, long taskCount) {
}
