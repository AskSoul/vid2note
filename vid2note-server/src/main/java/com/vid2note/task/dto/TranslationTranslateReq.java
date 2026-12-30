package com.vid2note.task.dto;

/** 翻译目标语言（POST /tasks/{id}/summary/translate 与 /tasks/{id}/map/translate）：lang=第一/第二语言码，空=旧调用兼容（第二语言） */
public record TranslationTranslateReq(String lang) {
}