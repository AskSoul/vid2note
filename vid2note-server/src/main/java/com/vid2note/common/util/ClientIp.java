package com.vid2note.common.util;

import jakarta.servlet.http.HttpServletRequest;

public final class ClientIp {

    private ClientIp() {
    }

    public static String of(HttpServletRequest request) {
        // 只信任自家 nginx 设置的 X-Real-IP（nginx.conf 固定 $remote_addr，客户端伪造会在代理层被覆盖）。
        // 不取 X-Forwarded-For 首段：$proxy_add_x_forwarded_for 是追加式，客户端伪造首段即可穿透 IP 限流
        String real = request.getHeader("X-Real-IP");
        if (real != null && !real.isBlank()) {
            return real.trim();
        }
        return request.getRemoteAddr();
    }
}
