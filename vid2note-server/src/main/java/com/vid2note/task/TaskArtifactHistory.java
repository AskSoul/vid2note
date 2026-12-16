package com.vid2note.task;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 任务产物历史版本：重新生成（regen）删除旧产物前自动快照，
 * 播放器页「历史版本」可回看旧文稿/总结/导图/词汇表。
 */
@TableName("task_artifact_history")
public class TaskArtifactHistory {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long taskId;
    /** cues/summary/map/vocab（与 TaskArtifact.type 同名对应，srt 为派生文件不入历史） */
    private String type;
    /** 快照文件路径（任务目录 history/ 下） */
    private String path;
    /** 快照字节数 */
    private Long size;
    /** 原产物生成时间（取自被快照的 task_artifact.created_at，展示用） */
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getPath() { return path; }
    public void setPath(String path) { this.path = path; }
    public Long getSize() { return size; }
    public void setSize(Long size) { this.size = size; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
