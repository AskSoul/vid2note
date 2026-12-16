package com.vid2note.user;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 用户界面偏好（2026-12-06）：把原本只存在浏览器 localStorage 的「界面偏好」同步到账号，
 * 实现手机端与电脑端一致。
 *
 * 为什么单独建表而不是塞进 user_setting：
 *  · user_setting 是**按业务字段建列**的强类型表（40+ 列，每加一项都要 Alter + 改 DTO 记录类）；
 *  · 界面偏好是「一堆开关的集合」，键会不断增减（这次 24 项、以后还会加），用 KV 表零成本扩展；
 *  · 也避免污染 SaveSettingsReq 那个已经很长的 record（44 个构造参数）。
 *
 * 值统一存字符串：布尔用 '1'/'0'，数值/枚举照原样——与前端 localStorage 的存储形态完全一致，
 * 同步时可以直接搬运，不需要类型转换。
 */
@TableName("user_ui_pref")
public class UserUiPref {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    /** 偏好键（与前端 localStorage key 同名，如 v2n_show_level，便于比对与迁移） */
    private String prefKey;

    /** 偏好值（字符串；布尔 '1'/'0'） */
    private String prefValue;

    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long v) { this.id = v; }

    public Long getUserId() { return userId; }
    public void setUserId(Long v) { this.userId = v; }

    public String getPrefKey() { return prefKey; }
    public void setPrefKey(String v) { this.prefKey = v; }

    public String getPrefValue() { return prefValue; }
    public void setPrefValue(String v) { this.prefValue = v; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime v) { this.updatedAt = v; }
}