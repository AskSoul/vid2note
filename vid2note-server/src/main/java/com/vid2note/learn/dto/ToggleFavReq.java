package com.vid2note.learn.dto;

/** 句子收藏切换请求：sentIdx=句子首条 cue 下标 */
public record ToggleFavReq(long taskId, int sentIdx) {
}
