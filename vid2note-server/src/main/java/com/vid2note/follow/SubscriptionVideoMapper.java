package com.vid2note.follow;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface SubscriptionVideoMapper extends BaseMapper<SubscriptionVideo> {

    /** 收件箱：某用户全部条目（按发现时间倒序，含已处理的，前端分区展示） */
    /** 收件箱（动态板块）：**排除 baseline 与 backlog**。
     *  · baseline = 订阅基线，只用于 diff 去重，用户从未见过 → 任何列表都不展示
     *  · backlog  = 回填的历史视频 → 归频道页（listBacklog），不混进动态
     *  2026-12-05-13 用户口径：「回填的视频卡片放进对应创作者视频页面，而不是放进已处理；
     *  已处理只放被忽略的新视频」。 */
    @Select("SELECT v.* FROM subscription_video v "
            + "JOIN creator_subscription s ON s.id = v.subscription_id "
            + "WHERE s.user_id = #{userId} AND v.state IN ('new','queued','skipped') "
            + "ORDER BY v.created_at DESC, v.id DESC LIMIT #{limit}")
    List<SubscriptionVideo> listByUser(@Param("userId") long userId, @Param("limit") int limit);

    /**
     * 动态收件箱（2026-12-06 用户口径改版）：
     *  · new      —— 待处理，全量返回（本来就只有真正的新视频）
     *  · skipped  —— 已忽略，只返回 #{skipDays} 天内的
     *  · queued   —— **默认不返回**（用户口径「生成了的视频不需要在已处理中显示」，
     *                已生成的任务在工作台/频道页自然可见，留在订阅页只是噪音）；
     *                仅当 includeQueued=true 时返回（保留给需要它的调用方/回归）。
     *  时间阈值由 Java 传入（cutoff = now - skipDays 天），MySQL / SQLite 共用。
     */
    default List<SubscriptionVideo> listForInbox(long userId, int limit, int skipDays, boolean includeQueued) {
        return listForInbox(userId, limit, skipDays, includeQueued, false);
    }

    default List<SubscriptionVideo> listForInbox(long userId, int limit, int skipDays, boolean includeQueued,
                                                 boolean includeCollectionVideos) {
        return listForInboxAt(userId, limit, LocalDateTime.now().minusDays(skipDays), includeQueued,
                includeCollectionVideos);
    }

    /** includeCollectionVideos=false（默认）：订阅的合集条目仍未读（同平台同用户 collection_video 且 state='new' AND viewed_at IS NULL）时
     *  该视频不在创作者侧动态显示（#108：合集已查看/已忽略/已排队后不再隐藏，避免未读孤儿） */
    @Select("<script>SELECT v.* FROM subscription_video v "
            + "JOIN creator_subscription s ON s.id = v.subscription_id "
            + "WHERE s.user_id = #{userId} AND ("
            + "  v.state = 'new' "
            + "  OR (v.state = 'skipped' AND v.created_at &gt;= #{cutoff})"
            + "  <if test='includeQueued'> OR v.state = 'queued' </if>"
            + ") "
            + "<if test='!includeCollectionVideos'>"
            + "AND NOT EXISTS (SELECT 1 FROM collection_video cv "
            + "JOIN collection_subscription cs ON cs.id = cv.collection_subscription_id "
            + "WHERE cs.user_id = s.user_id AND cs.platform = s.platform AND cv.video_id = v.video_id "
            + "AND cv.state = 'new' AND cv.viewed_at IS NULL) "
            + "</if>"
            + "ORDER BY v.created_at DESC, v.id DESC LIMIT #{limit}</script>")
    List<SubscriptionVideo> listForInboxAt(@Param("userId") long userId,
                                           @Param("limit") int limit,
                                           @Param("cutoff") LocalDateTime cutoff,
                                           @Param("includeQueued") boolean includeQueued,
                                           @Param("includeCollectionVideos") boolean includeCollectionVideos);

    /** 某用户「已忽略」的总条数（2026-12-06）：用于在只显示最近 N 天时提示「更早的 M 条已收起」 */
    @Select("SELECT COUNT(*) FROM subscription_video v "
            + "JOIN creator_subscription s ON s.id = v.subscription_id "
            + "WHERE s.user_id = #{userId} AND v.state = 'skipped'")
    long countSkipped(@Param("userId") long userId);

    /** 某用户「已忽略」中**早于窗口**的条数（= 显示窗口外的），提示用。
     *  ★用 `cutoff > v.created_at` 而不是 `v.created_at &lt; ...`：
     *  普通 @Select 字符串里的 `&lt;` 不一定被转义成 `<`（实测这段返回 0），
     *  换成把比较方向翻过来、只用 `>`，彻底避开注释里的尖括号转义坑。 */
    default long countSkippedOlderThan(long userId, int skipDays) {
        return countSkippedOlderThan(userId, skipDays, false);
    }

    default long countSkippedOlderThan(long userId, int skipDays, boolean includeCollectionVideos) {
        return countSkippedOlderThanAt(userId, LocalDateTime.now().minusDays(skipDays), includeCollectionVideos);
    }

    @Select("<script>SELECT COUNT(*) FROM subscription_video v "
            + "JOIN creator_subscription s ON s.id = v.subscription_id "
            + "WHERE s.user_id = #{userId} AND v.state = 'skipped' "
            + "AND #{cutoff} > v.created_at "
            + "<if test='!includeCollectionVideos'>"
            + "AND NOT EXISTS (SELECT 1 FROM collection_video cv "
            + "JOIN collection_subscription cs ON cs.id = cv.collection_subscription_id "
            + "WHERE cs.user_id = s.user_id AND cs.platform = s.platform AND cv.video_id = v.video_id "
            + "AND cv.state = 'new' AND cv.viewed_at IS NULL) "
            + "</if></script>")
    long countSkippedOlderThanAt(@Param("userId") long userId, @Param("cutoff") LocalDateTime cutoff,
                                 @Param("includeCollectionVideos") boolean includeCollectionVideos);

    /** 某创作者订阅下未读新视频数（可按合集视频去重过滤；listSubs 的 newCount 用） */
    @Select("<script>SELECT COUNT(1) FROM subscription_video v "
            + "JOIN creator_subscription s ON s.id = v.subscription_id "
            + "WHERE v.subscription_id = #{subId} AND v.state = 'new' AND v.viewed_at IS NULL "
            + "<if test='!includeCollectionVideos'>"
            + "AND NOT EXISTS (SELECT 1 FROM collection_video cv "
            + "JOIN collection_subscription cs ON cs.id = cv.collection_subscription_id "
            + "WHERE cs.user_id = s.user_id AND cs.platform = s.platform AND cv.video_id = v.video_id "
            + "AND cv.state = 'new' AND cv.viewed_at IS NULL) "
            + "</if></script>")
    int countNewForSub(@Param("subId") long subId,
                       @Param("includeCollectionVideos") boolean includeCollectionVideos);

    /** 某订阅的回填历史（频道页展示用，2026-12-05-13）：state=backlog */
    @Select("SELECT * FROM subscription_video WHERE subscription_id = #{subId} AND state = 'backlog' "
            + "ORDER BY published_at DESC, id DESC LIMIT #{limit}")
    List<SubscriptionVideo> listBacklog(@Param("subId") long subId, @Param("limit") int limit);

    /** 某订阅已收录的视频 ID 集合（diff 用：判断哪些是新视频） */
    @Select("SELECT video_id FROM subscription_video WHERE subscription_id = #{subId}")
    List<String> listKnownVideoIds(@Param("subId") long subId);

    /**
     * 插入一条收件箱记录（state 由调用方指定：new=检查发现 / backlog=回填历史 / baseline=订阅基线）。
     * 重复（同一订阅同一 video_id）静默跳过（返回 0）——唯一键 uk_sub_video 兜底，避免并发重复灌入。
     * 不用 MySQL 的 INSERT IGNORE（SQLite 不支持）：改为先查重 + 插入 + 唯一键冲突兜底，
     * MySQL / SQLite 便携版共用。
     */
    default int insertIgnore(long subscriptionId, String videoId, String videoUrl, String title,
                             BigDecimal duration, String cover, LocalDateTime publishedAt, String state) {
        if (selectCount(new LambdaQueryWrapper<SubscriptionVideo>()
                .eq(SubscriptionVideo::getSubscriptionId, subscriptionId)
                .eq(SubscriptionVideo::getVideoId, videoId)) > 0) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        SubscriptionVideo row = new SubscriptionVideo();
        row.setSubscriptionId(subscriptionId);
        row.setVideoId(videoId);
        row.setVideoUrl(videoUrl);
        row.setTitle(title);
        row.setDuration(duration);
        row.setCover(cover);
        row.setPublishedAt(publishedAt);
        row.setState(state);
        row.setTitleVerified(0);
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

    /** 历史的 5 参重载（默认 new），保留旧调用点兼容 */
    default int insertIgnore(long subscriptionId, String videoId, String videoUrl, String title,
                             BigDecimal duration, String cover, LocalDateTime publishedAt) {
        return insertIgnore(subscriptionId, videoId, videoUrl, title, duration, cover, publishedAt,
                SubscriptionVideo.STATE_NEW);
    }

    /** baseline → backlog 提级（2026-12-06）：回填范围改为「最近 N 条」后，
     *  订阅时静默录进 baseline 的最新视频需要在回填时变成可见的 backlog。
     *  只动 state，不碰 task_id（不该有）/分组等其它字段。 */
    default int promoteToBacklog(long subId, String videoId) {
        return promoteToBacklogAt(subId, videoId, LocalDateTime.now());
    }

    @Update("UPDATE subscription_video SET state = 'backlog', viewed_at = NULL, updated_at = #{now} "
            + "WHERE subscription_id = #{subId} AND video_id = #{videoId} AND state = 'baseline'")
    int promoteToBacklogAt(@Param("subId") long subId, @Param("videoId") String videoId,
                           @Param("now") LocalDateTime now);

    /** 标记为已排队（建任务成功后回写 taskId） */
    default int markQueued(long id, long taskId) {
        return markQueuedAt(id, taskId, LocalDateTime.now());
    }

    @Update("UPDATE subscription_video SET state = 'queued', task_id = #{taskId}, updated_at = #{now} WHERE id = #{id}")
    int markQueuedAt(@Param("id") long id, @Param("taskId") long taskId, @Param("now") LocalDateTime now);

    /** 忽略 / 撤销忽略 */
    default int markState(long id, String state) {
        return markStateAt(id, state, LocalDateTime.now());
    }

    @Update("UPDATE subscription_video SET state = #{state}, viewed_at = NULL, updated_at = #{now} WHERE id = #{id}")
    int markStateAt(@Param("id") long id, @Param("state") String state, @Param("now") LocalDateTime now);

    /** 设为已查看（仅 state=new 且未读时生效；已查看幂等返回 0，不报错）。 */
    @Update("UPDATE subscription_video SET viewed_at = #{now}, updated_at = #{now} "
            + "WHERE id = #{id} AND state = 'new' AND viewed_at IS NULL")
    int markViewed(@Param("id") long id, @Param("now") LocalDateTime now);

    /**
     * 批量标记当前用户未读 new 为已查看；ids=null 表示全部。
     * 归属过滤走子查询，禁止 UPDATE JOIN（SQLite 兼容）；userId 由服务层取登录用户。
     */
    default int markViewedForUser(long userId, java.util.List<Long> ids, LocalDateTime now) {
        return markViewedForUserAt(userId, ids, now);
    }

    @Update("<script>UPDATE subscription_video SET viewed_at = #{now}, updated_at = #{now} "
            + "WHERE state = 'new' AND viewed_at IS NULL "
            + "AND subscription_id IN (SELECT id FROM creator_subscription WHERE user_id = #{userId}) "
            + "<if test='ids != null'> AND id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</if></script>")
    int markViewedForUserAt(@Param("userId") long userId, @Param("ids") java.util.List<Long> ids,
                            @Param("now") LocalDateTime now);

    /** 该订阅下「已处理」的条目（skipped/queued），用于检查时校验平台侧是否已被删除（2026-12-06）。
     *  只取这两类：new 还在收件箱顶部（用户能看见且很快会处理）、backlog/baseline 不属于「已处理」。 */
    @Select("SELECT * FROM subscription_video WHERE subscription_id = #{subId} "
            + "AND state IN ('skipped','queued') ORDER BY id DESC")
    List<SubscriptionVideo> listHandled(@Param("subId") long subId);

    /** 删除一条记录（2026-12-06：平台侧视频已删除时同步清理，用户口径「这里的记录也应该也删掉」）。
     *  只按主键删，不做软删——这条记录本身就是「已处理动态」的展示缓存，视频没了它没有留存价值。 */
    @Delete("DELETE FROM subscription_video WHERE id = #{id}")
    int deleteById(@Param("id") long id);

    /** 补详情（2026-12-05-11）：flat 列表只有 ID，标题/封面/时长需逐条查详情后回写 */
    default int updateDetails(long subId, String videoId, String title, String cover,
                              BigDecimal duration, LocalDateTime publishedAt) {
        return updateDetailsAt(subId, videoId, title, cover, duration, publishedAt, LocalDateTime.now());
    }

    @Update("UPDATE subscription_video SET title = #{title}, cover = #{cover}, duration = #{duration}, "
            + "published_at = COALESCE(#{publishedAt}, published_at), updated_at = #{now} "
            + "WHERE subscription_id = #{subId} AND video_id = #{videoId}")
    int updateDetailsAt(@Param("subId") long subId,
                        @Param("videoId") String videoId,
                        @Param("title") String title,
                        @Param("cover") String cover,
                        @Param("duration") BigDecimal duration,
                        @Param("publishedAt") LocalDateTime publishedAt,
                        @Param("now") LocalDateTime now);

    /** 标题为空的条目（2026-12-05-11 懒补存量用）：返回 video_id 列表 */
    @Select("SELECT video_id FROM subscription_video "
            + "WHERE subscription_id = #{subId} AND (title IS NULL OR title = '') LIMIT #{limit}")
    List<String> listMissingTitles(@Param("subId") long subId, @Param("limit") int limit);

    /** 缺时长或发布时间的条目（2026-12-06 存量补全用）：返回 video_id 列表。
     *  用于修复历史数据——此前 YouTube 的 enrichDetails 见 title 已存在就跳过，
     *  导致旧的 YouTube 条目 duration/published_at 恒为 NULL。 */
    @Select("SELECT video_id FROM subscription_video "
            + "WHERE subscription_id = #{subId} "
            + "AND (duration IS NULL OR published_at IS NULL OR cover IS NULL OR cover = '') "
            + "ORDER BY id DESC LIMIT #{limit}")
    List<String> listMissingDetails(@Param("subId") long subId, @Param("limit") int limit);

    /** 列表自带的封面/时长/发布时间补进已有条目的空缺（#86）：基线提级成回填条目时用——
     *  老基线建于「检查路径不存这三项」的时期，全是空。只补空缺、不覆盖已有值，也不动标题。 */
    @Update("UPDATE subscription_video SET cover = COALESCE(#{cover}, cover), "
            + "duration = COALESCE(#{duration}, duration), "
            + "published_at = COALESCE(#{publishedAt}, published_at) "
            + "WHERE subscription_id = #{subId} AND video_id = #{videoId}")
    int fillMissingFromList(@Param("subId") long subId, @Param("videoId") String videoId,
                            @Param("cover") String cover, @Param("duration") BigDecimal duration,
                            @Param("publishedAt") LocalDateTime publishedAt);

    /** 标题按视频页校正成功（#86，YouTube）：标题直接换成视频页原始标题并打「已校正」标记；
     *  封面/时长只补空缺（列表自带的够用），发布时间用视频页的精确值（列表里那个是按天近似的）。 */
    default int applyVerifiedTitle(long subId, String videoId, String title, String cover,
                                   BigDecimal duration, LocalDateTime publishedAt) {
        return applyVerifiedTitleAt(subId, videoId, title, cover, duration, publishedAt, LocalDateTime.now());
    }

    @Update("UPDATE subscription_video SET title = #{title}, title_verified = 1, title_tried_at = #{now}, "
            + "cover = COALESCE(#{cover}, cover), duration = COALESCE(#{duration}, duration), "
            + "published_at = COALESCE(#{publishedAt}, published_at), updated_at = #{now} "
            + "WHERE subscription_id = #{subId} AND video_id = #{videoId}")
    int applyVerifiedTitleAt(@Param("subId") long subId, @Param("videoId") String videoId,
                             @Param("title") String title, @Param("cover") String cover,
                             @Param("duration") BigDecimal duration,
                             @Param("publishedAt") LocalDateTime publishedAt,
                             @Param("now") LocalDateTime now);

    /** 标题校正没成功（#86）：只记尝试时间，下次隔 retryMin 分钟再轮到它 */
    default int markTitleTried(long subId, String videoId) {
        return markTitleTriedAt(subId, videoId, LocalDateTime.now());
    }

    @Update("UPDATE subscription_video SET title_tried_at = #{now} "
            + "WHERE subscription_id = #{subId} AND video_id = #{videoId}")
    int markTitleTriedAt(@Param("subId") long subId, @Param("videoId") String videoId,
                         @Param("now") LocalDateTime now);

    /** 某订阅下「封面 / 时长 / 发布时间有缺」的 video_id 集合（#86 检查路径用）。
     *  检查时对已在库、但这三项不全的条目（存量：老代码写死 NULL，补详情又被风控拦掉的）
     *  用频道列表自带的字段补一次——只保空缺，不覆盖已有值、不动标题。 */
    @Select("SELECT video_id FROM subscription_video "
            + "WHERE subscription_id = #{subId} "
            + "AND (duration IS NULL OR published_at IS NULL OR cover IS NULL OR cover = '')")
    List<String> listIncompleteVideoIds(@Param("subId") long subId);

    /** 待校正标题的 YouTube 条目（#86）：只取会展示出来的 new / skipped / backlog——
     *  baseline 任何列表都不展示、queued 已建任务，不为它们打视频页。
     *  最近 retryMin 分钟内试过（失败）的先跳过：不可用的视频（已删除/私有）每次都失败，别每次进页都白打一遍。
     *  排序：没试过的在前（其中动态里的 new 优先、新的在前），其后上次尝试时间从早到晚——
     *  失败过的条目不会挡住还没试过的。
     *  ★时间比较改为 Java 传 cutoff（原 MySQL NOW()/DATE_SUB 在 SQLite 不存在），
     *  MySQL / SQLite 便携版共用。
     *  只用 `>` 不用 `&lt;`：普通 @Select 字符串里的实体不一定被还原成尖括号（见 countSkippedOlderThan）。 */
    default List<SubscriptionVideo> listPendingTitleFix(long userId, int limit, int retryMin) {
        return listPendingTitleFixAt(userId, limit, LocalDateTime.now().minusMinutes(retryMin));
    }

    @Select("SELECT v.* FROM subscription_video v "
            + "JOIN creator_subscription s ON s.id = v.subscription_id "
            + "WHERE s.user_id = #{userId} AND s.platform = 'youtube' "
            + "AND v.title_verified = 0 AND v.state IN ('new','skipped','backlog') "
            + "AND (v.title_tried_at IS NULL OR #{cutoff} > v.title_tried_at) "
            + "ORDER BY (v.title_tried_at IS NULL) DESC, (v.state = 'new') DESC, v.title_tried_at ASC, v.id DESC "
            + "LIMIT #{limit}")
    List<SubscriptionVideo> listPendingTitleFixAt(@Param("userId") long userId,
                                                  @Param("limit") int limit,
                                                  @Param("cutoff") LocalDateTime cutoff);

    /** 某创作者（本订阅）已生成的任务 id 列表（2026-12-05-7 频道专属任务页用） */
    @Select("SELECT task_id FROM subscription_video "
            + "WHERE subscription_id = #{subId} AND task_id IS NOT NULL ORDER BY task_id DESC")
    List<Long> listTaskIds(@Param("subId") long subId);
}
