package com.vid2note.auth;

import java.util.Locale;

/**
 * 手机/局域网设备配对鉴权策略（#98 2026-12-26，纯逻辑便于单测）。
 *
 * 免鉴权白名单（其余 /api/** 一律要求本机或已配对设备）：
 * - 非 /api/ 路径：PWA/前端静态资源（index.html/assets/manifest/sw.js/provider-logos）、/ca.crt、
 *   /lan-ip.txt、/actuator/health、/error、/internal/**（内部接口由 VID2NOTE_INTERNAL_TOKEN 自带校验）；
 *   这些必须在配对前可访问，手机才能加载配对页与下载 CA 证书。
 * - OPTIONS 预检：CORS 预检不带凭证。
 * - POST /api/device/pair：用一次性配对码换取设备 token，未配对设备必须能调用。
 * - /api/device/auth-status：前端启动时判断是否需要在当前设备显示配对门禁（只读布尔/设备名，不含敏感数据）。
 *
 * 本机免配对：TCP 对端为回环地址（127.0.0.0/8、::1）或 Host 头为 localhost/127.0.0.1/::1
 * （Docker 版经 nginx 转发时 server 看到的对端是容器网关，需要靠 nginx 透传的 Host 判断本机浏览器/curl；
 * 浏览器无法伪造 Host，因此不影响局域网手机；公网暴露请走带认证反代或隧道，不要直接暴露端口）。
 */
public final class DeviceAuthPolicy {

    public static final String PAIR_PATH = "/api/device/pair";
    public static final String AUTH_STATUS_PATH = "/api/device/auth-status";

    private DeviceAuthPolicy() {
    }

    /** 返回免鉴权原因；null 表示该请求需要本机或已配对设备凭证。 */
    public static String exemptReason(String method, String path) {
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return "cors-preflight";
        }
        String p = path == null ? "" : path;
        if (!p.startsWith("/api/")) {
            return "non-api-static-or-internal";
        }
        if (PAIR_PATH.equals(p) && "POST".equalsIgnoreCase(method)) {
            return "pair-exchange";
        }
        if (AUTH_STATUS_PATH.equals(p)) {
            return "auth-status";
        }
        return null;
    }

    public static boolean requiresDeviceAuth(String method, String path) {
        return exemptReason(method, path) == null;
    }

    public static boolean isLoopbackAddress(String remoteAddr) {
        if (remoteAddr == null) {
            return false;
        }
        String a = remoteAddr.trim().toLowerCase(Locale.ROOT);
        if (a.startsWith("[") && a.endsWith("]")) {
            a = a.substring(1, a.length() - 1);
        }
        int zone = a.indexOf('%');
        if (zone >= 0) {
            a = a.substring(0, zone);
        }
        if (a.startsWith("::ffff:")) {
            a = a.substring("::ffff:".length());
        }
        return a.startsWith("127.") || "::1".equals(a) || "0:0:0:0:0:0:0:1".equals(a);
    }

    /** Host 头去端口后判断是否本机地址（localhost / 127.x.x.x / ::1）。 */
    public static boolean isLocalHost(String hostHeader) {
        if (hostHeader == null) {
            return false;
        }
        String h = hostHeader.trim().toLowerCase(Locale.ROOT);
        if (h.isEmpty()) {
            return false;
        }
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            if (end > 0) {
                h = h.substring(1, end);
            }
        } else if (h.indexOf(':') >= 0 && h.indexOf(':') == h.lastIndexOf(':')) {
            h = h.substring(0, h.indexOf(':'));
        }
        return "localhost".equals(h) || "::1".equals(h) || h.startsWith("127.");
    }

    /** 本机免配对判定：回环对端，或 Host 为本机地址（Docker/nginx 转发场景）。 */
    public static boolean isLocalRequest(String remoteAddr, String hostHeader) {
        return isLoopbackAddress(remoteAddr) || isLocalHost(hostHeader);
    }
}
