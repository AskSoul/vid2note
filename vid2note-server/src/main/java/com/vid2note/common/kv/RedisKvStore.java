package com.vid2note.common.kv;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
@ConditionalOnProperty(name = "vid2note.kv-mode", havingValue = "redis", matchIfMissing = true)
public class RedisKvStore implements KvStore {

    private final StringRedisTemplate redis;

    public RedisKvStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public String get(String key) {
        return redis.opsForValue().get(key);
    }

    @Override
    public void set(String key, String value, Duration ttl) {
        redis.opsForValue().set(key, value, ttl);
    }

    @Override
    public void delete(String key) {
        redis.delete(key);
    }

    @Override
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        Boolean ok = redis.opsForValue().setIfAbsent(key, value, ttl);
        return Boolean.TRUE.equals(ok);
    }

    @Override
    public long increment(String key, Duration ttl) {
        Long v = redis.opsForValue().increment(key);
        if (v != null && v == 1L && ttl != null) {
            redis.expire(key, ttl);
        }
        return v == null ? 0L : v;
    }
}
