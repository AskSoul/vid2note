package com.vid2note.follow;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 创作者关注（#47 2026-12-05 用户口径）：
 * 「关注」不叫「订阅」（避免与买家会员订阅撞词）；按用户各自关注（同一 UP 主多人关注时各查一次，行为简单可预期）。
 *
 * 检查语义（用户明确）：**只探测有没有新视频，绝不自动建任务**——所有订阅库里出现的视频，
 * 都要用户逐条点「生成」才创建任务（因此不存在 ASR/LLM 成本，无需额度闸门；
 * 但仍有请求频控：进页才查、10 分钟冷却、失败退避 30 分钟——这是防风控不是防花钱）。
 */
@TableName("creator_subscription")
public class CreatorSubscription {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** bilibili / youtube */
    private String platform;
    /** 平台创作者唯一 ID：B站=uid（space.bilibili.com/{uid}）、YouTube=channelId 或 @handle */
    private String creatorUid;
    private String creatorName;
    private String avatar;
    /** 创作者主页链接（重新检查时用） */
    private String sourceUrl;
    private Integer enabled;
    /** 最近一次检查时间（进页时只查 last_checked 超过 30 分钟的） */
    private LocalDateTime lastCheckedAt;
    /** 最近一次检查结果摘要：ok / empty / error:... */
    private String lastResult;
    /** 失败退避截止时间（连续失败 30 分钟内不再重试） */
    private LocalDateTime backoffUntil;
    /** 首次检查只建基线不灌历史（用户口径）：1=已建基线 */
    private Integer baselineDone;
    /** 频道列表排序（2026-12-05-7 用户需求）：数值升序；置顶项之间也按此序排列 */
    private Integer sortOrder;
    /** 1=置顶（置顶的排在最前，且置顶项之间可再排序） */
    private Integer pinned;
    /** 最近一次「平台侧已失效」清理时间（2026-12-11 检查提速）：
     *  原逻辑每次检查都对全部已处理条目逐条打平台接口（B站 view / YouTube oEmbed），
     *  已处理几十条时单次检查被拖到几十秒，且 10 分钟冷却一过又全量重跑一遍。
     *  现在平台网络探测按 6 小时节流；「任务已被删除」的本地判定仍每次检查都做。 */
    private LocalDateTime lastPrunedAt;
    /** 平台探测游标（2026-12-11）：上一轮探测到的最大 subscription_video.id；
     *  下一轮从它之后继续，走到底归 0 从头发起——单轮上限 30 条时也能全部覆盖，不会只查最新 30 条。 */
    private Long lastPrunedId;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getPlatform() { return platform; }
    public void setPlatform(String platform) { this.platform = platform; }
    public String getCreatorUid() { return creatorUid; }
    public void setCreatorUid(String creatorUid) { this.creatorUid = creatorUid; }
    public String getCreatorName() { return creatorName; }
    public void setCreatorName(String creatorName) { this.creatorName = creatorName; }
    public String getAvatar() { return avatar; }
    public void setAvatar(String avatar) { this.avatar = avatar; }
    public String getSourceUrl() { return sourceUrl; }
    public void setSourceUrl(String sourceUrl) { this.sourceUrl = sourceUrl; }
    public Integer getEnabled() { return enabled; }
    public void setEnabled(Integer enabled) { this.enabled = enabled; }
    public LocalDateTime getLastCheckedAt() { return lastCheckedAt; }
    public void setLastCheckedAt(LocalDateTime lastCheckedAt) { this.lastCheckedAt = lastCheckedAt; }
    public String getLastResult() { return lastResult; }
    public void setLastResult(String lastResult) { this.lastResult = lastResult; }
    public LocalDateTime getBackoffUntil() { return backoffUntil; }
    public void setBackoffUntil(LocalDateTime backoffUntil) { this.backoffUntil = backoffUntil; }
    public Integer getBaselineDone() { return baselineDone; }
    public void setBaselineDone(Integer baselineDone) { this.baselineDone = baselineDone; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
    public Integer getPinned() { return pinned; }
    public void setPinned(Integer pinned) { this.pinned = pinned; }
    public LocalDateTime getLastPrunedAt() { return lastPrunedAt; }
    public void setLastPrunedAt(LocalDateTime lastPrunedAt) { this.lastPrunedAt = lastPrunedAt; }
    public Long getLastPrunedId() { return lastPrunedId; }
    public void setLastPrunedId(Long lastPrunedId) { this.lastPrunedId = lastPrunedId; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}