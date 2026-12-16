package com.vid2note.task.dto;

/** 移动分组：parentGroupId=null 升为顶级分组 */
public record MoveGroupReq(Long parentGroupId) {
}
