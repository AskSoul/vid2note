package com.vid2note.task.dto;

/**
 * 随手笔记自动保存请求：content 为整篇正文；baseRevision 为上次保存/加载的版本号（可选，缺省不校验）；
 * clear=true 表示明确清空（删除产物），普通自动保存空内容只写空草稿、不删产物。
 */
public record QuickNoteStateReq(String content, String baseRevision, Boolean clear) {
}
