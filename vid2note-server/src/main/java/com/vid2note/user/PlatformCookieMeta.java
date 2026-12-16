package com.vid2note.user;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 平台 Cookie 卡片元数据（2026-11-20 Cookie管理改版）：每用户每平台一行。
 * Cookie 密文本体仍存 user_setting.xxx_cookie_enc（六平台），本表只记展示/管理用元数据：
 * 保存时间（savedAt，扫码/粘贴导入成功时刷新）、有效期至（expiresAt，用户填写）、过期提示（expireNote）、
 * 最后自检（checkedAt/checkOk/checkMsg）。Cookie 清除时整行删除。
 * 五个可空业务字段全部 FieldStrategy.IGNORED——清除有效期/作废旧检查结果必须能把 null 写进库
 * （MyBatis-Plus 默认 NOT_NULL 策略会忽略 null 字段，update 永远清不掉，探针实测踩坑）。
 */
@TableName("platform_cookie_meta")
public class PlatformCookieMeta {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String platform;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private LocalDateTime expiresAt;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String expireNote;
    private LocalDateTime savedAt;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private LocalDateTime checkedAt;
    /** null=未检查；1=正常；0=失效/异常 */
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private Integer checkOk;
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String checkMsg;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getPlatform() { return platform; }
    public void setPlatform(String platform) { this.platform = platform; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }
    public String getExpireNote() { return expireNote; }
    public void setExpireNote(String expireNote) { this.expireNote = expireNote; }
    public LocalDateTime getSavedAt() { return savedAt; }
    public void setSavedAt(LocalDateTime savedAt) { this.savedAt = savedAt; }
    public LocalDateTime getCheckedAt() { return checkedAt; }
    public void setCheckedAt(LocalDateTime checkedAt) { this.checkedAt = checkedAt; }
    public Integer getCheckOk() { return checkOk; }
    public void setCheckOk(Integer checkOk) { this.checkOk = checkOk; }
    public String getCheckMsg() { return checkMsg; }
    public void setCheckMsg(String checkMsg) { this.checkMsg = checkMsg; }
}
