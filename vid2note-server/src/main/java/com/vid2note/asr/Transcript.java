package com.vid2note.asr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * ASR Sidecar 返回结构（技术文档 §3.2）
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Transcript(Double duration, List<Cue> cues) {
}
