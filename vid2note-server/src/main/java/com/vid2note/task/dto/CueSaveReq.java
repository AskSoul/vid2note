package com.vid2note.task.dto;

import com.vid2note.asr.Cue;

import java.util.List;

/** 字幕编辑保存请求：整表回写（前端在编辑后的完整 cue 列表上提交） */
public record CueSaveReq(List<Cue> cues) {
}
