package com.vid2note.common.util;

/** 固定条带锁：按 long key 稳定映射到固定数量锁对象，替代按用户/任务无限增长的锁 Map。 */
public final class StripedLocks {
    private final Object[] locks;

    public StripedLocks(int stripes) {
        if (stripes <= 0 || Integer.bitCount(stripes) != 1) {
            throw new IllegalArgumentException("stripes 必须为 2 的幂且大于 0");
        }
        locks = new Object[stripes];
        for (int i = 0; i < stripes; i++) {
            locks[i] = new Object();
        }
    }

    public Object of(long key) {
        int h = (int) (key ^ (key >>> 32));
        return locks[h & (locks.length - 1)];
    }
}