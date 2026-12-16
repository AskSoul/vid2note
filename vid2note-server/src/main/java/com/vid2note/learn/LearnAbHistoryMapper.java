package com.vid2note.learn;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface LearnAbHistoryMapper extends BaseMapper<LearnAbHistory> {

    /** 每用户每任务最多保留 limit 条历史，超出时删掉最老的（按 id 升序） */
    @Delete("DELETE FROM learn_ab_history WHERE user_id = #{userId} AND task_id = #{taskId} "
            + "AND id NOT IN (SELECT id FROM (SELECT id FROM learn_ab_history "
            + "WHERE user_id = #{userId} AND task_id = #{taskId} ORDER BY id DESC LIMIT #{limit}) t)")
    int trimOld(@Param("userId") long userId, @Param("taskId") long taskId, @Param("limit") int limit);
}
