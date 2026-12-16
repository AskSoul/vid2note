package com.vid2note.learn.dto;

/**
 * 查词请求：word=点击的单词；context=当前句（可选）；taskId=视频任务（可选，命中预生成词汇表免实时调用）；
 * lang=任务语言（可选，#38 日语试点：ja 时走日汉词典路由；缺省按词形是否含假名判断）。
 */
public record LookupReq(String word, String context, Long taskId, String lang) {
}
