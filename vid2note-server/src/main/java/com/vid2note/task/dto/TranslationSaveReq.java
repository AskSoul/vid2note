package com.vid2note.task.dto;

/** 保存总结译文编辑（PUT /tasks/{id}/summary/translation）：lang 定位译文版本；md 非空，baseRevision 非空时做版本冲突校验 */
public record TranslationSaveReq(String md, String baseRevision, String lang) {
}