package com.vid2note.llm;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** LLM Token 用量记录 Mapper（2026-12-18） */
@Mapper
public interface LlmUsageMapper extends BaseMapper<LlmUsage> {
}
