package com.vid2note.user;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserProviderMapper extends BaseMapper<UserProvider> {

    /** 切换启用供应商：先把同用户同 kind 的全部置 0，再启用目标行 */
    @Update("UPDATE user_provider SET enabled = 0 WHERE user_id = #{userId} AND kind = #{kind}")
    int disableAll(@Param("userId") long userId, @Param("kind") String kind);
}
