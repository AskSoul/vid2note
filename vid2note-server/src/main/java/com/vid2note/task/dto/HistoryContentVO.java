package com.vid2note.task.dto;

import com.vid2note.asr.Cue;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 历史版本内容（GET /tasks/{id}/history/{hid}/content）：按 type 只填对应字段——
 * summary→text；cues→cues；map→mapTree；vocab→vocab。文件已随任务清理时报 404 语义的 BizException。
 */
public record HistoryContentVO(
        Long id,
        String type,
        LocalDateTime createdAt,
        String text,
        List<Cue> cues,
        Object mapTree,
        Object vocab) {
}
