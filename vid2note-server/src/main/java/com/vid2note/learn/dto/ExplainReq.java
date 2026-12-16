package com.vid2note.learn.dto;

import java.util.List;

/** AI 讲解请求：sentences=要讲解的句子列表（可一/多句，按顺序编号）；context=补充上下文；history=多轮问答历史 */
public record ExplainReq(long taskId, List<String> sentences, String sentence, String context,
                         String question, List<Turn> history) {

    public record Turn(String q, String a) {
    }
}
