package com.vid2note.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #98 配对鉴权策略纯逻辑：免鉴权白名单、loopback 判定、Host 本机判定。 */
class DeviceAuthPolicyTest {

    @Test
    void 白名单仅放行配对换码与状态查询及静态非API路径() {
        assertEquals("pair-exchange", DeviceAuthPolicy.exemptReason("POST", "/api/device/pair"));
        assertEquals("auth-status", DeviceAuthPolicy.exemptReason("GET", "/api/device/auth-status"));
        assertEquals("cors-preflight", DeviceAuthPolicy.exemptReason("OPTIONS", "/api/settings"));
        assertEquals("non-api-static-or-internal", DeviceAuthPolicy.exemptReason("GET", "/ca.crt"));
        assertEquals("non-api-static-or-internal", DeviceAuthPolicy.exemptReason("GET", "/lan-ip.txt"));
        assertEquals("non-api-static-or-internal", DeviceAuthPolicy.exemptReason("GET", "/assets/index.js"));
        assertEquals("non-api-static-or-internal", DeviceAuthPolicy.exemptReason("GET", "/index.html"));
        assertEquals("non-api-static-or-internal", DeviceAuthPolicy.exemptReason("POST", "/internal/asr/progress"));
        assertEquals("non-api-static-or-internal", DeviceAuthPolicy.exemptReason("GET", "/actuator/health"));

        assertNull(DeviceAuthPolicy.exemptReason("GET", "/api/settings"));
        assertNull(DeviceAuthPolicy.exemptReason("GET", "/api/tasks/events"));
        assertNull(DeviceAuthPolicy.exemptReason("GET", "/api/tasks/1/files/a.mp4"));
        assertNull(DeviceAuthPolicy.exemptReason("GET", "/api/device/pair"));
        assertNull(DeviceAuthPolicy.exemptReason("GET", "/api/asr/voice-packs"));
        assertNull(DeviceAuthPolicy.exemptReason("POST", "/api/device/pairing-code"));
        assertTrue(DeviceAuthPolicy.requiresDeviceAuth("GET", "/api/settings"));
        assertFalse(DeviceAuthPolicy.requiresDeviceAuth("POST", "/api/device/pair"));
    }

    @Test
    void loopback与localHost识别() {
        assertTrue(DeviceAuthPolicy.isLoopbackAddress("127.0.0.1"));
        assertTrue(DeviceAuthPolicy.isLoopbackAddress("127.8.9.10"));
        assertTrue(DeviceAuthPolicy.isLoopbackAddress("::1"));
        assertTrue(DeviceAuthPolicy.isLoopbackAddress("[::1]"));
        assertTrue(DeviceAuthPolicy.isLoopbackAddress("0:0:0:0:0:0:0:1"));
        assertTrue(DeviceAuthPolicy.isLoopbackAddress("::ffff:127.0.0.1"));
        assertFalse(DeviceAuthPolicy.isLoopbackAddress("192.168.1.20"));
        assertFalse(DeviceAuthPolicy.isLoopbackAddress("172.18.0.1"));
        assertFalse(DeviceAuthPolicy.isLoopbackAddress(null));

        assertTrue(DeviceAuthPolicy.isLocalHost("localhost"));
        assertTrue(DeviceAuthPolicy.isLocalHost("LOCALHOST:8801"));
        assertTrue(DeviceAuthPolicy.isLocalHost("127.0.0.1:8801"));
        assertTrue(DeviceAuthPolicy.isLocalHost("[::1]:8443"));
        assertFalse(DeviceAuthPolicy.isLocalHost("192.168.1.5:8801"));
        assertFalse(DeviceAuthPolicy.isLocalHost("example.com"));
        assertFalse(DeviceAuthPolicy.isLocalHost(""));
    }

    @Test
    void 本机请求判定优先remoteAddr或Host() {
        assertTrue(DeviceAuthPolicy.isLocalRequest("127.0.0.1", "192.168.1.5:8801"));
        assertTrue(DeviceAuthPolicy.isLocalRequest("172.18.0.1", "127.0.0.1:8801"));
        assertTrue(DeviceAuthPolicy.isLocalRequest("172.18.0.1", "localhost:8443"));
        assertFalse(DeviceAuthPolicy.isLocalRequest("192.168.1.50", "192.168.1.5:8801"));
    }
}
