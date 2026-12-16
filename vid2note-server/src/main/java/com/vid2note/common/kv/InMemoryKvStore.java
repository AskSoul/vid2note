package com.vid2note.common.kv;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存降级实现：无 Redis 时使用（vid2note.kv-mode=memory）。
 * 仅适合单机开发/小规模部署。
 */
@Component
@ConditionalOnProperty(name = "vid2note.kv-mode", havingValue = "memory")
public class InMemoryKvStore implements KvStore {

    private record Entry(String value, long expireAt) {
    }

    private final Map<String, Entry> store = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> counters = new ConcurrentHashMap<>();

    @Override
    public String get(String key) {
        Entry e = store.get(key);
        if (e == null) {
            return null;
        }
        if (e.expireAt() > 0 && e.expireAt() < System.currentTimeMillis()) {
            store.remove(key);
            return null;
        }
        return e.value();
    }

    @Override
    public void set(String key, String value, Duration ttl) {
        store.put(key, new Entry(value, expireAt(ttl)));
    }

    @Override
    public void delete(String key) {
        store.remove(key);
        counters.remove(key);
    }

    @Override
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        Entry e = new Entry(value, expireAt(ttl));
        return store.putIfAbsent(key, e) == null;
    }

    @Override
    public long increment(String key, Duration ttl) {
        // 计数与窗口必须同生命周期：窗口过期后计数归零重来。
        // 旧实现 counters 只增不清、sweep 只清 store → 限流窗口过期后旧计数仍在，
        // IP/邮箱被「终身封禁」（登录 20 次/15 分钟、验证码 10 次/天 等全部失效为一次性）。
        long expireAt = expireAt(ttl);
        AtomicLong c = counters.compute(key, (k, prev) -> {
            Entry cur = store.get(k);
            boolean live = cur != null && (cur.expireAt() <= 0 || cur.expireAt() > System.currentTimeMillis());
            if (live && prev != null) {
                return prev;
            }
            store.put(k, new Entry("1", expireAt));
            return new AtomicLong();
        });
        return c.incrementAndGet();
    }

    private long expireAt(Duration ttl) {
        return ttl == null || ttl.isNegative() || ttl.isZero() ? 0 : System.currentTimeMillis() + ttl.toMillis();
    }

    @Scheduled(fixedDelay = 60_000)
    public void sweep() {
        long now = System.currentTimeMillis();
        store.entrySet().removeIf(e -> e.getValue().expireAt() > 0 && e.getValue().expireAt() < now);
        // 计数器随窗口一并回收，防无界增长
        counters.keySet().removeIf(k -> {
            Entry e = store.get(k);
            return e == null || (e.expireAt() > 0 && e.expireAt() < now);
        });
    }
}
