package com.vid2note.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * 2026-12-15 开源单用户化：不做登录鉴权，所有请求固定为本地用户。
 * 保留 LoginUser 形态（role=ADMIN）是为了让既有 327 处 @AuthenticationPrincipal 与
 * 服务层 user.id() 调用零改动；用户数据仍落在 user 表 id=1 这一行（开源自托管单用户）。
 */
@Component
public class LocalUserFilter extends OncePerRequestFilter {

    public static final long LOCAL_USER_ID = 1L;

    @Value("${vid2note.local-user-email:local@vid2note}")
    private String localEmail;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            LoginUser user = new LoginUser(LOCAL_USER_ID, localEmail, "ADMIN");
            UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                    user, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
            SecurityContextHolder.getContext().setAuthentication(auth);
        }
        chain.doFilter(request, response);
    }
}
