package com.vid2note.learn.dto;

/** AB 复读历史条目（tStart/tEnd 单位秒） */
public record AbVO(long id, long taskId, double tStart, double tEnd, String createdAt) {
}
