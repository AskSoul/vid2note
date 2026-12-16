package com.vid2note.learn.dto;

/** 保存 AB 复读历史：应用区间时由前端调用 */
public record SaveAbReq(long taskId, double start, double end) {
}
