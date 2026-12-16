package com.vid2note.task;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface TaskCategoryMapper extends BaseMapper<TaskCategory> {

    /** 删除分类时把该分类下的任务置为未分类 */
    @Update("UPDATE video_task SET category_id = NULL WHERE category_id = #{categoryId}")
    int clearCategoryRef(@Param("categoryId") long categoryId);
}
