package com.vid2note.user.dto;

/**
 * 扫码登录轮询状态：waiting=等待扫码 / scanned=已扫码待确认 / confirmed=已确认（Cookie 已入库） /
 * expired=二维码过期 / error=失败。msg 为展示文案。
 */
public record CookieQrStatusVO(String state, String msg) {
}
