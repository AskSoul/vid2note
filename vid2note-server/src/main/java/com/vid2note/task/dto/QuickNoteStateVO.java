package com.vid2note.task.dto;

/** 随手笔记状态：正文 + 内容版本号（自动保存冲突检测）。 */
public record QuickNoteStateVO(String content, String revision) {
}
