package com.vid2note.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/**
 * 设备配对鉴权过滤器（#98 2026-12-26）：在 LocalUserFilter 之前执行。
 * - 本机请求（回环/Host 本机）放行，由 LocalUserFilter 固定注入本地用户（保留电脑本机免配对）；
 * - 已配对设备（Header X-V2N-Device-Token 或 Cookie v2n_device_token）校验通过后，以设备归属用户写入 SecurityContext；
 * - 免鉴权白名单（见 DeviceAuthPolicy）放行；
 * - 其余未配对请求返回 HTTP 401 + JSON {code:40101,msg:...}（含 SSE/封面/文件等所有 /api 路径，已配对浏览器由 Cookie 自动携带）。
 * 不记录 token / Cookie 值；日志与响应均不含凭证。
 */
public class DeviceAuthFilter extends OncePerRequestFilter {

    public static final String COOKIE_NAME = "v2n_device_token";
    public static final String HEADER_NAME = "X-V2N-Device-Token";
    public static final String ATTR_LOCAL = "v2n.device.local";
    public static final String ATTR_DEVICE_ID = "v2n.device.id";
    public static final String ATTR_DEVICE_NAME = "v2n.device.name";
    public static final String ATTR_USER_ID = "v2n.device.userId";
    public static final String UNAUTHORIZED_JSON =
            "{\"code\":40101,\"msg\":\"设备未配对：请在电脑端打开「手机连接」扫码或输入配对码后重试\",\"data\":null}";

    private final DevicePairingService pairingService;

    public DeviceAuthFilter(DevicePairingService pairingService) {
        this.pairingService = pairingService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean local = DeviceAuthPolicy.isLocalRequest(request.getRemoteAddr(), request.getHeader("Host"));
        if (local) {
            request.setAttribute(ATTR_LOCAL, true);
            chain.doFilter(request, response);
            return;
        }
        Optional<PairedDevice> device = deviceOf(request);
        if (device.isPresent()) {
            authenticate(request, device.get());
            chain.doFilter(request, response);
            return;
        }
        if (!DeviceAuthPolicy.requiresDeviceAuth(request.getMethod(), request.getRequestURI())) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getOutputStream().write(UNAUTHORIZED_JSON.getBytes(StandardCharsets.UTF_8));
    }

    private Optional<PairedDevice> deviceOf(HttpServletRequest request) {
        String token = request.getHeader(HEADER_NAME);
        if (token == null || token.isBlank()) {
            Cookie[] cookies = request.getCookies();
            if (cookies != null) {
                for (Cookie c : cookies) {
                    if (COOKIE_NAME.equals(c.getName())) {
                        token = c.getValue();
                        break;
                    }
                }
            }
        }
        return pairingService.validateToken(token);
    }

    private void authenticate(HttpServletRequest request, PairedDevice d) {
        LoginUser user = new LoginUser(d.userId, "device:" + d.id, "ADMIN");
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                user, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        request.setAttribute(ATTR_DEVICE_ID, d.id);
        request.setAttribute(ATTR_DEVICE_NAME, d.name);
        request.setAttribute(ATTR_USER_ID, d.userId);
    }
}
