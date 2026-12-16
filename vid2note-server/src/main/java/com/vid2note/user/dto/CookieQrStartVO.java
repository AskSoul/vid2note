package com.vid2note.user.dto;

/**
 * 扫码登录会话创建（2026-11-20）：ticket=平台侧会话凭据（后续轮询透传），
 * qrContent=二维码内容（前端渲染成 QR 码，手机 App 扫码），ttlSeconds=二维码有效期秒数。
 */
public record CookieQrStartVO(String ticket, String qrContent, long ttlSeconds) {
}
