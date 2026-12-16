package com.vid2note.user.dto;

import java.time.LocalDateTime;

/**
 * Cookie管理卡片（2026-11-20）：设置→Cookie管理 每平台一张卡的状态与元数据。
 * qrSupported/checkSupported=false 时前端对应按钮置灰（能力随平台逐个接入）。
 */
public record CookieCardVO(
        String platform,
        String name,
        boolean has,
        LocalDateTime savedAt,
        LocalDateTime expiresAt,
        String expireNote,
        LocalDateTime checkedAt,
        Boolean checkOk,
        String checkMsg,
        boolean qrSupported,
        boolean checkSupported) {
}
