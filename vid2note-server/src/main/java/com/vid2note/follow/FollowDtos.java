package com.vid2note.follow;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 关注模块 DTO（#47） */
public final class FollowDtos {

    private FollowDtos() {
    }

    /** 新增关注请求：backfill>0 时同时回填最近 N 条 */
    public record AddReq(String platform, String creatorUid, String creatorName, String avatar,
                         String sourceUrl, Integer backfill) {
    }

    /** 编辑订阅请求（2026-12-05-8）：两字段都可为 null=不改；空串=清空 */
    public record UpdateSubReq(String creatorName, String avatar) {
    }

    /** 关注项（含未读数，前端列表 + 顶栏角标共用；generatedTaskCount=取消订阅可处理任务数，弹窗用） */
    public static class SubVO {
        public Long id;
        public String platform;
        public String creatorUid;
        public String creatorName;
        public String avatar;
        public String sourceUrl;
        public Integer enabled;
        public LocalDateTime lastCheckedAt;
        public String lastResult;
        public LocalDateTime backoffUntil;
        public Integer baselineDone;
        public Integer newCount;
        // 2026-12-05-7：频道卡片排序与置顶（前端据此分区与渲染星标）
        public Integer pinned;
        public Integer sortOrder;
        public Integer generatedTaskCount;

        public Long id() { return id; }
        public String platform() { return platform; }
        public String creatorUid() { return creatorUid; }
        public String creatorName() { return creatorName; }
        public String avatar() { return avatar; }
        public String sourceUrl() { return sourceUrl; }
        public Integer enabled() { return enabled; }
        public LocalDateTime lastCheckedAt() { return lastCheckedAt; }
        public String lastResult() { return lastResult; }
        public LocalDateTime backoffUntil() { return backoffUntil; }
        public Integer baselineDone() { return baselineDone; }
        public Integer newCount() { return newCount; }
        public Integer pinned() { return pinned; }
        public Integer sortOrder() { return sortOrder; }
        public Integer generatedTaskCount() { return generatedTaskCount; }

        public static SubVO of(CreatorSubscription s, int newCount) {
            SubVO vo = new SubVO();
            vo.id = s.getId();
            vo.platform = s.getPlatform();
            vo.creatorUid = s.getCreatorUid();
            vo.creatorName = s.getCreatorName();
            vo.avatar = s.getAvatar();
            vo.sourceUrl = s.getSourceUrl();
            vo.enabled = s.getEnabled();
            vo.lastCheckedAt = s.getLastCheckedAt();
            vo.lastResult = s.getLastResult();
            vo.backoffUntil = s.getBackoffUntil();
            vo.baselineDone = s.getBaselineDone();
            vo.newCount = newCount;
            vo.pinned = s.getPinned() == null ? 0 : s.getPinned();
            vo.sortOrder = s.getSortOrder();
            return vo;
        }
    }

    /** 订阅未读数替换（列表按合集去重口径重算 newCount 用） */
    public static SubVO withNewCount(SubVO s, int count) {
        SubVO vo = copySub(s);
        vo.newCount = count;
        return vo;
    }

    /** 订阅可操作任务数替换（取消订阅弹窗展示用） */
    public static SubVO withGeneratedTaskCount(SubVO s, int count) {
        SubVO vo = copySub(s);
        vo.generatedTaskCount = count;
        return vo;
    }

    private static SubVO copySub(SubVO s) {
        SubVO vo = new SubVO();
        vo.id = s.id;
        vo.platform = s.platform;
        vo.creatorUid = s.creatorUid;
        vo.creatorName = s.creatorName;
        vo.avatar = s.avatar;
        vo.sourceUrl = s.sourceUrl;
        vo.enabled = s.enabled;
        vo.lastCheckedAt = s.lastCheckedAt;
        vo.lastResult = s.lastResult;
        vo.backoffUntil = s.backoffUntil;
        vo.baselineDone = s.baselineDone;
        vo.newCount = s.newCount;
        vo.pinned = s.pinned;
        vo.sortOrder = s.sortOrder;
        vo.generatedTaskCount = s.generatedTaskCount;
        return vo;
    }

    /** 收件箱条目（带所属创作者名，列表直接渲染）。
     *  titlePending（#86，2026-12-13）：true=这条的标题还是频道列表给的（可能是 UP 主另配的英文版、或被截断），
     *  服务端后台正在换成视频页原始标题——前端看到就隔几秒静默刷新一次。B站条目恒为 false。 */
    public static class VideoVO {
        public Long id;
        public Long subscriptionId;
        public String creatorName;
        public String creatorUid;
        public String platform;
        public String videoId;
        public String videoUrl;
        public String title;
        public BigDecimal duration;
        public String cover;
        public LocalDateTime publishedAt;
        public String state;
        public Long taskId;
        /** 已查看时间（仅 state=new 有意义；NULL=未读） */
        public LocalDateTime viewedAt;
        public LocalDateTime createdAt;
        public boolean titlePending;

