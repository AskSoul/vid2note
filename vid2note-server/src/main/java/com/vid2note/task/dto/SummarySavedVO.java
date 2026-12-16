package com.vid2note.task.dto;

/** 总结编辑保存响应：服务端按编辑后的总结本地重解析出的新导图树（前端即时同步，不走 LLM） */
public record SummarySavedVO(Object mapTree) {
}
