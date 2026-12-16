package com.vid2note.task;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface TaskGroupMapper extends BaseMapper<TaskGroup> {

    /** 删除分组时把组内笔记移出分组（笔记本身不受影响） */
    @Update("UPDATE video_task SET group_id = NULL, board_order = NULL WHERE group_id = #{groupId}")
    int clearGroupRef(@Param("groupId") long groupId);
}
