package com.vid2note.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.PortableCapabilities;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 手机/局域网设备配对鉴权服务（#98 2026-12-26）：
 * - 一次性配对码（8 位无歧义字符，5 分钟有效，按用户仅保留最新一个，用后即焚）；
 * - 长期设备 token（256 位随机，v2n_dt_ 前缀，只持久化 SHA-256 哈希）；
 * - 设备列表/单个撤销/全部失效（跨用户隔离：按 userId 过滤；撤销他人设备返回 false）；
 * - 配对尝试限流（每客户端 5 分钟最多 10 次失败，防暴力猜码）；
 * - 存储 data/config/paired-devices.json（Docker 与便携版共用数据目录，原子写 + 0600 权限；
 *   不建数据库表，删除该文件即全部失效，回滚安全）。
 */
@Service
public class DevicePairingService {

    private static final Logger log = LoggerFactory.getLogger(DevicePairingService.class);
    private static final int STATE_VERSION = 1;
    private static final Duration CODE_TTL = Duration.ofMinutes(5);
    private static final int MAX_ATTEMPTS = 10;
    private static final Duration ATTEMPT_WINDOW = Duration.ofMinutes(5);
    private static final int MAX_DEVICES_PER_USER = 50;
    private static final int TOKEN_BYTES = 32;
    private static final String TOKEN_PREFIX = "v2n_dt_";
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    public static class DevicesFile {
        public int version = STATE_VERSION;
        public List<PairedDevice> devices = new ArrayList<>();
    }

    private static final class PairCode {
        String code;
        long userId;
        long expiresAtMillis;
    }

    public record PairCodeVO(String code, int expiresInSeconds, String expiresAt) {
    }

    public record PairResult(String token, String deviceId, String deviceName, long userId) {
    }

    public record DeviceVO(String id, String name, String createdAt, String lastSeenAt, boolean current) {
    }

    private final ObjectMapper om;
    private final Path storeFile;
    private final Clock clock;
    private final DevicesFile state = new DevicesFile();
    private final Map<String, PairCode> codes = new LinkedHashMap<>();
    private final Map<String, Deque<Long>> failedAttempts = new LinkedHashMap<>();

    @Autowired
    public DevicePairingService(PortableCapabilities caps, ObjectMapper om) {
        this(caps.dataDir().resolve("config").resolve("paired-devices.json"), om, Clock.systemUTC());
    }

    DevicePairingService(Path storeFile, ObjectMapper om, Clock clock) {
        this.om = om;
        this.storeFile = storeFile;
        this.clock = clock;
        load();
    }

    // ================= 配对码 / 配对 =================

    public synchronized PairCodeVO createCode(long userId) {
        long now = clock.millis();
        purgeExpiredCodes(now);
        codes.values().removeIf(c -> c.userId == userId);
        String code = newCode();
        PairCode pc = new PairCode();
        pc.code = code;
        pc.userId = userId;
        pc.expiresAtMillis = now + CODE_TTL.toMillis();
        codes.put(code, pc);
        log.info("已生成设备配对码: userId={}, expiresIn={}s", userId, CODE_TTL.toSeconds());
        return new PairCodeVO(code, (int) CODE_TTL.toSeconds(),
                Instant.ofEpochMilli(pc.expiresAtMillis).toString());
    }

    public synchronized PairResult pair(String rawCode, String rawDeviceName, String clientKey) {
        long now = clock.millis();
        checkAttempts(clientKey, now);
        String code = normalizeCode(rawCode);
        purgeExpiredCodes(now);
        PairCode pc = code.isEmpty() ? null : codes.get(code);
        if (pc == null) {
            recordFailure(clientKey, now);
            throw BizException.badRequest("配对码无效或已过期，请在电脑端重新生成");
        }
        long userId = pc.userId;
        List<PairedDevice> owned = devicesOf(userId);
        if (owned.size() >= MAX_DEVICES_PER_USER) {
            throw BizException.badRequest("已配对设备过多（上限 " + MAX_DEVICES_PER_USER + "），请先在设置中撤销旧设备");
        }
        codes.remove(code);
        clearAttempts(clientKey);
        String token = newToken();
        PairedDevice d = new PairedDevice();
        d.id = UUID.randomUUID().toString();
        d.userId = userId;
        d.name = sanitizeName(rawDeviceName);
        d.tokenHash = hashToken(token);
        d.createdAt = Instant.ofEpochMilli(now).toString();
        d.lastSeenAt = d.createdAt;
        state.devices.add(d);
        save();
        log.info("设备配对成功: deviceId={}, userId={}, name={}", d.id, userId, d.name);
        return new PairResult(token, d.id, d.name, userId);
    }

