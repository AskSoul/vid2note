package com.vid2note.learn.dto;

/** 生词行：bookId=所属生词本，taskTitle=来源视频标题（已删除时 null） */
public record WordVO(long bookId, long id, String word, String lemma, String uk, String us, String definition,
                     String source, Long taskId, String taskTitle, String createdAt) {
}
