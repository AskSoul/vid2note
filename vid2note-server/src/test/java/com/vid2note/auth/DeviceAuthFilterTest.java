package com.vid2note.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #98 过滤器单测：本机免配对、未配对 401、白名单放行、配对 token 识别与用户归属。 */
class DeviceAuthFilterTest {

    private DevicePairingService service;
    private DeviceAuthFilter filter;

    @BeforeEach
    void setUp() throws Exception {
        Path file = Files.createTempDirectory("v2n-filter-test-").resolve("config").resolve("paired-devices.json");
        service = new DevicePairingService(file, new ObjectMapper(), ClockFix.clock());
        filter = new DeviceAuthFilter(service);
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletRequest req(String method, String path, String remote, String host) {
        MockHttpServletRequest r = new MockHttpServletRequest(method, path);
        r.setRequestURI(path);
        r.setRemoteAddr(remote);
        r.setServerName("test");
        if (host != null) {
            r.addHeader("Host", host);
        }
        return r;
    }

    @Test
    void 本机请求免配对并标记local() throws Exception {
        MockHttpServletRequest r = req("GET", "/api/settings", "127.0.0.1", "127.0.0.1:8801");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(r, resp, chain);
        assertEquals(true, r.getAttribute(DeviceAuthFilter.ATTR_LOCAL));
        assertNotNull(chain.getRequest(), "本机请求应放行");
        assertEquals(200, resp.getStatus());
    }

    @Test
    void Docker转发本机Host也免配对() throws Exception {
        MockHttpServletRequest r = req("GET", "/api/settings", "172.18.0.1", "localhost:8801");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(r, resp, chain);
        assertEquals(true, r.getAttribute(DeviceAuthFilter.ATTR_LOCAL));
        assertNotNull(chain.getRequest());
    }

    @Test
    void 未配对局域网请求返回401且不进入业务链() throws Exception {
        MockHttpServletRequest r = req("GET", "/api/settings", "192.168.1.50", "192.168.1.5:8801");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(r, resp, chain);
        assertEquals(401, resp.getStatus());
        assertNull(chain.getRequest(), "未配对不得进入业务链");
        String body = resp.getContentAsString();
        assertTrue(body.contains("\"code\":40101"));
        assertTrue(body.contains("设备未配对"));
        assertTrue(resp.getHeader("Cache-Control").contains("no-store"));
    }

    @Test
    void 白名单路径与静态资源放行() throws Exception {
        for (String[] p : new String[][]{
                {"POST", "/api/device/pair"},
                {"GET", "/api/device/auth-status"},
                {"GET", "/ca.crt"},
                {"GET", "/lan-ip.txt"},
                {"GET", "/assets/index.js"},
                {"GET", "/manifest.webmanifest"},
                {"POST", "/internal/asr/progress"}}) {
            MockHttpServletRequest r = req(p[0], p[1], "192.168.1.50", "192.168.1.5:8801");
            MockHttpServletResponse resp = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(r, resp, chain);
            assertEquals(200, resp.getStatus(), p[0] + " " + p[1] + " 应放行");
            assertNotNull(chain.getRequest(), p[1] + " 应进入后续链");
        }
    }

    @Test
    void 配对后Header与Cookie均可访问且注入归属用户() throws Exception {
        DevicePairingService.PairResult paired = service.pair(
                service.createCode(1L).code(), "手机", "192.168.1.50");
        // Header 方式
        MockHttpServletRequest r1 = req("GET", "/api/settings", "192.168.1.50", "192.168.1.5:8801");
        r1.addHeader(DeviceAuthFilter.HEADER_NAME, paired.token());
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        MockFilterChain c1 = new MockFilterChain();
        filter.doFilter(r1, resp1, c1);
        assertNotNull(c1.getRequest());
        LoginUser user1 = (LoginUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        assertEquals(1L, user1.id());
        assertEquals(paired.deviceId(), r1.getAttribute(DeviceAuthFilter.ATTR_DEVICE_ID));
        SecurityContextHolder.clearContext();

        // Cookie 方式（图片/SSE/下载自动携带）
        MockHttpServletRequest r2 = req("GET", "/api/tasks/events", "192.168.1.50", "192.168.1.5:8801");
        r2.setCookies(new jakarta.servlet.http.Cookie(DeviceAuthFilter.COOKIE_NAME, paired.token()));
        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        MockFilterChain c2 = new MockFilterChain();
        filter.doFilter(r2, resp2, c2);
        assertNotNull(c2.getRequest());
        assertNotNull(r2.getAttribute(DeviceAuthFilter.ATTR_DEVICE_ID));
        assertEquals(200, resp2.getStatus());
        SecurityContextHolder.clearContext();

        // 撤销后立即拒绝
        service.revokeDevice(1L, paired.deviceId());
        MockHttpServletRequest r3 = req("GET", "/api/settings", "192.168.1.50", "192.168.1.5:8801");
        r3.addHeader(DeviceAuthFilter.HEADER_NAME, paired.token());
        MockHttpServletResponse resp3 = new MockHttpServletResponse();
        FilterChain c3 = new MockFilterChain();
        filter.doFilter(r3, resp3, c3);
        assertEquals(401, resp3.getStatus());
    }

    static final class ClockFix {
        static java.time.Clock clock() {
            return java.time.Clock.fixed(java.time.Instant.parse("2026-12-26T10:00:00Z"), java.time.ZoneOffset.UTC);
        }
    }
}
