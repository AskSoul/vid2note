package com.vid2note.follow;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface CollectionVideoMapper extends BaseMapper<CollectionVideo> {

    /** 合集详情条目：排除 baseline（仅去重），其余按合集/播放列表顺序展示。 */
    @Select("SELECT * FROM collection_video WHERE collection_subscription_id = #{subId} "
            + "AND state <> 'baseline' ORDER BY entry_index ASC, id ASC LIMIT #{limit}")
    List<CollectionVideo> listVisible(@Param("subId") long subId, @Param("limit") int limit);

    @Select("SELECT * FROM collection_video WHERE collection_subscription_id = #{subId}")
    List<CollectionVideo> listAll(@Param("subId") long subId);

    @Select("SELECT video_id FROM collection_video WHERE collection_subscription_id = #{subId}")
    List<String> listKnownVideoIds(@Param("subId") long subId);

    @Select("SELECT COUNT(1) FROM collection_video WHERE collection_subscription_id = #{subId} "
            + "AND state = #{state}")
    int countByState(@Param("subId") long subId, @Param("state") String state);

    /** 未读新条目数（state='new' 且 viewed_at IS NULL）：sub 卡片 newCount / 合集 tab 角标口径。 */
    @Select("SELECT COUNT(1) FROM collection_video WHERE collection_subscription_id = #{subId} "
            + "AND state = 'new' AND viewed_at IS NULL")
    int countUnreadNewBySub(@Param("subId") long subId);

    @Select("SELECT COUNT(1) FROM collection_video WHERE collection_subscription_id = #{subId} "
            + "AND state <> 'baseline'")
    int countVisible(@Param("subId") long subId);

    @Select("SELECT * FROM collection_video WHERE collection_subscription_id = #{subId} "
            + "AND state IN ('skipped','queued') ORDER BY id DESC")
    List<CollectionVideo> listHandled(@Param("subId") long subId);

    /** 重复（同一合集订阅同一视频）静默跳过；MySQL/SQLite 共用，唯一键兜底。 */
    default int insertIgnore(CollectionVideo row) {
        if (selectCount(new LambdaQueryWrapper<CollectionVideo>()
                .eq(CollectionVideo::getCollectionSubscriptionId, row.getCollectionSubscriptionId())
                .eq(CollectionVideo::getVideoId, row.getVideoId())) > 0) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        if (row.getState() == null) row.setState(CollectionVideo.STATE_NEW);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        try {
            return insert(row) > 0 ? 1 : 0;
        } catch (RuntimeException e) {
            if (isUniqueViolation(e)) {
                return 0;
            }
            throw e;
        }
    }

    private static boolean isUniqueViolation(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && (msg.contains("UNIQUE constraint failed")
                    || msg.contains("Duplicate entry") || msg.contains("SQLITE_CONSTRAINT"))) {
                return true;
            }
        }
        return false;
    }

    @Update("UPDATE collection_video SET state = 'backlog', viewed_at = NULL, updated_at = #{now} "
            + "WHERE collection_subscription_id = #{subId} AND video_id = #{videoId} AND state = 'baseline'")
    int promoteToBacklogAt(@Param("subId") long subId, @Param("videoId") String videoId,
                           @Param("now") LocalDateTime now);

    default int promoteToBacklog(long subId, String videoId) {
        return promoteToBacklogAt(subId, videoId, LocalDateTime.now());
    }

    @Update("UPDATE collection_video SET state = 'queued', task_id = #{taskId}, updated_at = #{now} "
            + "WHERE id = #{id}")
    int markQueuedAt(@Param("id") long id, @Param("taskId") long taskId, @Param("now") LocalDateTime now);

    default int markQueued(long id, long taskId) {
        return markQueuedAt(id, taskId, LocalDateTime.now());
    }

    @Update("UPDATE collection_video SET state = #{state}, viewed_at = NULL, updated_at = #{now} WHERE id = #{id}")
    int markStateAt(@Param("id") long id, @Param("state") String state, @Param("now") LocalDateTime now);

    default int markState(long id, String state) {
        return markStateAt(id, state, LocalDateTime.now());
    }

    /** 设为已查看（仅 state=new 且未读时生效；已查看幂等返回 0）。 */
    @Update("UPDATE collection_video SET viewed_at = #{now}, updated_at = #{now} "
            + "WHERE id = #{id} AND state = 'new' AND viewed_at IS NULL")
    int markViewed(@Param("id") long id, @Param("now") LocalDateTime now);

    /**
     * 批量标记当前用户未读 new 为已查看；subId=null 表示全部合集，ids=null 表示全部条目。
     * 归属过滤走子查询（SQLite 兼容）；userId 由服务层取登录用户。
     */
    default int markViewedForUser(long userId, Long subId, java.util.List<Long> ids, LocalDateTime now) {
        return markViewedForUserAt(userId, subId, ids, now);
    }

    @Update("<script>UPDATE collection_video SET viewed_at = #{now}, updated_at = #{now} "
            + "WHERE state = 'new' AND viewed_at IS NULL "
            + "AND collection_subscription_id IN "
            + "(SELECT id FROM collection_subscription WHERE user_id = #{userId}) "
            + "<if test='subId != null'> AND collection_subscription_id = #{subId} </if>"
            + "<if test='ids != null'> AND id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</if></script>")
    int markViewedForUserAt(@Param("userId") long userId, @Param("subId") Long subId,
                            @Param("ids") java.util.List<Long> ids, @Param("now") LocalDateTime now);

    @Update("UPDATE collection_video SET cover = COALESCE(#{cover}, cover), "
            + "duration = COALESCE(#{duration}, duration), "
            + "published_at = COALESCE(#{publishedAt}, published_at), "
            + "title = COALESCE(#{title}, title), entry_index = COALESCE(#{entryIndex}, entry_index) "
            + "WHERE collection_subscription_id = #{subId} AND video_id = #{videoId}")
    int fillMissingFromList(@Param("subId") long subId, @Param("videoId") String videoId,
                            @Param("title") String title, @Param("cover") String cover,
                            @Param("duration") BigDecimal duration,
                            @Param("publishedAt") LocalDateTime publishedAt,
                            @Param("entryIndex") Integer entryIndex);
}
