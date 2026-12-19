package com.group3.mcrescue.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginRateLimiterTest {

    @Test
    void blocksAfterMaxFailuresWithinWindow() {
        LoginRateLimiter limiter = new LoginRateLimiter(3, 60_000);
        long t = 1_000_000L;
        limiter.recordFailure("k", t);
        limiter.recordFailure("k", t + 1);
        assertFalse(limiter.tooManyAttempts("k", t + 2));
        limiter.recordFailure("k", t + 2);
        assertTrue(limiter.tooManyAttempts("k", t + 3));
    }

    @Test
    void windowSlidesAndClearResets() {
        LoginRateLimiter limiter = new LoginRateLimiter(2, 60_000);
        long t = 1_000_000L;
        limiter.recordFailure("k", t);
        limiter.recordFailure("k", t);
        assertTrue(limiter.tooManyAttempts("k", t + 100));
        // Window passed: old failures expire.
        assertFalse(limiter.tooManyAttempts("k", t + 61_000));
        limiter.recordFailure("k", t + 61_000);
        limiter.recordFailure("k", t + 61_001);
        assertTrue(limiter.tooManyAttempts("k", t + 61_002));
        limiter.clear("k");
        assertFalse(limiter.tooManyAttempts("k", t + 61_003));
    }
}
