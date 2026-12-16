package com.vid2note.task.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 创建分组（可同时把若干笔记移入，用于拖拽合并建组） */
public record CreateGroupReq(
        @NotBlank @Size(max = 32) String name,
        List<Long> taskIds,
        Long parentGroupId) {
}
