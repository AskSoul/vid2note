package com.vid2note.common.kv;

import java.time.Duration;

/**
 * 键值存储抽象：Redis 实现 + 无 Redis 时的内存降级实现。
 * 用于验证码、Refresh Token、限流计数、登录锁定、上传分片元数据等。
 */
public interface KvStore {

    String get(String key);

    void set(String key, String value, Duration ttl);

    void delete(String key);

    /** 不存在才写入（用于 60s 频控、分布式锁） */
    boolean setIfAbsent(String key, String value, Duration ttl);

    /** 自增；首次自增时设置过期时间。返回自增后的值 */
    long increment(String key, Duration ttl);

    default boolean has(String key) {
        return get(key) != null;
    }
}
