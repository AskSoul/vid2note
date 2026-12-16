package com.vid2note.task;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("task_artifact")
public class TaskArtifact {

    public static final String SOURCE = "source";
    public static final String AUDIO = "audio";
    /** 上架素材原画视频本地化（2026-11-13）：链接任务上架时异步下载的完整视频（video.mp4，avc 优先无高度上限）；平台任务播放源据此切本地文件单媒体 */
    public static final String VIDEO = "video";
    public static final String SRT = "srt";
    public static final String CUES = "cues";
    public static final String SUMMARY = "summary";
    public static final String MAP = "map";
    /** 预生成视频词汇表（语言学习模式，vocab.json） */
    public static final String VOCAB = "vocab";
    /** 字幕译文缓存（双语字幕，cues-i18n.json：按语言缓存整表译文，文稿重新生成时失效） */
    public static final String CUES_I18N = "cues-i18n";
    /** 整句 IPA（ipa.json：按句拼接词级音标，缺词省略不硬拼；文稿重新生成时失效重出） */
    public static final String IPA = "ipa";
    /** 词块级高亮（chunks.json：每句值得学习的短语+级别，渲染端词序列匹配上色；文稿重新生成时失效重出） */
    public static final String CHUNKS = "chunks";
    /** 随手笔记（quick-note.md：播放器总结区「随记」/ 字幕页「随手笔记」共用；非空才登记，空内容删除） */
    public static final String QUICK_NOTE = "quick-note";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long taskId;
    private String type;
    private String path;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getPath() { return path; }
    public void setPath(String path) { this.path = path; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
