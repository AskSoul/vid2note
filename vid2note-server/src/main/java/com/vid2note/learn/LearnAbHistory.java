package com.vid2note.learn;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** AB 复读历史（语言学习模式）：每次应用一个 AB 区间记一条，用户可从历史里重新选取 */
@TableName("learn_ab_history")
public class LearnAbHistory {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long taskId;
    /** A 点（秒） */
    private Double tStart;
    /** B 点（秒） */
    private Double tEnd;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }
    public Double gettStart() { return tStart; }
    public void settStart(Double tStart) { this.tStart = tStart; }
    public Double gettEnd() { return tEnd; }
    public void settEnd(Double tEnd) { this.tEnd = tEnd; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
