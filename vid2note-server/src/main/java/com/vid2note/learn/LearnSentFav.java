package com.vid2note.learn;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** 字幕句收藏（语言学习模式）：以句子首条 cue 的下标标识句子，同一任务同句唯一 */
@TableName("learn_sent_fav")
public class LearnSentFav {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long taskId;
    /** 句子下标（前端分句后 Sentence.startIdx） */
    private Integer sentIdx;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }
    public Integer getSentIdx() { return sentIdx; }
    public void setSentIdx(Integer sentIdx) { this.sentIdx = sentIdx; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
