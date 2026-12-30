package com.vid2note.task.dto;

/** 同步总结原文/译文（POST /tasks/{id}/summary/translation/sync）：side=source|translation 空=自动；lang 定位译文版本，空=唯一有效版本或第二语言 */
public record TranslationSyncReq(String side, String lang) {
}