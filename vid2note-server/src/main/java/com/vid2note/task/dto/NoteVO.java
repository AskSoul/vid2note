package com.vid2note.task.dto;

import com.vid2note.asr.Cue;

import java.util.List;

/**
 * 播放器页数据包（技术文档 §6：GET /tasks/{id}/note）
 * streamVideoUrl：链路任务的在线视频流代理地址（无声视频轨，音频走 mediaUrl 本地音轨）；
 * downloadVideoUrl：视频下载端点（ffmpeg 合流后管道输出，不落盘）；为 null 时按媒体类型降级。
 */
public record NoteVO(
        Long taskId,
        String title,
        Double duration,
        String coverUrl,
        /** 封面本地直链（2026-11-13）：任务目录 cover.jpg 落盘后的签名地址（1h 网格稳定可缓存），
         *  播放器 poster 优先用它（远程封面如 YouTube 无代理不可达）；未落盘为 null */
        String coverFileUrl,
        String mediaUrl,
        String streamVideoUrl,
        String downloadVideoUrl,
        String srtUrl,
        List<Cue> cues,
        String summaryMd,
        Object mapTree,
        /** 生成该笔记所用的总结模板：null=默认五段模板，-1=灵活总结，>0=自定义模板 id */
        Long templateId,
        /** 原始视频来源链接（上传任务为 null），字幕笔记导出 PDF 等场景展示 */
        String sourceUrl,
        /** 预生成视频词汇表（语言学习模式）：{lang, words:[{word,lemma,uk,us,senses,count}]}，未生成/非英文为 null */
        Object vocab,
        /** 词块级高亮（P1）：{version, chunks:[{s, items:[{w:短语, lv:1|2|3}]}]} 按 cue 对齐；未生成/试看为 null */
        Object chunks,
        /** C 端平台内容访问级别：full=全库可看 preview=试看（前 previewSentences 句）；个人任务为 null */
        String access,
        /** 试看句数（access=preview 时有意义） */
        Integer previewSentences,
        /** 素材难度定级指标（docs/07）：{wpm,avgSent,tokens,bands,level}；null=未定级（非英文/样本不足） */
        Object levelMetrics,
        /** #60（2026-12-04）视频信息页签：作者/频道名（null=未采集/本地任务） */
        String authorName,
        /** 平台作者唯一 ID（#47 关注去重也用它）；null=平台不提供 */
        String authorId,
        /** 发布时间（ISO 字符串 yyyy-MM-ddTHH:mm:ss）；null=未采集 */
        String publishedAt,
        /** 视频简介（≤2000 字）；null=未采集 */
        String description,
        /** 平台标识（local/bilibili/douyin/…，供前端降级展示） */
        String platform) {
}
