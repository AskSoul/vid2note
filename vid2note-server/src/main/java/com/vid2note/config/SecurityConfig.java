package com.vid2note.config;

import com.vid2note.auth.DeviceAuthFilter;
import com.vid2note.auth.DevicePairingService;
import com.vid2note.auth.LocalUserFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * 2026-12-15 开源单用户化：账号体系已移除，不做登录/角色鉴权。
 * 2026-12-26 #98：非本机设备（局域网/公网经 nginx）访问 /api/** 需先配对（DeviceAuthFilter，在 LocalUserFilter 之前）；
 * 本机回环/Host 本机请求仍免配对，由 LocalUserFilter 固定注入本地用户（id=1，ADMIN）；这里保留同源/CORS 与无状态配置。
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, LocalUserFilter localFilter,
                                           DevicePairingService pairingService,
                                           AppProperties props) throws Exception {
        http.csrf(c -> c.disable())
                .cors(c -> {
                    CorsConfigurationSource src = corsSource(props);
                    if (src != null) {
                        c.configurationSource(src);
                    } else {
                        c.disable(); // 未配置允许来源时不开 CORS：默认同源部署，不反射任意 Origin
                    }
                })
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(reg -> reg.anyRequest().permitAll())
                .addFilterBefore(localFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new DeviceAuthFilter(pairingService), LocalUserFilter.class);
        return http.build();
    }

    /** 未配置 VID2NOTE_CORS_ORIGINS 时返回 null（调用方关闭 CORS） */
    private CorsConfigurationSource corsSource(AppProperties props) {
        List<String> origins = props.getCors().getAllowedOrigins();
        if (origins == null || origins.isEmpty()) {
            return null;
        }
        CorsConfiguration cfg = new CorsConfiguration();
        cfg.setAllowedOrigins(origins);
        cfg.setAllowedMethods(List.of("*"));
        cfg.setAllowedHeaders(List.of("*"));
        cfg.setAllowCredentials(true);
        cfg.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cfg);
        return source;
    }
}
