package com.vid2note.follow;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 合集订阅 DTO（2026-12-26） */
public final class CollectionDtos {

    private CollectionDtos() {
    }

    /** 粘贴合集链接解析结果（未写库） */
    public static class ResolveVO {
        public String platform;
        public String collectionType;
        public String collectionId;
        public String ownerUid;
        public String ownerName;
        public String collectionName;
        public String cover;
        public Integer total;
        public String sourceUrl;
    }

    /** 新增合集订阅请求：客户端带解析后的展示信息（可空，后端会兜底解析）与回填条数 */
    public record AddReq(String sourceUrl, String collectionName, String ownerName, String cover,
                         Integer backfill) {
    }

    public static class SubVO {
        public Long id;
        public String platform;
        public String collectionType;
        public String collectionId;
        public String collectionName;
        public String ownerUid;
        public String ownerName;
        public String cover;
        public String sourceUrl;
        public Integer enabled;
        public LocalDateTime lastCheckedAt;
        public String lastResult;
        public LocalDateTime backoffUntil;
        public Integer baselineDone;
        public Integer newCount;
        public Integer entryCount;
        /** 取消订阅时可处理任务数（弹窗展示；不含 manual 复用/仍被共用/已删除任务） */
        public Integer generatedTaskCount;
    }

    public static class EntryVO {
        public Long id;
        public Long collectionSubscriptionId;
        public String videoId;
        public String videoUrl;
        public String title;
        public BigDecimal duration;
        public String cover;
        public LocalDateTime publishedAt;
        public Integer entryIndex;
        public String state;
        public Long taskId;
        /** 已查看时间（仅 state=new 有意义；NULL=未读） */
        public LocalDateTime viewedAt;
        public LocalDateTime createdAt;
    }

    public record CheckResult(Long collectionSubscriptionId, Integer added, Integer scanned, String message) {
    }

    public record SubCheckVO(Long collectionSubscriptionId, String collectionName, String platform,
                             Integer added, String message, String error) {
    }

    public record CheckDueResult(Integer checked, Integer added, Integer failed, List<SubCheckVO> results) {
    }
}
