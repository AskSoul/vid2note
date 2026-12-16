package com.vid2note.learn.dto;

import java.util.List;

/** 生词本封面拖拽排序：items=按新顺序排列的全部生词本 id */
public record WordbookOrderReq(List<Long> items) {
}
