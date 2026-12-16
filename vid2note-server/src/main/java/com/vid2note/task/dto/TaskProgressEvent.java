package com.vid2note.task.dto;

/**
 * SSE 推送的任务进度事件
 */
public record TaskProgressEvent(
        Long taskId,
        String status,
        Integer progress,
        String stepDetail,
        String errorCode,
        String errorMsg) {
}
