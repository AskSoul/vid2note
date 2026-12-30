package com.vid2note.task.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 创建链接任务。
 * templateId：null/0=标准总结，-1=内置灵活总结，&gt;0=自定义模板 summary_template.id。
 * groupId：null=未分组；非空=直接创建到该分组内（组内排到末尾）。
 */
/** subLang：字幕轨语言偏好（2026-11-16 B 站英文素材选轨）——素材批量创建传 'en'，个人创建不传=auto 现行为 */
public record CreateTaskReq(@NotBlank String url, Long templateId, Long groupId, String subLang,
                            /** #93 单任务级「不要总结」：true=跳过 AI 总结与导图（保留文稿/词汇），null/false=按默认 */
                            Boolean skipSummary) {
}
