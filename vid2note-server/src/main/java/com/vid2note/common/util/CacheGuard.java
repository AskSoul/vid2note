package com.vid2note.common.util;

import java.util.Map;

/** 无逐出内存缓存的简单容量护栏：超过上限直接清空（仅用于清空不破坏语义的缓存/提示映射）。 */
public final class CacheGuard {
    private CacheGuard() {
    }

    public static <K, V> void clearIfOver(Map<K, V> map, int maxEntries) {
        if (maxEntries > 0 && map.size() > maxEntries) {
            map.clear();
        }
    }
}