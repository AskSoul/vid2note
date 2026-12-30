package com.vid2note.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StripedLocksTest {
    @Test
    void stripedLocksStableAndValidated() {
        StripedLocks locks = new StripedLocks(8);
        assertSame(locks.of(123456789L), locks.of(123456789L));
        assertSame(locks.of(-42L), locks.of(-42L));
        assertNotNull(locks.of(0L));
        assertThrows(IllegalArgumentException.class, () -> new StripedLocks(0));
        assertThrows(IllegalArgumentException.class, () -> new StripedLocks(3));
    }
}