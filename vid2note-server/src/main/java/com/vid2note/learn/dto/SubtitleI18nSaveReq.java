package com.vid2note.learn.dto;

import com.vid2note.asr.Cue;

import java.util.List;

/** 保存人工编辑后的字幕译文（整语言列表覆盖写回 cues-i18n.json） */
public record SubtitleI18nSaveReq(long taskId, String lang, List<Cue> cues) {
}
