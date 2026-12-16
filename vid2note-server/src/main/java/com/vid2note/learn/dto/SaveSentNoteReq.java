package com.vid2note.learn.dto;

/** 句子笔记保存请求：content 为空串时删除该句笔记 */
public record SaveSentNoteReq(long taskId, int sentIdx, String content) {
}
