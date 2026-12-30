package com.vid2note.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetrySupportTest {
    @Test
    void hasMoreAttemptsChecksRemainingAttempts() {
        assertTrue(RetrySupport.hasMoreAttempts(1, 3));
        assertTrue(RetrySupport.hasMoreAttempts(2, 3));
        assertFalse(RetrySupport.hasMoreAttempts(3, 3));
        assertFalse(RetrySupport.hasMoreAttempts(1, 1));
    }

    @Test
    void quadraticDelayMatchesSummarizeBackoff() {
        assertEquals(2000L, RetrySupport.quadraticDelayMs(1, 2000L));
        assertEquals(8000L, RetrySupport.quadraticDelayMs(2, 2000L));
        assertEquals(18000L, RetrySupport.quadraticDelayMs(3, 2000L));
    }

    @Test
    void linearDelayMatchesExistingCallSiteSteps() {
        // SubtitleI18nService: call=1->1500ms, call=2->3000ms
        assertEquals(1500L, RetrySupport.linearDelayMs(1, 1500L));
        assertEquals(3000L, RetrySupport.linearDelayMs(2, 1500L));
        // BailianAsrClient: attempt+1 step, base 1200/800
        assertEquals(1200L, RetrySupport.linearDelayMs(1, 1200L));
        assertEquals(800L, RetrySupport.linearDelayMs(1, 800L));
        assertEquals(1600L, RetrySupport.linearDelayMs(2, 800L));
        // VolcanoAsrClient: attempt=1->2000ms, attempt=2->4000ms
        assertEquals(2000L, RetrySupport.linearDelayMs(1, 2000L));
        assertEquals(4000L, RetrySupport.linearDelayMs(2, 2000L));
    }
}