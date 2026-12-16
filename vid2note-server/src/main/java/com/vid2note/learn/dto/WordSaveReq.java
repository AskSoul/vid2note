package com.vid2note.learn.dto;

/** 生词收藏请求：definition=查词当时的释义快照（可空），taskId=来源视频（可空） */
public record WordSaveReq(String word, String lemma, String uk, String us, String definition, Long taskId, String source) {
}
