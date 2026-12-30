package com.vid2note.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #98 设备配对服务单测：一次性配对码/过期/撤销/全部失效/跨用户隔离/限流/持久化/不落明文 token。 */
class DevicePairingServiceTest {

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-26T10:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private Path file;
    private MutableClock clock;
    private DevicePairingService service;

    @BeforeEach
    void setUp() throws Exception {
        Path dir = Files.createTempDirectory("v2n-device-test-");
        file = dir.resolve("config").resolve("paired-devices.json");
        clock = new MutableClock();
        service = new DevicePairingService(file, new ObjectMapper(), clock);
    }

    private DevicePairingService.PairResult pairNew(long userId, String name) {
        String code = service.createCode(userId).code();
        return service.pair(code, name, "192.168.1.50");
    }

    @Test
    void 一次性配对码换取长期token且哈希落盘() throws Exception {
        DevicePairingService.PairCodeVO pc = service.createCode(1L);
        assertEquals(8, pc.code().length());
        assertEquals(300, pc.expiresInSeconds());
        assertTrue(pc.code().matches("[A-HJ-NP-Z2-9]{8}"));

        DevicePairingService.PairResult res = service.pair(pc.code().toLowerCase(), "我的手机", "10.0.0.2");
        assertTrue(res.token().startsWith("v2n_dt_"));
        assertEquals(1L, res.userId());
        assertEquals("我的手机", res.deviceName());

        Optional<PairedDevice> d = service.validateToken(res.token());
        assertTrue(d.isPresent());
        assertEquals(1L, d.get().userId);
        assertEquals(res.deviceId(), d.get().id);
        assertTrue(service.validateToken("v2n_dt_bad").isEmpty());

        // 一次性：同一个码不能再用
        BizException again = assertThrows(BizException.class,
                () -> service.pair(pc.code(), "另一台", "10.0.0.3"));
        assertTrue(again.getMessage().contains("无效或已过期"));

        // 文件只存哈希，不存明文 token/code
        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertFalse(text.contains(res.token()));
        assertTrue(text.contains(DevicePairingService.hashToken(res.token())));
    }

    @Test
    void 配对码过期失效() {
        DevicePairingService.PairCodeVO pc = service.createCode(1L);
        clock.advance(Duration.ofSeconds(301));
        BizException e = assertThrows(BizException.class, () -> service.pair(pc.code(), "手机", "10.0.0.2"));
        assertTrue(e.getMessage().contains("过期"));
    }

    @Test
    void 重复生成配对码使旧码失效() {
        DevicePairingService.PairCodeVO first = service.createCode(1L);
        DevicePairingService.PairCodeVO second = service.createCode(1L);
        assertFalse(first.code().equals(second.code()));
        assertThrows(BizException.class, () -> service.pair(first.code(), "手机", "10.0.0.2"));
        assertNotNull(service.pair(second.code(), "手机", "10.0.0.2").token());
    }

    @Test
    void 设备列表与撤销及全部失效() {
        DevicePairingService.PairResult a = pairNew(1L, "手机A");
        DevicePairingService.PairResult b = pairNew(1L, "平板B");
        DevicePairingService.PairResult c = pairNew(1L, "电脑C");
        List<DevicePairingService.DeviceVO> list = service.listDevices(1L, a.deviceId());
        assertEquals(3, list.size());
        assertTrue(list.get(0).current(), "当前设备排最前");
        assertEquals(a.deviceId(), list.get(0).id());

        assertTrue(service.revokeDevice(1L, b.deviceId()));
        assertTrue(service.validateToken(b.token()).isEmpty());
        assertNotNull(service.validateToken(a.token()).orElse(null));
        assertFalse(service.revokeDevice(1L, b.deviceId()), "重复撤销返回 false");

        int revoked = service.revokeAll(1L, a.deviceId());
        assertEquals(1, revoked, "保留当前设备时仅撤销 c");
        assertNotNull(service.validateToken(a.token()).orElse(null));
        assertTrue(service.validateToken(c.token()).isEmpty());

        int all = service.revokeAll(1L, null);
        assertEquals(1, all);
        assertTrue(service.validateToken(a.token()).isEmpty());
        assertTrue(service.listDevices(1L, null).isEmpty());
    }

