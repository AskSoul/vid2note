package com.vid2note.follow;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface CollectionSubscriptionMapper extends BaseMapper<CollectionSubscription> {

    @Select("SELECT * FROM collection_subscription WHERE user_id = #{userId} "
            + "ORDER BY created_at DESC, id DESC")
    List<CollectionSubscription> listByUser(@Param("userId") long userId);

    default List<CollectionSubscription> listDue(long userId, int cooldownMin, int limit) {
        LocalDateTime now = LocalDateTime.now();
        return listDueAt(userId, now, now.minusMinutes(cooldownMin), limit);
    }

    @Select("SELECT * FROM collection_subscription WHERE user_id = #{userId} AND enabled = 1 "
            + "AND (backoff_until IS NULL OR backoff_until < #{now}) "
            + "AND (last_checked_at IS NULL OR last_checked_at < #{cutoff}) "
            + "ORDER BY last_checked_at IS NULL DESC, last_checked_at ASC LIMIT #{limit}")
    List<CollectionSubscription> listDueAt(@Param("userId") long userId,
                                           @Param("now") LocalDateTime now,
                                           @Param("cutoff") LocalDateTime cutoff,
                                           @Param("limit") int limit);

    /** 手动「检查更新」强制全量：该用户全部启用合集订阅，不受冷却/退避/每页上限限制（#106）。 */
    @Select("SELECT * FROM collection_subscription WHERE user_id = #{userId} AND enabled = 1 "
            + "ORDER BY last_checked_at IS NULL DESC, last_checked_at ASC, id ASC")
    List<CollectionSubscription> listEnabledAll(@Param("userId") long userId);

    @Select("SELECT COUNT(1) FROM collection_subscription "
            + "WHERE user_id = #{userId} AND platform = #{platform} "
            + "AND collection_type = #{collectionType} AND collection_id = #{collectionId}")
    int countExisting(@Param("userId") long userId,
                      @Param("platform") String platform,
                      @Param("collectionType") String collectionType,
                      @Param("collectionId") String collectionId);

    @Select("SELECT COUNT(1) FROM collection_video v "
            + "JOIN collection_subscription s ON s.id = v.collection_subscription_id "
            + "WHERE s.user_id = #{userId} AND v.state = 'new' AND v.viewed_at IS NULL")
    int countNewByUser(@Param("userId") long userId);
}
