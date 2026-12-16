package com.vid2note.task.dto;

import java.util.List;

/**
 * 重新生成请求：targets = transcript / summary / mindmap 的任意组合；
 * templateId 可选：换模板重新总结（null=沿用任务当前模板）；
 * clearLearn=true 时同时清空该视频的句子收藏与笔记（仅 transcript 有意义；前端按设置+确认弹窗决定）。
 */
public record RegenReq(List<String> targets, Long templateId, Boolean clearLearn) {
}
