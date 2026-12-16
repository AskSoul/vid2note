package com.vid2note.learn.dto;

import java.util.List;

/** 生词本封面：wordCount=词数，preview=封面预览词（最近加入的前几个词头） */
public record WordbookVO(long id, String name, boolean selected, int wordCount, List<String> preview,
                         int boardOrder, String createdAt) {
}
