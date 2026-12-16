package com.vid2note.user.dto;

/** Cookie 卡片元数据编辑（有效期至 + 过期提示）：expiresAt 传 yyyy-MM-dd（空/不传=清除有效期） */
public record CookieMetaReq(String expiresAt, String expireNote) {
}
