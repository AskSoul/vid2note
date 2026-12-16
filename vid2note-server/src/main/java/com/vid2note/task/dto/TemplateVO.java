package com.vid2note.task.dto;

/**
 * 总结模板视图。builtin=true 为内置模板（id=0 默认模板 / id=-1 灵活总结，名称固定不可删除），
 * modified=true 表示内置模板结构文案已被用户修改（设置→总结模板可「恢复默认」清除覆盖）。
 */
public record TemplateVO(Long id, String name, String content, boolean builtin, boolean modified) {
}
