package com.vid2note.history;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 观看历史（2026-11-13，使用+用户两场景）：每用户每任务一行（UNIQUE），
 * upsert 只前进 position/watched_at；已下架/删除任务的历史行保留（列表照显，点击时任务不存在再提示）。
 */
@TableName("watch_history")
public class WatchHistory {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long taskId;
    /** 观看位置（秒，upsert 取上报值） */
    private Double positionSeconds;
    /** 任务总时长快照（秒） */
    private Double durationSeconds;
    /** 上报端：'手机' | '桌面'（前端 useDevice.isNarrow） */
    private String device;
    /** 最近观看时间（upsert 刷新） */
    private LocalDateTime watchedAt;
    /** 累计播放次数（fresh 起播上报+1，2026-11-16 管理后台数据分析） */
    private Integer playCount;
    /** 累计净播放秒数（deltaSeconds 累加，仅真实播放态计，单次封顶 30s） */
    private Double watchedSeconds;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }
    public Double getPositionSeconds() { return positionSeconds; }
    public void setPositionSeconds(Double positionSeconds) { this.positionSeconds = positionSeconds; }
    public Double getDurationSeconds() { return durationSeconds; }
    public void setDurationSeconds(Double durationSeconds) { this.durationSeconds = durationSeconds; }
    public String getDevice() { return device; }
    public void setDevice(String device) { this.device = device; }
    public LocalDateTime getWatchedAt() { return watchedAt; }
    public void setWatchedAt(LocalDateTime watchedAt) { this.watchedAt = watchedAt; }
    public Integer getPlayCount() { return playCount; }
    public void setPlayCount(Integer playCount) { this.playCount = playCount; }
    public Double getWatchedSeconds() { return watchedSeconds; }
    public void setWatchedSeconds(Double watchedSeconds) { this.watchedSeconds = watchedSeconds; }
}
