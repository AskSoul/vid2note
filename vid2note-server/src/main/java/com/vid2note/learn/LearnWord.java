package com.vid2note.learn;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** 生词：查词悬浮窗收藏的单词（挂在某本生词本下，同本同词唯一），保留释义快照与加入日期 */
@TableName("learn_word")
public class LearnWord {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** 所属生词本 learn_wordbook.id */
    private Long bookId;
    /** 收藏时的词头（原样展示） */
    private String word;
    /** 还原原形（可空） */
    private String lemma;
    /** 音标（英/美，可空） */
    private String uk;
    private String us;
    /** 释义快照（查词当时的释义，多行文本） */
    private String definition;
    /** 释义来源：词典名或大模型模型名 */
    private String source;
    /** 来源视频任务（可空：非视频场景收藏） */
    private Long fromTaskId;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getBookId() { return bookId; }
    public void setBookId(Long bookId) { this.bookId = bookId; }
    public String getWord() { return word; }
    public void setWord(String word) { this.word = word; }
    public String getLemma() { return lemma; }
    public void setLemma(String lemma) { this.lemma = lemma; }
    public String getUk() { return uk; }
    public void setUk(String uk) { this.uk = uk; }
    public String getUs() { return us; }
    public void setUs(String us) { this.us = us; }
    public String getDefinition() { return definition; }
    public void setDefinition(String definition) { this.definition = definition; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public Long getFromTaskId() { return fromTaskId; }
    public void setFromTaskId(Long fromTaskId) { this.fromTaskId = fromTaskId; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