        public Long id() { return id; }
        public Long subscriptionId() { return subscriptionId; }
        public String creatorName() { return creatorName; }
        public String creatorUid() { return creatorUid; }
        public String platform() { return platform; }
        public String videoId() { return videoId; }
        public String videoUrl() { return videoUrl; }
        public String title() { return title; }
        public BigDecimal duration() { return duration; }
        public String cover() { return cover; }
        public LocalDateTime publishedAt() { return publishedAt; }
        public String state() { return state; }
        public Long taskId() { return taskId; }
        public LocalDateTime viewedAt() { return viewedAt; }
        public LocalDateTime createdAt() { return createdAt; }
        public boolean titlePending() { return titlePending; }

        public static VideoVO of(SubscriptionVideo v, CreatorSubscription s) {
            VideoVO vo = new VideoVO();
            vo.id = v.getId();
            vo.subscriptionId = v.getSubscriptionId();
            vo.creatorName = s == null ? null : s.getCreatorName();
            vo.creatorUid = s == null ? null : s.getCreatorUid();
            vo.platform = s == null ? null : s.getPlatform();
            vo.videoId = v.getVideoId();
            vo.videoUrl = v.getVideoUrl();
            vo.title = v.getTitle();
            vo.duration = v.getDuration();
            vo.cover = v.getCover();
            vo.publishedAt = v.getPublishedAt();
            vo.state = v.getState();
            vo.taskId = v.getTaskId();
            vo.viewedAt = v.getViewedAt();
            vo.createdAt = v.getCreatedAt();
            vo.titlePending = s != null && com.vid2note.common.util.Platforms.YOUTUBE.equals(s.getPlatform())
                    && (v.getTitleVerified() == null || v.getTitleVerified() == 0);
            return vo;
        }
    }

    /** 检查结果：added=本次新增条数，scanned=列表扫到几条，
     *  removed=清理掉的「平台已删除视频」记录数（2026-12-06 用户需求：已处理的动态里被删的视频也要删） */
    public record CheckResult(Long subscriptionId, Integer added, Integer scanned, String message,
                              Integer removed) {
        /** 兼容旧调用点（不报告清理数） */
        public CheckResult(Long subscriptionId, Integer added, Integer scanned, String message) {
            this(subscriptionId, added, scanned, message, 0);
        }
    }

    /**
     * 动态收件箱响应（2026-12-06）：
     * items = 当前应展示的条目（new 全量 + 最近 skipDays 天的 skipped；queued 不再返回）
     * olderSkipped = 窗口外已收起的已忽略条数（前端提示「更早的 N 条已收起，仍保留不会重复推送」）
     * skipDays = 本次使用的窗口天数（回显，便于前端展示口径）
     */
    public record InboxVO(List<VideoVO> items, Integer olderSkipped, Integer skipDays) {
    }

    /** 批量标记已查看请求：all=true 全部未读 new；否则只标 ids（可空=0 条）。 */
    public record MarkViewedReq(List<Long> ids, Boolean all) {
    }

    /** 顶栏角标：newCount=创作者订阅未读；collectionNewCount=合集订阅未读（2026-12-26 新增，旧字段语义不变） */
    public record BadgeVO(Integer newCount, Integer collectionNewCount) {
        public BadgeVO(Integer newCount) {
            this(newCount, 0);
        }
    }

    /** 单个订阅的批量检查结果（2026-12-11）：error 非空表示该订阅检查失败（其它订阅不受影响） */
    public record SubCheckVO(Long subscriptionId, String creatorName, String platform,
                             Integer added, Integer removed, String message, String error) {
    }

    /** 批量检查汇总（POST /api/follow/subs/check-due）：
     *  checked=实际检查的订阅数，added/removed=合计新增与清理，failed=失败订阅数 */
    public record CheckDueResult(Integer checked, Integer added, Integer removed, Integer failed,
                                 List<SubCheckVO> results) {
    }

    /** 从视频链接反查到的创作者（关注页粘贴框用）：creatorUid 为后续关注所需的 ID */
    public record ResolveCreatorVO(String platform, String creatorUid, String creatorName, String avatar,
                                   String videoTitle) {
    }
}