package com.vid2note.task.dto;

/** categoryId=null 表示移出分类（未分类） */
public record SetCategoryReq(Long categoryId) {
}
