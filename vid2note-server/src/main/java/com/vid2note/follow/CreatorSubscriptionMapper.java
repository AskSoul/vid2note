package com.vid2note.follow;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface CreatorSubscriptionMapper extends BaseMapper<CreatorSubscription> {

    /** 某用户的全部关注（订阅页频道列表）：
     *  2026-12-05-7 排序口径 = 置顶优先 → 置顶内按 sort_order → 其余按 sort_order → 最后按创建时间。
     *  sort_order 为 NULL 的（历史数据）排在同组末尾。 */
    @Select("SELECT * FROM creator_subscription WHERE user_id = #{userId} "
            + "ORDER BY pinned DESC, (sort_order IS NULL) ASC, sort_order ASC, created_at DESC, id DESC")
    List<CreatorSubscription> listByUser(@Param("userId") long userId);

    /** 该用户订阅的全部创作者 UID（2026-12-06 工作台「隐藏订阅创作者任务」过滤用）。
     *  只取 creator_uid，不载整行——工作台每次分页查询都要用，保持轻量。 */
    @Select("SELECT DISTINCT creator_uid FROM creator_subscription WHERE user_id = #{userId}")
    List<String> listCreatorUids(@Param("userId") long userId);

    /** 待检查：启用的 + 冷却/退避期已过的（进页串行检查用）。
     *  时间阈值由 Java 传入（不用 NOW()/DATE_SUB）：MySQL 与 SQLite 便携版共用。 */
    default List<CreatorSubscription> listDue(long userId, int cooldownMin, int limit) {
        LocalDateTime now = LocalDateTime.now();
        return listDueAt(userId, now, now.minusMinutes(cooldownMin), limit);
    }

    @Select("SELECT * FROM creator_subscription WHERE user_id = #{userId} AND enabled = 1 "
            + "AND (backoff_until IS NULL OR backoff_until < #{now}) "
            + "AND (last_checked_at IS NULL OR last_checked_at < #{cutoff}) "
            + "ORDER BY last_checked_at IS NULL DESC, last_checked_at ASC LIMIT #{limit}")
    List<CreatorSubscription> listDueAt(@Param("userId") long userId,
                                        @Param("now") LocalDateTime now,
                                        @Param("cutoff") LocalDateTime cutoff,
                                        @Param("limit") int limit);

    /** 手动「检查更新」强制全量：该用户全部启用订阅，不受冷却/退避/每页上限限制（#106）。 */
    @Select("SELECT * FROM creator_subscription WHERE user_id = #{userId} AND enabled = 1 "
            + "ORDER BY last_checked_at IS NULL DESC, last_checked_at ASC, id ASC")
    List<CreatorSubscription> listEnabledAll(@Param("userId") long userId);

    /** 唯一性：同一用户同一平台同一创作者只能关注一次 */
    @Select("SELECT COUNT(1) FROM creator_subscription "
            + "WHERE user_id = #{userId} AND platform = #{platform} AND creator_uid = #{creatorUid}")
    int countExisting(@Param("userId") long userId,
                      @Param("platform") String platform,
                      @Param("creatorUid") String creatorUid);

    /** 顶栏角标：该用户全部为 new 的收件箱条目数（includeCollectionVideos=false 时仅排除合集条目仍未读的视频，#108） */
    default int countNewByUser(long userId) {
        return countNewByUser(userId, false);
    }

    @Select("<script>SELECT COUNT(1) FROM subscription_video v "
            + "JOIN creator_subscription s ON s.id = v.subscription_id "
            + "WHERE s.user_id = #{userId} AND v.state = 'new' AND v.viewed_at IS NULL "
            + "<if test='!includeCollectionVideos'>"
            + "AND NOT EXISTS (SELECT 1 FROM collection_video cv "
            + "JOIN collection_subscription cs ON cs.id = cv.collection_subscription_id "
            + "WHERE cs.user_id = s.user_id AND cs.platform = s.platform AND cv.video_id = v.video_id "
            + "AND cv.state = 'new' AND cv.viewed_at IS NULL) "
            + "</if></script>")
    int countNewByUser(@Param("userId") long userId,
                       @Param("includeCollectionVideos") boolean includeCollectionVideos);

    /** 频道排序落库（2026-12-05-7）：按前端传来的 id 顺序逐条写 sort_order */
    @org.apache.ibatis.annotations.Update("UPDATE creator_subscription SET sort_order = #{order} "
            + "WHERE id = #{id} AND user_id = #{userId}")
    int updateSortOrder(@Param("id") long id, @Param("userId") long userId, @Param("order") int order);

    /** 置顶/取消置顶 */
    @org.apache.ibatis.annotations.Update("UPDATE creator_subscription SET pinned = #{pinned} "
            + "WHERE id = #{id} AND user_id = #{userId}")
    int updatePinned(@Param("id") long id, @Param("userId") long userId, @Param("pinned") int pinned);
}
