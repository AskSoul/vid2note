package com.vid2note.task;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SummaryTemplateMapper extends BaseMapper<SummaryTemplate> {

    /** 删除模板时引用它的任务回退标准总结 */
    @Update("UPDATE video_task SET template_id = NULL WHERE template_id = #{templateId}")
    int clearTemplateRef(@Param("templateId") long templateId);
}
