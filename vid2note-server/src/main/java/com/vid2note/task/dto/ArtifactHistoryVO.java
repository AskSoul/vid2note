package com.vid2note.task.dto;

import java.time.LocalDateTime;

/** 任务产物历史版本条目（GET /tasks/{id}/history）：id 供内容查询，size 为快照字节数 */
public record ArtifactHistoryVO(
        Long id,
        String type,
        LocalDateTime createdAt,
        Long size) {
}