    @Test
    void 跨用户隔离_不能查看或撤销他人设备_凭证归属正确() {
        DevicePairingService.PairResult u1 = pairNew(1L, "用户1手机");
        DevicePairingService.PairResult u2 = pairNew(2L, "用户2手机");
        assertEquals(1, service.listDevices(1L, null).size());
        assertEquals(2L, service.listDevices(2L, null).get(0).id().equals(u2.deviceId()) ? 2L : 0L);
        assertFalse(service.revokeDevice(1L, u2.deviceId()), "user1 不能撤销 user2 设备");
        assertNotNull(service.validateToken(u2.token()).orElse(null));
        assertEquals(2L, service.validateToken(u2.token()).map(d -> d.userId).orElse(0L));
        assertEquals(0, service.revokeAll(1L, null) - 1, "user1 全部失效只动自己的 1 台");
        assertNotNull(service.validateToken(u2.token()).orElse(null));
        assertNotNull(service.validateToken(u1.token()).isEmpty() ? "ok" : null);
    }

    @Test
    void 暴力猜码限流与成功清除失败计数() {
        for (int i = 0; i < 10; i++) {
            final String bad = "BADCODE" + i;
            assertThrows(BizException.class, () -> service.pair(bad, "x", "10.0.0.9"));
        }
        String valid = service.createCode(1L).code();
        BizException limited = assertThrows(BizException.class, () -> service.pair(valid, "手机", "10.0.0.9"));
        assertTrue(limited.getMessage().contains("频繁"));
        // 其他客户端不受影响
        assertNotNull(service.pair(valid, "手机", "10.0.0.10").token());
        // 窗口过去后可恢复
        clock.advance(Duration.ofMinutes(6));
        String valid2 = service.createCode(1L).code();
        assertNotNull(service.pair(valid2, "手机", "10.0.0.9").token());
    }

    @Test
    void 设备名清洗与默认值_持久化重载() {
        DevicePairingService.PairResult r1 = pairNew(1L, "   ");
        assertEquals("手机/平板", r1.deviceName());
        DevicePairingService.PairResult r2 = pairNew(1L, "很长的设备名" + "x".repeat(40) + "\u0007");
        assertTrue(r2.deviceName().length() <= 32);
        assertFalse(r2.deviceName().contains("\u0007"));

        DevicePairingService reloaded = new DevicePairingService(file, new ObjectMapper(), clock);
        assertEquals(2, reloaded.listDevices(1L, null).size());
        Optional<PairedDevice> found = reloaded.validateToken(r2.token());
        assertTrue(found.isPresent());
        assertEquals(r2.deviceId(), found.get().id);
    }

    @Test
    void 重命名本人设备_名称清洗持久化_跨用户与不存在拒绝() {
        DevicePairingService.PairResult u1 = pairNew(1L, "手机A");
        DevicePairingService.PairResult u2 = pairNew(2L, "用户2手机");
        assertTrue(service.renameDevice(1L, u1.deviceId(), "  书房平板\u0007  "));
        DevicePairingService.DeviceVO named = service.listDevices(1L, null).get(0);
        assertEquals("书房平板", named.name(), "去控制字符/首尾空白后保存");

        // 空白名称走与配对一致的默认值
        assertTrue(service.renameDevice(1L, u1.deviceId(), "   "));
        assertEquals("手机/平板", service.listDevices(1L, null).get(0).name());

        // 跨用户与不存在的设备拒绝
        assertFalse(service.renameDevice(1L, u2.deviceId(), "改名"));
        assertEquals("用户2手机", service.listDevices(2L, null).get(0).name());
        assertFalse(service.renameDevice(1L, "missing-device", "改名"));

        // 持久化重载后名称仍在
        assertTrue(service.renameDevice(1L, u1.deviceId(), "手机A-新"));
        DevicePairingService reloaded = new DevicePairingService(file, new ObjectMapper(), clock);
        assertEquals("手机A-新", reloaded.listDevices(1L, null).get(0).name());
    }
}
