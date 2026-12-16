package com.vid2note.user;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserSettingMapper extends BaseMapper<UserSetting> {

    /** 显式置空：MyBatis-Plus updateById 默认忽略 null 字段，清 Cookie 必须走专门语句 */
    @Update("UPDATE user_setting SET bilibili_cookie_enc = NULL WHERE user_id = #{userId}")
    int clearBilibiliCookie(@Param("userId") long userId);

    @Update("UPDATE user_setting SET douyin_cookie_enc = NULL WHERE user_id = #{userId}")
    int clearDouyinCookie(@Param("userId") long userId);

    @Update("UPDATE user_setting SET youtube_cookie_enc = NULL WHERE user_id = #{userId}")
    int clearYoutubeCookie(@Param("userId") long userId);

    @Update("UPDATE user_setting SET twitter_cookie_enc = NULL WHERE user_id = #{userId}")
    int clearTwitterCookie(@Param("userId") long userId);

    @Update("UPDATE user_setting SET instagram_cookie_enc = NULL WHERE user_id = #{userId}")
    int clearInstagramCookie(@Param("userId") long userId);

    @Update("UPDATE user_setting SET facebook_cookie_enc = NULL WHERE user_id = #{userId}")
    int clearFacebookCookie(@Param("userId") long userId);

    /** 语言学习模式：清除有道/百度查词密钥（MyBatis-Plus 默认忽略 null 字段，同 Cookie 走专门语句） */
    @Update("UPDATE user_setting SET dict_youdao_secret_enc = NULL WHERE user_id = #{userId}")
    int clearYoudaoSecret(@Param("userId") long userId);

    @Update("UPDATE user_setting SET dict_baidu_secret_enc = NULL WHERE user_id = #{userId}")
    int clearBaiduSecret(@Param("userId") long userId);

    /** #87 网盘：断开百度网盘登录（扫码/粘贴登录态置空） */
    @Update("UPDATE user_setting SET baidu_pan_cookie_enc = NULL WHERE user_id = #{userId}")
    int clearBaiduPanCookie(@Param("userId") long userId);
}