    public synchronized Optional<PairedDevice> validateToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String hash = hashToken(token.trim());
        for (PairedDevice d : state.devices) {
            if (MessageDigest.isEqual(d.tokenHash.getBytes(StandardCharsets.UTF_8),
                    hash.getBytes(StandardCharsets.UTF_8))) {
                touchLastSeen(d);
                return Optional.of(d);
            }
        }
        return Optional.empty();
    }

    // ================= 设备管理 =================

    public synchronized List<DeviceVO> listDevices(long userId, String currentDeviceId) {
        List<PairedDevice> owned = devicesOf(userId);
        owned.sort(Comparator.comparing((PairedDevice d) -> d.id.equals(currentDeviceId)).reversed()
                .thenComparing((PairedDevice d) -> d.createdAt == null ? "" : d.createdAt, Comparator.reverseOrder()));
        List<DeviceVO> out = new ArrayList<>();
        for (PairedDevice d : owned) {
            out.add(new DeviceVO(d.id, d.name, d.createdAt, d.lastSeenAt, d.id.equals(currentDeviceId)));
        }
        return out;
    }

    public synchronized boolean revokeDevice(long userId, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return false;
        }
        boolean removed = state.devices.removeIf(d -> d.userId == userId && d.id.equals(deviceId));
        if (removed) {
            save();
            log.info("已撤销配对设备: userId={}, deviceId={}", userId, deviceId);
        }
        return removed;
    }

    /** 重命名已配对设备的显示名称（仅限本人设备；名称清洗/截断与配对时一致） */
    public synchronized boolean renameDevice(long userId, String deviceId, String rawName) {
        if (deviceId == null || deviceId.isBlank()) {
            return false;
        }
        for (PairedDevice d : state.devices) {
            if (d.userId == userId && d.id.equals(deviceId)) {
                d.name = sanitizeName(rawName);
                save();
                log.info("已重命名配对设备: userId={}, deviceId={}, name={}", userId, deviceId, d.name);
                return true;
            }
        }
        return false;
    }

    public synchronized int revokeAll(long userId, String keepDeviceId) {
        int before = state.devices.size();
        state.devices.removeIf(d -> d.userId == userId && !d.id.equals(keepDeviceId));
        int removed = before - state.devices.size();
        if (removed > 0) {
            save();
            log.info("已撤销用户全部配对设备: userId={}, revoked={}", userId, removed);
        }
        return removed;
    }

    // ================= 内部 =================

    private void touchLastSeen(PairedDevice d) {
        long now = clock.millis();
        String prev = d.lastSeenAt;
        if (prev != null && !prev.isBlank()) {
            try {
                if (Duration.between(Instant.parse(prev), Instant.ofEpochMilli(now)).toSeconds() < 30) {
                    return;
                }
            } catch (Exception ignored) {
                // 时间格式异常时直接刷新
            }
        }
        d.lastSeenAt = Instant.ofEpochMilli(now).toString();
        save();
    }

    private List<PairedDevice> devicesOf(long userId) {
        List<PairedDevice> out = new ArrayList<>();
        for (PairedDevice d : state.devices) {
            if (d.userId == userId) {
                out.add(d);
            }
        }
        return out;
    }

    private void purgeExpiredCodes(long now) {
        codes.values().removeIf(c -> c.expiresAtMillis <= now);
    }

    private String newCode() {
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < 8; i++) {
                sb.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
            }
            String code = sb.toString();
            if (!codes.containsKey(code)) {
                return code;
            }
        }
        throw new BizException("生成配对码失败，请重试");
    }

    private static String newToken() {
        byte[] raw = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(raw);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private static String normalizeCode(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().toUpperCase(Locale.ROOT).replaceAll("[\\s-]", "");
    }

    private static String sanitizeName(String raw) {
        String s = raw == null ? "" : raw.replaceAll("[\\p{Cntrl}]", "").trim();
        if (s.isEmpty()) {
            return "手机/平板";
        }
        return s.length() > 32 ? s.substring(0, 32) : s;
    }

    static String hashToken(String token) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private void checkAttempts(String clientKey, long now) {
        Deque<Long> q = attemptQueue(clientKey);
        pruneAttempts(q, now);
        if (q.size() >= MAX_ATTEMPTS) {
            throw BizException.rateLimited("配对尝试过于频繁，请 5 分钟后再试");
        }
    }

    private void recordFailure(String clientKey, long now) {
        Deque<Long> q = attemptQueue(clientKey);
        pruneAttempts(q, now);
        q.addLast(now);
        if (failedAttempts.size() > 1000) {
            failedAttempts.clear();
        }
    }

    private void clearAttempts(String clientKey) {
        failedAttempts.remove(clientKey);
    }

    private Deque<Long> attemptQueue(String clientKey) {
        String key = clientKey == null ? "" : clientKey.trim();
        return failedAttempts.computeIfAbsent(key, k -> new ArrayDeque<>());
    }

    private void pruneAttempts(Deque<Long> q, long now) {
        long cutoff = now - ATTEMPT_WINDOW.toMillis();
        while (!q.isEmpty() && q.peekFirst() < cutoff) {
            q.removeFirst();
        }
    }

    private void load() {
        if (!Files.isRegularFile(storeFile)) {
            return;
        }
        try {
            JsonNode n = om.readTree(Files.readString(storeFile, StandardCharsets.UTF_8));
            JsonNode arr = n.path("devices");
            if (arr.isArray()) {
                for (JsonNode v : arr) {
                    PairedDevice d = new PairedDevice();
                    d.id = v.path("id").asText("");
                    d.userId = v.path("userId").asLong(0);
                    d.name = v.path("name").asText("设备");
                    d.tokenHash = v.path("tokenHash").asText("");
                    d.createdAt = v.path("createdAt").asText(null);
                    d.lastSeenAt = v.path("lastSeenAt").asText(null);
                    if (!d.id.isBlank() && !d.tokenHash.isBlank()) {
                        state.devices.add(d);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("读取配对设备文件失败（按空列表处理）: {}", e.getMessage());
            state.devices.clear();
        }
    }

    private void save() {
        try {
            Files.createDirectories(storeFile.getParent());
            Path tmp = storeFile.resolveSibling("paired-devices-" + UUID.randomUUID() + ".tmp");
            Files.writeString(tmp, om.writeValueAsString(state), StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
            } catch (Exception ignored) {
                // Windows 等非 POSIX 文件系统忽略
            }
            try {
                Files.move(tmp, storeFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                Files.move(tmp, storeFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("保存配对设备文件失败: {}", e.getMessage());
        }
    }
}
