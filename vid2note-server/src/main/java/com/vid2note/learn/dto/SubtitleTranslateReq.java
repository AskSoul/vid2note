package com.vid2note.learn.dto;

/**
 * 字幕译文翻译请求：lang=目标字幕语言（zh/en）。
 */
public record SubtitleTranslateReq(long taskId, String lang) {
}
