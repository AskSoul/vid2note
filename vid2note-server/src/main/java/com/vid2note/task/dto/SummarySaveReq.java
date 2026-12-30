package com.vid2note.task.dto;

/**
 * 总结编辑保存请求：md 为整篇 Markdown；snapshot=true 时归档旧总结历史（缺省 true 保持旧手动保存语义，
 * 自动保存首次提交一次后传 false 避免每次快照）；baseRevision 为可选的版本校验。
 */
public record SummarySaveReq(String md, Boolean snapshot, String baseRevision) {
}
