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

    /** 关注项（含未读数，前端列表 + 顶栏角标共用） */
    public record SubVO(Long id, String platform, String creatorUid, String creatorName, String avatar,
                        String sourceUrl, Integer enabled, LocalDateTime lastCheckedAt, String lastResult,
                        LocalDateTime backoffUntil, Integer baselineDone, Integer newCount,
                        // 2026-12-05-7：频道卡片排序与置顶（前端据此分区与渲染星标）
                        Integer pinned, Integer sortOrder) {
        public static SubVO of(CreatorSubscription s, int newCount) {
            return new SubVO(s.getId(), s.getPlatform(), s.getCreatorUid(), s.getCreatorName(), s.getAvatar(),
                    s.getSourceUrl(), s.getEnabled(), s.getLastCheckedAt(), s.getLastResult(),
                    s.getBackoffUntil(), s.getBaselineDone(), newCount,
                    s.getPinned() == null ? 0 : s.getPinned(), s.getSortOrder());
        }
    }

    /** 收件箱条目（带所属创作者名，列表直接渲染）。
     *  titlePending（#86，2026-12-13）：true=这条的标题还是频道列表给的（可能是 UP 主另配的英文版、或被截断），
     *  服务端后台正在换成视频页原始标题——前端看到就隔几秒静默刷新一次。B站条目恒为 false。 */
    public record VideoVO(Long id, Long subscriptionId, String creatorName, String creatorUid, String platform,
                          String videoId, String videoUrl, String title, BigDecimal duration, String cover,
                          LocalDateTime publishedAt, String state, Long taskId, LocalDateTime createdAt,
                          boolean titlePending) {
        public static VideoVO of(SubscriptionVideo v, CreatorSubscription s) {
            boolean pending = s != null && com.vid2note.common.util.Platforms.YOUTUBE.equals(s.getPlatform())
                    && (v.getTitleVerified() == null || v.getTitleVerified() == 0);
            return new VideoVO(v.getId(), v.getSubscriptionId(),
                    s == null ? null : s.getCreatorName(), s == null ? null : s.getCreatorUid(),
                    s == null ? null : s.getPlatform(),
                    v.getVideoId(), v.getVideoUrl(), v.getTitle(), v.getDuration(), v.getCover(),
                    v.getPublishedAt(), v.getState(), v.getTaskId(), v.getCreatedAt(), pending);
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

    /** 顶栏角标 */
    public record BadgeVO(Integer newCount) {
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