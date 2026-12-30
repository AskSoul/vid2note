package com.vid2note.common.util;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CacheGuardTest {
    @Test
    void clearIfOverClearsOnlyWhenExceeded() {
        Map<String, String> map = new HashMap<>();
        map.put("a", "1");
        CacheGuard.clearIfOver(map, 1);
        assertEquals(1, map.size());
        map.put("b", "2");
        CacheGuard.clearIfOver(map, 1);
        assertTrue(map.isEmpty());
        CacheGuard.clearIfOver(map, 0);
        map.put("c", "3");
        CacheGuard.clearIfOver(map, 0);
        assertEquals(1, map.size());
    }
}